package dev.avijit.orbithealth.food

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.content.MealTemplate
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Calories for a manual entry left without kcal: the paired server's text estimate (the "Describe it" call) when it
 * answers, else [LocalFoodEstimates]. Not paired, no model, offline, slow or not food all fall back to the phone.
 */
class FoodGuesser(
    /** The server's text estimate; throws when there is no server or model (NotPaired, NoModel, ServerUnreachable, …). */
    private val estimateText: (suspend (description: String, meal: Meal) -> FoodEstimateResponse)? = null,
    private val templates: suspend () -> List<MealTemplate> = { emptyList() },
    /**
     * Whether the typed food may go to the server at all: only when the pairing shares nutrition. False (or throwing)
     * uses the phone's table silently, without calling [estimateText]. Defaults to not allowed.
     */
    private val serverAllowed: suspend () -> Boolean = { false },
    private val timeoutMs: Long = 8_000,
) {
    /** The phone-only guess (instant, no network). */
    suspend fun local(name: String, portion: String): FoodGuess? =
        LocalFoodEstimates.estimate(name, portion, runCatching { templates() }.getOrDefault(emptyList()))

    /** The server's guess, or null when it can't give one. */
    suspend fun server(name: String, portion: String, meal: Meal): FoodGuess? {
        val call = estimateText ?: return null
        val allowed = try { serverAllowed() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        if (!allowed) return null
        val r = try {
            withTimeoutOrNull(timeoutMs) { call(describe(name, portion), meal) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        if (r.imageQuality == "not_food" || r.items.isEmpty() || r.totals.kcal <= 0) return null
        val t = r.totals
        return FoodGuess(t.kcal.roundToInt(), r1(t.proteinG), r1(t.carbsG), r1(t.fatG), FoodGuess.Source.SERVER)
    }

    /** Server first, then the phone; null when neither knows the food. */
    suspend fun guess(name: String, portion: String, meal: Meal): FoodGuess? = server(name, portion, meal) ?: local(name, portion)

    companion object {
        /** "2 slices of toast with butter", or "toast (2 slices)" when the portion is separate. */
        fun describe(name: String, portion: String): String {
            val n = name.trim(); val p = portion.trim()
            return (if (p.isEmpty() || p.equals("1 portion", ignoreCase = true)) n else "$n ($p)").take(300)
        }

        private fun r1(d: Double) = (d * 10).roundToInt() / 10.0
    }
}
