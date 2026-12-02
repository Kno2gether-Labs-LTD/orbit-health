package dev.avijit.orbithealth.coach.engine

import java.time.LocalDate
import kotlin.math.roundToLong

/** One logged set. [reps] is seconds for a timed exercise; [rpe] 1..10 when the user said how hard it felt. */
data class SetLog(val exerciseId: String, val date: LocalDate, val reps: Int, val loadKg: Double?, val rpe: Int?)

/** "8-12" → 8..12, "10" → 10..10; null for timed ("30s"), unreadable or absurdly long (overflowing) targets. */
fun repRange(reps: String): IntRange? {
    val t = reps.trim()
    Regex("""(\d{1,4})\s*-\s*(\d{1,4})""").matchEntire(t)?.let { m ->
        val (a, b) = m.destructured
        return a.toInt()..b.toInt()
    }
    return if (Regex("""\d{1,4}""").matches(t)) t.toInt().let { it..it } else null
}

/** Above this load the step is [STEP_HEAVY_KG], below it [STEP_LIGHT_KG]. */
const val HEAVY_FROM_KG = 10.0
const val STEP_HEAVY_KG = 2.5
const val STEP_LIGHT_KG = 1.0
const val DROP = 0.95
const val DELOAD = 0.80
const val DELOAD_EVERY_WEEKS = 4

/**
 * The load for [plan]'s next session (double progression).
 *
 * One source of truth: a planned [PlannedExercise.loadKg] (set by the builder, an applied ChangeLoad or a previous
 * progression written back) is the working load until the latest working session was logged at it; only then does
 * the history move it on. [isBig] judges load changes against the same planned load.
 *
 * Working sessions are those outside deload weeks, worked out from each log's date and [programStart] (without it no
 * session counts as a deload). From the latest working session at the working load:
 * - every planned set reached the top of the rep range at RPE ≤ 8 (unlogged RPE counts as fine) → +2.5 kg, or +1 kg
 *   below 10 kg;
 * - RPE 10 in that session, or reps below the range in each of the last two working sessions → −5%;
 * - only sets logged with a load count towards "topped", and the load steps up at most once in seven days;
 * - otherwise the same load. A deliberate cut (100 kg → 60 kg) holds at the new load.
 * Timed targets ("30s", e.g. a loaded carry) and bodyweight keep the working load. In a deload [week] (every 4th) the
 * result is the pre-deload working load −20%, so deloads never ratchet loads down. Results round to 0.5 kg.
 */
fun nextLoad(history: List<SetLog>, plan: PlannedExercise, week: Int? = null, programStart: LocalDate? = null): Double? {
    val sessions = history.filter { it.exerciseId == plan.exerciseId }.groupBy { it.date }.toSortedMap(compareByDescending { it }).values.toList()
    val working = if (programStart == null) sessions else sessions.filter { s -> !isDeloadWeek(weekAt(programStart, s.first().date)) }
    val latestLoaded = working.firstOrNull { s -> s.any { it.loadKg != null } }
    val latestTop = latestLoaded?.let(::top)
    val planned = plan.loadKg
    if (planned != null && (latestTop == null || kotlin.math.abs(latestTop - planned) > 0.01)) return deload(planned, week)
    val range = repRange(plan.reps)
    if (range == null || latestLoaded == null || latestTop == null) return deload(latestTop ?: planned, week)

    val missedTwice = working.size >= 2 && working.take(2).all { s -> s.any { it.reps < range.first } }
    val maxEffort = latestLoaded.any { it.rpe == 10 }
    // Only sets logged with a load count: a set without one says nothing about the load (never "topped").
    val topped = latestLoaded.size >= plan.sets && latestLoaded.all { it.loadKg != null && it.reps >= range.last && (it.rpe ?: 0) <= 8 }
    // At most one step up per seven days (≤ 2.5 kg a week, the same cap as auto-applied load proposals).
    val latestDate = latestLoaded.first().date
    val steppedThisWeek = working.drop(working.indexOf(latestLoaded) + 1).any { s ->
        java.time.temporal.ChronoUnit.DAYS.between(s.first().date, latestDate) < 7 && (top(s) ?: Double.MAX_VALUE) < latestTop - 0.01
    }
    val next = when {
        missedTwice || maxEffort -> latestTop * DROP
        topped && !steppedThisWeek -> latestTop + if (latestTop >= HEAVY_FROM_KG) STEP_HEAVY_KG else STEP_LIGHT_KG
        else -> latestTop
    }
    return deload(next, week)
}

private fun top(session: List<SetLog>): Double? = session.mapNotNull { it.loadKg }.maxOrNull()

/** 1-based programme week of [date] for a programme starting [start]; null before the start. */
fun weekAt(start: LocalDate, date: LocalDate): Int? =
    if (date < start) null else (java.time.temporal.ChronoUnit.DAYS.between(start, date) / 7).toInt() + 1

/** Whether programme [week] (1-based) is a deload week. */
fun isDeloadWeek(week: Int?): Boolean = week != null && week > 0 && week % DELOAD_EVERY_WEEKS == 0

private fun deload(load: Double?, week: Int?): Double? = load?.let { roundHalf((if (isDeloadWeek(week)) it * DELOAD else it).coerceAtLeast(0.0)) }

private fun roundHalf(kg: Double): Double = (kg * 2).roundToLong() / 2.0
