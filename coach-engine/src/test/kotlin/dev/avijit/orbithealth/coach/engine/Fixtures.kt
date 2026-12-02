package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level
import java.io.File

/** The real starter pack (generated from the exercise library) and small synthetic exercises. */
object Fixtures {
    val starter: ContentPack by lazy { ContentPack.parse(File(System.getProperty("orbit.starterPack")).readText()) }
    val catalog: List<ExerciseDef> get() = starter.exercises

    fun ex(
        id: String, pattern: String, equipment: Set<String> = setOf("none"), locations: Set<String> = setOf("gym", "home", "outdoor"),
        level: Level = Level.BEGINNER, impact: Impact = Impact.LOW, knee: Boolean = true, back: Boolean = true, wrist: Boolean = true,
        category: String = "strength",
    ) = ExerciseDef(id, id, category, pattern, emptyList(), equipment, locations, level, impact, knee, back, wrist, listOf("a", "b", "c"), emptyMap())
}
