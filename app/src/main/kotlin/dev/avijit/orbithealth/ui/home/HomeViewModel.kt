package dev.avijit.orbithealth.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.data.BodyMeasurement
import dev.avijit.orbithealth.data.FoodEntry
import dev.avijit.orbithealth.data.FoodTotals
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What Today's new home cards read and write (check-in, What's new, scale and food summaries). Faked in tests. */
class HomeDeps(
    val settings: Flow<SettingsSnapshot>,
    /** Writes the check-in log and its totals together. */
    val saveCheckIn: suspend (log: String, stats: String) -> Unit,
    val setWhatsNewSeen: suspend (String) -> Unit = {},
    val latestWeight: Flow<BodyMeasurement?> = flowOf(null),
    val foodToday: Flow<List<FoodEntry>> = flowOf(emptyList()),
    val clock: Clock = Clock.systemDefaultZone(),
    val zone: ZoneId = ZoneId.systemDefault(),
    /** The What's new card shown (a fixed key per card, not the build's version name). */
    val version: String = WhatsNew.KEY,
)

data class HomeUiState(
    val loaded: Boolean = false,
    val name: String? = null,
    val today: LocalDate = LocalDate.EPOCH,
    val mood: Mood? = null,
    val streak: Int = 0,
    val week: List<Pair<LocalDate, Mood?>> = emptyList(),
    val totalCheckIns: Int = 0,
    /** The longest check-in run ever (kept beyond the log's window). */
    val bestStreak: Int = 0,
    val ringPaired: Boolean = false,
    val scalePaired: Boolean = false,
    val scaleWanted: Boolean = false,
    val latestKg: Double? = null,
    val latestWeighAt: Instant? = null,
    val food: FoodTotals = FoodTotals(0, 0.0, 0.0, 0.0, 0, 0),
    val meals: Int = 0,
    /** Upgraders see "What's new" once per release (fresh installs mark it seen when onboarding ends). */
    val showWhatsNew: Boolean = false,
    /** Setup was put off: Today offers to pick it up at [setupStep] (1-based). */
    val showFinishSetup: Boolean = false,
    val setupStep: Int = 1,
)

class HomeViewModel(private val deps: HomeDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope

    val state: StateFlow<HomeUiState> = combine(
        deps.settings,
        deps.latestWeight.onStart { emit(null) },
        deps.foodToday.onStart { emit(emptyList()) },
    ) { s, w, food -> HomeUi.state(s, w, food, LocalDate.now(deps.clock.withZone(deps.zone)), deps.version) }
        .stateIn(this.scope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun checkIn(mood: Mood) {
        scope.launch {
            val today = LocalDate.now(deps.clock.withZone(deps.zone))
            val s = deps.settings.first()
            val (log, stats) = checkInWrite(s.checkInLog, s.checkInStats, today, mood)
            deps.saveCheckIn(log, stats)
        }
    }

    fun dismissWhatsNew() { scope.launch { deps.setWhatsNewSeen(deps.version) } }
}

/** The 0.8 What's new card, remembered by this key once dismissed (or once onboarding ends). */
object WhatsNew {
    const val KEY = "whatsnew_0.8"
}

object HomeUi {
    /** Setup was put off and is not finished (the setup card covers what What's new would say). */
    fun finishSetup(s: SettingsSnapshot): Boolean =
        dev.avijit.orbithealth.ui.onboarding.OnboardingGate.status(s) == dev.avijit.orbithealth.ui.onboarding.OnboardingStatus.POSTPONED

    /** The check-in streak Today shows (also the weekly review's). */
    fun streak(s: SettingsSnapshot, today: LocalDate): Int {
        val log = CheckInLog.decode(s.checkInLog)
        return maxOf(CheckInStats.merged(CheckInStats.decode(s.checkInStats), log).currentStreak(today), CheckInLog.streak(log, today))
    }

    fun state(s: SettingsSnapshot, w: BodyMeasurement?, food: List<FoodEntry>, today: LocalDate, version: String): HomeUiState {
        val log = CheckInLog.decode(s.checkInLog)
        val stats = CheckInStats.merged(CheckInStats.decode(s.checkInStats), log)
        return HomeUiState(
            loaded = true,
            name = s.name,
            today = today,
            mood = log[today],
            streak = streak(s, today),
            week = CheckInLog.week(log, today),
            totalCheckIns = stats.total,
            bestStreak = stats.best,
            ringPaired = s.ringAddress != null,
            scalePaired = s.pairedScale != null,
            scaleWanted = s.scaleWanted,
            latestKg = w?.kg,
            latestWeighAt = w?.at,
            food = FoodTotals.of(food),
            meals = food.filter { it.meal != dev.avijit.orbithealth.coach.Meal.WATER }.map { it.meal }.distinct().size,
            // Only upgraders: anyone who began the 0.8 onboarding (even one left with a ring paired) has seen it all.
            showWhatsNew = s.whatsNewSeen != version && !s.onboarded && !s.onboardingStarted && s.ringAddress != null && !finishSetup(s),
            showFinishSetup = finishSetup(s),
            setupStep = dev.avijit.orbithealth.ui.onboarding.OnboardingGate.resumeStep(s).number,
        )
    }
}
