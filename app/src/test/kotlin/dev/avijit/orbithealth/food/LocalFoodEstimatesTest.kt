package dev.avijit.orbithealth.food

import dev.avijit.orbithealth.content.MealTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFoodEstimatesTest {
    private fun kcal(name: String, portion: String = "", templates: List<MealTemplate> = emptyList()) =
        LocalFoodEstimates.estimate(name, portion, templates)?.kcal

    @Test fun tableHasAboutEightyFoodsWithSaneValues() {
        assertTrue(LocalFoodEstimates.FOODS.size >= 80)
        LocalFoodEstimates.FOODS.forEach { f ->
            assertTrue(f.terms.first(), f.kcal in 1..1000 && f.grams > 0)
            // Macros roughly add up to the calories (alcohol aside).
            val fromMacros = f.proteinG * 4 + f.carbsG * 4 + f.fatG * 9
            if (f.terms.first() !in setOf("beer", "wine")) assertTrue("${f.terms.first()}: $fromMacros vs ${f.kcal}", fromMacros in f.kcal * 0.6..f.kcal * 1.45 + 10)
        }
        // No term belongs to two foods.
        val terms = LocalFoodEstimates.FOODS.flatMap { it.terms }
        assertEquals(terms.size, terms.toSet().size)
    }

    @Test fun matchesSynonymsAndPlurals() {
        assertEquals(105, kcal("Banana"))
        assertEquals(kcal("yoghurt"), kcal("Greek yogurt"))
        assertEquals(400, kcal("chips"))
        assertEquals(kcal("french fries"), kcal("chips"))
        assertEquals(450, kcal("chicken curry")) // the longer phrase wins over "chicken"
    }

    @Test fun compoundTextAddsItsParts() {
        // 2 × toast (95) + butter (72)
        assertEquals(262, kcal("2 slices of toast with butter"))
        // fish (400) + chips (400)
        assertEquals(800, kcal("fish and chips"))
        val g = LocalFoodEstimates.estimate("2 eggs and bacon")!!
        assertEquals(2 * 72 + 60, g.kcal)
        assertEquals(FoodGuess.Source.LOCAL, g.source)
        assertEquals(2 * 6.3 + 6.0, g.proteinG!!, 0.01)
    }

    @Test fun quantityScaling() {
        assertEquals(2.0, LocalFoodEstimates.quantity("2"), 0.0)
        assertEquals(2.0, LocalFoodEstimates.quantity("two slices"), 0.0)
        assertEquals(0.5, LocalFoodEstimates.quantity("half"), 0.0)
        assertEquals(0.5, LocalFoodEstimates.quantity("1/2 a tin"), 0.0)
        assertEquals(1.5, LocalFoodEstimates.quantity("one and a half"), 0.0)
        assertEquals(1.0, LocalFoodEstimates.quantity("a bowl"), 0.0)
        assertEquals(3.0, LocalFoodEstimates.quantity("3x"), 0.0)
        assertEquals(1.3, LocalFoodEstimates.quantity("a large bowl"), 0.001)
        assertEquals(1.0, LocalFoodEstimates.quantity("150 g"), 0.0) // grams with no known food: no count
        // The portion field scales the name; grams scale a single food's typical weight.
        assertEquals(210, kcal("banana", "2"))
        assertEquals(110, kcal("porridge", "half a bowl"))
        assertEquals(470, kcal("rice", "360 g"))
        assertEquals(105, kcal("banana", "1 portion"))
    }

    @Test fun packTemplatesWinForWholeMeals() {
        val t = listOf(
            MealTemplate("eggs-toast", "Two eggs on wholemeal toast", "breakfast", 330, 20, 30, 14, emptySet(), 10),
            MealTemplate("chicken-salad", "Grilled chicken salad", "lunch", 340, 35, 12, 15, emptySet(), 10),
        )
        assertEquals(330, kcal("two eggs on toast", templates = t))
        assertEquals(340, kcal("Grilled chicken salad", templates = t))
        assertEquals(170, kcal("grilled chicken salad", "half", t))
        assertEquals(35.0, LocalFoodEstimates.estimate("chicken salad", "", t)!!.proteinG!!, 0.0)
    }

    @Test fun unknownFoodIsNull() {
        assertNull(LocalFoodEstimates.estimate("Grandma's special", ""))
        assertNull(LocalFoodEstimates.estimate("   ", "2"))
        assertNotNull(LocalFoodEstimates.estimate("Grandma's special toast", ""))
    }
}
