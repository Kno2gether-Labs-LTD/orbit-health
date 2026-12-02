package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.platform.FoodPrefs
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.ScreenHeader

/** The "Food you love" form (onboarding and You › Coach › Food): cuisines, diet rules, likes, dislikes, meal times. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FoodPrefsEditor(prefs: FoodPrefs, onChange: (FoodPrefs) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        GroupLabel("Food you grew up with or love")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FoodPrefs.CUISINES.forEach { (code, label) ->
                val on = code in prefs.cuisines
                ChoiceChip(label, on, { onChange(prefs.copy(cuisines = if (on) prefs.cuisines - code else prefs.cuisines + code)) })
            }
        }
        if ("other" in prefs.cuisines) {
            CoachField(prefs.cuisineOther, { onChange(prefs.copy(cuisineOther = it)) }, "Which cuisine?", "Other cuisine", Modifier.fillMaxWidth().padding(top = 8.dp))
        }
        GroupLabel("Diet rules")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FoodPrefs.RULES.forEach { (code, label) ->
                val on = code in prefs.rules
                ChoiceChip(label, on, { onChange(prefs.copy(rules = if (on) prefs.rules - code else prefs.rules + code)) })
            }
        }
        if (FoodPrefs.ALLERGIES in prefs.rules) {
            CoachField(prefs.allergies, { onChange(prefs.copy(allergies = it)) }, "e.g. peanuts, shellfish", "Allergies", Modifier.fillMaxWidth().padding(top = 8.dp))
            Text("Meal ideas never claim to be allergen-free: always check the ingredients.", style = CoachType.Tiny, modifier = Modifier.padding(top = 6.dp))
        }
        GroupLabel("Foods you love")
        CoachField(prefs.loved, { onChange(prefs.copy(loved = it)) }, "e.g. fish curry, dal, porridge", "Foods you love", Modifier.fillMaxWidth())
        GroupLabel("Foods you avoid")
        CoachField(prefs.avoided, { onChange(prefs.copy(avoided = it)) }, "e.g. mushrooms, very spicy food", "Foods you avoid", Modifier.fillMaxWidth())
        GroupLabel("Usual meal times")
        FoodPrefs.MEALS.forEach { meal ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(meal.replaceFirstChar(Char::uppercase), style = CoachType.Body, modifier = Modifier.width(100.dp))
                CoachField(
                    prefs.mealTimes[meal].orEmpty(),
                    { t -> onChange(prefs.copy(mealTimes = (prefs.mealTimes + (meal to t.take(5))).filterValues { it.isNotBlank() })) },
                    "HH:MM", "Usual $meal time", Modifier.weight(1f),
                )
            }
        }
    }
}

/** You › Coach › Food: the same form, saved on "Save". */
@Composable
fun FoodPrefsContent(prefs: FoodPrefs, onChange: (FoodPrefs) -> Unit, onSave: () -> Unit, onBack: () -> Unit) {
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader("Food you love", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Text("Your coach plans meals around these, and remembers them (see What Orbit knows).", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
                FoodPrefsEditor(prefs, onChange)
                Spacer(Modifier.height(16.dp))
            }
            GradientButton("Save", onSave, Modifier.fillMaxWidth().padding(16.dp))
        }
    }
}
