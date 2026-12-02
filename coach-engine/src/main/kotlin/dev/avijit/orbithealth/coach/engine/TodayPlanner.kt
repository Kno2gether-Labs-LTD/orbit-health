package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Impact
import java.time.LocalDate

/**
 * Today's training: a [session], or a [restDay]; [reason] explains any change from the plan in plain words. [extras]
 * come after the session (make-ups from [Program.extras], each trimmed to its minutes). [care]: the app checks every
 * plan against protection, which is OFF until it does.
 */
data class TodayPlan(
    val session: SessionPlan?, val restDay: Boolean, val reason: String?, val extras: List<SessionPlan> = emptyList(),
    val care: CareStatus = CareStatus.OFF,
)

/** Below this readiness (0..100, an estimate from sleep and heart data) today becomes recovery. */
const val LOW_READINESS = 40
/** At or above this RPE last time, today's session loses a set per exercise. */
const val HARD_RPE = 9
private const val RECOVERY_ITEMS = 5

/**
 * What to do on [date]: the programme's session for that day (dated overrides first) or a rest day.
 * - [readiness] below [LOW_READINESS] swaps the session for easy mobility from [catalog] (bodyweight or mat, low
 *   impact, friendly to knees, back and wrists, at the session's place), or a rest day when there is no catalogue;
 * - a [recentRpe] of [HARD_RPE] or more trims one set from each exercise (never below one);
 * - deload weeks say so (the loads come from [nextLoad]);
 * - the date's [Program.extras] follow the session, trimmed to their minutes (never on a recovery or rest day).
 * The reason never diagnoses: readiness is described as an estimate.
 */
fun planToday(program: Program, date: LocalDate, readiness: Int?, recentRpe: Int?, catalog: List<ExerciseDef> = emptyList()): TodayPlan {
    val week = program.weekOf(date) ?: return TodayPlan(
        null, true,
        if (date < program.startDate) "Your programme starts on ${program.startDate}" else "Your programme has finished: time to pick the next one",
    )
    val session = program.sessionOn(date) ?: return TodayPlan(null, true, null)
    if (readiness != null && readiness < LOW_READINESS) {
        val easy = recovery(session, catalog)
        return if (easy == null) {
            TodayPlan(null, true, "Readiness looks low today ($readiness): rest, and ${session.name} can wait")
        } else {
            TodayPlan(easy, false, "Readiness looks low today ($readiness): easy mobility instead of ${session.name}")
        }
    }
    if (recentRpe != null && recentRpe >= HARD_RPE) {
        val lighter = session.copy(items = session.items.map { it.copy(sets = (it.sets - 1).coerceAtLeast(1)) })
        return TodayPlan(lighter, false, "Your last session felt very hard (RPE $recentRpe): one set fewer today", extrasOn(program, date))
    }
    return TodayPlan(
        session, false, if (isDeloadWeek(week)) "Deload week: lighter loads so you recover and keep progressing" else null,
        extrasOn(program, date),
    )
}

private fun extrasOn(program: Program, date: LocalDate): List<SessionPlan> =
    program.extras.filter { it.date == date }.mapIndexedNotNull { i, x ->
        program.session(x.sessionId)?.let { s ->
            val id = if (i == 0) "${s.id}_${x.reason}" else "${s.id}_${x.reason}${i + 1}"
            trimToMinutes(s.copy(id = id, name = "${s.name} (make-up)"), x.maxMinutes)
        }
    }

private fun recovery(session: SessionPlan, catalog: List<ExerciseDef>): SessionPlan? {
    val items = catalog.sortedBy { it.id }.filter {
        it.category == "mobility" && session.where.wire in it.locations && Kit.ALWAYS.containsAll(it.equipment) &&
            it.impact == Impact.LOW && it.kneeFriendly && it.backFriendly && it.wristFriendly
    }.take(RECOVERY_ITEMS).map { PlannedExercise(it.id, 2, "45s", 15, null) }
    return if (items.isEmpty()) null else SessionPlan("${session.id}_recovery", "Easy mobility", session.dayOfWeek, session.where, items)
}
