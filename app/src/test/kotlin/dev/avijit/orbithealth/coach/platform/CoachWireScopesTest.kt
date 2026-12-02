package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.platform.CoachWire.withinScopes
import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachProfileDto
import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.LimitsDto
import dev.avijit.orbithealth.sync.Scope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachWireScopesTest {
    private val req = CoachProgramRequest(
        CoachContextDto(profile = CoachProfileDto(goals = listOf("LOSE_FAT")), limits = LimitsDto(knees = true)),
    )

    @Test fun goalsLeaveOnlyWithCoachAndLimitsOnlyWithTraining() {
        val training = req.withinScopes(setOf(Scope.TRAINING.wire))
        assertEquals(emptyList<String>(), training.context.profile.goals)
        assertEquals(true, training.context.limits.knees)
        val both = req.withinScopes(setOf(Scope.TRAINING.wire, Scope.COACH.wire))
        assertEquals(listOf("LOSE_FAT"), both.context.profile.goals)
        assertEquals(LimitsDto(), req.withinScopes(setOf(Scope.COACH.wire)).context.limits)
    }

    @Test fun theModeTravelsAndFoodPreferencesOnlyWithCoachMemory() {
        val withMode = CoachProgramRequest(
            CoachContextDto(mode = dev.avijit.orbithealth.sync.CoachModeDto("PARTNER", strikesThisWeek = 1), diet = listOf("vegetarian", "cuisine:bengali")),
        )
        val training = withMode.withinScopes(setOf(Scope.TRAINING.wire))
        assertEquals("PARTNER", training.context.mode!!.mode)
        assertEquals(emptyList<String>(), training.context.diet)
        assertEquals(listOf("vegetarian", "cuisine:bengali"), withMode.withinScopes(setOf(Scope.TRAINING.wire, Scope.COACH_MEMORY.wire)).context.diet)
    }

    @Test fun theModeAsTheBrainSeesItCountsThisIsoWeeksMisses() {
        val monday = java.time.LocalDate.of(2026, 11, 23)
        val state = dev.avijit.orbithealth.coach.engine.ModeState(
            dev.avijit.orbithealth.coach.engine.CoachMode.COMMANDER, monday.minusDays(1), monday.plusDays(6), paused = false,
            misses = listOf(
                dev.avijit.orbithealth.coach.engine.Miss(monday.minusDays(1), dev.avijit.orbithealth.coach.engine.MissKind.SESSION_SKIPPED),
                dev.avijit.orbithealth.coach.engine.Miss(monday, dev.avijit.orbithealth.coach.engine.MissKind.MEAL_UNLOGGED, "lunch"),
            ),
        )
        val dto = with(CoachWire) { state.toDto(monday) }
        assertEquals(dev.avijit.orbithealth.sync.CoachModeDto("COMMANDER", "2026-11-29", false, 1), dto)
    }

    @Test fun aMomentContextIsTheModeOnlyWithoutScopesAndNeverKitEligibleOrBusyStations() {
        val mode = dev.avijit.orbithealth.sync.CoachModeDto("PARTNER", null, false, 0)
        val session = dev.avijit.orbithealth.sync.SessionContextDto("gym", "GYM", setOf("barbell"), 30, 18, true, mapOf("rack" to 3))
        val recent = dev.avijit.orbithealth.sync.RecentTrainingDto(5, 60, 7.5, "2026-11-20")
        fun ctx(scopes: Set<String>) = CoachWire.momentContext(
            scopes, mode, goals = listOf("LOSE_FAT"), trainingDays = listOf(1, 3, 5),
            limits = dev.avijit.orbithealth.coach.engine.Limits(knees = true), diet = listOf("halal"), recent = recent, session = session,
        )
        val none = ctx(emptySet())
        assertEquals(dev.avijit.orbithealth.sync.CoachContextDto(mode = mode), none)
        val noTraining = ctx(setOf("coach", "coach_memory", "nutrition", "heart"))
        assertNull(noTraining.recent)
        assertNull(noTraining.session)
        assertTrue(noTraining.profile.trainingDays.isEmpty())
        assertEquals(dev.avijit.orbithealth.sync.LimitsDto(), noTraining.limits)
        assertEquals(listOf("LOSE_FAT"), noTraining.profile.goals)
        assertEquals(listOf("halal"), noTraining.diet)
        val all = ctx(setOf("training", "coach", "coach_memory"))
        assertEquals(recent, all.recent)
        assertEquals(listOf(1, 3, 5), all.profile.trainingDays)
        assertTrue(all.limits.knees)
        for (c in listOf(none, noTraining, all)) {
            assertEquals(dev.avijit.orbithealth.sync.KitDto(), c.kit)
            assertTrue(c.eligible.isEmpty() && c.eligibleExerciseIds.isEmpty())
            assertTrue(c.session?.busyStations.orEmpty().isEmpty())
            assertTrue(c.session?.freeKit.orEmpty().isEmpty())
            assertEquals("", c.session?.placeId ?: "")
        }
        // The serialized request carries none of it either.
        val wire = dev.avijit.orbithealth.server.ServerClient.json.encodeToString(
            dev.avijit.orbithealth.sync.MomentRequest.serializer(), dev.avijit.orbithealth.sync.MomentRequest("MORNING_PLAN", context = noTraining),
        )
        for (word in listOf("barbell", "rack", "sessions28d", "trainingDays\":[1", "eligible\":[{")) assertFalse(word, word in wire)
    }
}
