package dev.avijit.orbithealth.ui.coach

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.coach.CoachPlan
import dev.avijit.orbithealth.coach.DayFacts
import dev.avijit.orbithealth.coach.PlanAction
import dev.avijit.orbithealth.coach.Rewards
import dev.avijit.orbithealth.coach.Streaks
import dev.avijit.orbithealth.insights.Goal
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ui.today.minuteTicks
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What Today's plan reads and does, so it runs against fakes in tests. */
class PlanDeps(
    /** Today's facts at a time, with Today's own step count and readiness-tuned target when known. */
    val facts: suspend (ZonedDateTime, Int?, Int?) -> DayFacts,
    /** Records what is done (completions and streaks). */
    val record: suspend (DayFacts) -> Unit = {},
    /** Fires when any data the plan reads may have changed (weigh-ins, food, completions, sync). */
    val changes: Flow<Any?> = flowOf(Unit),
    /** Today's step goal (target and progress), from Today's own numbers. */
    val stepGoal: Flow<Goal?> = flowOf(null),
    val settings: Flow<SettingsSnapshot>,
    val dismissGoalsCard: suspend () -> Unit = {},
    val addWater: suspend () -> Unit = {},
    val clock: Clock,
    val zone: ZoneId = ZoneId.systemDefault(),
    val now: Flow<Instant> = minuteTicks(clock),
    val compute: CoroutineDispatcher = Dispatchers.Default,
)

data class PlanUiState(
    val loaded: Boolean = false,
    val actions: List<PlanAction> = emptyList(),
    /** The big bottom button's action. */
    val primary: PlanAction? = null,
    val doneCount: Int = 0,
    /** A varied encouraging line. */
    val line: String = "",
    /** "7 days of weigh-ins in a row", on the day a milestone is reached. */
    val milestone: String? = null,
    /** Upgraders who never answered "Your goals" see it once, as a card. */
    val showGoalsCard: Boolean = false,
)

object PlanUi {
    fun state(facts: DayFacts, goalsAsked: Boolean): PlanUiState {
        val plan = CoachPlan.build(facts)
        val done = plan.count { it.done }
        val milestone = plan.filter { it.done && it.kind.streaks }
            .mapNotNull { a -> Streaks.milestone(a.streak, true)?.let { a.kind to it } }
            .maxByOrNull { it.second }
            ?.let { (k, n) -> Rewards.milestoneLine(k, n) }
        return PlanUiState(
            loaded = true,
            actions = plan,
            primary = CoachPlan.primary(plan, facts.now, facts),
            doneCount = done,
            line = Rewards.line(facts.today, done, plan.size),
            milestone = milestone,
            showGoalsCard = !goalsAsked,
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlanViewModel(private val deps: PlanDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope

    private val minute = deps.now.map { it.epochSecond / 60 }.distinctUntilChanged()

    val state: StateFlow<PlanUiState> = combine(
        deps.changes.onStart { emit(Unit) },
        deps.stepGoal.onStart { emit(null) }.distinctUntilChanged(),
        minute,
        deps.settings,
    ) { _, goal, _, s -> goal to s }
        .conflate()
        .mapLatest { (goal, s) ->
            val now = ZonedDateTime.ofInstant(deps.clock.instant(), deps.zone)
            val facts = deps.facts(now, goal?.progress, goal?.target?.takeIf { it > 0 })
            runCatching { deps.record(facts) }
            PlanUi.state(facts, s.goalsAsked)
        }
        .flowOn(deps.compute)
        .stateIn(this.scope, SharingStarted.WhileSubscribed(5_000), PlanUiState())

    fun dismissGoalsCard() { scope.launch { deps.dismissGoalsCard() } }

    fun addWater() { scope.launch { deps.addWater() } }

    /** True when [a] is done in place (water) rather than by opening a screen. */
    fun handlesInPlace(a: PlanAction): Boolean = a.kind == ActionKind.WATER
}
