package dev.avijit.orbithealth.cycle

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.R
import dev.avijit.orbithealth.coach.ReminderReceiver
import dev.avijit.orbithealth.coach.ReminderSchedule
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.ui.cycle.CycleCopy
import dev.avijit.orbithealth.ui.nav.Routes
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.retryWhen

/** Implemented by the app, so the receivers can reach [PartnerAlerts] (tests use their own application). */
interface PartnerAlertsHost {
    val partnerAlerts: PartnerAlerts
}

/**
 * The partner's optional reminder: once, at 09:00 local time on the first day of the likely fertile range she shared
 * (or the day after, if the phone was off). It's private like the period reminder: it says only
 * [CycleCopy.REMINDER_TEXT], on the lock screen too, and opens Today behind the app lock. There's never a pregnancy
 * reminder: only the fertile range can arm it.
 *
 * The same alarm also wakes the phone the day an update expires, so its content is deleted on time. Its ids and request
 * codes are its own. No date, name or phase ever goes into the notification, its id, its tag, the alarm's intent or a log.
 */
class PartnerReminder(context: Context) {
    private val app = context.applicationContext

    /** Arms the next time anything needs doing, or cancels it. */
    fun arm(at: ZonedDateTime?) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        if (at == null) am.cancel(alarm(app)) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), alarm(app))
    }

    /** Shows the reminder; false if it couldn't. */
    fun post(): Boolean {
        if (!ReminderScheduler.notificationsAllowed(app)) return false
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        CycleReminder.ensureChannel(app)
        nm.notify(NOTIFICATION_ID, build(app))
        return true
    }

    companion object {
        /** Generic, like the period reminder's. */
        const val ACTION = "dev.avijit.orbithealth.action.PRIVATE_REMINDER_2"
        /** Not used by any other notification or alarm (battery 7300s, modes 7400s, cycle 7500s, coach 7000-7200s, moments 7900 and 8000+). */
        const val NOTIFICATION_ID = 7600
        const val ALARM_REQUEST = 7601
        const val OPEN_REQUEST = 7602
        val AT: LocalTime = LocalTime.of(9, 0)

        /** The day it's for: the first day of a shown fertile range. Null for anything else, including a week. */
        fun startOf(shown: PartnerUpdate?): LocalDate? = StoredUpdate.strictDate(shown?.fertileFrom)

        /**
         * How long a check waits after failed reads before it tries again: 15 minutes after the first, an hour after the
         * second, then once a day. [failures] counts the failures in a row, this one included.
         */
        fun retryAfter(failures: Int): java.time.Duration = when {
            failures <= 1 -> java.time.Duration.ofMinutes(15)
            failures == 2 -> java.time.Duration.ofHours(1)
            else -> java.time.Duration.ofDays(1)
        }

        /**
         * Send it now: on, a shown fertile range starts today (or started yesterday), it's 09:00 or later, and it isn't
         * quiet hours (the same rule as [CycleReminder]: it waits for them to end).
         */
        fun due(shown: PartnerUpdate?, on: Boolean, now: ZonedDateTime, quiet: QuietHours? = null): Boolean {
            val start = startOf(shown) ?: return false
            val today = now.toLocalDate()
            return on && (today == start && !now.toLocalTime().isBefore(AT) || today == start.plusDays(1)) &&
                !quiet.has(now.toLocalTime())
        }

        /**
         * The next alarm: 09:00 on the start day while that's ahead (or the end of quiet hours, if 09:00 is inside them),
         * the end of the quiet hours it's in while it's still due, or the start of the day [stored] stops showing, so its
         * content is deleted on time. Whichever is first; null if none. The reminder is never later than the day after
         * the start.
         */
        fun nextFire(shown: PartnerUpdate?, stored: PartnerUpdate?, on: Boolean, now: ZonedDateTime, quiet: QuietHours? = null): ZonedDateTime? {
            val start = startOf(shown)?.takeIf { on }
            val remind = start?.let {
                val planned = it.atTime(AT).atZone(now.zone).let { at -> if (quiet.has(at.toLocalTime())) quiet!!.endAfter(at) else at }
                val today = now.toLocalDate()
                when {
                    planned.isAfter(now) -> planned
                    (today == it || today == it.plusDays(1)) && quiet.has(now.toLocalTime()) -> quiet!!.endAfter(now)
                    else -> null
                }?.takeIf { at -> at.toLocalDate() <= it.plusDays(1) }
            }
            val purge = StoredUpdate.goneOn(stored)?.atStartOfDay(now.zone)?.takeIf { it.isAfter(now) }
            return listOfNotNull(remind, purge).minOrNull()
        }

        private fun QuietHours?.has(t: LocalTime) = this != null && ReminderSchedule.inQuietHours(t, start, end)

        /** The first end of these quiet hours after [t]. */
        private fun QuietHours.endAfter(t: ZonedDateTime): ZonedDateTime =
            t.toLocalDate().atTime(end).atZone(t.zone).let { if (it.isAfter(t)) it else it.plusDays(1) }

        internal fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, ALARM_REQUEST, Intent(context, ReminderReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        internal fun build(context: Context): android.app.Notification {
            val open = PendingIntent.getActivity(
                context, OPEN_REQUEST,
                Intent(context, MainActivity::class.java).putExtra(ReminderScheduler.EXTRA_OPEN, Routes.TODAY)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val public = NotificationCompat.Builder(context, CycleReminder.CHANNEL_ID).setSmallIcon(R.drawable.ic_logo_mono)
                .setContentTitle(CycleCopy.REMINDER_TEXT).build()
            return NotificationCompat.Builder(context, CycleReminder.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_logo_mono)
                .setContentTitle(CycleCopy.REMINDER_TEXT)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .build()
        }
    }
}

/**
 * The partner's Android wiring, like [CycleWiring]: deletes expired content, sends the reminder if it's due (once per
 * range) and arms the next alarm. It runs when the app opens and follows the link, when the alarm fires (everything is
 * checked again first), and after a reboot, an app update or a clock or time-zone change. Passing 09:00 never loses
 * the reminder: if it's due, it's sent. It follows the same quiet hours as her own reminder. If the reads for the next
 * alarm fail, it tries again instead of cancelling: in 15 minutes, then an hour, then once a day, until a read works.
 * Nothing here is ever logged, not even a failure.
 */
class PartnerAlerts(
    private val repo: suspend () -> PartnerRepository,
    private val reminder: PartnerReminder,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
    /** Emits when the date may have changed (midnight or a time-zone change). */
    private val dateChanges: Flow<Any?> = flowOf(Unit),
    private val quiet: Flow<QuietHours?> = flowOf(null),
) {
    /** Failed reads in a row (in memory: a new process starts again at 15 minutes). */
    private val failures = java.util.concurrent.atomic.AtomicInteger()

    suspend fun rearm() = check()

    suspend fun fired() = check()

    private suspend fun check() {
        val r = repo()
        val at = now()
        val today = at.toLocalDate()
        val q = runCatching { quiet.first() }.getOrNull()
        try {
            r.purgeExpired(today)
            val link = r.partner.first()
            val on = link != null && link.reminder && r.ageCheck() == AgeCheck.ADULT
            val shown = if (link == null) null else r.visible(today).first()
            if (due(shown, on, at, q)) r.claimReminder(startOf(shown)!!) { reminder.post() }
        } finally {
            // Always re-armed from what's stored now, even if something above threw. If those reads fail, it tries again
            // later rather than cancelling (backing off): nothing expired shows meanwhile, because what shows is decided
            // when read.
            val next = runCatching {
                val stored = r.stored()
                val link = r.partner.first()
                val on = link != null && link.reminder && r.ageCheck() == AgeCheck.ADULT
                val shown = r.visible(today).first()
                // From the time this check started, so one that starts just before 09:00 still arms 09:00.
                PartnerReminder.nextFire(shown, stored, on, at, q)
            }.onSuccess { failures.set(0) }
                .getOrElse { now().plus(PartnerReminder.retryAfter(failures.incrementAndGet())) }
            reminder.arm(next)
        }
    }

    /** Follows his link, the date and the quiet hours. Runs until cancelled; a failed read is tried again after a minute. */
    suspend fun follow() {
        flow { val r = repo(); emitAll(combine(r.partner, dateChanges, quiet) { link, _, _ -> link }) }
            .retryWhen { _, _ -> delay(RETRY_MS); true }
            .collect { runCatching { check() } }
    }

    private fun due(shown: PartnerUpdate?, on: Boolean, at: ZonedDateTime, q: QuietHours?) = PartnerReminder.due(shown, on, at, q)

    private fun startOf(shown: PartnerUpdate?) = PartnerReminder.startOf(shown)

    private companion object {
        const val RETRY_MS = 60_000L
    }
}
