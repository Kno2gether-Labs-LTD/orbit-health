package dev.avijit.orbithealth.coach

import android.app.AlarmManager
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
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.policyFor
import dev.avijit.orbithealth.ui.nav.Routes
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The mode's own alarms. Only [DAILY_CHECK] still fires: the meal and training-window nudges are folded into the
 * proactive coach's moments (MEAL_CHECK, MORNING_PLAN; coach/moments), which add quiet hours, the daily cap, quick
 * replies and the chat. The other entries stay so an upgrade cancels alarms armed by 0.9 builds before moments.
 */
enum class ModeAlarm { DAILY_CHECK, BREAKFAST, LUNCH, DINNER, TRAINING }

/** When each mode alarm fires next (pure; tested): the daily check; the folded nudges never (null cancels them). */
object ModeAlarmPlan {
    val DAILY_CHECK_AT: LocalTime = LocalTime.of(0, 15)

    @Suppress("UNUSED_PARAMETER")
    fun nextFires(mode: CoachMode, paused: Boolean, mealTimes: Map<String, String>, usualHour: Int?, now: ZonedDateTime): Map<ModeAlarm, ZonedDateTime?> {
        val at = now.toLocalDate().atTime(DAILY_CHECK_AT).atZone(now.zone)
        val daily = if (at.isAfter(now)) at else at.plusDays(1)
        return ModeAlarm.entries.associateWith { if (it == ModeAlarm.DAILY_CHECK) daily else null }
    }
}

class ModeAlarms(private val context: Context) {
    private val app = context.applicationContext

    fun scheduleAll(mode: CoachMode, paused: Boolean, mealTimes: Map<String, String>, usualHour: Int?, now: ZonedDateTime = ZonedDateTime.now()) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        for ((a, at) in ModeAlarmPlan.nextFires(mode, paused, mealTimes, usualHour, now)) {
            val pi = pending(app, a)
            if (at == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), pi)
        }
    }

    companion object {
        const val ACTION = "dev.avijit.orbithealth.action.MODE_ALARM"
        const val EXTRA = "alarm"
        internal const val REQUEST_BASE = 7400

        private fun pending(context: Context, a: ModeAlarm): PendingIntent = PendingIntent.getBroadcast(
            context, REQUEST_BASE + a.ordinal, Intent(context, ModeAlarmReceiver::class.java).setAction(ACTION).putExtra(EXTRA, a.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Runs the daily mode check, then re-arms every mode alarm. */
class ModeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ModeAlarms.ACTION) return
        val alarm = ModeAlarm.entries.firstOrNull { it.name == intent.getStringExtra(ModeAlarms.EXTRA) } ?: return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val graph = (app as OrbitApp).graph
                // An old nudge alarm (armed before moments) does nothing; the moment check covers it.
                if (alarm == ModeAlarm.DAILY_CHECK) graph.runModeCheck()
                graph.armModeAlarms(ZonedDateTime.now().plusMinutes(1))
            } catch (e: Exception) {
                Log.w("OrbitCoach", "mode alarm failed: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }
}
