package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.coach.engine.mealAllowed
import dev.avijit.orbithealth.ui.plan.MealPlanner
import org.junit.Assert.assertTrue
import org.junit.Test

/** Food you love's diet codes shape the meal plan (Task A2; spec call 3). */
class MealDietTest {
    private val meals = TestCoach.pack.meals

    @Test fun hardRulesFilterEveryMealAndHalalOnlyAddsANote() {
        for (d in 0L..6L) {
            val day = MealPlanner.day(meals, TestCoach.monday.plusDays(d), emptyList(), emptyList(), diet = setOf("vegetarian"))
            assertTrue(day.all { it.template == null || mealAllowed(it.template!!, setOf("vegetarian")) })
            assertTrue(day.all { it.template != null || it.note == MealPlanner.ASK_COACH })
        }
        val halal = MealPlanner.day(meals, TestCoach.monday, emptyList(), emptyList(), diet = setOf("halal"))
        assertTrue(halal.filter { it.template != null }.all { it.note.orEmpty().contains("halal", ignoreCase = true) })
    }

    @Test fun aCoachMovedMealStillPassesTheDietRules() {
        val meat = meals.firstOrNull { !mealAllowed(it, setOf("vegetarian")) } ?: return
        val move = dev.avijit.orbithealth.coach.engine.MoveMeal("p1", "Swap in", TestCoach.monday, meat.meal, meat.id)
        val veg = MealPlanner.day(meals, TestCoach.monday, emptyList(), listOf(move), diet = setOf("vegetarian")).single { it.meal == meat.meal }
        assertTrue(veg.template?.id != meat.id)
        val any = MealPlanner.day(meals, TestCoach.monday, emptyList(), listOf(move), diet = setOf("halal")).single { it.meal == meat.meal }
        assertTrue(any.template?.id == meat.id && any.note!!.startsWith("Moved in by your coach") && "halal" in any.note!!.lowercase())
    }
}
