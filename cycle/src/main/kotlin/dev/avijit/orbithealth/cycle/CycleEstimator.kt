package dev.avijit.orbithealth.cycle

import java.time.LocalDate
import java.time.temporal.ChronoUnit.DAYS

/** Closer starts than this can't both be right; further apart than the maximum, a log is probably missing. */
private const val MIN_LENGTH = 15
internal const val MAX_LENGTH = 90
internal const val LENGTHS_USED = 6

/** Problems in the log and GP prompts about past events stop once they're this old. */
internal const val LOOK_BACK_DAYS = 180L

/** A declared start and a logged one this close (either side) are the same period. */
private const val SAME_PERIOD_DAYS = 10

/** Our limit for a date-based fertile range, not medical guidance. */
private const val MAX_SPREAD = 7
internal val TYPICAL_LENGTHS = 21..35

/** How long "Good days to try" lasts after a positive test. */
private const val DAYS_AFTER_TEST = 2L

private const val SYMPTOM_DAYS = 5L
private const val SYMPTOM_PERIODS = 3

/**
 * Period and fertile estimates, worked out from the whole log every time, so an edit to any day changes the result.
 * When the log is unclear there's no range: a missing date is better than a confident wrong one.
 */
fun estimateCycle(input: CycleInput, today: LocalDate): CycleView {
    val history = cycleHistory(input, today)
    if (input.paused) {
        return CycleView(
            cycleDay = null,
            periods = history.periods,
            lengths = emptyList(),
            confidence = Confidence.LEARNING,
            nextPeriod = null,
            late = false,
            fertile = null,
            fertileBasis = null,
            usualSymptoms = emptySet(),
            checkDates = false,
        )
    }
    // After a long gap, start again: older lengths may no longer fit.
    val lengths = history.cycles.filter { history.latestLongGapEnd == null || it.end > history.latestLongGapEnd }
        .map { it.length }.takeLast(LENGTHS_USED)
    val lastStart = history.starts.lastOrNull()
    val usualLength = input.usualLength?.takeIf { it in TYPICAL_LENGTHS }

    // Measured from the latest candidate, which is also the last counted start unless it's unclear. An unclear start
    // never shows this range, but it can still be late: that may matter for a pregnancy test.
    val latest = history.candidates.lastOrNull()?.date
    val expected = when {
        latest == null -> null
        lengths.size >= 2 -> daysAfter(latest, lengths.min() - 2, lengths.max() + 2)
        usualLength != null -> daysAfter(latest, usualLength - 4, usualLength + 4)
        else -> null
    }
    val late = expected != null && today > expected.to
    val confidence = when {
        expected == null || history.latestUnclear -> Confidence.LEARNING
        lengths.size >= 2 -> Confidence.ESTIMATE
        else -> Confidence.EARLY
    }

    val canShowFertile = input.fertileEstimates && lastStart != null && !history.latestUnclear
    val positiveTest = if (!canShowFertile) null else {
        history.days.lastOrNull { it.test == OvulationTest.POSITIVE && it.date > lastStart!! }?.date
    }
    val datesFertile = if (canShowFertile && !late && confidence == Confidence.ESTIMATE && !isIrregular(lengths)) {
        fertileByDates(expected!!, lastStart!!)
    } else null
    val fertile = when {
        !canShowFertile -> null
        // Any positive test this cycle replaces the date range, even after its own days are over. It still counts when
        // late; the date range doesn't.
        positiveTest != null -> DayRange(positiveTest, positiveTest.plusDays(DAYS_AFTER_TEST)).takeIf { today <= it.to }
        else -> datesFertile
    }

    return CycleView(
        cycleDay = lastStart?.let { DAYS.between(it, today).toInt() + 1 },
        periods = history.periods,
        lengths = lengths,
        confidence = confidence,
        nextPeriod = expected.takeUnless { late || history.latestUnclear },
        late = late,
        fertile = fertile,
        fertileBasis = fertile?.let { if (positiveTest != null) FertileBasis.TEST else FertileBasis.DATES },
        usualSymptoms = usualSymptoms(history),
        checkDates = history.checkDates,
        datesFertile = datesFertile,
    )
}

/** Any length outside 21–35, or more than [MAX_SPREAD] days between the shortest and longest. */
internal fun isIrregular(lengths: List<Int>): Boolean =
    lengths.isNotEmpty() && (lengths.any { it !in TYPICAL_LENGTHS } || lengths.max() - lengths.min() > MAX_SPREAD)

/**
 * A possible cycle start. [date] is what everything is measured from. [firstLogged] is the first day of its logged run:
 * later than [date] if the run took her chosen first day, and null for a declared start with no run.
 */
internal data class StartCandidate(val date: LocalDate, val firstLogged: LocalDate?)

/** Both can't be real starts. Logged days count too, so taking her chosen day can't hide runs that are close together. */
internal fun tooClose(a: StartCandidate, b: StartCandidate): Boolean =
    daysApart(a.date, b.date) < MIN_LENGTH ||
        (a.firstLogged != null && b.firstLogged != null && daysApart(a.firstLogged, b.firstLogged) < MIN_LENGTH)

/** One usable cycle length; [end] is the start of the next cycle. */
internal class Cycle(val end: LocalDate, val length: Int)

/**
 * The log after the basic rules, shared with [gpPrompts]. [days] are the usable days. [bleedingStarts] are the starts
 * of logged periods, using her chosen first day for the one it belongs to; [candidates] adds the declared start.
 * [starts] are the ones counted as a new cycle, and [cycles] every usable length, even from before
 * [latestLongGapEnd] (the start after the latest gap over 90 days), so GP prompts can use them. Lists are oldest first.
 */
internal class CycleHistory(
    val days: List<CycleDay>,
    val periods: List<Period>,
    val bleedingStarts: List<StartCandidate>,
    val candidates: List<StartCandidate>,
    val starts: List<LocalDate>,
    val cycles: List<Cycle>,
    val latestLongGapEnd: LocalDate?,
    val latestUnclear: Boolean,
    val checkDates: Boolean,
)

internal fun cycleHistory(input: CycleInput, today: LocalDate): CycleHistory {
    fun usable(date: LocalDate) = date <= today && (input.ignoreBefore == null || date >= input.ignoreBefore)

    // Drop days one by one before finding periods, so a run that crosses ignoreBefore is cut there.
    val days = input.days.filter { usable(it.date) }.sortedBy { it.date }
    val periods = findPeriods(days)
    val declared = input.declaredLastStart?.takeIf { usable(it) }
    // The first period back, chosen when she resumes after a pregnancy. It always counts, and only the first run soon
    // after it belongs to that period. Any other declared start gives way to a logged one nearby.
    val chosen = declared?.takeIf { it == input.ignoreBefore }
    val bleedingStarts = periods.mapIndexed { i, period ->
        val takesChosen = i == 0 && chosen != null && daysApart(chosen, period.from) <= SAME_PERIOD_DAYS
        StartCandidate(if (takesChosen) chosen!! else period.from, period.from)
    }
    val extraStart = chosen ?: declared?.takeIf { date -> periods.none { daysApart(it.from, date) <= SAME_PERIOD_DAYS } }
    val candidates = (bleedingStarts + listOfNotNull(extraStart).map { StartCandidate(it, null) })
        .distinctBy { it.date } // keeps the logged run when both have the chosen date
        .sortedBy { it.date }

    // A candidate too soon after the last counted start isn't a new cycle.
    val counted = candidates.fold(emptyList<StartCandidate>()) { counted, next ->
        if (counted.isEmpty() || !tooClose(counted.last(), next)) counted + next else counted
    }
    val starts = counted.map { it.date }
    // But we can't tell which of two close dates is right, so neither can be the end of a length, and neither can be
    // the date we estimate from.
    val closePairs = candidates.zipWithNext().filter { (a, b) -> tooClose(a, b) }.map { (a, b) -> a.date to b.date }
    val unclear = closePairs.flatMap { it.toList() }.toSet()
    val gaps = starts.zipWithNext()
    val longGaps = gaps.filter { (a, b) -> daysApart(a, b) > MAX_LENGTH }
    val cycles = gaps.filter { (a, b) -> a !in unclear && b !in unclear && daysApart(a, b) <= MAX_LENGTH }
        .map { (a, b) -> Cycle(b, daysApart(a, b)) }

    val latestUnclear = candidates.lastOrNull()?.date in unclear
    val since = today.minusDays(LOOK_BACK_DAYS)
    return CycleHistory(
        days = days,
        periods = periods,
        bleedingStarts = bleedingStarts,
        candidates = candidates,
        starts = starts,
        cycles = cycles,
        latestLongGapEnd = longGaps.lastOrNull()?.second,
        latestUnclear = latestUnclear,
        checkDates = latestUnclear || (closePairs + longGaps).any { (_, later) -> later >= since },
    )
}

/**
 * Runs of LIGHT or heavier days, allowing a gap of 1 day, or of 2 days if both are SPOTTING. [days] must be sorted by
 * date.
 */
private fun findPeriods(days: List<CycleDay>): List<Period> {
    val spotting = days.filter { it.flow == Flow.SPOTTING }.map { it.date }.toSet()
    fun sameRun(last: LocalDate, next: LocalDate): Boolean {
        val gap = daysApart(last, next) - 1
        return gap <= 1 || (gap == 2 && last.plusDays(1) in spotting && last.plusDays(2) in spotting)
    }
    val periods = mutableListOf<Period>()
    for (day in days) {
        if (day.flow == null || day.flow == Flow.SPOTTING) continue
        val last = periods.lastOrNull()
        if (last != null && sameRun(last.to, day.date)) {
            periods[periods.lastIndex] = last.copy(to = day.date)
        } else {
            periods += Period(day.date, day.date)
        }
    }
    return periods
}

/**
 * Earliest ovulation (16 days before the earliest next period) − 5 days, but never before [lastStart], to latest
 * ovulation (10 before the latest).
 */
private fun fertileByDates(nextPeriod: DayRange, lastStart: LocalDate) =
    DayRange(maxOf(nextPeriod.from.minusDays(16 + 5), lastStart), nextPeriod.to.minusDays(10))

/**
 * Symptoms logged in the 5 days before at least 2 of the last 3 logged periods. A start whose 5 earlier days aren't
 * all within the logged dates is left out: no symptoms there may only mean she wasn't logging yet.
 */
private fun usualSymptoms(history: CycleHistory): Set<Symptom> {
    val firstDay = history.days.firstOrNull()?.date ?: return emptySet()
    val loggedStarts = history.periods.map { it.from }.toSet()
    val perPeriod = history.starts
        .filter { it in loggedStarts && it.minusDays(SYMPTOM_DAYS) >= firstDay }
        .takeLast(SYMPTOM_PERIODS)
        .map { start ->
            history.days.filter { it.date >= start.minusDays(SYMPTOM_DAYS) && it.date < start }.flatMap { it.symptoms }.toSet()
        }
    return Symptom.entries.filter { symptom -> perPeriod.count { symptom in it } >= 2 }.toSet()
}

private fun daysAfter(start: LocalDate, from: Int, to: Int) = DayRange(start.plusDays(from.toLong()), start.plusDays(to.toLong()))

internal fun daysApart(a: LocalDate, b: LocalDate): Int = Math.abs(DAYS.between(a, b)).toInt()
