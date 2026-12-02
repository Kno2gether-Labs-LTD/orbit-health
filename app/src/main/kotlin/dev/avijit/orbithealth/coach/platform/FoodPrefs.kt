package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.cleanText
import dev.avijit.orbithealth.data.DietPrefsEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import java.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * "Food you love" (onboarding, and You › Coach › Food). Decision (plan A1, diet_prefs): the whole form is one row in
 * the encrypted database (`diet_prefs`), so it can be edited again as the user typed it; each save also rewrites the
 * coach memory facts it produced (kinds `preference` and `limitation`) for the brain and the meal plans, and
 * [dietCodes] gives the short codes the engine's meal filters and the brain's `CoachContextDto.diet` take.
 */
data class FoodPrefs(
    /** [CUISINES] codes. */
    val cuisines: Set<String> = emptySet(),
    val cuisineOther: String = "",
    /** [RULES] codes. */
    val rules: Set<String> = emptySet(),
    val allergies: String = "",
    val loved: String = "",
    val avoided: String = "",
    /** "breakfast", "lunch", "dinner" → "HH:mm". */
    val mealTimes: Map<String, String> = emptyMap(),
) {
    /**
     * The codes: diet rules ("vegetarian", "halal", "no_pork"), "allergy:<item>" for each listed allergy and
     * "cuisine:<code>" for each cuisine. Sorted and de-duplicated.
     */
    fun dietCodes(): List<String> = buildSet {
        for (r in rules) if (r in RULES && r != ALLERGIES) add(r)
        if (VEGAN in rules) add(VEGETARIAN) // vegan ⇒ vegetarian
        if (ALLERGIES in rules || allergies.isNotBlank()) {
            for (item in allergies.split(',', ';', '\n')) slug(item)?.let { add("allergy:$it") }
        }
        for (c in cuisines) if (c in CUISINES) add("cuisine:$c")
    }.sorted()

    companion object {
        const val VEGETARIAN = "vegetarian"
        const val VEGAN = "vegan"
        const val ALLERGIES = "allergies"
        /** Diet rules, in the order the form shows them. "allergies" turns on the free-text allergy list. */
        val RULES = linkedMapOf(
            "halal" to "Halal", "kosher" to "Kosher", VEGETARIAN to "Vegetarian", VEGAN to "Vegan",
            "no_pork" to "No pork", "no_beef" to "No beef", ALLERGIES to "Allergies",
        )
        val CUISINES = linkedMapOf(
            "south_asian" to "South Asian", "bengali" to "Bengali", "east_asian" to "East Asian", "middle_eastern" to "Middle Eastern",
            "african" to "African", "caribbean" to "Caribbean", "mediterranean" to "Mediterranean", "latin_american" to "Latin American",
            "british_european" to "British/European", "other" to "Other",
        )
        val MEALS = listOf("breakfast", "lunch", "dinner")
        private val TIME = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")
        const val MAX_TEXT = 200

        fun validTime(t: String) = TIME.matches(t)

        /** A short code from the user's words ("Peanuts" → "peanuts", "tree nuts" → "tree_nuts"); null when empty. */
        fun slug(s: String): String? =
            s.trim().lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }.joinToString("")
                .replace(Regex("_+"), "_").trim('_').take(24).ifEmpty { null }
    }
}

interface FoodPrefsStore {
    val prefs: Flow<FoodPrefs>
    /** Whether the form was ever saved (onboarding skips nothing; You › Coach › Food shows "Not set" before). */
    val saved: Flow<Boolean>
    suspend fun save(prefs: FoodPrefs)
}

/** [FoodPrefsStore] on the `diet_prefs` row, writing its facts through [memory]. */
class RoomFoodPrefsStore(
    db: OrbitDatabase,
    private val memory: MemoryStore,
    private val clock: Clock,
) : FoodPrefsStore {
    private val dao = db.dietPrefsDao()
    private val lock = Mutex()

    override val prefs: Flow<FoodPrefs> = dao.row().map { it?.toPrefs() ?: FoodPrefs() }
    override val saved: Flow<Boolean> = dao.row().map { it != null }

    override suspend fun save(prefs: FoodPrefs) = lock.withLock {
        val clean = clean(prefs)
        val old = dao.rowNow()
        // Replace the facts this form wrote last time (the user may have forgotten some already: forgetting is idempotent).
        old?.factUids?.split(',')?.filter { it.isNotBlank() }?.forEach { memory.forget(it) }
        val uids = mutableListOf<String>()
        for ((text, kind) in facts(clean)) {
            memory.remember(text, kind)
            memory.facts.first().firstOrNull { it.text == text && it.uid !in uids }?.let { uids += it.uid }
        }
        dao.upsert(
            DietPrefsEntity(
                cuisines = clean.cuisines.sorted().joinToString(","), cuisineOther = clean.cuisineOther,
                rules = clean.rules.sorted().joinToString(","), allergies = clean.allergies, loved = clean.loved, avoided = clean.avoided,
                mealTimes = clean.mealTimes.entries.joinToString(",") { "${it.key}=${it.value}" }, factUids = uids.joinToString(","),
                updatedAtMs = clock.millis(),
            ),
        )
    }

    companion object {
        private fun text(s: String) = cleanText(s)?.trim()?.take(FoodPrefs.MAX_TEXT).orEmpty()

        fun clean(p: FoodPrefs) = FoodPrefs(
            cuisines = p.cuisines.filter { it in FoodPrefs.CUISINES }.toSet(),
            cuisineOther = text(p.cuisineOther),
            rules = p.rules.filter { it in FoodPrefs.RULES }.toSet(),
            allergies = text(p.allergies),
            loved = text(p.loved),
            avoided = text(p.avoided),
            mealTimes = p.mealTimes.filter { (k, v) -> k in FoodPrefs.MEALS && FoodPrefs.validTime(v) }
                .toSortedMap(compareBy { FoodPrefs.MEALS.indexOf(it) }),
        )

        /** The memory facts the form stands for, as (text, kind). */
        fun facts(p: FoodPrefs): List<Pair<String, String>> = buildList {
            val cuisines = FoodPrefs.CUISINES.filterKeys { it in p.cuisines && it != "other" }.values.toList() + listOfNotNull(p.cuisineOther.ifBlank { null }?.takeIf { "other" in p.cuisines })
            if (cuisines.isNotEmpty()) add("Food they love cooking and eating: ${cuisines.joinToString(", ")}" to "preference")
            if (p.loved.isNotBlank()) add("Favourite foods: ${p.loved}" to "preference")
            val rules = FoodPrefs.RULES.filterKeys { it in p.rules && it != FoodPrefs.ALLERGIES }.values.map { it.lowercase() }
            if (rules.isNotEmpty()) add("Diet rules: ${rules.joinToString(", ")}" to "limitation")
            if (p.allergies.isNotBlank()) add("Food allergies: ${p.allergies}" to "limitation")
            if (p.avoided.isNotBlank()) add("Foods they avoid: ${p.avoided}" to "limitation")
            if (p.mealTimes.isNotEmpty()) add("Usual meal times: ${p.mealTimes.entries.joinToString(", ") { "${it.key} ${it.value}" }}" to "preference")
        }
    }
}

private fun DietPrefsEntity.toPrefs() = FoodPrefs(
    cuisines = cuisines.split(',').filter { it.isNotBlank() }.toSet(),
    cuisineOther = cuisineOther,
    rules = rules.split(',').filter { it.isNotBlank() }.toSet(),
    allergies = allergies, loved = loved, avoided = avoided,
    mealTimes = mealTimes.split(',').mapNotNull { e -> e.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(),
)
