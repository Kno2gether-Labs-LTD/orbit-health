package dev.avijit.orbithealth.coach

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.R
import androidx.core.app.NotificationManagerCompat
import dev.avijit.orbithealth.prefs.Settings
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.sync.SyncMode
import dev.avijit.orbithealth.sync.SyncState
import dev.avijit.orbithealth.sync.TransportKind
import dev.avijit.orbithealth.sync.isFailedConnect
import dev.avijit.orbithealth.sync.syncModeFor
import androidx.annotation.VisibleForTesting
import dev.avijit.orbithealth.ui.nav.Routes
import dev.avijit.orbithealth.ui.onboarding.OnboardingPermissions
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Ring and scale low-battery notifications on their own "Device battery" channel (on by default; Me › Reminders).
 * Lock screen shows only [ReminderScheduler.PUBLIC_TEXT]. Logs never hold a battery value.
 *
 * The ring's alerts (rules in [BatteryAlerts]): the low alert on a new reading, the daily bedtime check, and "may be
 * flat or out of range" once the link has been lost for 30 minutes after a low reading. All three share one
 * notification, so a later one replaces an earlier one instead of repeating it; a recharge withdraws it, and a
 * reconnect while it says the ring may be flat replaces it with the honest status (R115). Alerts held back by quiet hours, the bedtime check and the flat-ring
 * check are alarms handled by [BatteryReceiver]; everything they need is stored, so they survive process death, and
 * [rearm] sets them again after a reboot, an update or a clock change. The bedtime check never rests on its alarm
 * alone: [rearm] and every sync attempt catch up one that is late or lost (up to an hour), and tomorrow's alarm is
 * armed whatever happens to tonight's check.
 */
class BatteryNotifier(
    context: Context,
    private val settings: Settings,
    /** What the app knows about the ring link right now (SyncEngine), given the settings [step] read. */
    private val live: (SettingsSnapshot) -> RingLive = { NO_RING },
    /** Bluetooth is on and the app may use it. */
    private val bluetoothUsable: () -> Boolean = { OnboardingPermissions.bluetoothGranted(context) && OnboardingPermissions.bluetoothOn(context) },
) {
    private val app = context.applicationContext
    private val lock = Mutex()

    /**
     * [linked]: SyncEngine holds a link. [exclusive]: the app alone reaches for the ring (no vendor app holding it).
     * [connectFailing]: the latest attempt couldn't reach the ring at all. Built by [ringLive].
     */
    data class RingLive(val linked: Boolean, val exclusive: Boolean, val connectFailing: Boolean)

    /** After a battery reading was stored: alert once per discharge, or hold it for quiet hours. */
    suspend fun onRingReading(now: ZonedDateTime = ZonedDateTime.now()) = step(now, BatteryAlerts::onRing)

    /** A held alert is due: checked again and sent (or held again, or dropped). */
    suspend fun deliverHeld(now: ZonedDateTime = ZonedDateTime.now()) = step(now, BatteryAlerts::deliverHeld)

    /**
     * Rule 4: at each sync attempt, on sync start and 30 minutes after the link dropped. While Bluetooth is unusable the
     * 30 minutes start again from now; the alarm moves with them only while rule 4 could still fire. When only a time
     * block stops it, the alarm is armed for when the block ends (fix round 3, Minor 1).
     */
    suspend fun checkFlat(now: ZonedDateTime = ZonedDateTime.now()): Unit = lock.withLock {
        decideLocked(now, BatteryAlerts::checkFlat, restartClock = true)
        val s = settings.current()
        BatteryAlerts.flatRecheckAt(now, situation(s), s.ringAlertState)?.let { arm(it, FLAT_REQUEST, ACTION_FLAT) }
        Unit
    }

    /** After every sync attempt, whatever its outcome: the flat-ring check, and a bedtime check that is due. */
    suspend fun onSyncAttempt(now: ZonedDateTime = ZonedDateTime.now()) {
        try {
            checkFlat(now)
        } finally {
            withContext(NonCancellable) { step(now, BatteryAlerts::bedtimeCheckDue) }
        }
    }

    /** The daily bedtime check's alarm (late or not), then tomorrow's is armed, even if the check fails. */
    suspend fun bedtimeCheck(now: ZonedDateTime = ZonedDateTime.now()) {
        try {
            step(now, BatteryAlerts::bedtimeCheckDue)
        } finally {
            withContext(NonCancellable) { armBedtime(now) }
        }
    }

    /** Plan's "Charge your ring" for a ring that may be flat (rule 7). */
    suspend fun mayBeFlatNow(now: Instant = Instant.now()): Boolean = BatteryAlerts.mayBeFlat(situation(settings.current()), now)

    /**
     * The link came up or went down, under the same lock as every decision (Minor 6). Down: the first moment is stored
     * (kept across process death) and the flat-ring check is armed for 30 minutes later if it could fire. Up: cleared,
     * and the ring is back ([BatteryAlerts.onReconnect]).
     */
    suspend fun onLinked(linked: Boolean, now: Instant = Instant.now()): Unit = lock.withLock {
        if (linked) {
            settings.setRingUnlinkedSince(null)
            cancel(FLAT_REQUEST, ACTION_FLAT)
            decideLocked(now.atZone(java.time.ZoneId.systemDefault()), BatteryAlerts::onReconnect)
        } else if (settings.current().ringAddress != null) {
            val since = settings.markRingUnlinked(now)
            armFlat(since, settings.current(), now)
        }
        Unit
    }

    /** The flat-ring alarm at [since] + 30 minutes, only while rule 4 could still fire (no alarm loop, Minor 1). */
    private fun armFlat(since: Instant, s: SettingsSnapshot, now: Instant) {
        if (BatteryAlerts.flatAlarmWanted(situation(s), s.ringAlertState, now)) arm(since.plus(BatteryAlerts.UNLINKED_FOR), FLAT_REQUEST, ACTION_FLAT)
        else cancel(FLAT_REQUEST, ACTION_FLAT)
    }

    /**
     * After a reboot, an app update, a clock or time-zone change, or an app start: a held alert is sent now if quiet
     * hours are over, or re-armed for when they end in the current zone; a bedtime check that is due (its alarm was
     * lost) is sent; and the bedtime and flat-ring alarms are set again.
     */
    suspend fun rearm(now: ZonedDateTime = ZonedDateTime.now()) {
        try {
            if (settings.current().ringLowHeld) deliverHeld(now)
            step(now, BatteryAlerts::bedtimeCheckDue)
        } finally {
            withContext(NonCancellable) {
                armBedtime(now)
                val s = settings.current()
                s.ringUnlinkedSince?.let { lock.withLock { armFlat(it, s, now.toInstant()) } }
            }
        }
    }

    /** The next bedtime check (none while alerts are off or no ring is paired). */
    suspend fun armBedtime(now: ZonedDateTime = ZonedDateTime.now()) {
        val s = settings.current()
        if (!s.batteryAlerts || s.ringAddress == null) {
            cancel(BEDTIME_REQUEST, ACTION_BEDTIME)
            return
        }
        val at = BatteryAlerts.nextBedtimeCheck(now, s.bedtimeTarget, s.reminders.quiet(s.coachGoals, s.bedtimeTarget))
        arm(at.toInstant(), BEDTIME_REQUEST, ACTION_BEDTIME)
    }

    /** The ring was forgotten or replaced (its stored battery and alert state are already cleared): no alarms, no notice. */
    fun forgetRing() {
        cancel(HELD_REQUEST, ACTION_HELD)
        cancel(FLAT_REQUEST, ACTION_FLAT)
        app.getSystemService(NotificationManager::class.java)?.cancel(RING_ID)
    }

    /** One decision under the lock, from one settings read (the link's mode is judged from that same read). */
    private suspend fun step(
        now: ZonedDateTime,
        decide: (ZonedDateTime, BatteryAlerts.RingSituation, BatteryAlerts.RingState) -> Pair<BatteryAlerts.RingState, BatteryAlerts.RingAction>,
        restartClock: Boolean = false,
    ) = lock.withLock { decideLocked(now, decide, restartClock) }

    /** [step]'s body; the caller holds [lock]. */
    private suspend fun decideLocked(
        now: ZonedDateTime,
        decide: (ZonedDateTime, BatteryAlerts.RingSituation, BatteryAlerts.RingState) -> Pair<BatteryAlerts.RingState, BatteryAlerts.RingAction>,
        restartClock: Boolean = false,
    ) {
        val s = settings.current()
        val before = s.ringAlertState
        var sit = situation(s)
        if (restartClock && BatteryAlerts.restartUnlinkedClock(sit, now.toInstant())) {
            settings.setRingUnlinkedSince(now.toInstant())
            sit = sit.copy(unlinkedSince = now.toInstant())
            if (BatteryAlerts.flatAlarmWanted(sit, before, now.toInstant())) arm(now.toInstant().plus(BatteryAlerts.UNLINKED_FOR), FLAT_REQUEST, ACTION_FLAT)
            else cancel(FLAT_REQUEST, ACTION_FLAT)
        }
        val (state, action) = decide(now, sit, before)
        if (state != before) settings.setRingAlertState(state)
        when (action) {
            is BatteryAlerts.RingAction.Notify -> post(RING_ID, action.message.title, action.message.body, Routes.ME, silent = action.silent)
            is BatteryAlerts.RingAction.Hold -> arm(action.until.toInstant(), HELD_REQUEST, ACTION_HELD)
            BatteryAlerts.RingAction.Clear -> app.getSystemService(NotificationManager::class.java)?.cancel(RING_ID)
            BatteryAlerts.RingAction.None -> Unit
        }
        // The flat notice stopped being true and nothing replaced it: withdraw it. Not while the next current reading is
        // still to replace it with the honest status (replaceFlat, fix round 4): the link alone never empties 7300.
        if (before.flatShowing && !state.flatShowing && action !is BatteryAlerts.RingAction.Notify && !state.replaceFlat) withdrawFlatNotice()
        if (before.held && !state.held) cancel(HELD_REQUEST, ACTION_HELD)
        // Held without a Hold (the honest status in quiet hours, R115): its alarm still has to be set.
        if (!before.held && state.held && action !is BatteryAlerts.RingAction.Hold) state.heldUntil?.let { arm(it, HELD_REQUEST, ACTION_HELD) }
    }

    private fun situation(s: SettingsSnapshot): BatteryAlerts.RingSituation {
        val l = if (s.ringAddress == null) NO_RING else live(s) // no ring: nothing to ask SyncEngine
        return BatteryAlerts.RingSituation(
            paired = s.ringAddress != null, pct = s.ringBatteryPct, at = s.ringBatteryAt, linked = l.linked,
            unlinkedSince = s.ringUnlinkedSince, exclusive = l.exclusive,
            bluetoothOn = bluetoothUsable(),
            threshold = s.ringLowThreshold, enabled = s.batteryAlerts && notificationsOn(),
            quiet = s.reminders.quiet(s.coachGoals, s.bedtimeTarget), bedtime = s.bedtimeTarget,
            connectFailing = l.connectFailing,
        )
    }

    /** The ring is back: a notice saying it may be flat is no longer true (any other ring notice stays). */
    private fun withdrawFlatNotice() {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val shown = nm.activeNotifications.firstOrNull { it.id == RING_ID } ?: return
        if (shown.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == BatteryAlerts.FLAT_TITLE) nm.cancel(RING_ID)
    }

    /** The permission is granted and notifications aren't switched off for the app. */
    private fun notificationsOn(): Boolean =
        ReminderScheduler.notificationsAllowed(app) && NotificationManagerCompat.from(app).areNotificationsEnabled()

    /** After a weigh-in reported the scale's battery. [percentTrusted]: the family's report is a real percentage. */
    suspend fun onScaleReading(percentTrusted: Boolean, lowFlag: Boolean = false, now: ZonedDateTime = ZonedDateTime.now()) {
        val s = settings.current()
        val (q0, q1) = s.reminders.quiet(s.coachGoals, s.bedtimeTarget)
        val quiet = ReminderSchedule.inQuietHours(now.toLocalTime(), q0, q1)
        val (notified, notify) = BatteryAlerts.onScale(
            s.scaleBatteryPct, percentTrusted, lowFlag, s.scaleLowNotified,
            s.batteryAlerts && !quiet && ReminderScheduler.notificationsAllowed(app),
        )
        if (notified != s.scaleLowNotified) settings.setScaleLowNotified(notified)
        if (notify) post(SCALE_ID, BatteryAlerts.SCALE_TITLE, BatteryAlerts.SCALE_MESSAGE, Routes.WEIGHT)
    }

    private fun arm(at: Instant, request: Int, action: String) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent(app, request, action))
    }

    private fun cancel(request: Int, action: String) {
        app.getSystemService(AlarmManager::class.java)?.cancel(intent(app, request, action))
    }

    /** [silent]: no sound or vibration (the channel's sound included), with the same private lock-screen version. */
    private fun post(id: Int, title: String, body: String, route: String, silent: Boolean = false) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Device battery", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            app, id, Intent(app, MainActivity::class.java).putExtra(ReminderScheduler.EXTRA_OPEN, route)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val public = NotificationCompat.Builder(app, CHANNEL_ID).setSmallIcon(R.drawable.ic_logo_mono)
            .setContentTitle(ReminderScheduler.PUBLIC_TEXT).build()
        nm.notify(
            id,
            NotificationCompat.Builder(app, CHANNEL_ID).setSmallIcon(R.drawable.ic_logo_mono)
                .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(open).setAutoCancel(true).setSilent(silent)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
                .setCategory(NotificationCompat.CATEGORY_STATUS).build(),
        )
    }

    companion object {
        const val CHANNEL_ID = "device_battery"
        const val ACTION_HELD = "dev.avijit.orbithealth.action.BATTERY_HELD"
        const val ACTION_BEDTIME = "dev.avijit.orbithealth.action.BATTERY_BEDTIME"
        const val ACTION_FLAT = "dev.avijit.orbithealth.action.BATTERY_FLAT"
        val ACTIONS = setOf(ACTION_HELD, ACTION_BEDTIME, ACTION_FLAT)
        private val NO_RING = RingLive(linked = false, exclusive = false, connectFailing = false)

        /**
         * What the battery alerts need to know about the ring link, from SyncEngine's [state] and [linked] and the mode
         * of the settings the alert just read ([kind], [vendorAppInstalled]), never from a cold-start default. Reconnects
         * failing only mean something while the app alone reaches for the ring. Idle and Connecting are alike: neither
         * is a failed connect (the cold-start race, Minor 2).
         */
        fun ringLive(state: SyncState, linked: Boolean, kind: TransportKind, vendorAppInstalled: Boolean): RingLive = RingLive(
            linked = linked,
            exclusive = syncModeFor(kind, vendorAppInstalled) == SyncMode.EXCLUSIVE && state !is SyncState.RingBusy,
            connectFailing = state.isFailedConnect,
        )

        /** Tests only: the notifier the receivers use instead of the app graph's. */
        @VisibleForTesting @Volatile internal var forTests: BatteryNotifier? = null

        /** The app's notifier (what [BatteryReceiver] and BootReceiver call). */
        fun of(context: Context): BatteryNotifier = forTests ?: (context.applicationContext as OrbitApp).graph.battery
        /** Every ring battery message (low, flat, bedtime): a later one replaces the one before. */
        internal const val RING_ID = 7300
        internal const val SCALE_ID = 7301
        internal const val HELD_REQUEST = 7302
        internal const val BEDTIME_REQUEST = 7303
        internal const val FLAT_REQUEST = 7304

        private fun intent(context: Context, request: Int, action: String): PendingIntent = PendingIntent.getBroadcast(
            context, request, Intent(context, BatteryReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** A ring battery alarm: a held alert is due, the bedtime check, or the flat-ring check. */
class BatteryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in BatteryNotifier.ACTIONS) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val battery = BatteryNotifier.of(app)
                when (action) {
                    BatteryNotifier.ACTION_HELD -> battery.deliverHeld()
                    BatteryNotifier.ACTION_BEDTIME -> battery.bedtimeCheck()
                    BatteryNotifier.ACTION_FLAT -> battery.checkFlat()
                }
            } catch (e: Exception) {
                Log.w("OrbitBattery", "battery alarm failed: ${e.javaClass.simpleName}") // never values
            } finally {
                pending.finish()
            }
        }
    }
}
