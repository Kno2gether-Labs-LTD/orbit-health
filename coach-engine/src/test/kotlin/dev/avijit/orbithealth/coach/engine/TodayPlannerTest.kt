package dev.avijit.orbithealth.coach.engine

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayPlannerTest {
    private val monday = LocalDate.of(2026, 11, 23)
    private val program = Program(
        "p", "t", "Test", monday, 4,
        listOf(
            SessionPlan("s1", "Full body A", 1, Where.HOME, listOf(PlannedExercise("bodyweight_squat", 3, "10", 60, null), PlannedExercise("plank", 1, "30s", 30, null))),
            SessionPlan("s2", "Full body B", 4, Where.HOME, listOf(PlannedExercise("glute_bridge", 3, "12", 60, null))),
        ),
        1,
    )

    @Test fun trainingDayGetsItsSession() {
        val t = planToday(program, monday, 80, null)
        assertEquals("s1", t.session!!.id)
        assertFalse(t.restDay)
        assertNull(t.reason)
        assertEquals("s2", planToday(program, monday.plusDays(10), null, null).session!!.id)
    }

    @Test fun otherDaysRest() {
        val t = planToday(program, monday.plusDays(1), 80, null)
        assertNull(t.session)
        assertTrue(t.restDay)
    }

    @Test fun outsideTheProgrammeRestsWithAReason() {
        assertTrue(planToday(program, monday.minusDays(7), 80, null).let { it.restDay && it.reason!!.contains("starts") })
        assertTrue(planToday(program, monday.plusWeeks(4), 80, null).let { it.restDay && it.reason!!.contains("finished") })
    }

    @Test fun lowReadinessSwapsToMobilityOrRest() {
        val rest = planToday(program, monday, 35, null)
        assertTrue(rest.restDay)
        assertNull(rest.session)
        assertTrue(rest.reason!!, rest.reason!!.contains("35"))
        val easy = planToday(program, monday, 39, null, Fixtures.catalog)
        assertFalse(easy.restDay)
        val s = easy.session!!
        assertNotNull(easy.reason)
        assertTrue(s.items.isNotEmpty() && s.items.size <= 5)
        val byId = Fixtures.catalog.associateBy { it.id }
        assertTrue(s.items.all { byId.getValue(it.exerciseId).category == "mobility" })
        assertEquals("readiness 40 trains as planned", "s1", planToday(program, monday, 40, null, Fixtures.catalog).session!!.id)
    }

    @Test fun aVeryHardLastSessionTrimsASet() {
        val t = planToday(program, monday, 70, 9)
        assertEquals(listOf(2, 1), t.session!!.items.map { it.sets })
        assertTrue(t.reason!!.contains("RPE 9"))
        assertEquals(listOf(3, 1), planToday(program, monday, 70, 8).session!!.items.map { it.sets })
    }

    @Test fun deloadWeekSaysSo() {
        assertTrue(planToday(program, monday.plusWeeks(3), 70, null).reason!!.contains("Deload"))
    }

    @Test fun overridesWin() {
        val moved = program.copy(overrides = listOf(DateOverride(monday, null), DateOverride(monday.plusDays(1), "s1")))
        assertTrue(planToday(moved, monday, 80, null).restDay)
        assertEquals("s1", planToday(moved, monday.plusDays(1), 80, null).session!!.id)
    }
}
