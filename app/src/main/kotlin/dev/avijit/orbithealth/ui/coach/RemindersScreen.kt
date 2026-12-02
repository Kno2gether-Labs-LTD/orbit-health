package dev.avijit.orbithealth.ui.coach

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.ReminderKind
import dev.avijit.orbithealth.coach.ReminderSchedule
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.coach.ReminderSetting
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ui.components.GhostButton
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitSheet
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.components.StepperRow
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RemindersDeps(
    val settings: Flow<SettingsSnapshot>,
    val set: suspend (ReminderKind, ReminderSetting) -> Unit,
    val setQuiet: suspend (LocalTime?, LocalTime?) -> Unit,
    val markNotificationsAsked: suspend () -> Unit = {},
    val setBatteryAlerts: suspend (Boolean) -> Unit = {},
    val setRingThreshold: suspend (Int) -> Unit = {},
)

/** [conflict]: its time falls in quiet hours, so it would never show. */
data class ReminderRow(val kind: ReminderKind, val on: Boolean, val time: LocalTime, val custom: Boolean, val caption: String, val conflict: Boolean = false)
data class RemindersUiState(
    val loaded: Boolean = false,
    val rows: List<ReminderRow> = emptyList(),
    val quietStart: LocalTime = LocalTime.MIDNIGHT,
    val quietEnd: LocalTime = LocalTime.MIDNIGHT,
    /** Quiet hours follow the bedtime and wake time (the default). */
    val quietFollowsSleep: Boolean = true,
    /** "Device battery" alerts and the ring's threshold. */
    val batteryAlerts: Boolean = true,
    val ringThreshold: Int = dev.avijit.orbithealth.coach.BatteryAlerts.RING_DEFAULT_THRESHOLD,
)

class RemindersViewModel(private val deps: RemindersDeps) : ViewModel() {
    val state: StateFlow<RemindersUiState> = deps.settings.map { s ->
        val g = s.coachGoals
        RemindersUiState(
            loaded = true,
            rows = ReminderKind.entries.map { k ->
                val set = s.reminders.of(k)
                val t = ReminderSchedule.timeFor(k, s.reminders, g, s.bedtimeTarget)
                ReminderRow(
                    k, set.enabled, t, set.time != null, RemindersCopy.caption(k, set.time != null),
                    conflict = ReminderSchedule.conflictsWithQuiet(k, s.reminders, g, s.bedtimeTarget),
                )
            },
            quietStart = s.reminders.quiet(g, s.bedtimeTarget).first, quietEnd = s.reminders.quiet(g, s.bedtimeTarget).second,
            quietFollowsSleep = s.reminders.quietFollowsSleep,
            batteryAlerts = s.batteryAlerts, ringThreshold = s.ringLowThreshold,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RemindersUiState())

    fun toggle(r: ReminderRow, on: Boolean) { viewModelScope.launch { deps.set(r.kind, ReminderSetting(on, if (r.custom) r.time else null)) } }
    fun setTime(r: ReminderRow, t: LocalTime?) { viewModelScope.launch { deps.set(r.kind, ReminderSetting(r.on, t)) } }
    fun setQuiet(start: LocalTime?, end: LocalTime?) { viewModelScope.launch { deps.setQuiet(start, end) } }
    fun setBatteryAlerts(on: Boolean) { viewModelScope.launch { deps.setBatteryAlerts(on) } }
    fun setRingThreshold(pct: Int) { viewModelScope.launch { deps.setRingThreshold(pct) } }
    fun notificationsAsked() { viewModelScope.launch { deps.markNotificationsAsked() } }
}

object RemindersCopy {
    fun caption(k: ReminderKind, custom: Boolean): String {
        val base = when (k) {
            ReminderKind.WEIGH_IN -> if (custom) "Only if you haven't weighed in" else "15 min after you wake · only if you haven't weighed in"
            ReminderKind.BREAKFAST, ReminderKind.LUNCH, ReminderKind.DINNER -> "Only if that meal isn't logged"
            ReminderKind.WAIST -> "Sundays · only if not done this week"
            ReminderKind.WIND_DOWN -> if (custom) "Lights low, screens down" else "45 min before your bedtime"
            ReminderKind.RING -> "Only when the ring hasn't synced for 6 h"
            ReminderKind.STEPS -> "Only if you're short of your steps"
        }
        return base
    }
}

/**
 * Me › Reminders: every reminder with its own switch and time (tap the row to change the time), and quiet hours.
 * Reminders are local notifications and never fire for something already done.
 */
@Composable
fun RemindersScreen(vm: RemindersViewModel, onBack: () -> Unit) {
    val st by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editing by remember { mutableStateOf<ReminderRow?>(null) }
    var quiet by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(ReminderScheduler.notificationsAllowed(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { g -> allowed = g; vm.notificationsAsked() }
    CoachScaffold("Me", "Reminders", "", onBack = onBack) {
        if (!st.loaded) return@CoachScaffold
        Text(
            "Gentle nudges at the moments that matter. They stay on this phone and stay quiet once the thing is done.",
            style = OrbitTypography.Lead, modifier = Modifier.padding(top = 10.dp),
        )
        if (!allowed && Build.VERSION.SDK_INT >= 33) {
            TintedCard(OrbitPalette.Attention, Modifier.padding(top = 16.dp).fillMaxWidth()) {
                Text("Notifications are off for Orbit Health", style = OrbitTypography.BodyStrong)
                Text("Reminders can't show until Android allows them.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                WarmButton("Allow notifications", {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }, Modifier.fillMaxWidth())
                GhostButton("Open system settings", {
                    runCatching {
                        context.startActivity(
                            Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }, Modifier.padding(top = 8.dp).fillMaxWidth())
            }
        }
        CoachLabel("Reminders")
        ListCard {
            st.rows.forEachIndexed { i, r ->
                ListRow(
                    r.kind.label, first = i == 0,
                    caption = if (r.conflict && r.on) "${r.time} · in quiet hours, so it won't show. Change its time or quiet hours."
                    else "${r.time} · ${r.caption}",
                    onClick = { editing = r },
                    trailing = { OrbitToggle(r.on, onCheckedChange = { vm.toggle(r, it) }) },
                )
            }
        }
        CoachLabel("Device battery")
        ListCard {
            ListRow(
                "Low battery alerts", first = true, caption = BATTERY_ALERTS_CAPTION,
                onClick = { vm.setBatteryAlerts(!st.batteryAlerts) },
                trailing = { OrbitToggle(st.batteryAlerts, onCheckedChange = vm::setBatteryAlerts) },
            )
            StepperRow(
                "Ring alert at", "%", st.ringThreshold.toString(), null, first = false, onValue = {},
                onStep = { vm.setRingThreshold((st.ringThreshold + 5 * it).coerceIn(5, 60)) }, readOnly = true,
            )
        }
        CoachLabel("Quiet hours")
        ListCard {
            ListRow(
                "Quiet hours", first = true, value = "${st.quietStart}–${st.quietEnd}", chevron = true,
                caption = if (st.quietFollowsSleep) "Bedtime to wake time · no reminders" else "No reminders in this window",
            ) { quiet = true }
        }
    }
    editing?.let { r ->
        var t by remember(r) { mutableStateOf(r.time) }
        OrbitSheet(title = r.kind.label, kicker = "Reminder time", onDismiss = { editing = null }) {
            Text(r.caption, style = OrbitTypography.Lead)
            ListCard(Modifier.padding(top = 16.dp)) {
                StepperRow("At", "", t.toString(), null, first = true, onValue = {}, onStep = { t = t.plusMinutes(15L * it) }, readOnly = true)
            }
            WarmButton("Save", { vm.setTime(r, t); editing = null }, Modifier.padding(top = 20.dp).fillMaxWidth())
            if (r.custom) GhostButton("Follow my goals and bedtime", { vm.setTime(r, null); editing = null }, Modifier.padding(top = 8.dp).fillMaxWidth())
        }
    }
    if (quiet) {
        var start by remember { mutableStateOf(st.quietStart) }
        var end by remember { mutableStateOf(st.quietEnd) }
        OrbitSheet(title = "Quiet hours", kicker = "Reminders", onDismiss = { quiet = false }) {
            Text("Nothing fires between these times, whatever its own time.", style = OrbitTypography.Lead)
            ListCard(Modifier.padding(top = 16.dp)) {
                StepperRow("From", "", start.toString(), null, first = true, onValue = {}, onStep = { start = start.plusMinutes(15L * it) }, readOnly = true)
                StepperRow("Until", "", end.toString(), null, first = false, onValue = {}, onStep = { end = end.plusMinutes(15L * it) }, readOnly = true)
            }
            WarmButton("Save", { vm.setQuiet(start, end); quiet = false }, Modifier.padding(top = 20.dp).fillMaxWidth())
            if (!st.quietFollowsSleep) {
                GhostButton("Follow my bedtime and wake time", { vm.setQuiet(null, null); quiet = false }, Modifier.padding(top = 8.dp).fillMaxWidth())
            }
        }
    }
}

/** Me › Reminders › Low battery alerts: what they do, in one line. */
const val BATTERY_ALERTS_CAPTION = "Ring and scale · once per charge, plus a ring check before bed · no sound in quiet hours"
