package dev.avijit.orbithealth.cycle

import java.time.LocalDate

/** Made-up logs shared by the tests. */
internal fun d(text: String): LocalDate = LocalDate.parse(text)

/** A period of [days] MEDIUM days from [start]. */
internal fun period(start: LocalDate, days: Int = 4): List<CycleDay> =
    (0L until days).map { CycleDay(start.plusDays(it), flow = Flow.MEDIUM) }

/** 4-day periods: one at [first], then one after each of [lengths]. */
internal fun periods(first: LocalDate, vararg lengths: Int): List<CycleDay> =
    lengths.runningFold(first) { start, length -> start.plusDays(length.toLong()) }.flatMap { period(it) }

internal fun input(
    days: List<CycleDay>,
    goal: CycleGoal = CycleGoal.TRACK,
    usualLength: Int? = null,
    declaredLastStart: LocalDate? = null,
    fertileEstimates: Boolean = true,
    ignoreBefore: LocalDate? = null,
    paused: Boolean = false,
) = CycleInput(days, goal, usualLength, declaredLastStart, fertileEstimates, ignoreBefore, paused)

internal fun spotting(start: LocalDate, days: Int = 1): List<CycleDay> =
    (0L until days).map { CycleDay(start.plusDays(it), flow = Flow.SPOTTING) }

/** A view with no estimates, only [periods]. */
internal fun emptyView(periods: List<Period> = emptyList()) = CycleView(
    cycleDay = null,
    periods = periods,
    lengths = emptyList(),
    confidence = Confidence.LEARNING,
    nextPeriod = null,
    late = false,
    fertile = null,
    fertileBasis = null,
    usualSymptoms = emptySet(),
    checkDates = false,
)

internal fun positive(date: String) = CycleDay(d(date), test = OvulationTest.POSITIVE)
