package dev.avijit.orbithealth.coach

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.R
import dev.avijit.orbithealth.ui.nav.Routes
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Local reminders on AlarmManager (no WorkManager dependency): one inexact, idle-allowed alarm per [ReminderKind],
 * re-armed after each fire, on settings changes ([dev.avijit.orbithealth.AppGraph.start]) and after a reboot or an
 * update ([dev.avijit.orbithealth.sync.BootReceiver]). Nothing leaves the phone; inexact alarms need no special
 * permission.
 */
class ReminderScheduler(private val context: Context) {
    private val app = context.applicationContext

    /**
     * Arms (or cancels) every reminder's next fire after [now]. [goals] is the user's own choice
     * (SettingsSnapshot.coachGoalsStored): null cancels everything, so nobody is nudged before choosing goals.
     */
    fun scheduleAll(prefs: ReminderPrefs, goals: CoachGoals?, bedtime: LocalTime, now: ZonedDateTime = ZonedDateTime.now()) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        for ((k, next) in ReminderSchedule.nextFires(prefs, goals, bedtime, now)) {
            val pi = pending(app, k)
            if (next == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), pi)
        }
    }

    companion object {
        const val ACTION = "dev.avijit.orbithealth.action.COACH_REMINDER"
        const val EXTRA_KIND = "kind"
        /** MainActivity opens this route when started from a reminder. */
        const val EXTRA_OPEN = "dev.avijit.orbithealth.extra.OPEN_ROUTE"
        /** All a locked screen ever shows of a coach or battery notification. */
        const val PUBLIC_TEXT = "Orbit Health · you have a reminder"
        // Alarm request codes, open request codes and notification ids: one per kind, from these.
        internal const val ALARM_BASE = 7000
        internal const val OPEN_BASE = 7100
        internal const val NOTIFY_BASE = 7200

        /**
         * The route a launch asks to open: the reminder extra, unless the activity was relaunched from recents
         * (the old intent is replayed then, and must not navigate again).
         */
        fun openRouteOf(extra: String?, flags: Int): String? =
            extra.takeIf { flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }

        private fun pending(context: Context, k: ReminderKind): PendingIntent = PendingIntent.getBroadcast(
            context, ALARM_BASE + k.ordinal,
            Intent(context, ReminderReceiver::class.java).setAction(ACTION).putExtra(EXTRA_KIND, k.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** One channel per reminder kind, so each can be silenced in system settings too. */
        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            for (k in ReminderKind.entries) {
                if (nm.getNotificationChannel(k.channelId) == null) {
                    nm.createNotificationChannel(NotificationChannel(k.channelId, k.channelName, NotificationManager.IMPORTANCE_DEFAULT))
                }
            }
        }

        fun notificationsAllowed(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        /** Where tapping a reminder goes. */
        fun routeFor(k: ReminderKind): String = when (k) {
            ReminderKind.WEIGH_IN -> Routes.WEIGH_IN
            ReminderKind.BREAKFAST, ReminderKind.LUNCH, ReminderKind.DINNER -> Routes.food(k.meal)
            ReminderKind.WAIST -> Routes.WAIST
            ReminderKind.WIND_DOWN -> Routes.SLEEP
            ReminderKind.RING -> Routes.TODAY
            ReminderKind.STEPS -> Routes.BODY
        }

        internal fun post(context: Context, k: ReminderKind, title: String, body: String) {
            ensureChannels(context)
            val open = PendingIntent.getActivity(
                context, OPEN_BASE + k.ordinal,
                Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN, routeFor(k))
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // On the lock screen only PUBLIC_TEXT shows (no steps or health numbers); the text appears once unlocked.
            val public = NotificationCompat.Builder(context, k.channelId).setSmallIcon(R.drawable.ic_logo_mono)
                .setContentTitle(PUBLIC_TEXT).build()
            val n = NotificationCompat.Builder(context, k.channelId)
                .setSmallIcon(R.drawable.ic_logo_mono)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(NOTIFY_BASE + k.ordinal, n)
        }
    }
}

/**
 * Fires one reminder: shows it only if [ReminderSchedule.shouldNotify] (on, outside quiet hours, in today's plan
 * and not already done, checked against the database right now), then arms the next one.
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == dev.avijit.orbithealth.cycle.CycleReminder.ACTION) return privateReminder(context)
        if (intent.action == dev.avijit.orbithealth.cycle.PartnerReminder.ACTION) return partnerReminder(context)
        if (intent.action != ReminderScheduler.ACTION) return
        val kind = ReminderKind.entries.firstOrNull { it.name == intent.getStringExtra(ReminderScheduler.EXTRA_KIND) } ?: return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val graph = (app as OrbitApp).graph
                val s = graph.settings.current()
                val now = ZonedDateTime.now()
                // Nothing before the user has chosen goals (a "Not now" stays a no).
                if (s.coachGoalsStored != null) {
                    // The same facts Today shows: Today's readiness-tuned step target, completions recorded.
                    val facts = graph.coach.facts(now)
                    runCatching { graph.coach.record(facts) }
                    if (ReminderSchedule.shouldNotify(kind, s.reminders, facts) && ReminderScheduler.notificationsAllowed(app)) {
                        val (title, body) = ReminderSchedule.message(kind, facts.today, facts)
                        ReminderScheduler.post(app, kind, title, body)
                    }
                }
                // Re-arm from a minute on, so a fire a little early never lands twice today.
                graph.reminders.scheduleAll(s.reminders, s.coachGoalsStored, s.bedtimeTarget, now.plusMinutes(1))
            } catch (e: Exception) {
                Log.w("OrbitCoach", "reminder failed: ${e.javaClass.simpleName}") // never values
            } finally {
                pending.finish()
            }
        }
    }

    /** The period reminder: checked again before it shows, then re-armed. Never logged, not even a failure. */
    private fun privateReminder(context: Context) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                (app as dev.avijit.orbithealth.cycle.CycleWiringHost).cycleWiring.fired()
            } catch (e: Exception) {
                // Nothing is logged: even a failure would show that cycle tracking is in use.
            } finally {
                pending.finish()
            }
        }
    }

    /** The partner's reminder and expiry: checked again before anything shows, then re-armed. Never logged. */
    private fun partnerReminder(context: Context) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                (app as dev.avijit.orbithealth.cycle.PartnerAlertsHost).partnerAlerts.fired()
            } catch (e: Exception) {
                // Nothing is logged: even a failure would show that partner sharing is in use.
            } finally {
                pending.finish()
            }
        }
    }
}
