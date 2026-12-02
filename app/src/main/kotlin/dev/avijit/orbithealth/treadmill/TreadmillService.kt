package dev.avijit.orbithealth.treadmill

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.IBinder
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps a treadmill session going with the app closed or the screen off (type connectedDevice). Its ongoing
 * notification shows time, distance, steps and speed with Stop, −0.5 and +0.5 (each a user tap). It also plays the
 * session's cues (a short beep and a vibration for a programme card, the end, a stretch nudge or an alert) and posts
 * "Time for a stretch?". It stops itself when the session ends.
 */
class TreadmillService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private val feature get() = (application as OrbitApp).graph.treadmill
    private val tone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }.getOrNull() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = feature.session
        handle(intent?.action, session)
        when (intent?.action) {
            // "I've stopped it at the console": first a confirmation, then (on Clear) the stuck state goes.
            ACTION_CLEAR_ASK -> getSystemService(NotificationManager::class.java).notify(CONFIRM_ID, confirmClear())
            ACTION_CLEAR_CONFIRM -> { getSystemService(NotificationManager::class.java).cancel(CONFIRM_ID); session.clearStuck() }
            ACTION_CLEAR_CANCEL -> getSystemService(NotificationManager::class.java).cancel(CONFIRM_ID)
        }
        try {
            startForeground(ONGOING_ID, ongoing(session.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            Log.w(TAG, "cannot start foreground: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!observing) {
            observing = true
            var seenActive = false
            fun done() { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            scope.launch {
                session.state.collect { s ->
                    if (s.needsForeground) seenActive = true
                    // Ended, and the belt is still (or out of reach): the in-app summary takes over.
                    if (seenActive && !s.needsForeground) { done(); return@collect }
                    getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoing(s))
                    kotlinx.coroutines.delay(1_000) // at most once a second
                }
            }
            scope.launch {
                // The tap didn't start a session (the belt never ran): nothing to keep alive.
                kotlinx.coroutines.delay(TreadmillSession.START_TIMEOUT_MS + 5_000)
                if (!seenActive) done()
            }
            scope.launch {
                session.cues.collect { cue ->
                    cue()
                    if (cue == Cue.STRETCH) getSystemService(NotificationManager::class.java).notify(NUDGE_ID, nudge())
                }
            }
        }
        // Never restarted by the system: a session only ever starts from a tap.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        tone?.release()
        super.onDestroy()
    }

    private fun cue() {
        runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150) }
        runCatching {
            getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Treadmill session", NotificationManager.IMPORTANCE_LOW))
        if (nm.getNotificationChannel(NUDGE_CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(NUDGE_CHANNEL, "Treadmill nudges", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun open(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(name: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, TreadmillService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun ongoing(s: TreadmillState): Notification {
        channels()
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_logo_mono)
            .setContentTitle(TreadmillText.notificationTitle(s))
            .setContentText(TreadmillText.notificationLine(s))
            .setContentIntent(open())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            // Stop must show (and work) on a locked screen, even with sensitive content hidden.
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        notificationActions(s).forEachIndexed { i, a ->
            b.addAction(NotificationCompat.Action.Builder(0, a.label, action(a.action, i + 1)).setAuthenticationRequired(a.needsUnlock).build())
        }
        return b.build()
    }

    private fun confirmClear(): Notification {
        channels()
        return NotificationCompat.Builder(this, NUDGE_CHANNEL)
            .setSmallIcon(R.drawable.ic_logo_mono)
            .setContentTitle(TreadmillText.CLEAR_STUCK)
            .setContentText(TreadmillText.CLEAR_STUCK_CONFIRM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .addAction(0, "Clear", action(ACTION_CLEAR_CONFIRM, 10))
            .addAction(0, "Cancel", action(ACTION_CLEAR_CANCEL, 11))
            .build()
    }

    private fun nudge(): Notification {
        channels()
        return NotificationCompat.Builder(this, NUDGE_CHANNEL)
            .setSmallIcon(R.drawable.ic_logo_mono)
            .setContentTitle(TreadmillText.STRETCH)
            .setContentText("You've been walking a while. Slow down or stop for a minute and stretch.")
            .setContentIntent(open())
            .setAutoCancel(true)
            .build()
    }

    /** One notification button: what it does and whether the phone must be unlocked first. */
    data class NotificationAction(val action: String, val label: String, val needsUnlock: Boolean)

    companion object {
        /**
         * Stop always, usable on a locked screen; while running, −0.5 (slower is always safe) and +0.5, which needs the
         * phone unlocked so nobody can speed the belt up from the lock screen.
         */
        fun notificationActions(s: TreadmillState): List<NotificationAction> = buildList {
            // (the service itself runs while needsForeground: a session, a Stop pending, or a moving belt)
            add(NotificationAction(ACTION_STOP, "Stop", needsUnlock = false))
            if (s.phase == Phase.RUNNING && !s.linkLost && !s.stopping && s.linkUp) {
                add(NotificationAction(ACTION_SLOWER, "−0.5", needsUnlock = false))
                add(NotificationAction(ACTION_FASTER, "+0.5", needsUnlock = true))
            }
            // Unreachable: let the user say they stopped it (asks to confirm first).
            if (s.canClearStuck) add(NotificationAction(ACTION_CLEAR_ASK, "Stopped at console", needsUnlock = false))
        }

        /** What a notification button does to the belt. */
        internal fun handle(action: String?, session: TreadmillSession) {
            when (action) {
                ACTION_STOP -> session.stop()
                ACTION_SLOWER -> session.slower()
                ACTION_FASTER -> session.faster()
            }
        }

        private const val TAG = "OrbitTreadmill"
        private const val CHANNEL = "treadmill"
        private const val NUDGE_CHANNEL = "treadmill_nudge"
        internal const val ONGOING_ID = 0x7EAD
        internal const val NUDGE_ID = 0x7EAE
        const val ACTION_STOP = "dev.avijit.orbithealth.treadmill.STOP"
        const val ACTION_SLOWER = "dev.avijit.orbithealth.treadmill.SLOWER"
        const val ACTION_FASTER = "dev.avijit.orbithealth.treadmill.FASTER"
        const val ACTION_CLEAR_ASK = "dev.avijit.orbithealth.treadmill.CLEAR_ASK"
        const val ACTION_CLEAR_CONFIRM = "dev.avijit.orbithealth.treadmill.CLEAR_CONFIRM"
        const val ACTION_CLEAR_CANCEL = "dev.avijit.orbithealth.treadmill.CLEAR_CANCEL"
        internal const val CONFIRM_ID = 0x7EAF

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, TreadmillService::class.java)) }
                .onFailure { Log.w(TAG, "service not started: ${it.javaClass.simpleName}") }
        }
    }
}
