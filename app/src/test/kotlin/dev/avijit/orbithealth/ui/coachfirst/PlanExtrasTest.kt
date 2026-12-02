package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.coach.engine.validate
import dev.avijit.orbithealth.coach.engine.ValidationResult
import dev.avijit.orbithealth.ui.library.addToWorkoutProposal
import dev.avijit.orbithealth.ui.plan.ShoppingList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanExtrasTest {
    @Test fun mealNamesBecomeGroupedIngredients() {
        assertEquals(listOf("chicken", "rice", "greens"), ShoppingList.ingredients("Chicken, rice and greens box"))
        assertEquals("Meat and fish", ShoppingList.aisleOf("chicken"))
        assertEquals("Fruit and veg", ShoppingList.aisleOf("berries"))
        val meals = TestCoach.pack.meals.filter { it.id == "overnight_oats" } + TestCoach.pack.meals.filter { "Chicken" in it.name }.take(2)
        val list = ShoppingList.build(meals)
        assertTrue(list.map { it.first }.all { it in ShoppingList.AISLES })
        val chicken = list.first { it.first == "Meat and fish" }.second.first { it.name == "Chicken" }
        assertEquals(2, chicken.meals)
    }

    @Test fun theWeeksListCoversEveryPlannedMeal() {
        val week = ShoppingList.week(TestCoach.pack.meals, TestCoach.monday, emptyList(), emptyList())
        assertEquals(28, week.size) // four slots, seven days
        assertTrue(ShoppingList.build(week).isNotEmpty())
    }

    @Test fun addToAWorkoutSwapsTheSamePatternInTheNextSession() = runBlocking {
        val platform = TestCoach.platform()
        val program = platform.training.activeProgram.first()!!
        val catalog = TestCoach.pack.exercises
        val session = program.sessionOn(TestCoach.monday)!!
        val inSession = session.items.map { it.exerciseId }.toSet()
        val pattern = catalog.first { it.id == session.items.first().exerciseId }.pattern
        val other = catalog.first { it.pattern == pattern && it.id !in inSession && it.equipment.all { e -> e in setOf("none", "mat") } }
        val p = addToWorkoutProposal(program, TestCoach.monday, other, catalog, "add-test0001")
        assertNotNull(p)
        assertEquals(session.id, p!!.sessionId)
        assertEquals(other.id, p.toId)
        val setup = platform.setupStore.setup.first()
        assertTrue(validate(p, catalog, setup.kit, setup.limits, program, TestCoach.monday) is ValidationResult.Valid)
        // Through the store: it waits as a suggestion (a swap is a big change).
        assertEquals(p.id, platform.proposals.propose(p).getOrThrow().id)
        assertNull(addToWorkoutProposal(null, TestCoach.monday, other, catalog, "x"))
    }
}
