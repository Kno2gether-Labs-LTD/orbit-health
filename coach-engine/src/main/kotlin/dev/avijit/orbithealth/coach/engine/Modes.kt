package dev.avijit.orbithealth.coach.engine

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.Serializable

/*
 * Coach modes (spec: docs/superpowers/specs/2026-11-21-coach-modes-and-places-design.md). The rules live here as code
 * and the phone enforces them; the agent only explains them. Dates are the phone's local dates, so the caller turns
 * instants into dates in the user's zone before calling (a miss at 23:30 on Sunday belongs to Sunday's ISO week).
 */

/** How hard the coach pushes. Wire = [name], matching `CoachModeDto` (GUIDE, PARTNER, COMMANDER). Softest first. */
@Serializable
enum class CoachMode { GUIDE, PARTNER, COMMANDER }

/** What meal logging the mode asks for: none, a photo or text for each main meal, or a photo for each main meal. */
enum class MealLogRule { OPTIONAL, EACH_MEAL, PHOTO_EACH_MEAL }

/** What a missed session leads to: a quiet re-plan, a reschedule within 3 days, or a make-up session. */
enum class MissedRule { REPLAN, RESCHEDULE_3D, MAKEUP }

/**
 * One mode's rules. Null counts mean "no limit" (misses are not counted). [windowMin] is the training window either
 * side of the usual time (null: any time); a session outside it still counts as done. [screenTimeRule] true makes
 * going over the screen-time target a miss (Partner only shows screen time).
 */
data class ModePolicy(
    val mealLog: MealLogRule,
    val portionProof: Boolean,
    val dailyCheckIn: Boolean,
    val missed: MissedRule,
    val freeMissesPerWeek: Int?,
    val warnAt: Int?,
    val pauseAt: Int?,
    val windowMin: Int?,
    val screenTimeRule: Boolean,
)

/** The days a mode is locked for after it is chosen: softer is refused until the 8th day. */
const val MODE_LOCK_DAYS = 7L
/** Days a Commander pause lasts before "Restart Commander" is offered. */
const val PAUSE_COOL_OFF_DAYS = 3L
/** The default Commander screen-time target (3 h a day; settable from 1 to 6 h). */
const val DEFAULT_SCREEN_TARGET_MIN = 180
/** The main meals every mode that asks for meals means; snacks are optional. */
val MAIN_MEALS: List<String> = listOf("breakfast", "lunch", "dinner")

private val GUIDE_POLICY = ModePolicy(MealLogRule.OPTIONAL, false, false, MissedRule.REPLAN, null, null, null, null, false)
private val PARTNER_POLICY = ModePolicy(MealLogRule.EACH_MEAL, false, true, MissedRule.RESCHEDULE_3D, null, null, null, 120, false)
private val COMMANDER_POLICY = ModePolicy(MealLogRule.PHOTO_EACH_MEAL, true, true, MissedRule.MAKEUP, 2, 3, 4, 45, true)

/** The spec's policy table. */
fun policyFor(mode: CoachMode): ModePolicy = when (mode) {
    CoachMode.GUIDE -> GUIDE_POLICY
    CoachMode.PARTNER -> PARTNER_POLICY
    CoachMode.COMMANDER -> COMMANDER_POLICY
}

/**
 * What the eligibility guard needs. Unknown [age] or [bmi] (null) does not block. [pregnant], [eatingDisorderHistory]
 * and [careMode] never leave the phone. [pregnant] is only the answer to the switch; [careMode] (protection) can stay
 * on after that's turned off.
 */
data class Eligibility(val age: Int?, val bmi: Double?, val pregnant: Boolean, val eatingDisorderHistory: Boolean, val careMode: Boolean = false)

/** Why Commander is not offered (a short, kind reason), or null when it is allowed. Partner is then the strictest. */
fun commanderBlockedReason(e: Eligibility): String? = when {
    e.age != null && e.age < 18 -> "Commander is for adults (18 and over)."
    e.bmi != null && e.bmi < 18.5 -> "Commander isn't offered while your BMI is under 18.5."
    // One text for both, because protection can continue after a pregnancy ends, and the text mustn't reveal it.
    e.pregnant || e.careMode -> "Commander isn't available with your current plan."
    e.eatingDisorderHistory -> "Commander isn't offered with a history of eating disorders."
    else -> null
}

/** What counts as a miss. Busy machines, low-confidence judgements and unwell days never do. */
enum class MissKind { SESSION_SKIPPED, MEAL_UNLOGGED, MEAL_NOT_FOOD, SCREEN_TIME_OVER }

/** One miss on a local [date]. [ref] tells same-kind misses apart (the meal: "breakfast", "lunch", "dinner"). */
@Serializable
data class Miss(@Serializable(LocalDateSerializer::class) val date: LocalDate, val kind: MissKind, val ref: String? = null)

/**
 * The user's mode. [lockedUntil] is the first day a softer mode may be chosen (null: no lock, as after the 0.8
 * upgrade). [misses] is the history (kept across changes); strikes count only misses on or after [chosenOn], so
 * restarting Commander resets them. [paused]: a Commander pause (strict rules, strikes and make-ups stop).
 */
@Serializable
data class ModeState(
    val mode: CoachMode,
    @Serializable(LocalDateSerializer::class) val chosenOn: LocalDate,
    @Serializable(LocalDateSerializer::class) val lockedUntil: LocalDate?,
    val paused: Boolean = false,
    @Serializable(LocalDateSerializer::class) val pausedOn: LocalDate? = null,
    val misses: List<Miss> = emptyList(),
    val screenTargetMin: Int = DEFAULT_SCREEN_TARGET_MIN,
)

/** The answer to "may I switch to this mode today?". */
sealed interface ModeChange {
    data object Allowed : ModeChange
    /** Softer is locked; [until] is the first day it is allowed. */
    data class Locked(val until: LocalDate) : ModeChange
    data class NotEligible(val reason: String) : ModeChange
}

/**
 * Whether [state] may move to [to] on [today].
 * - Commander needs [commanderBlockedReason] to be null.
 * - Stricter (or the same mode) is always allowed, except restarting a paused Commander before the 3-day cool-off.
 * - Softer is allowed from [ModeState.lockedUntil] on, at any time while paused (the pause offers Partner), or one
 *   step down when [unwellToday] (the check-in said unwell or injured).
 */
fun canChange(state: ModeState, to: CoachMode, today: LocalDate, unwellToday: Boolean, e: Eligibility): ModeChange {
    if (to == CoachMode.COMMANDER) commanderBlockedReason(e)?.let { return ModeChange.NotEligible(it) }
    if (state.paused && to == state.mode) {
        return if (canRestartCommander(state, today)) ModeChange.Allowed else ModeChange.Locked(state.pausedOn!!.plusDays(PAUSE_COOL_OFF_DAYS))
    }
    if (to.ordinal >= state.mode.ordinal) return ModeChange.Allowed
    if (state.paused) return ModeChange.Allowed
    val until = state.lockedUntil
    if (until == null || today >= until) return ModeChange.Allowed
    if (unwellToday && to.ordinal == state.mode.ordinal - 1) return ModeChange.Allowed
    return ModeChange.Locked(until)
}

/** [to] chosen on [today]: a new 7-day lock, the pause cleared, misses and the screen target kept. Check [canChange] first. */
fun changeMode(state: ModeState?, to: CoachMode, today: LocalDate): ModeState = ModeState(
    mode = to,
    chosenOn = today,
    lockedUntil = today.plusDays(MODE_LOCK_DAYS),
    paused = false,
    pausedOn = null,
    misses = state?.misses.orEmpty(),
    screenTargetMin = state?.screenTargetMin ?: DEFAULT_SCREEN_TARGET_MIN,
)

/** The Monday that starts [date]'s ISO week. */
internal fun isoWeekStart(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

private fun countInWeek(state: ModeState, day: LocalDate): Int {
    val week = isoWeekStart(day)
    return state.misses.count { it.date >= state.chosenOn && isoWeekStart(it.date) == week }
}

/** Strikes in [today]'s ISO week (Monday to Sunday) since the mode was chosen. */
fun missesThisWeek(state: ModeState, today: LocalDate): Int = countInWeek(state, today)

/** What a recorded miss led to. */
enum class MissAction { NONE, STRIKE, WARNING, PAUSE }

data class MissOutcome(val state: ModeState, val action: MissAction)

/**
 * Records [miss] by the mode's policy. Nothing happens ([MissAction.NONE], the same state) when paused, when the mode
 * doesn't count misses (Guide, Partner) or when the same (date, kind, ref) is already recorded. Otherwise the miss
 * counts in its own date's ISO week: at [ModePolicy.pauseAt] the plan pauses (from [today]), at [ModePolicy.warnAt]
 * the coach warns, below that it is a strike within the allowance.
 */
fun recordMiss(state: ModeState, miss: Miss, today: LocalDate): MissOutcome {
    val policy = policyFor(state.mode)
    val pauseAt = policy.pauseAt
    if (state.paused || pauseAt == null) return MissOutcome(state, MissAction.NONE)
    if (state.misses.any { it.date == miss.date && it.kind == miss.kind && it.ref == miss.ref }) return MissOutcome(state, MissAction.NONE)
    val next = state.copy(misses = state.misses + miss)
    if (miss.date < state.chosenOn) return MissOutcome(next, MissAction.NONE)
    val n = countInWeek(next, miss.date)
    val warnAt = policy.warnAt
    return when {
        n >= pauseAt -> MissOutcome(next.copy(paused = true, pausedOn = today), MissAction.PAUSE)
        warnAt != null && n >= warnAt -> MissOutcome(next, MissAction.WARNING)
        else -> MissOutcome(next, MissAction.STRIKE)
    }
}

/** A paused Commander may restart after the 3-day cool-off. */
fun canRestartCommander(state: ModeState, today: LocalDate): Boolean {
    if (state.mode != CoachMode.COMMANDER || !state.paused) return false
    val on = state.pausedOn ?: return true
    return ChronoUnit.DAYS.between(on, today) >= PAUSE_COOL_OFF_DAYS
}

/**
 * The evidence for one main meal. Callers map a not-food judgement below 0.75 confidence to [PHOTO_UNCLEAR]; an
 * unjudged photo (no model, or judging failed) counts as logged.
 */
enum class MealEvidence { NONE, TEXT, PHOTO_UNJUDGED, PHOTO_FOOD, PHOTO_UNCLEAR, PHOTO_NOT_FOOD }

/** What happened on [date]. [mainMeals] is keyed by [MAIN_MEALS] (missing = [MealEvidence.NONE]); [screenMin] null: not read. */
data class DayFacts(
    val date: LocalDate,
    val sessionPlanned: Boolean,
    val sessionDone: Boolean,
    val mainMeals: Map<String, MealEvidence>,
    val screenMin: Int?,
    val unwell: Boolean,
)

/**
 * The misses on a finished day under [policy] (empty when [DayFacts.unwell]): a planned session not done; a main meal
 * without the log the policy asks for (any log for [MealLogRule.EACH_MEAL], a photo for
 * [MealLogRule.PHOTO_EACH_MEAL]) or with a confident not-food photo; screen time over [screenTargetMin] when the
 * policy has the rule and usage access gave a reading. Whether a miss becomes a strike is [recordMiss]'s call.
 */
fun evaluateDay(policy: ModePolicy, facts: DayFacts, screenTargetMin: Int): List<Miss> {
    if (facts.unwell) return emptyList()
    val out = mutableListOf<Miss>()
    if (facts.sessionPlanned && !facts.sessionDone) out += Miss(facts.date, MissKind.SESSION_SKIPPED)
    if (policy.mealLog != MealLogRule.OPTIONAL) {
        for (meal in MAIN_MEALS) {
            val kind = when (facts.mainMeals[meal] ?: MealEvidence.NONE) {
                MealEvidence.NONE -> MissKind.MEAL_UNLOGGED
                MealEvidence.TEXT -> if (policy.mealLog == MealLogRule.PHOTO_EACH_MEAL) MissKind.MEAL_UNLOGGED else null
                MealEvidence.PHOTO_NOT_FOOD -> MissKind.MEAL_NOT_FOOD
                MealEvidence.PHOTO_UNJUDGED, MealEvidence.PHOTO_FOOD, MealEvidence.PHOTO_UNCLEAR -> null
            }
            if (kind != null) out += Miss(facts.date, kind, meal)
        }
    }
    val screen = facts.screenMin
    if (policy.screenTimeRule && screen != null && screen > screenTargetMin) out += Miss(facts.date, MissKind.SCREEN_TIME_OVER)
    return out
}

/** The longest a make-up session may run. */
const val MAKEUP_MAX_MINUTES = 20
private const val MAKEUP_SEARCH_DAYS = 14L

/**
 * A one-off extra session on [date]: [sessionId] again, after the day's own session, trimmed to [maxMinutes].
 * Written by [makeupFor]; [planToday] returns it in [TodayPlan.extras].
 */
@Serializable
data class DateExtra(
    @Serializable(LocalDateSerializer::class) val date: LocalDate,
    val sessionId: String,
    val reason: String = "makeup",
    val maxMinutes: Int = MAKEUP_MAX_MINUTES,
)

/** How far ahead "Move it" looks for a free (non-training) day. */
const val MOVE_SEARCH_DAYS = 3L

/** The next day after [from], within [MOVE_SEARCH_DAYS], with nothing planned and inside the programme; or null. */
fun nextFreeDay(program: Program, from: LocalDate): LocalDate? =
    (1..MOVE_SEARCH_DAYS).map { from.plusDays(it) }.firstOrNull { program.weekOf(it) != null && program.sessionOn(it) == null }

/**
 * Moves [sessionId] off [from] (a coach moment's "Move it"): [from] becomes a rest day, and the session goes on the
 * next free day within 3 days ([nextFreeDay]), else runs as an extra, full-length session tomorrow. Returns the new
 * programme and the day it went to; null when the session is unknown or tomorrow is past the programme.
 */
fun moveSession(program: Program, sessionId: String, from: LocalDate): Pair<Program, LocalDate>? {
    if (program.session(sessionId) == null) return null
    val free = nextFreeDay(program, from)
    val rest = program.overrides.filter { it.date != from && it.date != free } + DateOverride(from, null)
    if (free != null) return program.copy(overrides = rest + DateOverride(free, sessionId), version = program.version + 1) to free
    val tomorrow = from.plusDays(1)
    if (program.weekOf(tomorrow) == null) return null
    val extra = DateExtra(tomorrow, sessionId, reason = MOVED, maxMinutes = MOVED_MAX_MINUTES)
    return program.copy(overrides = rest, extras = program.extras + extra, version = program.version + 1) to tomorrow
}

const val MOVED = "moved"
/** A moved session isn't trimmed like a make-up. */
const val MOVED_MAX_MINUTES = 240

/**
 * Commander's make-up for [missedSessionId] missed on [missedOn]: a [DateExtra] on the next training day after it (not
 * before [today]), capped at [MAKEUP_MAX_MINUTES], with the programme version bumped. Null when [blocked] (unwell or
 * soreness ≥ 4/5), the session is unknown, there is no training day left in the programme, or that day's ISO week
 * already has a make-up. Only missed training ever adds one; food never does.
 */
fun makeupFor(program: Program, missedSessionId: String, missedOn: LocalDate, today: LocalDate, blocked: Boolean): Program? {
    if (blocked || program.session(missedSessionId) == null) return null
    val from = maxOf(missedOn.plusDays(1), today)
    val day = (0 until MAKEUP_SEARCH_DAYS).asSequence().map { from.plusDays(it) }.firstOrNull { program.sessionOn(it) != null } ?: return null
    val week = isoWeekStart(day)
    if (program.extras.any { it.reason == "makeup" && isoWeekStart(it.date) == week }) return null
    return program.copy(extras = program.extras + DateExtra(day, missedSessionId), version = program.version + 1)
}
