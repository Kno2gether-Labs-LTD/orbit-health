package dev.avijit.orbithealth.cycle

import java.time.LocalDate
import java.time.temporal.ChronoUnit.DAYS

/** Reasons to suggest talking to a GP. Never a diagnosis; each can be dismissed, which the app handles. */
enum class GpPrompt { SHORT_CYCLE, LONG_CYCLE, LONG_PERIOD, BLEEDING_BETWEEN, IRREGULAR_TRYING, TRYING_12_MONTHS }

private const val LONG_PERIOD_OVER = 7
private const val TRYING_MONTHS = 12L

/**
 * The GP prompts that apply today, worked out from [input]. [view] isn't used, so an old or blank view can't hide
 * advice. Irregular cycles use the latest six usable lengths, even from before a long gap.
 *
 * Hiding an estimate never hides advice, so two prompts don't need a usable length. Bleeding runs that start too close
 * together count as bleeding between periods. A long gap between neighbouring starts (declared ones too) counts as a
 * long cycle, even over 90 days or next to an unclear start: it's long whichever start is right. So does more than 90
 * days since the latest start.
 */
@Suppress("UNUSED_PARAMETER")
fun gpPrompts(view: CycleView, input: CycleInput, tryingSince: LocalDate?, today: LocalDate): Set<GpPrompt> {
    if (input.paused) return emptySet()
    val since = today.minusDays(LOOK_BACK_DAYS)
    val history = cycleHistory(input, today)
    val recentLengths = history.cycles.filter { it.end >= since }.map { it.length }
    val closeRuns = history.bleedingStarts.zipWithNext().any { (a, b) -> b.date >= since && tooClose(a, b) }
    val longGap = history.candidates.zipWithNext().any { (a, b) -> b.date >= since && daysApart(a.date, b.date) > TYPICAL_LENGTHS.last }
    val noNewPeriod = history.candidates.lastOrNull()?.let { daysApart(it.date, today) > MAX_LENGTH } ?: false
    val trying = input.goal == CycleGoal.TRYING
    return buildSet {
        if (recentLengths.any { it < TYPICAL_LENGTHS.first }) add(GpPrompt.SHORT_CYCLE)
        if (longGap || noNewPeriod) add(GpPrompt.LONG_CYCLE)
        if (history.periods.any { it.to >= since && DAYS.between(it.from, it.to) + 1 > LONG_PERIOD_OVER }) add(GpPrompt.LONG_PERIOD)
        if (closeRuns || history.days.any { it.bleedingBetween && it.date >= since }) add(GpPrompt.BLEEDING_BETWEEN)
        if (trying && isIrregular(history.cycles.map { it.length }.takeLast(LENGTHS_USED))) add(GpPrompt.IRREGULAR_TRYING)
        if (trying && tryingSince != null && today >= tryingSince.plusMonths(TRYING_MONTHS)) add(GpPrompt.TRYING_12_MONTHS)
    }
}
