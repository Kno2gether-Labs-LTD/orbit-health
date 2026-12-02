package dev.avijit.orbithealth.coach.engine

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgressionTest {
    private val d1 = LocalDate.of(2026, 11, 23)
    private val d2 = d1.plusDays(3)
    private val d3 = d1.plusDays(7)
    private val plan = PlannedExercise("squat", 3, "8-12", 90, 40.0)
    private fun sets(date: LocalDate, reps: List<Int>, load: Double?, rpe: Int? = 8) = reps.map { SetLog("squat", date, it, load, rpe) }

    @Test fun noHistoryKeepsThePlannedLoad() {
        assertEquals(40.0, nextLoad(emptyList(), plan)!!, 0.0)
        assertNull(nextLoad(emptyList(), plan.copy(loadKg = null)))
        assertEquals(40.0, nextLoad(listOf(SetLog("other", d1, 12, 100.0, 5)), plan)!!, 0.0)
    }

    @Test fun allSetsAtTheTopAtRpe8OrLessAdds2point5() {
        assertEquals(42.5, nextLoad(sets(d1, listOf(12, 12, 12), 40.0, 8), plan)!!, 0.0)
        assertEquals("RPE not logged counts as fine", 42.5, nextLoad(sets(d1, listOf(12, 12, 12), 40.0, null), plan)!!, 0.0)
    }

    @Test fun lightLoadsAddOneKilo() {
        assertEquals(9.0, nextLoad(sets(d1, listOf(12, 12, 12), 8.0, 7), plan.copy(loadKg = 8.0))!!, 0.0)
        assertEquals(12.5, nextLoad(sets(d1, listOf(12, 12, 12), 10.0, 7), plan.copy(loadKg = 10.0))!!, 0.0)
    }

    @Test fun notAllSetsAtTheTopOrTooHardHolds() {
        assertEquals(40.0, nextLoad(sets(d1, listOf(12, 12, 10), 40.0), plan)!!, 0.0)
        assertEquals(40.0, nextLoad(sets(d1, listOf(12, 12, 12), 40.0, 9), plan)!!, 0.0)
        assertEquals("fewer sets than planned", 40.0, nextLoad(sets(d1, listOf(12, 12), 40.0), plan)!!, 0.0)
    }

    @Test fun rpe10DropsFivePercent() {
        assertEquals(38.0, nextLoad(sets(d1, listOf(12, 12, 12), 40.0, 10), plan)!!, 0.0)
    }

    @Test fun missedRepsTwiceDropsFivePercent() {
        val once = sets(d1, listOf(12, 12, 12), 40.0) + sets(d2, listOf(8, 7, 6), 40.0)
        assertEquals("once: hold", 40.0, nextLoad(once, plan)!!, 0.0)
        val twice = sets(d1, listOf(8, 7, 6), 40.0) + sets(d2, listOf(8, 6, 6), 40.0)
        assertEquals(38.0, nextLoad(twice, plan)!!, 0.0)
    }

    @Test fun everyFourthWeekDeloadsTwentyPercent() {
        val h = sets(d1, listOf(10, 10, 10), 50.0)
        val p50 = plan.copy(loadKg = 50.0)
        assertEquals(40.0, nextLoad(h, p50, week = 4)!!, 0.0)
        assertEquals(50.0, nextLoad(h, p50, week = 3)!!, 0.0)
        assertEquals(40.0, nextLoad(h, p50, week = 8)!!, 0.0)
    }

    // d1 is in week 3 and d3 in week 4 (a deload week) of a programme starting three weeks before d3.
    private val start = d3.minusWeeks(3)

    @Test fun theWeekAfterADeloadResumesFromTheWorkingLoad() {
        val h = sets(d1, listOf(10, 10, 10), 50.0) + sets(d3, listOf(10, 10, 10), 40.0, 6)
        assertEquals(50.0, nextLoad(h, plan.copy(loadKg = null), week = 5, programStart = start)!!, 0.0)
    }

    @Test fun aDeliberateCutHolds() {
        val h = sets(d1, listOf(10, 10, 10), 100.0) + sets(d2, listOf(10, 10, 10), 60.0)
        assertEquals(60.0, nextLoad(h, plan.copy(loadKg = 60.0), week = 3, programStart = start)!!, 0.0)
        assertEquals(60.0, nextLoad(h, plan.copy(loadKg = null), week = 3, programStart = start)!!, 0.0)
    }

    @Test fun aPlannedLoadWinsUntilItIsLogged() {
        val h = sets(d1, listOf(12, 12, 12), 40.0)
        assertEquals("ChangeLoad to 60 holds before any log at 60", 60.0, nextLoad(h, plan.copy(loadKg = 60.0))!!, 0.0)
        assertEquals("cut to 30 holds", 30.0, nextLoad(h, plan.copy(loadKg = 30.0))!!, 0.0)
        assertEquals("logged at the planned load: progress", 42.5, nextLoad(h, plan)!!, 0.0)
        assertEquals("planned load in a deload week", 48.0, nextLoad(h, plan.copy(loadKg = 60.0), week = 4)!!, 0.0)
    }

    @Test fun loadedHoldsNeverRatchetDown() {
        val carry = PlannedExercise("squat", 3, "30s", 60, null)
        val h = sets(d1, listOf(30, 30, 30), 24.0) + sets(d3, listOf(30, 30, 30), 19.0)
        assertEquals("after the deload: back to 24", 24.0, nextLoad(h, carry, week = 5, programStart = start)!!, 0.0)
        assertEquals("next deload from 24, not 19", 19.0, nextLoad(h, carry, week = 8, programStart = start)!!, 0.0)
        assertEquals(24.0, nextLoad(h + sets(d3.plusWeeks(4), listOf(30, 30, 30), 19.0), carry, week = 9, programStart = start)!!, 0.0)
    }

    @Test fun timedAndBodyweightKeepTheirLoad() {
        val hold = PlannedExercise("squat", 3, "30s", 30, null)
        assertNull(nextLoad(sets(d1, listOf(30, 30, 30), null), hold))
        assertNull(nextLoad(sets(d1, listOf(12, 12, 12), null), plan.copy(loadKg = null)))
    }

    @Test fun recentSessionsWithoutALoadFallBackToTheLastLoaded() {
        val h = sets(d1, listOf(12, 12, 12), 40.0) + (1..3L).flatMap { sets(d1.plusDays(it), listOf(10, 10, 10), null) }
        assertEquals(42.5, nextLoad(h, plan)!!, 0.0)
    }

    @Test fun fixedRepTargetsWork() {
        val fixed = plan.copy(reps = "5")
        assertEquals(42.5, nextLoad(sets(d1, listOf(5, 5, 5), 40.0, 7), fixed)!!, 0.0)
        assertEquals(40.0, nextLoad(sets(d1, listOf(5, 5, 4), 40.0, 7), fixed)!!, 0.0)
    }

    @Test fun parsesRepRanges() {
        assertEquals(8..12, repRange("8-12"))
        assertEquals(10..10, repRange("10"))
        assertNull(repRange("30s"))
        assertNull(repRange("junk"))
        assertNull("no overflow", repRange("99999999999-99999999999"))
        assertNull(repRange("99999999999"))
    }

    @Test fun setsWithoutALoadNeverCountAsToppedAndTheLoadStepsAtMostOnceAWeek() {
        val plan = PlannedExercise("goblet_squat", 3, "8-12", 90, 40.0)
        val d0 = LocalDate.of(2026, 11, 23)
        // Two sets at the top with a load and one without: not topped.
        val mixed = listOf(SetLog("goblet_squat", d0, 12, 40.0, 7), SetLog("goblet_squat", d0, 12, 40.0, 7), SetLog("goblet_squat", d0, 12, null, 7))
        assertEquals(40.0, nextLoad(mixed, plan)!!, 0.0)
        // Topped on Monday at 40 (→ 42.5), then topped again on Wednesday at 42.5: holds until a week has passed.
        val mon = (1..3).map { SetLog("goblet_squat", d0, 12, 40.0, 7) }
        val wed = (1..3).map { SetLog("goblet_squat", d0.plusDays(2), 12, 42.5, 7) }
        assertEquals(42.5, nextLoad(mon + wed, plan.copy(loadKg = 42.5))!!, 0.0)
        val nextMon = (1..3).map { SetLog("goblet_squat", d0.plusDays(7), 12, 42.5, 7) }
        assertEquals(45.0, nextLoad(mon + nextMon, plan.copy(loadKg = 42.5))!!, 0.0)
    }
}
