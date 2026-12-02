package dev.avijit.orbithealth.cycle

import java.time.LocalDate

/** Bleeding on one day. SPOTTING never starts or extends a period. */
enum class Flow { SPOTTING, LIGHT, MEDIUM, HEAVY }

enum class Symptom { CRAMPS, HEADACHE, BLOATING, TENDER_BREASTS, ACNE, TIRED, LOW_MOOD, IRRITABLE, BACK_PAIN }

enum class OvulationTest { NEGATIVE, POSITIVE }

enum class CycleGoal { TRACK, TRYING }

/** One logged day. [temperatureC] is only logged and charted; no estimate uses it. */
data class CycleDay(
    val date: LocalDate,
    val flow: Flow? = null,
    val symptoms: Set<Symptom> = emptySet(),
    val bleedingBetween: Boolean = false,
    val test: OvulationTest? = null,
    val temperatureC: Double? = null,
    val note: String? = null,
)

/**
 * Everything the estimates use. [usualLength] and [declaredLastStart] are her optional setup answers;
 * [fertileEstimates] is off when something can change her cycle. Nothing before [ignoreBefore] is used. [paused] is
 * set when a pregnancy ends, because bleeding after one may not be a period: logged runs still show, but there are no
 * estimates or prompts. When she resumes, [ignoreBefore] and [declaredLastStart] both become the first day of her
 * first period back, which then always counts as a start.
 */
data class CycleInput(
    val days: List<CycleDay>,
    val goal: CycleGoal,
    val usualLength: Int?,
    val declaredLastStart: LocalDate?,
    val fertileEstimates: Boolean,
    val ignoreBefore: LocalDate?,
    val paused: Boolean = false,
)

/** Both ends included. */
data class DayRange(val from: LocalDate, val to: LocalDate)

/** LEARNING: not enough to go on, or the latest dates are unclear. EARLY: from her usual length. ESTIMATE: from 2+ logged lengths. */
enum class Confidence { LEARNING, EARLY, ESTIMATE }

/** DATES: "Likely fertile days". TEST: "Good days to try", after a positive ovulation test. */
enum class FertileBasis { DATES, TEST }

/** A logged period, both ends included. */
data class Period(val from: LocalDate, val to: LocalDate)

/**
 * What the screens show. [lengths] has the latest 6 usable cycle lengths, oldest first. [nextPeriod] and [fertile] are
 * null whenever there's no trustworthy range. [late] means today is after the latest estimated date. If the latest
 * start is unclear, that date is measured from it but never shown; with nothing to measure with, [late] is false.
 * [checkDates] asks her to check the log while the latest start is unclear, or for a problem in the last 180 days.
 * [datesFertile] is [fertile] as it would be with no positive test.
 */
data class CycleView(
    val cycleDay: Int?,
    val periods: List<Period>,
    val lengths: List<Int>,
    val confidence: Confidence,
    val nextPeriod: DayRange?,
    val late: Boolean,
    val fertile: DayRange?,
    val fertileBasis: FertileBasis?,
    val usualSymptoms: Set<Symptom>,
    val checkDates: Boolean,
    /** The range from her dates alone, ignoring any test. The only fertile range a partner is ever sent. */
    val datesFertile: DayRange? = null,
)
