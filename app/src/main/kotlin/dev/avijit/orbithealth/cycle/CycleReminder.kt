package dev.avijit.orbithealth.cycle

import android.app.AlarmManager
import android.app.NotificationChannel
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

/** Quiet hours, [start] to [end], which may wrap midnight. */
data class QuietHours(val start: LocalTime, val end: LocalTime)

/**
 * The optional period reminder: once, at 09:00 local time, 2 days before the earliest date her period may start. It's
 * private: the notification says only [CycleCopy.REMINDER_TEXT], on the lock screen too, and opens Today behind the app
 * lock, never a cycle screen. Its channel, notification id and alarm request code are its own. No date, phase or log
 * ever goes into the notification, its id, its tag, the alarm's intent or a log.
 *
 * [CycleWiring] runs it after every change to her log or settings, at midnight, after a time-zone or clock change, a
 * reboot or an app update, and when it fires. Each time, if it's [due] it goes the fired path straight away (the claim
 * keeps it to once per period), so passing 09:00 while it's still due never cancels it. When it fires, everything is
 * checked again before anything shows. If 09:00 falls inside quiet hours, it's sent when they end (R111).
 */
class CycleReminder(context: Context) {
    private val app = context.applicationContext

    /**
     * Arms the next reminder, or cancels it when there's none: turned off, protection on or unknown, no estimate, or
     * nothing left to send for this period. Callers send it first if it's [due].
     */
    fun reschedule(view: CycleView, enabled: Boolean, now: ZonedDateTime, quiet: QuietHours? = null) =
        arm(nextFire(view, enabled, now, quiet))

    private fun arm(at: ZonedDateTime?) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        if (at == null) am.cancel(alarm(app)) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), alarm(app))
    }

    /**
     * The alarm went off, or it's [due] now: checks everything again, shows the reminder (once for this period, unless
     * saving the claim fails after the post: then nothing is recorded, and the next check can show it again), then arms
     * the next one. True if it was shown. [claim] is given the post: it records the period only if the post
     * worked, and says whether it was new and sent.
     *
     * The re-arm is in a finally (R114 e), so a throw (from the claim, the post or saving) never leaves it unarmed. If
     * nothing was shown, it's tried again [RETRY_MINUTES] later while still before the start day; the alarm it already
     * used is gone, and nothing else would try before an edit, midnight or a restart. If it was shown and then saving
     * threw, there's no retry, so a retry can't show it twice.
     */
    suspend fun fired(
        view: CycleView, enabled: Boolean, now: ZonedDateTime, quiet: QuietHours? = null,
        claim: suspend (LocalDate, suspend () -> Boolean) -> Boolean,
    ): Boolean {
        val start = view.nextPeriod?.from
        var posted = false
        var threw = true
        try {
            val show = start != null && due(view, enabled, now, quiet) && ReminderScheduler.notificationsAllowed(app) &&
                claim(start) { post().also { posted = it } }
            threw = false
            return show
        } finally {
            val retry = now.plusMinutes(RETRY_MINUTES).takeIf { threw && !posted && shouldPost(view, enabled, it.toLocalDate()) }
            if (retry != null) arm(retry) else reschedule(view, enabled, now.plusMinutes(1), quiet)
        }
    }

    /** Shows the reminder; false if it couldn't. Call it only when [due] says so. */
    fun post(): Boolean {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        ensureChannel(app)
        nm.notify(NOTIFICATION_ID, build(app))
        return true
    }

    companion object {
        const val ACTION = "dev.avijit.orbithealth.action.PRIVATE_REMINDER"
        /** Generic, because system settings show it to anyone holding the phone. */
        const val CHANNEL_ID = "private_reminder"
        const val CHANNEL_NAME = "Private reminders"
        /** Not used by any other notification or alarm (see ReminderScheduler, BatteryNotifier, ModeAlarms, moments). */
        const val NOTIFICATION_ID = 7500
        const val ALARM_REQUEST = 7501
        const val OPEN_REQUEST = 7502
        val AT: LocalTime = LocalTime.of(9, 0)
        const val DAYS_BEFORE = 2L
        /**
         * After a throw with nothing shown, the next try is this much later. Worst case: while the fault lasts, it can
         * repeat every 15 minutes until the start day.
         */
        const val RETRY_MINUTES = 15L

        /** Made at app start for everyone, so its presence in system settings says nothing about cycle tracking. */
        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT))
            }
        }

        /** Send it now: [shouldPost] holds, it's 09:00 or later on the day (or the day after), and it isn't quiet hours. */
        fun due(view: CycleView, enabled: Boolean, now: ZonedDateTime, quiet: QuietHours? = null): Boolean {
            val start = view.nextPeriod?.from ?: return false
            val today = now.toLocalDate()
            val passed = today > start.minusDays(DAYS_BEFORE) || !now.toLocalTime().isBefore(AT)
            return shouldPost(view, enabled, today) && passed && !quiet.has(now.toLocalTime())
        }

        /**
         * 09:00 local, 2 days before the earliest estimated start, or the end of quiet hours if 09:00 is inside them. Once
         * that has passed: the end of the quiet hours it's in while still due, otherwise null (it's sent straight away
         * when due, see [due], or there's nothing left to send). Null too if it's off or there's no estimate, and if the
         * time would fall on the start day or later: so when it's still unsent as quiet hours begin on the eve of the
         * start day, and they end on the start day, it's dropped (R114 c). By then "before my period" no longer holds,
         * and Today's own line covers the start day.
         */
        fun nextFire(view: CycleView, enabled: Boolean, now: ZonedDateTime, quiet: QuietHours? = null): ZonedDateTime? {
            val start = view.nextPeriod?.from ?: return null
            if (!enabled || view.late) return null
            val planned = start.minusDays(DAYS_BEFORE).atTime(AT).atZone(now.zone).let { at -> if (quiet.has(at.toLocalTime())) quiet!!.endAfter(at) else at }
            val next = when {
                planned.isAfter(now) -> planned
                shouldPost(view, enabled, now.toLocalDate()) && quiet.has(now.toLocalTime()) -> quiet!!.endAfter(now)
                else -> null
            }
            return next?.takeIf { it.toLocalDate() < start }
        }

        private fun QuietHours?.has(t: LocalTime) = this != null && ReminderSchedule.inQuietHours(t, start, end)

        /** The first end of these quiet hours after [t]. */
        private fun QuietHours.endAfter(t: ZonedDateTime): ZonedDateTime =
            t.toLocalDate().atTime(end).atZone(t.zone).let { if (it.isAfter(t)) it else it.plusDays(1) }

        /** When it fires: still on, still an estimate, and today is the day (or the day after, if the alarm was late). */
        fun shouldPost(view: CycleView, enabled: Boolean, today: LocalDate): Boolean {
            val start = view.nextPeriod?.from ?: return false
            return enabled && !view.late && today >= start.minusDays(DAYS_BEFORE) && today < start
        }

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
            val public = NotificationCompat.Builder(context, CHANNEL_ID).setSmallIcon(R.drawable.ic_logo_mono)
                .setContentTitle(CycleCopy.REMINDER_TEXT).build()
            return NotificationCompat.Builder(context, CHANNEL_ID)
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
