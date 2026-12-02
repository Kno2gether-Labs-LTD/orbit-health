package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The spec's approved lists and the one session check. */
class PregnancySafetyTest {
    private val pack = Fixtures.starter
    private val limits = Limits.NONE

    private fun item(id: String, kg: Double? = null) = PlannedExercise(id, 3, "10", 60, kg)
    private fun session(vararg ids: String) = SessionPlan("s1", "Full body", 1, Where.GYM, ids.map { item(it) })
    private fun check(s: SessionPlan?, care: Boolean = true, cleared: Boolean = true, l: Limits = limits) = careSession(s, care, cleared, pack.exercises, l)

    @Test fun exercisesMatchTheSpecAndThePack() {
        val spec = ("bodyweight_squat, goblet_squat, db_goblet_squat, box_squat, sumo_squat, wall_sit, calf_raise, leg_extension, incline_push_up, " +
            "band_chest_press, lateral_raise, front_raise, cable_tricep_pushdown, db_row, lat_pulldown, seated_cable_row, band_row, face_pull, " +
            "band_pull_apart, bicep_curl, hammer_curl, bird_dog, pallof_press, cat_cow, childs_pose, arm_circles, neck_stretch, march_in_place, " +
            "stationary_bike, treadmill_walk, brisk_walk").split(", ")
        assertEquals(31, spec.size)
        assertEquals(spec.toSet(), PREGNANCY_EXERCISES)
        assertEquals(emptySet<String>(), PREGNANCY_EXERCISES - pack.exercises.map { it.id }.toSet())
    }

    @Test fun mealsMatchTheSpecAndThePack() {
        val spec = ("overnight_oats, greek_yoghurt_bowl, avocado_toast, cottage_cheese_fruit, chicken_salad, lentil_soup, falafel_pitta, " +
            "chicken_rice_box, bean_chilli_bowl, chicken_stir_fry, veggie_curry, beef_chilli, tofu_teriyaki, turkey_meatballs, pork_chop_mash, " +
            "cod_potatoes, bean_burrito, apple_peanut_butter, hummus_veg, skyr_pot, mixed_nuts, rice_cakes_cottage, banana, edamame").split(", ")
        assertEquals(24, spec.size)
        assertEquals(spec.toSet(), PREGNANCY_MEALS)
        assertEquals(emptySet<String>(), PREGNANCY_MEALS - pack.meals.map { it.id }.toSet())
    }

    @Test fun everythingElseIsBlocked() {
        val inPack = pack.exercises.map { it.id }.toSet()
        for (id in listOf("db_bench_press", "bb_bench_press", "glute_bridge", "dead_bug", "pull_up", "box_breathing")) {
            assertTrue(id, id in inPack)
            assertFalse(id, allowedInCare(id))
        }
        for (id in listOf("machine_chest_press", "cross_trainer", "not_an_exercise", "", "GOBLET_SQUAT", " goblet_squat")) assertFalse(id, allowedInCare(id))
        assertTrue(PREGNANCY_EXERCISES.all(::allowedInCare))
    }

    @Test fun blockedItemsAreRemovedNotMovedToTheEnd() {
        assertEquals(CareSession.Ready(session("goblet_squat", "db_row")), check(session("pull_up", "goblet_squat", "glute_bridge", "db_row", "nope")))
    }

    @Test fun withoutConfirmationEverythingNeedsItEvenAnEmptySession() {
        for (s in listOf(null, session(), session("goblet_squat"), session("pull_up"))) assertEquals(CareSession.NeedsClearance, check(s, cleared = false))
    }

    @Test fun nothingLeftIsARestDay() {
        for (s in listOf(null, session(), session("pull_up", "dead_bug"))) assertEquals(CareSession.Rest, check(s))
    }

    @Test fun anApprovedIdMissingFromTheCatalogueIsRemoved() {
        val catalog = pack.exercises.filter { it.id != "goblet_squat" }
        assertEquals(CareSession.Ready(session("db_row")), careSession(session("goblet_squat", "db_row"), true, true, catalog, limits))
    }

    @Test fun kneeLimitsStillApply() {
        val knees = Limits(knees = true)
        val hard = pack.exercises.first { it.id in PREGNANCY_EXERCISES && !it.kneeFriendly }.id
        val easy = pack.exercises.first { it.id in PREGNANCY_EXERCISES && it.kneeFriendly }.id
        assertEquals(CareSession.Ready(session(easy)), check(session(hard, easy), l = knees))
    }

    @Test fun withCareOffNothingChanges() {
        val s = session("pull_up", "nope").copy(items = listOf(item("pull_up", 40.0), item("nope")))
        for (cleared in listOf(false, true)) {
            assertEquals(CareSession.Ready(s), check(s, care = false, cleared = cleared))
            assertEquals(CareSession.Rest, check(null, care = false, cleared = cleared))
            assertEquals(CareStatus.OFF, careStatus(false, cleared))
        }
        assertEquals(CareStatus.PAUSED, careStatus(true, false))
        assertEquals(CareStatus.ON, careStatus(true, true))
        assertEquals(pack.exercises, careCatalog(pack.exercises, care = false))
        assertEquals(PREGNANCY_EXERCISES, careCatalog(pack.exercises, care = true).map { it.id }.toSet())
    }

    @Test fun onlyWalksWithEverySegmentAtFiveOrBelowAreOffered() {
        fun walk(id: String, vararg kmh: Double) = CardioProgramme(id, id, CardioProgramme.TREADMILL, kmh.map { CardioSegment(60, it, "x") }, 1)
        val all = listOf(walk("five", 2.5, 5.0), walk("over", 2.5, 5.1, 3.0), walk("justover", 5.01), walk("none"), walk("nan", Double.NaN))
        assertEquals(listOf("five"), careWalks(all, care = true, cleared = true).map { it.id })
        assertEquals(emptyList<CardioProgramme>(), careWalks(all, care = true, cleared = false))
        assertEquals(all, careWalks(all, care = false, cleared = false))
        assertEquals(setOf("brisk_intervals_25", "pyramid_24"), (pack.cardioProgrammes - careWalks(pack.cardioProgrammes, true, true).toSet()).map { it.id }.toSet())
    }
}
