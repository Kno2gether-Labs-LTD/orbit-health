package dev.avijit.orbithealth.food

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.server.NoModel
import dev.avijit.orbithealth.server.NotPaired
import dev.avijit.orbithealth.server.ServerUnreachable
import dev.avijit.orbithealth.sync.EstimateTotalsDto
import dev.avijit.orbithealth.sync.EstimatedItemDto
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.Per100gDto
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoodGuesserTest {
    private fun response(kcal: Double, quality: String = "ok") = FoodEstimateResponse(
        quality,
        if (quality == "not_food") emptyList() else listOf(EstimatedItemDto("toast", true, 70.0, 60.0, 80.0, "", Per100gDto(290.0, 9.0, 50.0, 4.0), "model", "medium", kcal, 9.0, 50.0, 4.0)),
        null, "medium", EstimateTotalsDto(kcal, kcal * 0.8, kcal * 1.2, 12.34, 50.0, 18.0), "test",
    )

    @Test fun serverEstimateIsUsedWhenPaired() = runTest {
        val sent = mutableListOf<Pair<String, Meal>>()
        val g = FoodGuesser({ d, m -> sent += d to m; response(421.6) }, serverAllowed = { true }).guess("toast with butter", "2 slices", Meal.BREAKFAST)!!
        assertEquals(422, g.kcal)
        assertEquals(12.3, g.proteinG!!, 0.0)
        assertEquals(FoodGuess.Source.SERVER, g.source)
        assertEquals(listOf("toast with butter (2 slices)" to Meal.BREAKFAST), sent)
        assertEquals("≈ 422 kcal · estimate", g.label)
    }

    @Test fun noServerNoModelOfflineOrNotFoodFallBackToThePhone() = runTest {
        val local = LocalFoodEstimates.estimate("banana", "")!!
        for (call in listOf<suspend (String, Meal) -> FoodEstimateResponse>(
            { _, _ -> throw NotPaired() }, { _, _ -> throw NoModel() }, { _, _ -> throw ServerUnreachable(RuntimeException("x")) },
            { _, _ -> response(0.0, "not_food") }, { _, _ -> awaitCancellation() },
        )) {
            assertEquals(local, FoodGuesser(call, serverAllowed = { true }, timeoutMs = 1_000).guess("banana", "", Meal.SNACK))
        }
        assertEquals(local, FoodGuesser().guess("banana", "", Meal.SNACK))
    }

    @Test fun withoutTheNutritionScopeTheServerIsNeverCalled() = runTest {
        var calls = 0
        val call: suspend (String, Meal) -> FoodEstimateResponse = { _, _ -> calls++; response(999.0) }
        val local = LocalFoodEstimates.estimate("banana", "")!!
        assertEquals(local, FoodGuesser(call, serverAllowed = { false }).guess("banana", "", Meal.SNACK))
        assertEquals(local, FoodGuesser(call, serverAllowed = { throw IllegalStateException("store") }).guess("banana", "", Meal.SNACK))
        assertNull(FoodGuesser(call, serverAllowed = { false }).server("banana", "", Meal.SNACK))
        assertEquals(0, calls)
        assertEquals(999, FoodGuesser(call, serverAllowed = { true }).guess("banana", "", Meal.SNACK)!!.kcal)
        assertEquals(1, calls)
    }

    @Test fun unknownEverywhereIsNull() = runTest {
        assertNull(FoodGuesser({ _, _ -> throw NoModel() }, serverAllowed = { true }).guess("Grandma's special", "", Meal.DINNER))
    }

    @Test fun describeJoinsNameAndPortion() {
        assertEquals("toast", FoodGuesser.describe(" toast ", "1 portion"))
        assertEquals("porridge (a big bowl)", FoodGuesser.describe("porridge", "a big bowl"))
    }
}
