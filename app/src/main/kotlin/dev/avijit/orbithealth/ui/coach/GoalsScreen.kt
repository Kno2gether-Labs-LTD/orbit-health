package dev.avijit.orbithealth.ui.coach

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ui.components.GhostButton
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.StepperRow
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class GoalsDeps(
    val settings: Flow<SettingsSnapshot>,
    val save: suspend (CoachGoals) -> Unit,
    val markNotificationsAsked: suspend () -> Unit,
)

/** The editable goals, pre-filled from settings (the user's, or the paved-path defaults). */
data class GoalsUiState(val loaded: Boolean = false, val goals: CoachGoals = CoachGoals(setOf(GoalKind.SLEEP_BETTER)), val targetText: String = "", val askNotifications: Boolean = false)

class GoalsViewModel(private val deps: GoalsDeps) : ViewModel() {
    private val _state = MutableStateFlow(GoalsUiState())
    val state: StateFlow<GoalsUiState> = _state

    init {
        viewModelScope.launch {
            val s = deps.settings.first()
            val g = s.coachGoals
            _state.value = GoalsUiState(true, g, g.targetWeightKg?.let { GoalsMath.kg(it) }.orEmpty(), !s.notificationsAsked)
        }
    }

    fun toggle(k: GoalKind) { _state.value = _state.value.let { it.copy(goals = it.goals.toggle(k)) } }
    fun setTarget(text: String) { _state.value = _state.value.copy(targetText = text.filter { it.isDigit() || it == '.' || it == ',' }.take(5)) }
    fun stepWake(by: Int) { _state.value = _state.value.let { it.copy(goals = it.goals.copy(wakeTime = it.goals.wakeTime.plusMinutes(15L * by))) } }

    /** Saves and returns once stored. An unreadable target weight is left out (it is optional). */
    suspend fun save() {
        val st = _state.value
        deps.save(st.goals.copy(targetWeightKg = GoalsMath.parseKg(st.targetText)))
    }

    fun notificationsAsked() { viewModelScope.launch { deps.markNotificationsAsked() } }
}

object GoalsMath {
    fun kg(v: Double): String = if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(java.util.Locale.UK, v)
    fun parseKg(s: String): Double? = s.replace(',', '.').toDoubleOrNull()?.takeIf { it in 30.0..250.0 }
}

/**
 * "Your goals": goal choices (multi-select, pre-filled), an optional target weight and the usual wake time, then a
 * polite ask for notifications on Android 13+ (only once, only from here). In onboarding and from Me.
 */
@Composable
fun GoalsScreen(vm: GoalsViewModel, onDone: () -> Unit, onBack: (() -> Unit)?, onboarding: Boolean) {
    val st by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var saving by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> vm.notificationsAsked(); onDone() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val finish: () -> Unit = {
        saving = true
        scope.launch {
            vm.save()
            val needsAsk = Build.VERSION.SDK_INT >= 33 && st.askNotifications && !ReminderScheduler.notificationsAllowed(context)
            if (needsAsk) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else onDone()
        }
    }
    CoachScaffold(
        eyebrow = if (onboarding) "One last thing" else "Coach", title = "Your ", italic = "goals", onBack = onBack,
        bottom = {
            if (st.loaded) {
                if (st.askNotifications && Build.VERSION.SDK_INT >= 33 && !ReminderScheduler.notificationsAllowed(context)) {
                    Text(
                        "Orbit can nudge you at the right moments, like a weigh-in after you wake. Android will ask if that's OK; you can change each reminder in Me.",
                        style = OrbitTypography.Meta, modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                WarmButton(if (onboarding) "Start my plan" else "Save", finish, Modifier.fillMaxWidth(), busy = saving, busyText = "Saving…")
                if (onboarding) {
                    Spacer(Modifier.height(8.dp))
                    GhostButton("Use these for now", finish, Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        if (!st.loaded) return@CoachScaffold
        Text(
            "Pick what matters. Today turns it into a short plan, and you can change it any time.",
            style = OrbitTypography.Lead, modifier = Modifier.padding(top = 10.dp).livingEnter(40),
        )
        CoachLabel("What are you working on?")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.livingEnter(80)) {
            GoalKind.entries.forEach { k ->
                ChoiceRow(k.label, k.detail, k in st.goals.kinds, goalHue(k), onClick = { vm.toggle(k) })
            }
        }
        if (st.goals.hasWeightGoal) {
            CoachLabel("Target weight (optional)")
            CoachField(st.targetText, vm::setTarget, "e.g. 72", "Target weight in kilograms", Modifier.fillMaxWidth(), numeric = true, imeAction = ImeAction.Done)
            Text("kg · only used for your trend line", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp))
        }
        CoachLabel("Usually up at")
        ListCard {
            StepperRow(
                label = "Wake time", unit = "", value = st.goals.wakeTime.toString(), error = null, first = true,
                onValue = {}, onStep = vm::stepWake, readOnly = true,
            )
        }
        Text("Times your morning weigh-in (15 min after) and breakfast nudge.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp))
    }
}

internal fun goalHue(k: GoalKind) = when (k) {
    GoalKind.LOSE_FAT -> OrbitPalette.ActivityA
    GoalKind.BUILD_MUSCLE -> OrbitPalette.HeartA
    GoalKind.MAINTAIN -> OrbitPalette.ReadinessA
    GoalKind.SLEEP_BETTER -> OrbitPalette.SleepB
    GoalKind.MOVE_MORE -> OrbitPalette.ActivityB
}
