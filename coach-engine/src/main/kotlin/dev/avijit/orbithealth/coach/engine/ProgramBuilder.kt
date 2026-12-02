package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Level
import dev.avijit.orbithealth.content.ProgramTemplate
import java.time.LocalDate
import kotlin.random.Random

/** Patterns to try, in order, when the user's kit and limits leave nothing for a slot's own pattern. */
internal val FALLBACKS: Map<String, List<String>> = mapOf(
    "squat" to listOf("lunge"),
    "lunge" to listOf("squat"),
    "hinge" to listOf("lunge", "squat"),
    "push" to listOf("isolation"),
    "pull" to listOf("isolation"),
    "core" to listOf("rotation", "anti_rotation"),
    "rotation" to listOf("core", "anti_rotation"),
    "anti_rotation" to listOf("core", "rotation"),
    "isolation" to listOf("push", "pull"),
    "calf" to listOf("lunge", "squat"),
    "carry" to listOf("core", "anti_rotation"),
    "cardio" to listOf("full_body"),
    "full_body" to listOf("cardio"),
    "mobility" to listOf("stretch"),
    "stretch" to listOf("mobility"),
    "breathing" to listOf("stretch", "mobility"),
    "recovery" to listOf("stretch", "mobility"),
)

/** Fillers for a session that came out short: gentle patterns almost every kit has. */
private val FILLERS = listOf("core", "mobility", "stretch", "squat", "hinge", "cardio")
private val TIMED = setOf("core", "mobility", "stretch", "cardio", "breathing", "recovery", "rotation", "anti_rotation", "carry")

/** The fewest exercises a session should hold (when the template has that many slots). */
const val MIN_SESSION_ITEMS = 3

/**
 * Fills [template] for this person: each session's slots get an exercise of the slot's pattern from [eligible] (with
 * [FALLBACKS]), preferring exercises at or below [CoachProfile.experience], never repeating one within a session,
 * and topping up a short session with gentle fillers. Sessions land on [CoachProfile.trainingDays], brought into the
 * template's day range (missing days are added as far from the others as possible; extra days are thinned evenly).
 * Deterministic for [seed], whatever the catalogue order. A template without sessions gives a programme without
 * sessions (which validation rejects). Loads start empty: [nextLoad] fills them from logs.
 */
fun buildProgram(
    template: ProgramTemplate,
    profile: CoachProfile,
    kit: Kit,
    limits: Limits,
    catalog: List<ExerciseDef>,
    start: LocalDate,
    seed: Long,
): Program {
    val id = "${template.id.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(50).ifEmpty { "program" }}_${start.toString().replace("-", "")}"
    if (template.sessions.isEmpty()) return Program(id, template.id, template.name, start, template.weeks, emptyList(), 1)
    val pool = eligible(catalog.sortedBy { it.id }, profile.where, kit, limits)
    val random = Random(seed)
    val days = trainingDays(profile.trainingDays.map { it.value }.toSet(), template.minDays, template.maxDays)
    val sessions = days.mapIndexed { i, day ->
        val t = template.sessions[i % template.sessions.size]
        val used = LinkedHashSet<String>()
        val items = mutableListOf<PlannedExercise>()
        for (slot in t.slots) pick(pool, slot.pattern, profile.experience, used, random)?.let { e ->
            used += e.id
            items += PlannedExercise(e.id, slot.sets.coerceIn(1, 8), slot.reps, slot.restSec, null)
        }
        val wanted = minOf(MIN_SESSION_ITEMS, t.slots.size.coerceAtLeast(1))
        for (pattern in FILLERS) {
            if (items.size >= wanted) break
            pick(pool, pattern, profile.experience, used, random)?.let { e ->
                used += e.id
                items += filler(e.id, pattern)
            }
        }
        SessionPlan("s${i + 1}", t.name, day, profile.where, items)
    }
    return Program(id, template.id, template.name, start, template.weeks, sessions, 1)
}

internal fun filler(id: String, pattern: String): PlannedExercise =
    if (pattern in TIMED) PlannedExercise(id, 2, "30s", 30, null) else PlannedExercise(id, 2, "10-12", 60, null)

/** An unused exercise for [pattern] (then its fallbacks), easier ones first; null when there is none. */
private fun pick(pool: List<ExerciseDef>, pattern: String, experience: Level, used: Set<String>, random: Random): ExerciseDef? {
    for (p in listOf(pattern) + FALLBACKS[pattern].orEmpty()) {
        val all = pool.filter { it.pattern == p && it.id !in used }
        if (all.isEmpty()) continue
        val atLevel = all.filter { it.level <= experience }
        return (atLevel.ifEmpty { all }).shuffled(random).first()
    }
    return null
}

/** ISO days (1..7) to train: [chosen] brought into [min]..[max] days, spread across the week. */
internal fun trainingDays(chosen: Set<Int>, min: Int, max: Int): List<Int> {
    val base = chosen.filter { it in 1..7 }.sorted().ifEmpty { CoachProfile.DEFAULT_DAYS.map { it.value }.sorted() }
    val target = base.size.coerceIn(min.coerceIn(1, 7), max.coerceIn(min.coerceIn(1, 7), 7))
    if (base.size > target) return List(target) { i -> base[i * base.size / target] }
    val days = base.toMutableSet()
    while (days.size < target) {
        days += (1..7).filter { it !in days }.maxBy { d -> days.minOf { o -> circular(d, o) } * 10 - d }
    }
    return days.sorted()
}

private fun circular(a: Int, b: Int): Int = minOf((a - b + 7) % 7, (b - a + 7) % 7)

/**
 * The template that suits [profile]'s goals and place: muscle → gym strength (lean and strong away from a gym), fat
 * loss → lean and strong, maintain → beginner full body for beginners (else home no-kit at home, gym strength at a
 * gym), move more → run-ready, sleep only → mobility and core. Falls back to a template with the same goal, then the
 * first one (custom packs).
 */
fun pickTemplate(profile: CoachProfile, kit: Kit, templates: List<ProgramTemplate>): ProgramTemplate {
    require(templates.isNotEmpty()) { "no programme templates" }
    val g = profile.goals.kinds
    val gym = profile.where == Where.GYM && kit.gym.isNotEmpty()
    val (id, goal) = when {
        GoalKind.BUILD_MUSCLE in g -> (if (gym) "gym_strength" else "lean_and_strong") to "build_muscle"
        GoalKind.LOSE_FAT in g -> "lean_and_strong" to "lose_fat"
        GoalKind.MAINTAIN in g -> when {
            profile.experience == Level.BEGINNER -> "beginner_full_body"
            gym -> "gym_strength"
            else -> "home_no_kit"
        } to "maintain"
        GoalKind.MOVE_MORE in g -> "run_ready" to "move_more"
        else -> "mobility_and_core" to "move_more"
    }
    return templates.firstOrNull { it.id == id } ?: templates.firstOrNull { it.goal == goal } ?: templates.first()
}
