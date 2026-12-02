package dev.avijit.orbit.server.coach

import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachProfileDto
import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.EligibleExerciseDto
import dev.avijit.orbithealth.sync.LimitsDto
import dev.avijit.orbithealth.sync.PlannedExerciseDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ProgramTemplateDto
import dev.avijit.orbithealth.sync.SessionPlanDto
import dev.avijit.orbithealth.sync.SessionTemplateDto
import dev.avijit.orbithealth.sync.SlotDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Review Focus 2 on the server: drafts that reference unknown ids or absurd numbers are cleaned, and the fallback fills a week. */
class ProgramRulesTest {
    private val start = LocalDate.parse("2026-11-23")
    private fun item(id: String, sets: Int = 3, reps: String = "8-12", load: Double? = null) = PlannedExerciseDto(id, sets, reps, 90, load)
    private fun program(vararg items: PlannedExerciseDto, day: Int = 1) =
        ProgramDto("p", "t", "Lean and strong", "2026-11-23", 12, listOf(SessionPlanDto("s1", "Full body A", day, "GYM", items.toList())), 1)

    @Test fun unknownIneligibleAndAbsurdItemsAreDroppedOrClamped() {
        val allowed = setOf("goblet_squat", "push_up", "dead_bug")
        val r = ProgramRules.validate(
            program(
                item("goblet_squat", load = 500.0), // absurd load: kept, load cleared for the user to set
                item("made_up_move"), // not in the catalogue the phone sent
                item("barbell_back_squat"), // a real exercise the kit can't do (not eligible)
                item("push_up", reps = "0"), // 0 reps
                item("push_up", sets = 40), // absurd sets
                item("dead_bug", reps = "30s"),
                item("push_up", reps = "6-10", load = -5.0),
            ),
            allowed, start, defaultWhere = "HOME",
        )
        val items = r.program.sessions.single().items
        assertEquals(listOf("goblet_squat", "dead_bug", "push_up"), items.map { it.exerciseId })
        assertNull(items[0].loadKg)
        assertNull(items[2].loadKg)
        assertEquals(4, r.dropped)
        assertEquals(2, r.loadsCleared)
        assertTrue(r.notes.isNotEmpty())
    }

    @Test fun badSessionsAndFieldsAreRepaired() {
        val p = ProgramDto(
            "p", "t\u0000", "  ", "not-a-date", 400,
            listOf(
                SessionPlanDto("s1", "Mon", 9, "GYM", listOf(item("push_up"))), // no such weekday
                SessionPlanDto("s1", "Tue", 2, "SPACE", listOf(item("push_up"))), // unknown place, duplicate id
                SessionPlanDto("s3", "Wed", 3, "HOME", emptyList()),
            ),
            0,
        )
        val r = ProgramRules.validate(p, setOf("push_up"), start, defaultWhere = "HOME")
        val s = r.program.sessions.single()
        assertEquals(2, s.dayOfWeek)
        assertEquals("HOME", s.where)
        assertEquals(52, r.program.weeks)
        assertEquals("2026-11-23", r.program.startDate)
        assertEquals(1, r.program.version)
        assertTrue(r.program.name.isNotBlank())
        assertEquals(1, r.dropped)
    }

    @Test fun anEmptyDraftStaysEmpty() {
        val r = ProgramRules.validate(program(item("made_up_move")), setOf("push_up"), start, "HOME")
        assertTrue(r.program.sessions.isEmpty())
    }

    private val bodyweightKnees = CoachContextDto(
        profile = CoachProfileDto(goals = listOf("LOSE_FAT"), daysPerWeek = 3, where = "HOME"),
        limits = LimitsDto(knees = true, noJumping = true),
        eligible = listOf(
            EligibleExerciseDto("glute_bridge", "hinge", listOf("mat")),
            EligibleExerciseDto("wall_sit", "squat", listOf("none")),
            EligibleExerciseDto("box_squat", "squat", listOf("none")),
            EligibleExerciseDto("incline_push_up", "push", listOf("none")),
            EligibleExerciseDto("towel_row", "pull", listOf("none")),
            EligibleExerciseDto("dead_bug", "core", listOf("mat")),
            EligibleExerciseDto("advanced_dragon_flag", "core", listOf("mat"), level = "ADVANCED"),
        ),
    )

    @Test fun fallbackFillsAFullWeekFromAlmostNothing() {
        val p = FallbackProgram.build(CoachProgramRequest(bodyweightKnees, seed = 7), start)
        assertEquals(listOf(1, 3, 5), p.sessions.map { it.dayOfWeek })
        val allowed = bodyweightKnees.allowedIds()
        for (s in p.sessions) {
            assertTrue(s.items.size >= 4)
            assertTrue(s.items.all { it.exerciseId in allowed && it.sets in 1..8 && it.loadKg == null })
            assertEquals("HOME", s.where)
            assertEquals(s.items.size, s.items.map { it.exerciseId }.distinct().size)
        }
        // A beginner does not get the advanced move while a beginner one fits the slot.
        assertTrue(p.sessions.flatMap { it.items }.none { it.exerciseId == "advanced_dragon_flag" })
        assertEquals("2026-11-23", p.startDate)
    }

    @Test fun fallbackIsDeterministicForASeedAndFollowsTheTemplateAndDays() {
        val t = ProgramTemplateDto(
            "home_no_kit", "Home no-kit", weeks = 6,
            sessions = listOf(SessionTemplateDto("Legs and core", listOf(SlotDto("squat", 3, "10-15", 60), SlotDto("core", 2, "30s", 45)))),
        )
        val req = CoachProgramRequest(bodyweightKnees.copy(profile = bodyweightKnees.profile.copy(trainingDays = listOf(6, 2))), template = t, seed = 3)
        val a = FallbackProgram.build(req, start)
        assertEquals(a, FallbackProgram.build(req, start))
        assertEquals("home_no_kit", a.templateId)
        assertEquals(6, a.weeks)
        assertEquals(listOf(2, 6), a.sessions.map { it.dayOfWeek })
        assertEquals("10-15", a.sessions[0].items[0].reps)
        assertTrue(a.sessions[0].items[0].exerciseId in setOf("wall_sit", "box_squat"))
    }

    @Test fun fallbackWithNoEligibleExercisesIsEmpty() {
        assertTrue(FallbackProgram.build(CoachProgramRequest(CoachContextDto()), start).sessions.isEmpty())
    }
}
