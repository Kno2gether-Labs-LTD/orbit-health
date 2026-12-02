package dev.avijit.orbithealth.ui.nav

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType

/** Whether coach notifications may show ([allowed], re-read on every resume) and how to ask for them. */
class CoachNotificationsState(val allowed: Boolean, val ask: () -> Unit)

/** Whether "Turn on" should open the system dialog or the app's notification settings (pure; tested). */
object NotificationAsk {
    enum class Next { DIALOG, SETTINGS }

    /**
     * The dialog until the user has refused for good: asked before and Android won't show the rationale any more (or
     * below API 33, where there is no dialog), then the app's notification settings.
     */
    fun next(sdk: Int, askedBefore: Boolean, showRationale: Boolean): Next = when {
        sdk < 33 -> Next.SETTINGS
        askedBefore && !showRationale -> Next.SETTINGS
        else -> Next.DIALOG
    }
}

/**
 * POST_NOTIFICATIONS for the proactive coach: [CoachNotificationsState.ask] shows the system dialog, and once the user
 * has refused it for good ([NotificationAsk]) opens the app's notification settings instead.
 */
@Composable
fun rememberCoachNotifications(): CoachNotificationsState {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("coach_notifications", android.content.Context.MODE_PRIVATE) }
    var allowed by remember { mutableStateOf(ReminderScheduler.notificationsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = ReminderScheduler.notificationsAllowed(context)
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        prefs.edit().putBoolean("asked", true).apply()
    }
    return CoachNotificationsState(allowed) {
        val activity = context as? android.app.Activity
        val rationale = Build.VERSION.SDK_INT >= 33 && activity != null &&
            androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        when (NotificationAsk.next(Build.VERSION.SDK_INT, prefs.getBoolean("asked", false), rationale)) {
            NotificationAsk.Next.DIALOG -> launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            NotificationAsk.Next.SETTINGS -> runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
}

/** Today's small card while coach notifications are off: check-ins still arrive, in Coach chat only. */
@Composable
fun CoachNotificationsCard(onTurnOn: () -> Unit, modifier: Modifier = Modifier) {
    CoachCard(modifier, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Turn on coach notifications", style = CoachType.BodyStrong)
                Text("Your coach's check-ins show in Coach chat until you do.", style = CoachType.Tiny)
            }
            ChipAction("Turn on", onTurnOn, color = CoachColors.Violet, underline = false)
        }
    }
}
