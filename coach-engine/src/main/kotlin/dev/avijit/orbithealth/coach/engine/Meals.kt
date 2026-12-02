package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.MealTemplate

/*
 * Diet rules for meal ideas (spec: "Calls made after the builder check", 3). Hard filters use the meal's tags plus its
 * diet tags; halal, kosher and allergies are never claimed by tags, so those meals get a "check ingredients" line.
 * Nothing here ever says a meal is allergen-free.
 */

/** Rules that filter meals out. Vegan implies vegetarian; vegetarian (and vegan) meals have no pork or beef. */
val HARD_DIET_RULES: Set<String> = setOf("vegetarian", "vegan", "no_pork", "no_beef")
private const val ALLERGY_PREFIX = "allergy:"

/** Whether [meal] passes every hard rule in [diet] ("vegetarian", "vegan", "no_pork", "no_beef"); other rules don't filter. */
fun mealAllowed(meal: MealTemplate, diet: Set<String>): Boolean {
    val tags = meal.tags + meal.diet
    val vegan = "vegan" in tags
    val vegetarian = vegan || "vegetarian" in tags
    return diet.all { rule ->
        when (rule) {
            "vegan" -> vegan
            "vegetarian" -> vegetarian
            "no_pork" -> vegetarian || "no_pork" in tags
            "no_beef" -> vegetarian || "no_beef" in tags
            else -> true
        }
    }
}

/**
 * Lines to show with [meal] for rules tags can't vouch for: "Check ingredients for halal" / "… for kosher", and
 * "Check ingredients for <allergen> (allergy)" for each `allergy:<allergen>` (underscores read as spaces), in that order.
 */
fun mealNotes(meal: MealTemplate, diet: Set<String>): List<String> {
    val out = mutableListOf<String>()
    for (rule in listOf("halal", "kosher")) if (rule in diet) out += "Check ingredients for $rule"
    diet.filter { it.startsWith(ALLERGY_PREFIX) }
        .map { it.removePrefix(ALLERGY_PREFIX).replace('_', ' ').trim() }
        .filter { it.isNotEmpty() }
        .sorted()
        .forEach { out += "Check ingredients for $it (allergy)" }
    return out
}
