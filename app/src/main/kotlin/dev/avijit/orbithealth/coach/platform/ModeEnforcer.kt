package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.DateOverride
import dev.avijit.orbithealth.coach.engine.DayFacts
import dev.avijit.orbithealth.coach.engine.MAIN_MEALS
import dev.avijit.orbithealth.coach.engine.MealEvidence
import dev.avijit.orbithealth.coach.engine.MissAction
import dev.avijit.orbithealth.coach.engine.MissKind
import dev.avijit.orbithealth.coach.engine.MissedRule
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.canRestartCommander
import dev.avijit.orbithealth.coach.engine.evaluateDay
import dev.avijit.orbithealth.coach.engine.makeupFor
import dev.avijit.orbithealth.coach.engine.missesThisWeek
import dev.avijit.orbithealth.coach.engine.policyFor
import dev.avijit.orbithealth.coach.engine.recordMiss
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.ProofResponse
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What one meal's log looked like: [photo] true for a photo estimate (Snap a plate). */
data class MealLog(val meal: String, val photo: Boolean)

/**
 * The evidence for each main meal on a day: the best of the food log and the proofs. A proof counts as a photo
 * (unjudged and unclear are logged; a not-food judgement below [ProofResponse.MISS_CONFIDENCE] is unclear). A
 * confident not-food proof only stands when nothing better exists for that meal.
 */
fun mealEvidence(logs: List<MealLog>, proofs: List<ProofRecord>): Map<String, MealEvidence> = MAIN_MEALS.associateWith { meal ->
    val fromProofs = proofs.filter { it.meal == meal }.map { p ->
        when {
            !p.judged -> MealEvidence.PHOTO_UNJUDGED
            p.verdict == ProofResponse.FOOD -> MealEvidence.PHOTO_FOOD
            p.verdict == ProofResponse.NOT_FOOD && p.confidence >= ProofResponse.MISS_CONFIDENCE -> MealEvidence.PHOTO_NOT_FOOD
            else -> MealEvidence.PHOTO_UNCLEAR
        }
    }
    val fromLog = logs.filter { it.meal == meal }.map { if (it.photo) MealEvidence.PHOTO_FOOD else MealEvidence.TEXT }
    val all = fromProofs + fromLog
    EVIDENCE_RANK.firstOrNull { it in all } ?: MealEvidence.NONE
}

/** Best first: a food photo, an unjudged or unclear photo (both count as logged), words, then a not-food photo. */
private val EVIDENCE_RANK = listOf(MealEvidence.PHOTO_FOOD, MealEvidence.PHOTO_UNJUDGED, MealEvidence.PHOTO_UNCLEAR, MealEvidence.TEXT, MealEvidence.PHOTO_NOT_FOOD)

/**
 * Partner's missed session: the same session again on the first rest day within 3 days of the miss (a dated
 * override), not before [today]. Null when there is no free day, the miss is older than that, or it was already moved.
 */
fun rescheduleWithin3Days(program: Program, sessionId: String, missedOn: LocalDate, today: LocalDate): Program? {
    if (program.session(sessionId) == null) return null
    val last = missedOn.plusDays(3)
    if (program.overrides.any { it.sessionId == sessionId && it.date > missedOn && it.date <= last }) return null
    var d = maxOf(missedOn.plusDays(1), today)
    while (d <= last) {
        if (program.sessionOn(d) == null && program.overrides.none { it.date == d }) {
            return program.copy(overrides = program.overrides + DateOverride(d, sessionId), version = program.version + 1)
        }
        d = d.plusDays(1)
    }
    return null
}

/** The session id a treadmill desk walk is saved under: activity, never the day's training session. */
const val DESK_WALK_SESSION_ID = dev.avijit.orbithealth.sync.WorkoutSessionDto.DESK_WALK_SESSION_ID

/**
 * Whether [row] counts as training for the mode rules and the coach: every workout (a guided treadmill walk too)
 * except a desk walk, which is activity only.
 */
fun countsAsTraining(row: WorkoutSessionRow): Boolean = row.sessionId != DESK_WALK_SESSION_ID

/** A guided treadmill walk (stored as `treadmill:<programme>`), never a desk walk. */
fun isGuidedWalk(row: WorkoutSessionRow): Boolean = row.sessionId?.startsWith("treadmill:") == true && countsAsTraining(row)

/** [row] does the day's planned session [sessionId]: the session itself, or a guided treadmill walk in its place. */
fun doesSession(row: WorkoutSessionRow, sessionId: String): Boolean = row.sessionId == sessionId || isGuidedWalk(row)

/**
 * What the user told the coach about a day (a coach moment's MISSED_SESSION): [doneElsewhere] "I trained elsewhere"
 * (the session counts as done), [skipped] "Skip this week" (Partner doesn't move it).
 */
data class DayMarks(val doneElsewhere: Boolean = false, val skipped: Boolean = false) {
    companion object {
        /** From the behaviour record: an `off_plan` event that day, a `session_skipped` with source "moment". */
        fun from(events: List<InsightEvent>, day: LocalDate, zone: java.time.ZoneId): DayMarks {
            val that = events.filter { it.at.atZone(zone).toLocalDate() == day }
            return DayMarks(
                doneElsewhere = that.any { it.kind == InsightEventDto.OFF_PLAN },
                skipped = that.any { it.kind == InsightEventDto.SESSION_SKIPPED && it.attrs["source"] == "moment" },
            )
        }
    }
}

/** What one daily run did (for tests and the log line). */
data class EnforcementResult(val days: List<LocalDate>, val actions: List<MissAction>, val makeups: Int, val rescheduled: Int)

/**
 * The daily mode check (00:15 local, plus app start): evaluates each finished day since the last run (at most
 * [MAX_DAYS_BACK]) with the engine's [evaluateDay], records each miss with [recordMiss] and acts on the policy:
 * Commander adds a make-up ([makeupFor]) for a skipped session, Partner moves it within 3 days. Unwell days are
 * excused (the engine returns no misses) and never get a make-up. Every step goes in the behaviour record.
 * [screenMinutes] reads the previous day's screen time (null without usage access: the rule is off).
 *
 * During protection, a planned session is never missed, made up or moved. While protection can't be read, nothing is
 * judged, saved or logged, and those days wait for a later run. It's checked again just before a day's result is applied.
 */
class ModeEnforcer(
    private val modes: ModeStore,
    private val training: TrainingStore,
    private val checkIns: CheckInStore,
    private val insights: InsightLog,
    private val meals: suspend (LocalDate) -> Map<String, MealEvidence>,
    private val screenMinutes: suspend (LocalDate) -> Int?,
    private val clock: Clock,
    /** What the user told the coach about each day (default: read from [insights]' own record). */
    private val marks: (suspend (LocalDate) -> DayMarks)? = null,
    /** The local zone, read on each run (a UTC [clock] plus this, as RoomModeStore does). */
    private val zone: () -> java.time.ZoneId = { clock.zone },
) {
    suspend fun run(today: LocalDate = LocalDate.now(clock.withZone(zone()))): EnforcementResult {
        stepDownIfIneligible(modes, insights, today, checkIns.forDate(today).first())
        val yesterday = today.minusDays(1)
        val after = modes.lastEvaluated()
        val first = maxOf(after?.plusDays(1) ?: yesterday, today.minusDays(MAX_DAYS_BACK))
        val days = generateSequence(first) { it.plusDays(1) }.takeWhile { it <= yesterday }.toList()
        val judged = mutableListOf<LocalDate>()
        val actions = mutableListOf<MissAction>()
        var makeups = 0
        var moved = 0
        for (day in days) {
            var state = modes.current()
            // The day a mode is chosen (or Commander restarted) is never held against its rules.
            if (day <= state.chosenOn) { modes.markEvaluated(day); judged += day; continue }
            val protectedNow = modes.eligibility.first().careMode
            val plan = training.today(day).first()
            // Can't be read, or still changing.
            if (!protectedNow && (training.care.gate.current().careMode || (plan != null && plan.care != CareStatus.OFF))) break
            val policy = policyFor(state.mode)
            val session = if (protectedNow) null else plan?.session
            val zone = zone()
            // Any workout that day with sets logged counts, whatever session id it ran under (a recovery variant,
            // a replaced programme, a make-up).
            val mark = marks?.invoke(day) ?: DayMarks.from(insights.events.first(), day, zone)
            // "I trained elsewhere" (a coach moment) counts like a logged workout.
            // A desk walk is activity, not the day's session; a guided treadmill walk counts.
            val done = session != null && (mark.doneElsewhere || training.recentSessions.first().any {
                countsAsTraining(it) && it.startedAt.atZone(zone).toLocalDate() == day && training.setsFor(it.uid).first().isNotEmpty()
            })
            val checkIn = checkIns.forDate(day).first()
            val unwell = checkIn?.unwell == true
            val screen = if (day == yesterday && state.mode != CoachMode.GUIDE) screenMinutes(day) else null
            val facts = DayFacts(day, session != null, done, meals(day), screen, unwell)
            val applied = modeChanges.withLock {
                // A change or step-down since this day was read must not be overwritten.
                val latest = modes.current()
                if (latest.mode != state.mode || latest.chosenOn != state.chosenOn) return@withLock false
                if (!protectedNow && training.care.gate.current().careMode) return@withLock false
                if (latest.mode == CoachMode.COMMANDER && commanderBlocked(modes, training.care.gate)) return@withLock false
                state = latest
                if (screen != null) insights.log(InsightEventDto.SCREEN_TIME, mapOf("minutes" to screen, "targetMin" to state.screenTargetMin))
                val misses = evaluateDay(policy, facts, state.screenTargetMin)
                for (miss in misses) {
                    insights.log(InsightEventDto.MISS, mapOf("missKind" to miss.kind, "ref" to miss.ref))
                    if (miss.kind == MissKind.SESSION_SKIPPED) insights.log(InsightEventDto.SESSION_SKIPPED, mapOf("sessionId" to session?.id))
                    val outcome = recordMiss(state, miss, today)
                    state = outcome.state
                    actions += outcome.action
                    val count = missesThisWeek(state, miss.date)
                    when (outcome.action) {
                        MissAction.STRIKE -> insights.log(InsightEventDto.STRIKE, mapOf("count" to count))
                        MissAction.WARNING -> insights.log(InsightEventDto.WARNING, mapOf("count" to count))
                        MissAction.PAUSE -> insights.log(InsightEventDto.PAUSE, mapOf("count" to count))
                        MissAction.NONE -> Unit
                    }
                }
                modes.save(state)
                val skipped = session != null && misses.any { it.kind == MissKind.SESSION_SKIPPED }
                if (skipped && !state.paused) {
                    val program = training.activeProgram.first()
                    val sore = checkIn?.blocksMakeup == true || checkIns.forDate(today).first()?.blocksMakeup == true
                    when (policy.missed) {
                        MissedRule.MAKEUP -> program?.let { makeupFor(it, session!!.id, day, today, blocked = unwell || sore) }?.let {
                            if (!savePlan(it)) return@let
                            makeups++
                            insights.log(InsightEventDto.MAKEUP_ADDED, mapOf("sessionId" to session!!.id, "maxMinutes" to it.extras.last().maxMinutes))
                        }
                        // "Skip this week" from the coach: Partner leaves it skipped instead of moving it.
                        MissedRule.RESCHEDULE_3D -> if (mark.skipped) Unit else program?.let { rescheduleWithin3Days(it, session!!.id, day, today) }?.let {
                            if (savePlan(it)) moved++
                        }
                        MissedRule.REPLAN -> Unit
                    }
                }
                modes.markEvaluated(day)
                true
            }
            if (!applied) break
            judged += day
        }
        return EnforcementResult(judged, actions, makeups, moved)
    }

    /** False if protection started meanwhile, so the plan stays as it was. */
    private suspend fun savePlan(program: Program): Boolean = try {
        training.saveProgram(program)
        true
    } catch (e: TrainingPausedException) {
        false
    }

    companion object {
        const val MAX_DAYS_BACK = 3L
        /** Soreness (0..10 on the check-in) at which no make-up is added: the spec's "4 of 5". */
        const val SORE_BLOCKS = CheckIn.SORE_BLOCKS
    }
}

/** The card Today shows for the mode, derived from the state (nothing extra is stored). */
sealed interface ModeCard {
    /** No mode chosen yet (an upgrade from 0.8): "Choose how your coach works with you". */
    data object Offer : ModeCard
    data class Strike(val count: Int, val of: Int) : ModeCard
    data object Warning : ModeCard
    data class Paused(val canRestart: Boolean, val restartOn: LocalDate?) : ModeCard
}

fun modeCard(state: ModeState, chosen: Boolean, today: LocalDate): ModeCard? {
    if (!chosen) return ModeCard.Offer
    val policy = policyFor(state.mode)
    val pauseAt = policy.pauseAt ?: return null
    if (state.paused) {
        return ModeCard.Paused(canRestartCommander(state, today), state.pausedOn?.plusDays(dev.avijit.orbithealth.coach.engine.PAUSE_COOL_OFF_DAYS))
    }
    val n = missesThisWeek(state, today)
    val warn = policy.warnAt
    return when {
        n == 0 -> null
        warn != null && n >= warn -> ModeCard.Warning
        else -> ModeCard.Strike(n, pauseAt)
    }
}

/**
 * Spec call 4: a session started more than the mode's training window ([dev.avijit.orbithealth.coach.engine.ModePolicy.windowMin])
 * either side of [usualHour] (wrapping at midnight) is off-window. It still counts as done and is never a miss; the
 * record flags it. False with no window (Guide) or no usual hour.
 */
fun isOffWindow(mode: CoachMode, usualHour: Int?, now: java.time.LocalTime): Boolean {
    val window = policyFor(mode).windowMin ?: return false
    val hour = usualHour ?: return false
    val diff = Math.floorMod(now.toSecondOfDay() / 60 - hour * 60, 24 * 60)
    return minOf(diff, 24 * 60 - diff) > window
}

/** Commander's gentle Today note after an off-window start today. */
const val OFF_WINDOW_NOTE = "Outside your usual time. Done still counts."

/** Whether today's record has an off-window session start (the note shows only in Commander). */
fun offWindowToday(events: List<InsightEvent>, mode: CoachMode, today: LocalDate, zone: java.time.ZoneId): Boolean =
    mode == CoachMode.COMMANDER && events.any {
        it.kind == InsightEventDto.SESSION_STARTED && it.attrs["offWindow"] == "true" && it.at.atZone(zone).toLocalDate() == today
    }

/**
 * The engine's [dev.avijit.orbithealth.coach.engine.canChange], plus one rule: a Commander user the eligibility
 * guard now blocks (protection, an eating-disorder answer, BMI under 18.5, under 18) may always move softer.
 */
fun canChangeMode(state: ModeState, to: CoachMode, today: LocalDate, unwellToday: Boolean, e: dev.avijit.orbithealth.coach.engine.Eligibility): dev.avijit.orbithealth.coach.engine.ModeChange =
    if (state.mode == CoachMode.COMMANDER && to != CoachMode.COMMANDER && dev.avijit.orbithealth.coach.engine.commanderBlockedReason(e) != null) {
        dev.avijit.orbithealth.coach.engine.ModeChange.Allowed
    } else {
        dev.avijit.orbithealth.coach.engine.canChange(state, to, today, unwellToday, e)
    }

/**
 * Hold this to read, save and log a mode change. Otherwise two step-downs at once could both be logged, or an old state
 * could overwrite a step-down. It can't be taken twice, so don't call [stepDownIfIneligible] while holding it.
 */
internal val modeChanges = Mutex()

/**
 * Whether Commander's rules (strikes, proof, pauses, nudges) can't be used: the answers block it, or they or protection
 * can't be read. It's only used for what applies now: an unreadable state never changes the saved mode.
 */
suspend fun commanderBlocked(modes: ModeStore, gate: CareGate): Boolean = try {
    gate.current().careMode || dev.avijit.orbithealth.coach.engine.commanderBlockedReason(modes.eligibility.first()) != null
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Throwable) { // including the database library failing to load
    true
}

/** [state] with the rules that apply now: Partner's instead of a [blocked] Commander's. Only for reading: never save it. */
fun rulesFor(state: ModeState, blocked: Boolean): ModeState =
    if (blocked && state.mode == CoachMode.COMMANDER) state.copy(mode = CoachMode.PARTNER, paused = false, pausedOn = null) else state

const val STEP_DOWN_NOTE = "Commander isn't the right fit for you just now, so I've moved you to Partner. Nothing counts against you."

/**
 * A Commander user who is no longer eligible (an answer changed, a weigh-in moved the BMI, a birthday) steps down to
 * Partner at once, unlocked, with nothing held against them. Returns [STEP_DOWN_NOTE] when it did.
 *
 * The record can be synced and exported, so every step-down is logged exactly like the user's own change on the same
 * day ([modeChangedAttrs]), and never shows the cause. [checkIn] is today's. Calls at the same time log it once.
 *
 * It only uses answers it can read. If it can't, it throws and nothing changes: a failed read isn't a reason to step down.
 */
suspend fun stepDownIfIneligible(modes: ModeStore, insights: InsightLog, today: LocalDate, checkIn: CheckIn?): String? = modeChanges.withLock {
    val s = modes.current()
    if (s.mode != CoachMode.COMMANDER) return null
    dev.avijit.orbithealth.coach.engine.commanderBlockedReason(modes.eligibility.first()) ?: return null
    modes.save(dev.avijit.orbithealth.coach.engine.changeMode(s, CoachMode.PARTNER, today).copy(lockedUntil = null))
    insights.log(InsightEventDto.MODE_CHANGED, modeChangedAttrs(CoachMode.COMMANDER, CoachMode.PARTNER, checkIn))
    STEP_DOWN_NOTE
}

/** MODE_CHANGED's attributes, worked out in one place for the user's own changes and every step-down. [checkIn] is today's. */
fun modeChangedAttrs(from: CoachMode, to: CoachMode, checkIn: CheckIn?): Map<String, Any> =
    mapOf("from" to from, "to" to to, "unwellStepDown" to (checkIn?.unwell == true && to.ordinal < from.ordinal), "reason" to "user")

/**
 * Whether Today shows [STEP_DOWN_NOTE]: Commander changed to Partner today, and [e] (the current answers on this phone)
 * blocks Commander. The record never shows why. If the user makes that change and is blocked later the same day, the
 * note shows by mistake.
 */
fun steppedDownToday(events: List<InsightEvent>, e: dev.avijit.orbithealth.coach.engine.Eligibility, today: LocalDate, zone: java.time.ZoneId): Boolean = dev.avijit.orbithealth.coach.engine.commanderBlockedReason(e) != null && events.any {
    it.kind == InsightEventDto.MODE_CHANGED && it.attrs["from"] == CoachMode.COMMANDER.name &&
        it.attrs["to"] == CoachMode.PARTNER.name && it.at.atZone(zone).toLocalDate() == today
}
