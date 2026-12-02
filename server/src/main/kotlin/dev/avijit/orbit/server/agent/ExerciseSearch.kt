package dev.avijit.orbit.server.agent

import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level

/**
 * The coach's `find_exercises`: a read-only search over the installed content pack's catalogue, so the chat agent can
 * name real exercises with their cues (and pick a REPLACE_EXERCISE target the phone will accept). Catalogue content
 * only; no user data is read here.
 */
object ExerciseSearch {
    /** Always fine whatever kit is listed. */
    val FREE_KIT = setOf("none", "mat")
    const val DEFAULT_LIMIT = 8
    const val MAX_LIMIT = 20
    private const val MAX_QUERY_WORDS = 6

    data class Filter(
        val query: String? = null,
        val pattern: String? = null,
        /** Only exercises needing nothing beyond this kit (plus [FREE_KIT]); null: any kit. */
        val equipment: Set<String>? = null,
        val location: String? = null,
        val maxLevel: Level? = null,
        val lowImpact: Boolean = false,
        val kneeFriendly: Boolean = false,
        val backFriendly: Boolean = false,
        val wristFriendly: Boolean = false,
        val limit: Int = DEFAULT_LIMIT,
    )

    data class Result(val matches: List<ExerciseDef>, val total: Int)

    fun search(catalog: List<ExerciseDef>, f: Filter): Result {
        val words = f.query.orEmpty().lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }.take(MAX_QUERY_WORDS)
        val kit = f.equipment?.map { it.lowercase() }?.toSet()?.plus(FREE_KIT)
        val passing = catalog.filter { e ->
            (f.pattern == null || e.pattern.equals(f.pattern, ignoreCase = true)) &&
                (kit == null || e.equipment.all { it.lowercase() in kit }) &&
                (f.location == null || e.locations.any { it.equals(f.location, ignoreCase = true) }) &&
                (f.maxLevel == null || e.level.ordinal <= f.maxLevel.ordinal) &&
                (!f.lowImpact || e.impact == Impact.LOW) &&
                (!f.kneeFriendly || e.kneeFriendly) && (!f.backFriendly || e.backFriendly) && (!f.wristFriendly || e.wristFriendly)
        }
        val ranked = if (words.isEmpty()) passing.sortedBy { it.name } else passing
            .map { it to score(it, words) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ExerciseDef, Int>> { it.second }.thenBy { it.first.name })
            .map { it.first }
        return Result(ranked.take(f.limit.coerceIn(1, MAX_LIMIT)), ranked.size)
    }

    /** Name and id hits weigh most, then muscles, then pattern and category. */
    private fun score(e: ExerciseDef, words: List<String>): Int {
        val name = (e.name + " " + e.id.replace('_', ' ')).lowercase()
        val muscles = e.muscles.joinToString(" ").lowercase()
        val kind = (e.pattern + " " + e.category).lowercase().replace('_', ' ')
        return words.sumOf { w -> (if (w in name) 3 else 0) + (if (w in muscles) 2 else 0) + (if (w in kind) 1 else 0) }
    }

    /** Which athletes have a demo video: "both", "female", "male" or "none". */
    fun video(e: ExerciseDef): String {
        val f = e.media[Gender.FEMALE]?.loop != null
        val m = e.media[Gender.MALE]?.loop != null
        return when { f && m -> "both"; f -> "female"; m -> "male"; else -> "none" }
    }
}
