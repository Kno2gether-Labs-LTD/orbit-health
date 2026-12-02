package dev.avijit.orbit.server.food

import dev.avijit.orbithealth.sync.Per100gDto
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory

/** A nutrient-database match: the database's own [description] and its per-100 g values. */
data class NutrientMatch(val description: String, val per100g: Per100gDto)

/** Looks a food up by a short search phrase; null when there is no confident match. Never throws. */
fun interface NutrientLookup {
    suspend fun lookup(query: String): NutrientMatch?
}

/**
 * USDA FoodData Central search (`/fdc/v1/foods/search`, Foundation and SR Legacy foods, whose nutrients are per 100 g).
 * The key goes in the `X-Api-Key` header, never the URL. Only the search phrase leaves the server: no image, no user data.
 * A match is "confident" when most of the query's words appear in the description and the values are plausible.
 */
class UsdaFdc(
    private val http: () -> HttpClient,
    private val apiKey: String,
    private val baseUrl: String = "https://api.nal.usda.gov",
    private val timeoutMs: Long = 6_000,
) : NutrientLookup {
    override suspend fun lookup(query: String): NutrientMatch? {
        val q = query.trim().take(100)
        if (q.isEmpty()) return null
        val text = try {
            withTimeoutOrNull(timeoutMs) {
                val r = http().get("${baseUrl.trimEnd('/')}/fdc/v1/foods/search") {
                    header("X-Api-Key", apiKey)
                    parameter("query", q)
                    parameter("dataType", "Foundation,SR Legacy")
                    parameter("pageSize", 8)
                }
                if (r.status.isSuccess()) r.bodyAsText() else { log.warn("USDA search failed: HTTP {}", r.status.value); null }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("USDA search failed: {}", e::class.java.simpleName)
            null
        } ?: return null
        return best(q, text)
    }

    companion object {
        private val log = LoggerFactory.getLogger(UsdaFdc::class.java)
        const val ENV = "USDA_FDC_API_KEY"
        const val MIN_SCORE = 0.6
        private val STOP = setOf("and", "with", "the", "fresh", "plain", "food", "of", "in")

        /**
         * Preparation states that change kcal per 100 g a lot (dry pasta is ~2.5× cooked pasta). They count as words, and
         * a description naming a different state than the query is not a match.
         */
        val STATES = setOf("raw", "cooked", "boiled", "fried", "dry", "dried", "roasted", "baked", "grilled", "steamed", "uncooked")
        private val SAME_STATE = mapOf("dried" to "dry", "uncooked" to "raw")

        fun words(s: String): Set<String> =
            s.lowercase().split(Regex("[^a-z]+")).map { it.removeSuffix("s") }.filter { it.length >= 3 && it !in STOP }
                .map { SAME_STATE[it] ?: it }.toSet()

        /** Share of the query's words found in [description] (0..1); 0 when they name different preparation states. */
        fun score(query: String, description: String): Double {
            val q = words(query)
            if (q.isEmpty()) return 0.0
            val d = words(description)
            val qs = q intersect STATES; val ds = d intersect STATES
            if (qs.isNotEmpty() && ds.isNotEmpty() && (qs intersect ds).isEmpty()) return 0.0
            return q.count { it in d }.toDouble() / q.size
        }

        /** The best confident match in a search response, or null. Values are checked with [Plausible]. */
        fun best(query: String, json: String): NutrientMatch? {
            val foods = try {
                (Json.parseToJsonElement(json).jsonObject["foods"] as? JsonArray).orEmpty()
            } catch (e: Exception) {
                return null
            }
            return foods.mapNotNull { it as? JsonObject }.mapNotNull { f ->
                val desc = (f["description"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val nutrients = (f["foodNutrients"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                fun value(ids: Set<Int>, numbers: Set<String>): Double? = nutrients.firstOrNull { n ->
                    ((n["nutrientId"] as? JsonPrimitive)?.intOrNull in ids) || ((n["nutrientNumber"] as? JsonPrimitive)?.content in numbers)
                }?.let { (it["value"] as? JsonPrimitive)?.doubleOrNull }
                val kcal = value(setOf(1008, 2047, 2048), setOf("208", "957", "958")) ?: return@mapNotNull null
                val per = Per100gDto(
                    kcal, value(setOf(1003), setOf("203")) ?: 0.0, value(setOf(1005), setOf("205")) ?: 0.0, value(setOf(1004), setOf("204")) ?: 0.0,
                )
                val p = Plausible.per100g(per) ?: return@mapNotNull null
                Triple(score(query, desc), desc, p)
            }.filter { it.first >= MIN_SCORE }.maxByOrNull { it.first }?.let { NutrientMatch(it.second, it.third) }
        }
    }
}

/** Sanity checks shared by model output and database values. */
object Plausible {
    const val MAX_GRAMS = 3_000.0

    /** Per-100 g values clamped to what food can hold; null when unusable (not finite, or kcal far beyond the macros). */
    fun per100g(p: Per100gDto): Per100gDto? {
        val all = listOf(p.kcal, p.proteinG, p.carbsG, p.fatG)
        if (all.any { !it.isFinite() || it < 0 }) return null
        var protein = p.proteinG.coerceAtMost(100.0); var carbs = p.carbsG.coerceAtMost(100.0); var fat = p.fatG.coerceAtMost(100.0)
        val sum = protein + carbs + fat
        if (sum > 100.0) { val k = 100.0 / sum; protein *= k; carbs *= k; fat *= k }
        val fromMacros = 4 * protein + 4 * carbs + 9 * fat
        var kcal = p.kcal.coerceAtMost(900.0)
        // A kcal figure with no macros, or macros with no kcal: fill one from the other.
        if (kcal == 0.0 && fromMacros > 0) kcal = fromMacros
        if (kcal > fromMacros + 150 && fromMacros > 0) kcal = fromMacros
        return Per100gDto(kcal, protein, carbs, fat)
    }
}
