package dev.avijit.orbit.server.coach

import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.EligibleExerciseDto
import dev.avijit.orbithealth.sync.PlannedExerciseDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ProgramTemplateDto
import dev.avijit.orbithealth.sync.SessionPlanDto
import dev.avijit.orbithealth.sync.SessionTemplateDto
import dev.avijit.orbithealth.sync.SlotDto
import java.time.LocalDate
import java.util.UUID

/**
 * Builds a programme without a model. The server uses [FallbackProgram]; at the lane merge this can be swapped for an
 * adapter over `:coach-engine`'s `buildProgram`, which follows the same idea.
 */
fun interface ProgramBuilder {
    fun build(req: CoachProgramRequest, start: LocalDate): ProgramDto
}

/**
 * The deterministic template fill: the request's template (or [DEFAULT_TEMPLATE], full body A/B) spread over the
 * user's training days (their chosen ISO days, else [daysFor] their days per week). Each slot takes an eligible
 * exercise of its pattern, preferring ones at or below the user's level, rotating by the seed so a re-roll varies,
 * and never repeating within a session. A session left short (patterns the kit can't cover) is topped up from the
 * other eligible exercises, so even a bodyweight-only kit with knee limits gets a full week. Loads are left null: the
 * phone's progression sets them from the first session. The same request and seed always give the same programme.
 */
object FallbackProgram : ProgramBuilder {
    const val MIN_ITEMS = 4

    val DEFAULT_TEMPLATE = ProgramTemplateDto(
        id = "full_body_default", name = "Full body", goal = "general", weeks = 8, minDays = 1, maxDays = 6,
        sessions = listOf(
            SessionTemplateDto("Full body A", listOf(slot("squat"), slot("push"), slot("hinge"), slot("pull"), slot("core", "30s"))),
            SessionTemplateDto("Full body B", listOf(slot("hinge"), slot("pull"), slot("squat"), slot("push"), slot("core", "10-15"))),
        ),
    )

    private fun slot(pattern: String, reps: String = "8-12") = SlotDto(pattern, 3, reps, if (reps.endsWith("s")) 45 else 75)

    private val LEVELS = listOf("BEGINNER", "INTERMEDIATE", "ADVANCED")

    /** Days of the week (ISO) for [n] sessions, spread with rest between. */
    fun daysFor(n: Int): List<Int> = when (n.coerceIn(1, 7)) {
        1 -> listOf(3)
        2 -> listOf(2, 5)
        3 -> listOf(1, 3, 5)
        4 -> listOf(1, 2, 4, 5)
        5 -> listOf(1, 2, 3, 5, 6)
        6 -> listOf(1, 2, 3, 4, 5, 6)
        else -> (1..7).toList()
    }

    override fun build(req: CoachProgramRequest, start: LocalDate): ProgramDto {
        val ctx = req.context
        val template = req.template?.takeIf { t -> t.sessions.any { it.slots.isNotEmpty() } } ?: DEFAULT_TEMPLATE
        val chosen = ctx.profile.trainingDays.filter { it in 1..7 }.distinct().sorted()
        val days = chosen.ifEmpty { daysFor(ctx.profile.daysPerWeek) }
        val where = ctx.profile.where.takeIf { it in ProgramRules.WHERES } ?: "HOME"
        val userLevel = LEVELS.indexOf(ctx.profile.level).takeIf { it >= 0 } ?: 0
        val pool = ctx.eligible.filter { ProgramRules.EXERCISE_ID.matches(it.id) }.distinctBy { it.id }.sortedBy { it.id }
        val sessions = if (pool.isEmpty()) emptyList() else days.mapIndexedNotNull { i, day ->
            val t = template.sessions[i % template.sessions.size]
            val items = fill(t, pool, userLevel, req.seed + i)
            if (items.isEmpty()) null else SessionPlanDto("s${i + 1}", ProgramRules.clean(t.name, 60) ?: "Session ${i + 1}", day, where, items)
        }
        val key = "${template.id}|$start|${req.seed}|${days.joinToString(",")}|${pool.joinToString(",") { it.id }}"
        return ProgramDto(
            id = "prog-" + UUID.nameUUIDFromBytes(key.toByteArray()).toString().take(13),
            templateId = template.id, name = ProgramRules.clean(template.name, 60) ?: "Your programme",
            startDate = start.toString(), weeks = template.weeks.coerceIn(1, 52), sessions = sessions, version = 1,
        )
    }

    private fun fill(t: SessionTemplateDto, pool: List<EligibleExerciseDto>, userLevel: Int, seed: Long): List<PlannedExerciseDto> {
        val used = LinkedHashSet<String>()
        val items = ArrayList<PlannedExerciseDto>()
        fun level(e: EligibleExerciseDto) = LEVELS.indexOf(e.level).takeIf { it >= 0 } ?: 0
        fun pick(candidates: List<EligibleExerciseDto>, salt: Int): EligibleExerciseDto? {
            val fresh = candidates.filter { it.id !in used }
            val fitting = fresh.filter { level(it) <= userLevel }.ifEmpty { fresh }
            if (fitting.isEmpty()) return null
            return fitting[Math.floorMod(seed + salt, fitting.size.toLong()).toInt()]
        }
        t.slots.forEachIndexed { j, s ->
            val e = pick(pool.filter { it.pattern.equals(s.pattern, ignoreCase = true) }, j) ?: return@forEachIndexed
            used += e.id
            items += PlannedExerciseDto(e.id, s.sets.coerceIn(1, ProgramRules.MAX_SETS), s.reps.takeIf(ProgramRules::repsOk) ?: "8-12", s.restSec.coerceIn(0, 600), null)
        }
        // Top up a short session from what the kit can do, so a sparse catalogue still gives a real workout.
        val target = minOf(maxOf(MIN_ITEMS, t.slots.size), pool.size)
        var salt = 100
        while (items.size < target) {
            val e = pick(pool, salt++) ?: break
            used += e.id
            items += PlannedExerciseDto(e.id, 3, "8-12", 75, null)
        }
        return items
    }
}
