package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.content.Level
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgramBuilderTest {
    private val start = LocalDate.of(2026, 11, 23) // a Monday
    private val catalog = Fixtures.catalog
    private val templates = Fixtures.starter.programs
    private fun profile(
        days: Set<DayOfWeek> = CoachProfile.DEFAULT_DAYS, where: Where = Where.HOME, level: Level = Level.BEGINNER,
        goals: Set<GoalKind> = setOf(GoalKind.MAINTAIN),
    ) = CoachProfile(null, CoachGoals(goals), experience = level, trainingDays = days, where = where)

    @Test fun deterministicForASeed() {
        for (t in templates) {
            val a = buildProgram(t, profile(), Kit.NONE, Limits.NONE, catalog, start, 42)
            assertEquals(a, buildProgram(t, profile(), Kit.NONE, Limits.NONE, catalog, start, 42))
            assertEquals(a, buildProgram(t, profile(), Kit.NONE, Limits.NONE, catalog.reversed(), start, 42))
        }
        val seeds = (1L..10L).map { buildProgram(templates.first(), profile(), Kit.NONE, Limits.NONE, catalog, start, it) }.toSet()
        assertTrue("seeds vary the picks", seeds.size > 1)
    }

    @Test fun neverUsesIneligibleExercises() {
        val cases = listOf(
            Triple(Where.HOME, Kit.NONE, Limits(knees = true)),
            Triple(Where.HOME, Kit(home = setOf("dumbbell", "bench")), Limits(back = true)),
            Triple(Where.GYM, Kit.FULL_GYM, Limits.NONE),
            Triple(Where.GYM, Kit.FULL_GYM, Limits(knees = true, wrists = true, noJumping = true)),
            Triple(Where.OUTDOOR, Kit.NONE, Limits(noJumping = true)),
        )
        for ((where, kit, limits) in cases) for (t in templates) for (seed in 1L..3L) {
            val p = buildProgram(t, profile(where = where, level = Level.ADVANCED), kit, limits, catalog, start, seed)
            val ok = eligible(catalog, where, kit, limits).map { it.id }.toSet()
            for (s in p.sessions) {
                assertEquals(where, s.where)
                for (i in s.items) assertTrue("${t.id} $where $limits: ${i.exerciseId}", i.exerciseId in ok)
            }
        }
    }

    /** Review Focus 1: almost no kit (bodyweight only) and knee limits still give a full week. */
    @Test fun bodyweightWithKneeLimitsStillGivesAFullWeek() {
        for (t in templates) {
            val p = buildProgram(t, profile(), Kit.NONE, Limits(knees = true), catalog, start, 7)
            assertTrue(t.id, p.sessions.size in t.minDays..t.maxDays)
            assertTrue(t.id, p.sessions.size >= 3.coerceAtMost(t.maxDays))
            assertEquals(t.id, p.sessions.size, p.sessions.map { it.dayOfWeek }.toSet().size)
            for (s in p.sessions) {
                assertTrue("${t.id}/${s.name} is empty", s.items.size >= 3)
                assertTrue(s.items.all { it.sets in 1..8 })
            }
            val patterns = p.sessions.flatMap { it.items }.map { id -> catalog.first { it.id == id.exerciseId }.pattern }.toSet()
            assertTrue("${t.id}: $patterns", patterns.size >= 3)
        }
        // Every limit at once: still a week, with whatever is left.
        val all = buildProgram(templates.first { it.id == "lean_and_strong" }, profile(), Kit.NONE, Limits(true, true, true, true), catalog, start, 1)
        assertEquals(3, all.sessions.size)
        assertTrue(all.sessions.all { it.items.isNotEmpty() })
    }

    @Test fun sessionsLandOnTheUsersDaysWithinTheTemplateRange() {
        val t = templates.first { it.id == "lean_and_strong" } // 3..4 days
        val p = buildProgram(t, profile(days = setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY)), Kit.NONE, Limits.NONE, catalog, start, 1)
        assertEquals(listOf(2, 4, 6), p.sessions.map { it.dayOfWeek })
        // One chosen day, template needs 3: days are added, spread out, keeping the chosen one.
        val few = buildProgram(t, profile(days = setOf(DayOfWeek.MONDAY)), Kit.NONE, Limits.NONE, catalog, start, 1)
        assertEquals(3, few.sessions.size)
        assertTrue(1 in few.sessions.map { it.dayOfWeek })
        assertTrue("no back-to-back days", few.sessions.map { it.dayOfWeek }.zipWithNext().all { (a, b) -> b - a >= 2 })
        // Seven chosen, template allows 4: four of them.
        val many = buildProgram(t, profile(days = DayOfWeek.entries.toSet()), Kit.NONE, Limits.NONE, catalog, start, 1)
        assertEquals(4, many.sessions.size)
        assertEquals(t.weeks, p.weeks)
        assertEquals(start, p.startDate)
        assertEquals(t.id, p.templateId)
        assertEquals(1, p.version)
        assertEquals(p.sessions.size, p.sessions.map { it.id }.toSet().size)
    }

    @Test fun noRepeatsWithinASessionWhenThereIsChoice() {
        val t = templates.first { it.id == "gym_strength" }
        val p = buildProgram(t, profile(where = Where.GYM, level = Level.ADVANCED), Kit.FULL_GYM, Limits.NONE, catalog, start, 3)
        for (s in p.sessions) assertEquals(s.name, s.items.size, s.items.map { it.exerciseId }.toSet().size)
    }

    @Test fun beginnersGetBeginnerExercisesWhenThereAreSome() {
        val t = templates.first { it.id == "gym_strength" }
        val p = buildProgram(t, profile(where = Where.GYM, level = Level.BEGINNER), Kit.FULL_GYM, Limits.NONE, catalog, start, 3)
        val levels = p.sessions.flatMap { it.items }.map { i -> catalog.first { it.id == i.exerciseId }.level }
        assertTrue(levels.all { it == Level.BEGINNER })
    }

    @Test fun slotsCarrySetsRepsAndRest() {
        val t = templates.first { it.id == "beginner_full_body" }
        val p = buildProgram(t, profile(days = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY)), Kit.NONE, Limits.NONE, catalog, start, 1)
        val first = p.sessions.first()
        assertEquals(t.sessions[0].name, first.name)
        assertEquals(t.sessions[0].slots[0].reps, first.items[0].reps)
        assertEquals(t.sessions[0].slots[0].sets, first.items[0].sets)
        assertEquals(t.sessions[0].slots[0].restSec, first.items[0].restSec)
        assertEquals(t.sessions[1].name, p.sessions[1].name)
        assertTrue(p.sessions.flatMap { it.items }.all { it.loadKg == null })
    }

    @Test fun aTemplateWithoutSessionsDoesNotCrash() {
        val empty = templates.first().copy(sessions = emptyList())
        assertTrue(buildProgram(empty, profile(), Kit.NONE, Limits.NONE, catalog, start, 1).sessions.isEmpty())
    }

    @Test fun pickTemplateFollowsGoalsAndPlace() {
        fun pick(goals: Set<GoalKind>, where: Where = Where.HOME, kit: Kit = Kit.NONE, level: Level = Level.BEGINNER) =
            pickTemplate(profile(where = where, goals = goals, level = level), kit, templates).id
        assertEquals("lean_and_strong", pick(setOf(GoalKind.LOSE_FAT)))
        assertEquals("gym_strength", pick(setOf(GoalKind.BUILD_MUSCLE), Where.GYM, Kit.FULL_GYM))
        assertNotEquals("gym_strength", pick(setOf(GoalKind.BUILD_MUSCLE)))
        assertEquals("run_ready", pick(setOf(GoalKind.MOVE_MORE)))
        assertEquals("mobility_and_core", pick(setOf(GoalKind.SLEEP_BETTER)))
        assertEquals("home_no_kit", pick(setOf(GoalKind.MAINTAIN), level = Level.INTERMEDIATE))
        assertEquals("beginner_full_body", pick(setOf(GoalKind.MAINTAIN), Where.GYM, Kit.FULL_GYM))
    }
}
