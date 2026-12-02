package dev.avijit.orbithealth.sync

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import dev.avijit.orbithealth.OrbitApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restarts ring sync after a reboot or an app update, so history keeps flowing without the user
 * opening the app. Starts [SyncService] only when a ring is paired and BLUETOOTH_CONNECT is granted
 * (the connectedDevice foreground service type needs it); otherwise does nothing and never prompts.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS && !shouldRearmReminders(intent.action)) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                restart(
                    old = {
                        val graph = (app as OrbitApp).graph
                        val s = graph.settings.current()
                        // Alarms don't survive a reboot and are wall-clock: re-arm the coach's reminders (local only).
                        if (shouldRearmReminders(intent.action)) runCatching { graph.reminders.scheduleAll(s.reminders, s.coachGoalsStored, s.bedtimeTarget) }
                        if (shouldRearmReminders(intent.action)) runCatching { graph.armModeAlarms() }
                        val paired = s.ringAddress != null
                        val granted = ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) ==
                            PackageManager.PERMISSION_GRANTED
                        if (shouldStartSync(intent.action, paired, granted)) SyncService.start(app)
                    },
                    rearms = listOf(
                        // The private period reminder: sent now if it's due (once per period), otherwise re-armed or cancelled.
                        { rearmPrivateReminder(intent.action, app as dev.avijit.orbithealth.cycle.CycleWiringHost) },
                        // The partner's reminder, and deleting an expired update on time.
                        { rearmPartnerReminder(intent.action, app as dev.avijit.orbithealth.cycle.PartnerAlertsHost) },
                        // Ring battery: a held alert (sent now if overdue), the bedtime check and the flat-ring check.
                        { rearmBattery(intent.action, dev.avijit.orbithealth.coach.BatteryNotifier.of(app)) },
                    ),
                )
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        val ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)

        /** A clock or time-zone change moves every reminder; these never start sync. */
        val TIME_ACTIONS = setOf(Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)

        /** Reminders are re-armed after a reboot, an update, or a clock / time-zone change. */
        fun shouldRearmReminders(action: String?): Boolean = action in ACTIONS || action in TIME_ACTIONS

        /** After a reboot, an update or a clock or time-zone change: the private period reminder. */
        suspend fun rearmPrivateReminder(action: String?, host: dev.avijit.orbithealth.cycle.CycleWiringHost) {
            if (shouldRearmReminders(action)) host.cycleWiring.rearm()
        }

        /** After a reboot, an update or a clock or time-zone change: the partner's reminder and expiry. */
        suspend fun rearmPartnerReminder(action: String?, host: dev.avijit.orbithealth.cycle.PartnerAlertsHost) {
            if (shouldRearmReminders(action)) host.partnerAlerts.rearm()
        }

        /** The ring battery alarms are wall-clock too: re-armed on the same occasions as the reminders. */
        fun shouldRearmBattery(action: String?): Boolean = shouldRearmReminders(action)

        /** After a reboot, an update or a clock change: the ring battery's held alert, bedtime check and flat-ring check. */
        suspend fun rearmBattery(action: String?, battery: dev.avijit.orbithealth.coach.BatteryNotifier) {
            if (shouldRearmBattery(action)) battery.rearm()
        }

        /**
         * The 0.9 work first (the coach's reminders, the mode alarms and sync), so a slow database open in a 0.10 re-arm
         * can't delay it. Then each 0.10 re-arm on its own: one that fails doesn't stop the next, and is logged by its
         * exception's class name only (never its message, which could say what it was doing).
         */
        suspend fun restart(old: suspend () -> Unit, rearms: List<suspend () -> Unit>, log: (String) -> Unit = { Log.w(TAG, it) }) {
            try { old() } catch (e: Exception) { log("could not restart sync: $e") }
            for (r in rearms) runCatching { r() }.onFailure { log("a re-arm failed: ${it.javaClass.simpleName}") }
        }

        private const val TAG = "OrbitBoot"

        /** Pure decision: restart sync only for our actions, with a paired ring and Bluetooth access. */
        fun shouldStartSync(action: String?, paired: Boolean, bluetoothGranted: Boolean): Boolean =
            action in ACTIONS && paired && bluetoothGranted
    }
}
