package dev.avijit.orbithealth.cycle

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleEstimatorTest {
    private val s1 = d("2026-09-01")
    private val regular = periods(s1, 28, 28) // starts 09-01, 09-29, 10-27

    private fun range(from: String, to: String) = DayRange(d(from), d(to))

    private fun assertNoDates(view: CycleView) {
        assertNull(view.nextPeriod)
        assertNull(view.fertile)
        assertNull(view.fertileBasis)
    }

    @Test fun `regular 28 day cycles`() {
        val v = estimateCycle(input(regular), d("2026-11-01"))
        assertEquals(6, v.cycleDay)
        assertEquals(listOf(28, 28), v.lengths)
        assertEquals(
            listOf(
                Period(d("2026-09-01"), d("2026-09-04")),
                Period(d("2026-09-29"), d("2026-10-02")),
                Period(d("2026-10-27"), d("2026-10-30")),
            ),
            v.periods,
        )
        assertEquals(range("2026-11-22", "2026-11-26"), v.nextPeriod)
        assertEquals(range("2026-11-01", "2026-11-16"), v.fertile)
        assertEquals(FertileBasis.DATES, v.fertileBasis)
        assertEquals(Confidence.ESTIMATE, v.confidence)
        assertFalse(v.late)
        assertFalse(v.checkDates)
    }

    @Test fun `fertile estimates off still shows the next period`() {
        val v = estimateCycle(input(regular, fertileEstimates = false), d("2026-11-01"))
        assertEquals(range("2026-11-22", "2026-11-26"), v.nextPeriod)
        assertNull(v.fertile)
        assertNull(v.fertileBasis)
    }

    @Test fun `one length uses the early estimate`() {
        val days = periods(d("2026-09-29"), 28)
        val early = estimateCycle(input(days, usualLength = 30), d("2026-11-01"))
        assertEquals(range("2026-11-22", "2026-11-30"), early.nextPeriod)
        assertEquals(Confidence.EARLY, early.confidence)
        assertNull(early.fertile)

        val learning = estimateCycle(input(days), d("2026-11-01"))
        assertEquals(Confidence.LEARNING, learning.confidence)
        assertNull(learning.nextPeriod)
        assertNull(learning.fertile)
    }

    @Test fun `usual length outside what setup allows is ignored`() {
        for (length in listOf(20, 36)) {
            val v = estimateCycle(input(period(s1), usualLength = length), s1)
            assertNull(v.nextPeriod)
            assertEquals(Confidence.LEARNING, v.confidence)
        }
    }

    @Test fun `spread over seven hides fertile dates`() {
        val last = s1.plusDays(56)
        val v = estimateCycle(input(periods(s1, 24, 32)), last.plusDays(5))
        assertEquals(DayRange(last.plusDays(22), last.plusDays(34)), v.nextPeriod)
        assertNull(v.fertile)
        assertNull(v.fertileBasis)
        // A spread of exactly seven still counts.
        assertEquals(
            FertileBasis.DATES,
            estimateCycle(input(periods(s1, 24, 31)), s1.plusDays(60)).fertileBasis,
        )
    }

    @Test fun `cycle outside 21 to 35 hides fertile dates`() {
        val last = s1.plusDays(72)
        val v = estimateCycle(input(periods(s1, 36, 36)), last.plusDays(5))
        assertEquals(DayRange(last.plusDays(34), last.plusDays(38)), v.nextPeriod)
        assertNull(v.fertile)
        for (edge in listOf(21, 35)) {
            val ok = estimateCycle(input(periods(s1, edge, edge)), s1.plusDays(2L * edge + 1))
            assertEquals(FertileBasis.DATES, ok.fertileBasis)
        }
        assertNull(estimateCycle(input(periods(s1, 20, 20)), s1.plusDays(41)).fertile)
    }

    @Test fun `positive test wins and never falls back to dates`() {
        val days = regular + positive("2026-11-09")
        for (day in listOf("2026-11-09", "2026-11-11")) {
            val v = estimateCycle(input(days), d(day))
            assertEquals(range("2026-11-09", "2026-11-11"), v.fertile)
            assertEquals(FertileBasis.TEST, v.fertileBasis)
        }
        val after = estimateCycle(input(days), d("2026-11-12"))
        assertNull(after.fertile)
        assertNull(after.fertileBasis)
        assertEquals(range("2026-11-22", "2026-11-26"), after.nextPeriod)

        // The latest positive counts.
        val twice = estimateCycle(input(days + positive("2026-11-11")), d("2026-11-12"))
        assertEquals(range("2026-11-11", "2026-11-13"), twice.fertile)

        // A test from an earlier cycle, or a negative one, changes nothing.
        val negative = CycleDay(d("2026-11-09"), test = OvulationTest.NEGATIVE)
        for (other in listOf(positive("2026-10-12"), negative)) {
            val v = estimateCycle(input(regular + other), d("2026-11-10"))
            assertEquals(range("2026-11-01", "2026-11-16"), v.fertile)
            assertEquals(FertileBasis.DATES, v.fertileBasis)
        }

        // Irregular cycles still get the test's range.
        val irregular = periods(d("2026-09-01"), 24, 32) + positive("2026-11-09") // last start 10-27
        val v = estimateCycle(input(irregular), d("2026-11-10"))
        assertEquals(range("2026-11-09", "2026-11-11"), v.fertile)
        assertEquals(FertileBasis.TEST, v.fertileBasis)

        val off = estimateCycle(input(days, fertileEstimates = false), d("2026-11-09"))
        assertNull(off.fertile)
        assertNull(off.fertileBasis)
    }

    @Test fun `a positive test with no known cycle start shows nothing`() {
        assertNull(estimateCycle(input(listOf(positive("2026-11-09"))), d("2026-11-09")).fertile)
    }

    @Test fun `spotting never starts a period`() {
        val spotting = (0L..2L).map { CycleDay(s1.plusDays(it), flow = Flow.SPOTTING) }
        val only = estimateCycle(input(spotting), s1.plusDays(5))
        assertEquals(emptyList<Period>(), only.periods)
        assertNull(only.cycleDay)

        val light = CycleDay(s1.plusDays(3), flow = Flow.LIGHT)
        val v = estimateCycle(input(spotting + light), s1.plusDays(5))
        assertEquals(listOf(Period(s1.plusDays(3), s1.plusDays(3))), v.periods)
        assertEquals(3, v.cycleDay)
    }

    @Test fun `a one day gap is one period`() {
        // Newest first: the order of the logs doesn't matter.
        val days = (period(s1, 2) + period(s1.plusDays(3), 2)).reversed()
        val v = estimateCycle(input(days), s1.plusDays(5))
        assertEquals(listOf(Period(s1, s1.plusDays(4))), v.periods)
        assertFalse(v.checkDates)
    }

    @Test fun `a two day gap starts another run and asks to check dates`() {
        val days = period(s1, 2) + period(s1.plusDays(4), 2)
        val v = estimateCycle(input(days, usualLength = 28), s1.plusDays(6))
        assertEquals(
            listOf(Period(s1, s1.plusDays(1)), Period(s1.plusDays(4), s1.plusDays(5))),
            v.periods,
        )
        assertTrue(v.checkDates)
        assertEquals(emptyList<Int>(), v.lengths)
        assertEquals(7, v.cycleDay)
        assertNoDates(v)
    }

    @Test fun `bleeding under 15 days after a start hides dates and keeps the cycle day`() {
        val last = d("2026-10-27")
        val extra = last.plusDays(14)
        val days = regular + period(extra, 2)
        val v = estimateCycle(input(days, usualLength = 28), extra.plusDays(1))
        assertEquals(16, v.cycleDay)
        assertEquals(Period(extra, extra.plusDays(1)), v.periods.last())
        assertTrue(v.checkDates)
        assertFalse(v.late)
        assertEquals(Confidence.LEARNING, v.confidence)
        assertNoDates(v)

        // A positive test doesn't bring the dates back.
        val tested = days + CycleDay(extra.plusDays(3), test = OvulationTest.POSITIVE)
        assertNoDates(estimateCycle(input(tested), extra.plusDays(3)))

        // Fifteen days is a real start, and a real length.
        val fifteen = estimateCycle(input(regular + period(last.plusDays(15), 2)), last.plusDays(16))
        assertEquals(2, fifteen.cycleDay)
        assertEquals(listOf(28, 28, 15), fifteen.lengths)
        assertFalse(fifteen.checkDates)
    }

    @Test fun `an unclear latest start can still be late`() {
        // 10-27 is unclear, so there's one length (28) and the usual length is used: 11-10 + 32 days is 12-12.
        val days = regular + period(d("2026-11-10"), 2)
        val trying = input(days, goal = CycleGoal.TRYING, usualLength = 28)
        for ((day, late) in mapOf("2026-12-12" to false, "2026-12-13" to true, "2027-01-15" to true)) {
            val v = estimateCycle(trying, d(day))
            assertEquals(day, late, v.late)
            assertEquals(Confidence.LEARNING, v.confidence)
            assertTrue(v.checkDates)
            assertNoDates(v)
        }
        // Nothing to measure with.
        assertFalse(estimateCycle(input(days), d("2027-01-15")).late)

        // With two lengths (0 to 28 to 56), those are used: day 98 + 30 is day 128.
        val twoLengths = input(periods(s1, 28, 28, 28, 14))
        for ((day, late) in mapOf(128L to false, 129L to true)) {
            val v = estimateCycle(twoLengths, s1.plusDays(day))
            assertEquals(listOf(28, 28), v.lengths)
            assertEquals("day $day", late, v.late)
            assertNoDates(v)
        }
    }

    @Test fun `check dates stops after 180 days`() {
        fun check(input: CycleInput, laterStart: LocalDate) {
            assertTrue(estimateCycle(input, laterStart.plusDays(180)).checkDates)
            assertFalse(estimateCycle(input, laterStart.plusDays(181)).checkDates)
        }
        check(input(periods(s1, 10, 28)), s1.plusDays(10))
        check(input(periods(s1, 91)), s1.plusDays(91))
        val declared = s1.plusDays(12)
        check(input(periods(s1, 40), declaredLastStart = declared), declared)

        // An unclear latest start keeps it on.
        assertTrue(estimateCycle(input(periods(s1, 10)), s1.plusDays(400)).checkDates)
    }

    @Test fun `an old mistake then clean cycles no longer asks to check dates`() {
        // Starts at 0 and 5, then every 28 days from 33 to 229.
        val days = period(s1, 2) + periods(s1.plusDays(5), 28, 28, 28, 28, 28, 28, 28, 28)
        val v = estimateCycle(input(days), s1.plusDays(231))
        assertFalse(v.checkDates)
        assertEquals(List(6) { 28 }, v.lengths)
        assertEquals(DayRange(s1.plusDays(255), s1.plusDays(259)), v.nextPeriod)
    }

    @Test fun `only lengths after the latest gap over 90 days count`() {
        val back = d("2027-03-26") // 150 days after 10-27
        val days = regular + period(back)
        val today = back.plusDays(2)
        val learning = estimateCycle(input(days), today)
        assertEquals(emptyList<Int>(), learning.lengths)
        assertEquals(Confidence.LEARNING, learning.confidence)
        assertNoDates(learning)

        val early = estimateCycle(input(days, usualLength = 28), today)
        assertEquals(Confidence.EARLY, early.confidence)
        assertEquals(DayRange(back.plusDays(24), back.plusDays(32)), early.nextPeriod)
        assertNull(early.fertile)

        val one = estimateCycle(input(regular + periods(back, 30)), back.plusDays(32))
        assertEquals(listOf(30), one.lengths)
        assertEquals(Confidence.LEARNING, one.confidence)

        val two = estimateCycle(input(regular + periods(back, 30, 30)), back.plusDays(62))
        assertEquals(listOf(30, 30), two.lengths)
        assertEquals(Confidence.ESTIMATE, two.confidence)
        assertEquals(DayRange(back.plusDays(88), back.plusDays(92)), two.nextPeriod)
        assertEquals(FertileBasis.DATES, two.fertileBasis)
    }

    @Test fun `two spotting days inside a period don't split it`() {
        val v = estimateCycle(input(period(s1, 2) + spotting(s1.plusDays(2), 2) + period(s1.plusDays(4), 2)), s1.plusDays(6))
        assertEquals(listOf(Period(s1, s1.plusDays(5))), v.periods)
        assertFalse(v.checkDates)
    }

    @Test fun `other gaps of two days or more still split a period`() {
        fun runs(gap: List<CycleDay>, gapDays: Long) =
            estimateCycle(input(period(s1, 2) + gap + period(s1.plusDays(2 + gapDays), 2)), s1.plusDays(8)).periods.size
        val third = s1.plusDays(2)
        assertEquals(2, runs(emptyList(), 2))
        assertEquals(2, runs(spotting(third), 2))
        assertEquals(2, runs(spotting(third.plusDays(1)), 2))
        assertEquals(2, runs(spotting(third, 3), 3))

        // Spotting before or after a run isn't part of it.
        val around = spotting(s1.minusDays(2), 2) + period(s1, 2) + spotting(third, 2)
        assertEquals(listOf(Period(s1, s1.plusDays(1))), estimateCycle(input(around), s1.plusDays(8)).periods)
    }

    @Test fun `a positive test counts only after day 1`() {
        val today = d("2026-10-28") // day 2
        for (day in listOf("2026-10-26", "2026-10-27")) {
            val days = regular.map { if (it.date == d(day)) it.copy(test = OvulationTest.POSITIVE) else it } +
                if (day == "2026-10-26") listOf(positive(day)) else emptyList()
            val v = estimateCycle(input(days), today)
            assertEquals(day, FertileBasis.DATES, v.fertileBasis)
            assertEquals(range("2026-11-01", "2026-11-16"), v.fertile)
        }
        val dayTwo = regular.map { if (it.date == today) it.copy(test = OvulationTest.POSITIVE) else it }
        val v = estimateCycle(input(dayTwo), today)
        assertEquals(FertileBasis.TEST, v.fertileBasis)
        assertEquals(range("2026-10-28", "2026-10-30"), v.fertile)
    }

    @Test fun `the date-based range is kept beside a positive test, for sharing`() {
        val today = d("2026-10-28")
        val dayTwo = regular.map { if (it.date == today) it.copy(test = OvulationTest.POSITIVE) else it }
        val v = estimateCycle(input(dayTwo), today)
        assertEquals(FertileBasis.TEST, v.fertileBasis)
        assertEquals("the same range as with no test", estimateCycle(input(regular), today).fertile, v.datesFertile)
        assertEquals(range("2026-11-01", "2026-11-16"), v.datesFertile)
        // Without a test the two are the same.
        assertEquals(estimateCycle(input(regular), today).fertile, estimateCycle(input(regular), today).datesFertile)
        // When the dates give no range, neither field has one from the dates.
        assertNull(estimateCycle(input(dayTwo).copy(fertileEstimates = false), today).datesFertile)
    }

    @Test fun `fertile dates never start before the latest start`() {
        val v = estimateCycle(input(periods(s1, 21, 21)), d("2026-10-14"))
        assertEquals(range("2026-11-01", "2026-11-05"), v.nextPeriod)
        assertEquals(range("2026-10-13", "2026-10-26"), v.fertile)
    }

    @Test fun `only the first run near the chosen day takes its date`() {
        // Flow on the chosen day, then again 8 days later.
        val logged = period(chosen, 3) + period(chosen.plusDays(8), 3)
        // No flow on the chosen day, then two runs within 10 days.
        val notLogged = period(chosen.plusDays(2), 2) + period(chosen.plusDays(8), 2)
        for (days in listOf(logged, notLogged)) {
            val v = estimateCycle(resumedAt(chosen, days), chosen.plusDays(12))
            assertEquals(13, v.cycleDay)
            assertEquals(2, v.periods.size)
            assertTrue(v.checkDates)
            assertEquals(Confidence.LEARNING, v.confidence)
            assertNoDates(v)
        }
    }

    // Chosen day 11-01 with no flow, then runs 5 days apart. The first takes the chosen date, so the starts are 15 apart.
    private val resumeDay = d("2026-11-01")
    private val closeRuns = period(d("2026-11-11"), 2) + period(d("2026-11-16"), 2)

    @Test fun `logged runs close together are unclear even when the chosen date is further away`() {
        val v = estimateCycle(resumedAt(resumeDay, closeRuns), d("2026-11-18"))
        assertTrue(v.checkDates)
        assertEquals(18, v.cycleDay)
        assertEquals(2, v.periods.size)
        assertEquals(emptyList<Int>(), v.lengths)
        assertEquals(Confidence.LEARNING, v.confidence)
        assertFalse(v.late)
        assertNoDates(v)

        // Late is still measured from the latest candidate: 11-16 + 32 days is 12-18.
        assertFalse(estimateCycle(resumedAt(resumeDay, closeRuns), d("2026-12-18")).late)
        assertTrue(estimateCycle(resumedAt(resumeDay, closeRuns), d("2026-12-19")).late)
    }

    @Test fun `a positive test gives no range when logged runs are close together`() {
        val days = closeRuns.map { if (it.date == d("2026-11-17")) it.copy(test = OvulationTest.POSITIVE) else it }
        assertNoDates(estimateCycle(resumedAt(resumeDay, days), d("2026-11-18")))
    }

    @Test fun `first logged days need 15 days between them too`() {
        // The first run starts on day 5, so the adjusted starts are 19 and 20 days apart.
        val first = period(chosen.plusDays(5), 2)
        val unclear = estimateCycle(resumedAt(chosen, first + period(chosen.plusDays(19), 2)), chosen.plusDays(20))
        assertTrue(unclear.checkDates)
        assertEquals(21, unclear.cycleDay)
        assertEquals(emptyList<Int>(), unclear.lengths)
        assertNoDates(unclear)

        val clear = estimateCycle(resumedAt(chosen, first + period(chosen.plusDays(20), 2)), chosen.plusDays(21))
        assertFalse(clear.checkDates)
        assertEquals(2, clear.cycleDay)
        assertEquals(listOf(20), clear.lengths)
        assertEquals(DayRange(chosen.plusDays(44), chosen.plusDays(52)), clear.nextPeriod)
    }

    @Test fun `clear cycles after close logged runs bring the estimates back`() {
        val days = closeRuns + periods(d("2026-12-14"), 28, 28) // 12-14, 01-11, 02-08
        val input = resumedAt(resumeDay, days)
        val first = estimateCycle(input, d("2026-12-15"))
        assertEquals(2, first.cycleDay)
        assertEquals(emptyList<Int>(), first.lengths)
        assertEquals(Confidence.EARLY, first.confidence)
        assertEquals(range("2027-01-07", "2027-01-15"), first.nextPeriod)
        assertTrue(first.checkDates)

        assertEquals(listOf(28), estimateCycle(input, d("2027-01-12")).lengths)

        val third = estimateCycle(input, d("2027-02-09"))
        assertEquals(listOf(28, 28), third.lengths)
        assertEquals(Confidence.ESTIMATE, third.confidence)
        assertEquals(range("2027-03-06", "2027-03-10"), third.nextPeriod)
        assertEquals(FertileBasis.DATES, third.fertileBasis)

        // 180 and 181 days after the later run, 11-16.
        assertTrue(estimateCycle(input, d("2027-05-15")).checkDates)
        assertFalse(estimateCycle(input, d("2027-05-16")).checkDates)
    }

    @Test fun `two starts 5 days apart give no dates until the log is fixed`() {
        val last = d("2026-10-27")
        val days = periods(s1, 28) + period(last, 2) + period(last.plusDays(5), 4)
        val v = estimateCycle(input(days, usualLength = 28), d("2026-11-05"))
        assertTrue(v.checkDates)
        assertEquals(10, v.cycleDay)
        assertEquals(4, v.periods.size)
        assertNoDates(v)

        // Removing the wrong entry brings the estimate back from the start she kept (11-01, lengths 28 and 33).
        val fixed = estimateCycle(input(days.filter { it.date !in last..last.plusDays(1) }), d("2026-11-05"))
        assertFalse(fixed.checkDates)
        assertEquals(listOf(28, 33), fixed.lengths)
        assertEquals(range("2026-11-27", "2026-12-06"), fixed.nextPeriod)
    }

    @Test fun `lengths on either side of an unclear start are left out`() {
        // Starts at 0, 28, 56, 62 (unclear), 84, 112: 28 to 56 and 56 to 84 may really be 34 and 22.
        val days = periods(s1, 28, 28, 28, 28) + period(s1.plusDays(62), 2)
        val v = estimateCycle(input(days), s1.plusDays(113))
        assertEquals(listOf(28, 28), v.lengths)
        assertTrue(v.checkDates)
        assertEquals(2, v.cycleDay)
        assertEquals(DayRange(s1.plusDays(138), s1.plusDays(142)), v.nextPeriod)
    }

    @Test fun `a start close to an unclear one gives no dates either`() {
        // 16 days after the last counted start, so it's a new cycle, but only 6 after the unclear bleeding.
        val last = d("2026-10-27")
        val days = regular + period(last.plusDays(10), 2) + period(last.plusDays(16), 2)
        val v = estimateCycle(input(days, usualLength = 28), last.plusDays(17))
        assertEquals(2, v.cycleDay)
        assertTrue(v.checkDates)
        assertNoDates(v)
    }

    @Test fun `missed log of 150 days is not a length`() {
        val v = estimateCycle(input(periods(s1, 28, 150)), s1.plusDays(180))
        assertEquals(emptyList<Int>(), v.lengths)
        assertTrue(v.checkDates)
        assertEquals(Confidence.LEARNING, v.confidence)
        assertNoDates(v)

        val ninety = estimateCycle(input(periods(s1, 90)), s1.plusDays(91))
        assertEquals(listOf(90), ninety.lengths)
        assertFalse(ninety.checkDates)
        val ninetyOne = estimateCycle(input(periods(s1, 91)), s1.plusDays(92))
        assertEquals(emptyList<Int>(), ninetyOne.lengths)
        assertTrue(ninetyOne.checkDates)
    }

    @Test fun `only the latest six lengths count`() {
        val v = estimateCycle(input(periods(s1, 40, 26, 27, 28, 29, 30, 31)), s1.plusDays(212))
        assertEquals(listOf(26, 27, 28, 29, 30, 31), v.lengths)
        assertEquals(FertileBasis.DATES, v.fertileBasis)
    }

    @Test fun `editing an old day recalculates`() {
        val today = d("2026-11-01")
        // The middle period's first day moves from 09-29 to 10-01: lengths 30 and 26.
        val edited = regular.filter { it.date !in d("2026-09-29")..d("2026-09-30") }
        val v = estimateCycle(input(edited), today)
        assertEquals(listOf(30, 26), v.lengths)
        assertEquals(range("2026-11-20", "2026-11-28"), v.nextPeriod)
        assertEquals(range("2026-10-30", "2026-11-18"), v.fertile)
    }

    @Test fun `late gives no new range`() {
        val onTime = estimateCycle(input(regular), d("2026-11-26"))
        assertFalse(onTime.late)
        assertEquals(range("2026-11-22", "2026-11-26"), onTime.nextPeriod)

        val late = estimateCycle(input(regular), d("2026-11-27"))
        assertTrue(late.late)
        assertEquals(32, late.cycleDay)
        assertNoDates(late)

        // The same for an early estimate.
        val early = estimateCycle(input(period(s1), usualLength = 28), s1.plusDays(33))
        assertTrue(early.late)
        assertNoDates(early)
    }

    @Test fun `a positive test still gives its days when late`() {
        val days = regular + positive("2026-11-27")
        for (day in listOf("2026-11-27", "2026-11-29", "2026-11-30")) {
            val v = estimateCycle(input(days), d(day))
            assertTrue(v.late)
            assertNull(v.nextPeriod)
            if (day == "2026-11-30") {
                assertNoDates(v)
            } else {
                assertEquals(range("2026-11-27", "2026-11-29"), v.fertile)
                assertEquals(FertileBasis.TEST, v.fertileBasis)
            }
        }
    }

    @Test fun `lengths never cross a pregnancy`() {
        val end = d("2026-09-20")
        val v = estimateCycle(input(regular, ignoreBefore = end), d("2026-11-01"))
        assertEquals(listOf(28), v.lengths)
        assertEquals(listOf(d("2026-09-29"), d("2026-10-27")), v.periods.map { it.from })
        assertNoDates(v)

        // A run that crosses the date is cut there.
        val cut = estimateCycle(input(regular, ignoreBefore = d("2026-10-28"), usualLength = 28), d("2026-11-01"))
        assertEquals(5, cut.cycleDay)
        assertEquals(listOf(Period(d("2026-10-28"), d("2026-10-30"))), cut.periods)
        assertEquals(emptyList<Int>(), cut.lengths)
        assertEquals(range("2026-11-21", "2026-11-29"), cut.nextPeriod)
    }

    @Test fun `paused gives no estimates after a pregnancy`() {
        val cramps = setOf(Symptom.CRAMPS)
        val days = period(d("2026-08-30")) + // under way when the pregnancy ended, so cut to start on 09-01
            period(d("2026-09-10")) + period(d("2026-09-20")) + period(d("2026-10-08")) +
            listOf("2026-09-18", "2026-10-05").map { CycleDay(d(it), symptoms = cramps) } +
            positive("2026-11-04")
        val active = input(
            days,
            goal = CycleGoal.TRYING,
            usualLength = 28,
            declaredLastStart = d("2026-11-01"),
            ignoreBefore = d("2026-09-01"),
        )
        val today = d("2026-11-05")

        // Without the pause, every field has something to hide.
        val v = estimateCycle(active, today)
        assertEquals(5, v.cycleDay)
        assertEquals(listOf(24), v.lengths)
        assertEquals(Confidence.EARLY, v.confidence)
        assertEquals(range("2026-11-25", "2026-12-03"), v.nextPeriod)
        assertEquals(range("2026-11-04", "2026-11-06"), v.fertile)
        assertEquals(cramps, v.usualSymptoms)
        assertTrue(v.checkDates)
        val later = d("2026-12-04")
        assertTrue(estimateCycle(active, later).late)

        val logged = listOf(Period(d("2026-09-01"), d("2026-09-02"))) +
            listOf("2026-09-10", "2026-09-20", "2026-10-08").map { Period(d(it), d(it).plusDays(3)) }
        for (day in listOf(today, later)) {
            assertEquals(emptyView(logged), estimateCycle(active.copy(paused = true), day))
        }
    }

    @Test fun `estimates resume from the first period back`() {
        // The bleeding in September came after the pregnancy and is before the first period back, 11-20.
        val days = period(d("2026-09-05"), 10) + period(d("2026-09-25")) + periods(d("2026-11-20"), 28, 28)
        val resumed = resumedAt(d("2026-11-20"), days)

        val first = estimateCycle(resumed, d("2026-11-22"))
        assertEquals(3, first.cycleDay)
        assertEquals(listOf(Period(d("2026-11-20"), d("2026-11-22"))), first.periods)
        assertEquals(Confidence.EARLY, first.confidence)
        assertEquals(range("2026-12-14", "2026-12-22"), first.nextPeriod)
        assertFalse(first.checkDates)

        val third = estimateCycle(resumed, d("2027-01-16"))
        assertEquals(listOf(28, 28), third.lengths)
        assertEquals(Confidence.ESTIMATE, third.confidence)
        assertEquals(range("2027-02-10", "2027-02-14"), third.nextPeriod)
        assertEquals(range("2027-01-20", "2027-02-04"), third.fertile)
    }

    /** What `resumeEstimates` saves: the chosen first day is both the declared start and [CycleInput.ignoreBefore]. */
    private fun resumedAt(chosen: LocalDate, days: List<CycleDay>) =
        input(days, usualLength = 28, declaredLastStart = chosen, ignoreBefore = chosen)

    private val chosen = d("2026-11-20")

    @Test fun `bleeding on the two days before the chosen day is cut off`() {
        val v = estimateCycle(resumedAt(chosen, period(chosen.minusDays(2), 5)), chosen.plusDays(4))
        assertEquals(listOf(Period(chosen, chosen.plusDays(2))), v.periods)
        assertEquals(5, v.cycleDay)
        assertEquals(DayRange(chosen.plusDays(24), chosen.plusDays(32)), v.nextPeriod)
        assertFalse(v.checkDates)
    }

    @Test fun `the chosen day is a start with no flow logged`() {
        val before = period(chosen.minusDays(2), 2) // not on the chosen day, and none after
        for (days in listOf(emptyList(), before)) {
            val v = estimateCycle(resumedAt(chosen, days), chosen.plusDays(4))
            assertEquals(emptyList<Period>(), v.periods)
            assertEquals(5, v.cycleDay)
            assertEquals(Confidence.EARLY, v.confidence)
            assertEquals(DayRange(chosen.plusDays(24), chosen.plusDays(32)), v.nextPeriod)
            assertFalse(v.checkDates)
        }
        // Not before it arrives.
        assertNull(estimateCycle(resumedAt(chosen, emptyList()), chosen.minusDays(1)).cycleDay)
    }

    @Test fun `flow up to ten days after the chosen day is the same period`() {
        for (after in listOf(1L, 2L, 10L)) {
            val flow = chosen.plusDays(after)
            val v = estimateCycle(resumedAt(chosen, period(flow, 3)), chosen.plusDays(13))
            assertEquals("$after days", 14, v.cycleDay)
            assertEquals(listOf(Period(flow, flow.plusDays(2))), v.periods)
            assertEquals(emptyList<Int>(), v.lengths)
            assertEquals(DayRange(chosen.plusDays(24), chosen.plusDays(32)), v.nextPeriod)
            assertFalse(v.checkDates)
        }
    }

    @Test fun `flow 11 to 14 days after the chosen day is unclear`() {
        for (after in listOf(11L, 14L)) {
            val v = estimateCycle(resumedAt(chosen, period(chosen.plusDays(after), 3)), chosen.plusDays(16))
            assertEquals("$after days", 17, v.cycleDay)
            assertEquals(emptyList<Int>(), v.lengths)
            assertTrue(v.checkDates)
            assertNoDates(v)
        }
        val fifteen = estimateCycle(resumedAt(chosen, period(chosen.plusDays(15), 3)), chosen.plusDays(16))
        assertEquals(2, fifteen.cycleDay)
        assertEquals(listOf(15), fifteen.lengths)
        assertFalse(fifteen.checkDates)
    }

    @Test fun `the next period's length is measured from the chosen day`() {
        for (after in listOf(0L, 2L, 10L)) {
            val days = period(chosen.plusDays(after)) + period(chosen.plusDays(28))
            val v = estimateCycle(resumedAt(chosen, days), chosen.plusDays(29))
            assertEquals("$after days", listOf(28), v.lengths)
            assertEquals(2, v.cycleDay)
            assertEquals(2, v.periods.size)
            assertFalse(v.checkDates)
        }
    }

    @Test fun `nothing before ignoreBefore changes the estimates`() {
        val cramps = setOf(Symptom.CRAMPS)
        val before = periods(chosen.minusDays(60), 20, 10) + period(chosen.minusDays(9), 9) +
            CycleDay(chosen.minusDays(20), symptoms = cramps, bleedingBetween = true, test = OvulationTest.POSITIVE)
        val testedBefore = before.map {
            if (it.date == chosen.minusDays(1)) it.copy(symptoms = cramps, test = OvulationTest.POSITIVE) else it
        }
        val after = periods(chosen, 28, 28) + CycleDay(chosen.plusDays(27), symptoms = cramps)
        for (declared in listOf(null, chosen)) {
            for (day in listOf(2L, 30L, 60L)) {
                val clean = resumedAt(chosen, after).copy(declaredLastStart = declared)
                val today = chosen.plusDays(day)
                assertEquals(estimateCycle(clean, today), estimateCycle(clean.copy(days = testedBefore + after), today))
            }
        }
        // Nor does it stop a later declared start from counting.
        val later = input(emptyList(), declaredLastStart = chosen.plusDays(1), ignoreBefore = chosen)
        assertEquals(2, estimateCycle(later.copy(days = testedBefore), chosen.plusDays(2)).cycleDay)
    }

    @Test fun `future days are ignored`() {
        val today = d("2026-10-28")
        val v = estimateCycle(input(regular + positive("2026-10-29")), today)
        assertEquals(Period(d("2026-10-27"), today), v.periods.last())
        assertEquals(FertileBasis.DATES, v.fertileBasis)

        val before = estimateCycle(input(regular), d("2026-10-01"))
        assertEquals(listOf(28), before.lengths)
        assertEquals(3, before.cycleDay)
    }

    @Test fun `declared start counts only when it fits the log`() {
        val today = d("2026-11-01")
        fun view(declared: String, days: List<CycleDay> = emptyList(), ignoreBefore: LocalDate? = null) =
            estimateCycle(input(days, usualLength = 28, declaredLastStart = d(declared), ignoreBefore = ignoreBefore), today)

        val alone = view("2026-10-27")
        assertEquals(6, alone.cycleDay)
        assertEquals(emptyList<Period>(), alone.periods)
        assertEquals(range("2026-11-20", "2026-11-28"), alone.nextPeriod)
        assertEquals(Confidence.EARLY, alone.confidence)

        assertEquals(1, view("2026-11-01").cycleDay)
        assertNull(view("2026-11-02").cycleDay)
        assertEquals(6, view("2026-10-27", ignoreBefore = d("2026-10-27")).cycleDay)
        assertNull(view("2026-10-27", ignoreBefore = d("2026-10-28")).cycleDay)

        // Ten days from a logged start (either side) it's the same period; eleven is a start, but too close to trust.
        val logged = period(d("2026-10-20"))
        for (near in listOf("2026-10-10", "2026-10-30")) {
            val v = view(near, logged)
            assertEquals(13, v.cycleDay)
            assertFalse(v.checkDates)
            assertEquals(range("2026-11-13", "2026-11-21"), v.nextPeriod)
        }
        for (close in listOf("2026-10-09", "2026-10-31")) {
            val v = view(close, logged)
            assertTrue(v.checkDates)
            assertNoDates(v)
        }

        // Further away, it gives a length like any other start.
        val v = view("2026-09-22", logged)
        assertEquals(listOf(28), v.lengths)
        assertEquals(listOf(Period(d("2026-10-20"), d("2026-10-23"))), v.periods)
    }

    @Test fun `empty input is learning`() {
        val v = estimateCycle(input(emptyList(), usualLength = 28), s1)
        assertEquals(emptyView(), v)
    }

    @Test fun `leap day and year end`() {
        // 2028-01-31 to 2028-02-28 to 2028-03-27: both 28 days, across 29 February.
        val leap = estimateCycle(input(periods(d("2028-01-31"), 28, 28)), d("2028-03-28"))
        assertEquals(listOf(d("2028-01-31"), d("2028-02-28"), d("2028-03-27")), leap.periods.map { it.from })
        assertEquals(Period(d("2028-02-28"), d("2028-03-02")), leap.periods[1])
        assertEquals(range("2028-04-22", "2028-04-26"), leap.nextPeriod)

        val yearEnd = estimateCycle(input(periods(d("2026-10-20"), 28, 28)), d("2027-01-01"))
        assertEquals(18, yearEnd.cycleDay) // last start 2026-12-15
        assertEquals(range("2027-01-10", "2027-01-14"), yearEnd.nextPeriod)
        assertEquals(range("2026-12-20", "2027-01-04"), yearEnd.fertile)
    }

    @Test fun `usual symptoms need two of the last three periods`() {
        val today = d("2026-12-01")
        val starts = listOf("2026-09-01", "2026-09-29", "2026-10-27", "2026-11-24").map(::d)
        fun before(start: LocalDate, days: Long, vararg s: Symptom) = CycleDay(start.minusDays(days), symptoms = s.toSet())
        val periods = starts.flatMap { period(it) }
        val days = periods + listOf(
            before(starts[0], 10), // makes the first period's 5 days known
            before(starts[0], 1, Symptom.ACNE), // the fourth period back is too old
            before(starts[1], 5, Symptom.CRAMPS),
            before(starts[1], 6, Symptom.HEADACHE), // six days before is too early
            before(starts[1], 1, Symptom.ACNE),
            before(starts[2], 1, Symptom.CRAMPS, Symptom.TIRED),
            before(starts[2], 2, Symptom.HEADACHE, Symptom.TIRED), // the same period twice is still one
            before(starts[3], 1, Symptom.BLOATING),
            CycleDay(starts[3].plusDays(5), symptoms = setOf(Symptom.BLOATING)), // after the start
        )
        assertEquals(setOf(Symptom.CRAMPS), estimateCycle(input(days), today).usualSymptoms)

        // A first start without 5 earlier days in the data is left out.
        val two = period(starts[0]) + period(starts[1]) + before(starts[1], 2, Symptom.CRAMPS)
        fun withFirst(daysBefore: Long) =
            estimateCycle(input(two + before(starts[0], daysBefore, Symptom.CRAMPS)), today).usualSymptoms
        assertEquals(emptySet<Symptom>(), withFirst(4))
        assertEquals(setOf(Symptom.CRAMPS), withFirst(5))
    }
}
