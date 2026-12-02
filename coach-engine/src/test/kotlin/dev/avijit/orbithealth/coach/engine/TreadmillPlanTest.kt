package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TreadmillPlanTest {
    private fun ex(id: String, category: String) = ExerciseDef(
        id, id, category, category, emptyList(), setOf("none"), setOf("gym", "home"), Level.BEGINNER, Impact.LOW, true, true, true, listOf("a", "b", "c"), emptyMap(),
    )
    private val catalog = listOf(ex("brisk_walk", "cardio"), ex("rowing_machine", "cardio"), ex("back_squat", "strength"), ex("plank", "core"))
    private fun walk(id: String, minutes: Int) = CardioProgramme(id, id, "treadmill", listOf(CardioSegment(minutes * 60, 3.0, "Walk")), minutes)
    private val walks = listOf(walk("recovery_walk_15", 15), walk("brisk_intervals_25", 25), walk("progressive_build_30", 30))

    private val home = Place("home", "Home", PlaceKind.HOME, setOf("mat", TREADMILL))
    private val gym = Place("gym", "Gym", PlaceKind.GYM, setOf("barbell", "rack"))

    private fun day(where: Where, vararg ids: String) =
        TodayPlan(SessionPlan("s1", "Day", 3, where, ids.map { PlannedExercise(it, 3, "10", 60, null) }), false, null)

    @Test fun aCardioDayGetsATreadmillWalkThatFitsTheTime() {
        val p = planTreadmill(day(Where.HOME, "brisk_walk", "rowing_machine", "plank"), listOf(gym, home), walks, catalog)!!
        assertEquals(TreadmillReason.CARDIO_DAY, p.reason)
        assertEquals("progressive_build_30", p.programme.id)
        assertEquals("home", p.place.id)
        assertEquals("brisk_intervals_25", planTreadmill(day(Where.HOME, "brisk_walk"), listOf(home), walks, catalog, minutes = 26)!!.programme.id)
        assertEquals("the shortest when none fits", "recovery_walk_15", planTreadmill(day(Where.HOME, "brisk_walk"), listOf(home), walks, catalog, minutes = 10)!!.programme.id)
    }

    @Test fun aBusyGymGetsAWalkAtHomeInstead() {
        val strength = day(Where.GYM, "back_squat", "plank")
        assertNull("not busy", planTreadmill(strength, listOf(gym, home), walks, catalog))
        val p = planTreadmill(strength, listOf(gym, home), walks, catalog, busy = true)!!
        assertEquals(TreadmillReason.BUSY_GYM, p.reason)
        assertEquals("home", p.place.id)
    }

    @Test fun nothingWithoutATreadmillProgrammesOrATrainingDay() {
        val cardio = day(Where.HOME, "brisk_walk")
        assertNull("no treadmill in any kit", planTreadmill(cardio, listOf(gym, home.copy(kit = setOf("mat"))), walks, catalog))
        assertNull("no programmes", planTreadmill(cardio, listOf(home), emptyList(), catalog))
        assertNull("rest day", planTreadmill(TodayPlan(null, true, null), listOf(home), walks, catalog))
        assertNull("recovery day", planTreadmill(TodayPlan(cardio.session!!.copy(id = "s1_recovery"), false, "low"), listOf(home), walks, catalog))
        assertNull("a strength day at home", planTreadmill(day(Where.HOME, "back_squat"), listOf(home), walks, catalog, busy = true))
        assertNull("busy gym, but the only treadmill is at the gym", planTreadmill(day(Where.GYM, "back_squat"), listOf(gym.copy(kit = setOf(TREADMILL))), walks, catalog, busy = true))
    }
}
