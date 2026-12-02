package dev.avijit.orbithealth.coach.moments

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.R
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.sync.MomentRequest as K
import dev.avijit.orbithealth.ui.nav.Routes
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Coach moments as notifications on the "Coach" channel (default importance). The lock screen shows only
 * [ReminderScheduler.PUBLIC_TEXT]. Tapping opens Coach chat at the moment; up to 3 quick replies are actions: most are
 * answered in the background by [MomentReplyReceiver] (the app never opens), and the ones that need a screen (a photo,
 * typing a meal, the plan) open it.
 */
class AndroidMomentNotifier(context: Context) : MomentNotifier {
    private val app = context.applicationContext

    override fun allowed(): Boolean = ReminderScheduler.notificationsAllowed(app)

    override fun show(m: CoachMoment) {
        if (!allowed()) return
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(nm)
        val public = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_logo_mono).setContentTitle(ReminderScheduler.PUBLIC_TEXT).build()
        val b = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_logo_mono)
            .setContentTitle("Orbit")
            .setContentText(m.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(m.text))
            .setContentIntent(openChat(app, m.id))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
        // Gone on its own once the moment can't be answered (the end of its day; a get-to-know question's second day).
        val left = m.validUntil(java.time.ZoneId.systemDefault()) - System.currentTimeMillis()
        if (left <= 0) return
        b.setTimeoutAfter(left)
        for ((i, r) in m.replies.take(MAX_ACTIONS).withIndex()) {
            // Every quick reply changes the plan, a check-in or the server's scopes: never from a locked screen.
            b.addAction(
                NotificationCompat.Action.Builder(0, r.label, replyIntent(app, m, r, i)).setAuthenticationRequired(true).build(),
            )
        }
        nm.notify(notificationId(m.id), b.build())
    }

    override fun cancel(m: CoachMoment) {
        app.getSystemService(NotificationManager::class.java)?.cancel(notificationId(m.id))
    }

    companion object {
        const val CHANNEL = "coach"
        const val MAX_ACTIONS = 3
        const val ACTION_REPLY = "dev.avijit.orbithealth.action.MOMENT_REPLY"
        const val EXTRA_MOMENT = "dev.avijit.orbithealth.extra.MOMENT"
        const val EXTRA_REPLY = "dev.avijit.orbithealth.extra.MOMENT_REPLY"

        fun ensureChannel(nm: NotificationManager) {
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Coach", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Your coach's check-ins and questions"
                })
            }
        }

        internal const val ID_BASE = 8000

        fun notificationId(momentId: String) = ID_BASE + Math.floorMod(momentId.hashCode(), 100_000)

        /** Coach chat, scrolled to [momentId]. */
        fun openChat(context: Context, momentId: String): PendingIntent = PendingIntent.getActivity(
            context, notificationId(momentId),
            Intent(context, MainActivity::class.java).putExtra(ReminderScheduler.EXTRA_OPEN, Routes.COACH).putExtra(EXTRA_MOMENT, momentId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** The screen a reply needs, or null when it is answered in the background. */
        fun screenFor(m: CoachMoment, replyId: String): String? {
            val meal = Meal.of(m.facts[MomentFacts.MEAL]?.uppercase()) ?: Meal.SNACK
            return when {
                m.kind == K.MEAL_CHECK && replyId == MomentCopy.PHOTO -> Routes.foodPhoto(meal)
                m.kind == K.MEAL_CHECK && replyId == MomentCopy.PROOF -> Routes.foodProof(meal)
                m.kind == K.MEAL_CHECK && replyId == MomentCopy.TYPE -> Routes.food(meal)
                m.kind == K.WEEKLY_REVIEW && replyId == MomentCopy.SEE_PLAN -> Routes.PLAN
                else -> null
            }
        }

        private fun replyIntent(context: Context, m: CoachMoment, r: MomentReply, index: Int): PendingIntent {
            val code = notificationId(m.id) * 4 + index + 1
            val screen = screenFor(m, r.id)
            return if (screen != null) PendingIntent.getActivity(
                context, code,
                Intent(context, MainActivity::class.java).putExtra(ReminderScheduler.EXTRA_OPEN, screen)
                    .putExtra(EXTRA_MOMENT, m.id).putExtra(EXTRA_REPLY, r.id)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ) else PendingIntent.getBroadcast(
                context, code,
                Intent(context, MomentReplyReceiver::class.java).setAction(ACTION_REPLY).putExtra(EXTRA_MOMENT, m.id).putExtra(EXTRA_REPLY, r.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}

/** A quick reply tapped on a notification: answered without opening the app (our own PendingIntents only). */
class MomentReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidMomentNotifier.ACTION_REPLY) return
        val moment = intent.getStringExtra(AndroidMomentNotifier.EXTRA_MOMENT) ?: return
        val reply = intent.getStringExtra(AndroidMomentNotifier.EXTRA_REPLY) ?: return
        val app = context.applicationContext as? OrbitApp ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val outcome = app.graph.coachMoments.answer(moment, reply, fromNotification = true)
                // A reply that needs a screen after all (unwell → the Not feeling right sheet): open the chat there.
                if (outcome?.open == MomentOpen.NOT_FEELING_RIGHT) app.graph.pendingSheet.value = true
            } catch (e: Exception) {
                Log.w("OrbitCoach", "moment reply failed: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Wakes the moment check as the next window opens: one inexact, idle-allowed alarm (like ReminderScheduler; no exact
 * alarm permission), re-armed by every check. The 15-minute worker stays as the backstop.
 */
class AlarmMomentWaker(context: Context) : MomentWaker {
    private val app = context.applicationContext

    override fun wakeAt(epochMs: Long) {
        val am = app.getSystemService(android.app.AlarmManager::class.java) ?: return
        am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, epochMs, pending(app))
    }

    companion object {
        const val ACTION = "dev.avijit.orbithealth.action.MOMENT_CHECK"
        internal const val REQUEST = 7900
        fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, REQUEST, Intent(context, MomentAlarmReceiver::class.java).setAction(ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** The wake-up alarm: runs the moment check (which arms the next one). */
class MomentAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmMomentWaker.ACTION) return
        val app = context.applicationContext as? OrbitApp ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.graph.coachMoments.check()
            } catch (t: Throwable) {
                Log.w("OrbitCoach", "moment alarm failed: ${t.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }
}

/** The moment check, every 15 minutes (inexact, with flex) while the app is installed. */
class MomentWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? OrbitApp ?: return Result.success()
        try {
            app.graph.coachMoments.check()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w("OrbitCoach", "moment check skipped: ${t.javaClass.simpleName}")
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "coach_moments"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<MomentWorker>(15, TimeUnit.MINUTES, 5, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
