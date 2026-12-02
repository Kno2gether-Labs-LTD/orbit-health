package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.coach.engine.Fixtures.ex
import dev.avijit.orbithealth.content.Impact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EligibilityTest {
    private val catalog = listOf(
        ex("bw_squat", "squat"),
        ex("db_row", "pull", equipment = setOf("dumbbell", "bench"), locations = setOf("gym", "home")),
        ex("bb_squat", "squat", equipment = setOf("barbell", "rack"), locations = setOf("gym"), knee = false),
        ex("plank", "core", equipment = setOf("mat")),
        ex("jump", "cardio", impact = Impact.HIGH),
        ex("push_up", "push", wrist = false),
        ex("good_morning", "hinge", back = false),
        ex("walk", "cardio", locations = setOf("outdoor")),
    )

    private fun ids(where: Where, kit: Kit = Kit.NONE, limits: Limits = Limits.NONE) = eligible(catalog, where, kit, limits).map { it.id }.toSet()

    @Test fun bodyweightAndMatAlwaysCount() {
        assertEquals(setOf("bw_squat", "plank", "jump", "push_up", "good_morning"), ids(Where.HOME))
    }

    @Test fun equipmentMustBeInTheKitForThatPlace() {
        val kit = Kit(gym = setOf("barbell", "rack", "dumbbell", "bench"), home = setOf("dumbbell"))
        assertTrue("bb_squat" in ids(Where.GYM, kit))
        assertTrue("db_row" in ids(Where.GYM, kit))
        assertTrue("home has a dumbbell but no bench", "db_row" !in ids(Where.HOME, kit))
        assertTrue("db_row" in ids(Where.HOME, kit.copy(home = setOf("dumbbell", "bench"))))
    }

    @Test fun locationMustMatch() {
        assertTrue("walk" in ids(Where.OUTDOOR))
        assertTrue("walk" !in ids(Where.HOME))
        assertTrue("bb_squat" !in ids(Where.HOME, Kit.FULL_GYM.let { Kit(it.gym, it.gym) }))
    }

    @Test fun limitsExcludeUnfriendlyAndJumping() {
        assertTrue("bb_squat" !in ids(Where.GYM, Kit.FULL_GYM, Limits(knees = true)))
        assertTrue("good_morning" !in ids(Where.HOME, limits = Limits(back = true)))
        assertTrue("push_up" !in ids(Where.HOME, limits = Limits(wrists = true)))
        assertTrue("jump" !in ids(Where.HOME, limits = Limits(noJumping = true)))
        assertTrue("jump" in ids(Where.HOME, limits = Limits(knees = true)))
    }

    /** Review Focus 1: bodyweight only with knee limits still covers every main pattern, on the real catalogue. */
    @Test fun bodyweightWithKneeLimitsCoversEveryMainPattern() {
        val pool = eligible(Fixtures.catalog, Where.HOME, Kit.NONE, Limits(knees = true))
        for (p in listOf("squat", "hinge", "push", "pull", "core")) {
            assertTrue("no $p exercise", pool.any { it.pattern == p })
        }
        assertTrue(pool.all { it.kneeFriendly && it.equipment.all { e -> e == "none" || e == "mat" } })
    }
}
