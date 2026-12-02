package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.MealTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealsTest {
    private fun meal(id: String, tags: Set<String>, diet: Set<String> = emptySet()) =
        MealTemplate(id, id, "lunch", 500, 30, 50, 15, tags, 10, diet = diet)

    private val chicken = meal("chicken", setOf("no_pork", "high_protein"))
    private val pork = meal("pork", setOf("high_protein"))
    private val beef = meal("beef", setOf("no_pork"))
    private val chickenTagged = meal("chicken2", setOf("no_pork"), diet = setOf("no_beef"))
    private val veggie = meal("veggie", setOf("vegetarian", "no_pork"))
    private val vegan = meal("vegan", setOf("vegetarian", "no_pork"), diet = setOf("vegan"))
    private val veganTagOnly = meal("vegan2", setOf("vegan"))

    @Test fun noRulesAllowsEverything() {
        for (m in listOf(chicken, pork, beef, veggie, vegan)) assertTrue(mealAllowed(m, emptySet()))
    }

    @Test fun vegetarianAndVegan() {
        assertTrue(mealAllowed(veggie, setOf("vegetarian")))
        assertTrue(mealAllowed(vegan, setOf("vegetarian")))
        assertTrue(mealAllowed(veganTagOnly, setOf("vegetarian")))
        assertFalse(mealAllowed(chicken, setOf("vegetarian")))
        assertTrue(mealAllowed(vegan, setOf("vegan")))
        assertTrue(mealAllowed(veganTagOnly, setOf("vegan")))
        assertFalse(mealAllowed(veggie, setOf("vegan")))
        assertFalse(mealAllowed(chicken, setOf("vegan")))
    }

    @Test fun noPorkAndNoBeef() {
        assertTrue(mealAllowed(chicken, setOf("no_pork")))
        assertFalse(mealAllowed(pork, setOf("no_pork")))
        assertTrue(mealAllowed(veganTagOnly, setOf("no_pork")))
        assertFalse(mealAllowed(beef, setOf("no_beef")))
        assertFalse(mealAllowed(chicken, setOf("no_beef")))
        assertTrue(mealAllowed(chickenTagged, setOf("no_beef")))
        assertTrue(mealAllowed(veggie, setOf("no_beef", "no_pork")))
        assertFalse(mealAllowed(chickenTagged, setOf("no_beef", "vegetarian")))
    }

    @Test fun softRulesNeverFilter() {
        val rules = setOf("halal", "kosher", "allergy:peanut")
        for (m in listOf(chicken, pork, beef, veggie)) assertTrue(mealAllowed(m, rules))
    }

    @Test fun notesAskToCheckIngredients() {
        assertEquals(
            listOf("Check ingredients for halal", "Check ingredients for kosher", "Check ingredients for peanut (allergy)", "Check ingredients for tree nut (allergy)"),
            mealNotes(chicken, setOf("kosher", "allergy:tree_nut", "halal", "allergy:peanut", "vegan")),
        )
        assertEquals(emptyList<String>(), mealNotes(chicken, setOf("vegetarian", "no_pork")))
        for (n in mealNotes(vegan, setOf("allergy:milk"))) assertFalse(n, n.contains("free", ignoreCase = true))
    }

    @Test fun starterPackHasMealsForEveryHardRule() {
        val meals = Fixtures.starter.meals
        for (rule in listOf("vegetarian", "vegan", "no_pork", "no_beef")) {
            for (kind in listOf("breakfast", "lunch", "dinner", "snack").filter { rule != "vegan" }) {
                assertTrue("$rule $kind", meals.any { it.meal == kind && mealAllowed(it, setOf(rule)) })
            }
        }
        assertTrue(meals.any { mealAllowed(it, setOf("vegan")) })
        assertFalse(meals.first { it.id == "beef_chilli" }.let { mealAllowed(it, setOf("no_beef")) })
        assertFalse(meals.first { it.id == "pork_chop_mash" }.let { mealAllowed(it, setOf("no_pork")) })
    }
}
