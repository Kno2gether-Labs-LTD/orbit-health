package dev.avijit.orbithealth.ui.coach

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.foundation.verticalScroll
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.EquipmentCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The one kit picker: search with synonyms, custom items, counts, and the place edits it drives. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class EquipmentPickerTest {
    @get:Rule val rule = createComposeRule()
    private val pack = ContentPack.parse(File("src/main/assets/content/starter.json").readText())
    private val catalog = EquipmentCatalog.of(pack)

    @Test fun theStarterCarriesTheCatalogue() {
        assertEquals(EquipmentCatalog.BUILT_IN.items, catalog.items)
    }

    @Test fun searchSynonymsAndCustomOffers() {
        assertEquals("kettlebell", EquipmentPicking.results(catalog, "kb", null).first().id)
        assertEquals("treadmill", EquipmentPicking.results(catalog, "running machine", null).first().id)
        assertNull(EquipmentPicking.customOffer(catalog, "kettle", null))
        assertEquals("custom:vibration_plate", EquipmentPicking.customOffer(catalog, "Vibration plate", null))
        // The pre-session picker only offers the place's kit, and never custom items.
        assertEquals(listOf("kettlebell"), EquipmentPicking.results(catalog, "kettle", setOf("kettlebell", "treadmill")).map { it.id })
        assertTrue(EquipmentPicking.results(catalog, "leg press", setOf("kettlebell")).isEmpty())
        assertNull(EquipmentPicking.customOffer(catalog, "Vibration plate", setOf("kettlebell")))
        assertEquals(listOf("kettlebell", "custom:peloton"), EquipmentPicking.offered(catalog, setOf("custom:peloton", "kettlebell", "mat")).map { it.id })
        assertEquals("+1 exercise", EquipmentPicking.countLabel(1))
        assertEquals("+3 exercises", EquipmentPicking.countLabel(3))
        assertEquals("Coach will know", EquipmentPicking.countLabel(0))
        val counts = EquipmentPicking.counts(listOf("kettlebell", "sled"), emptySet(), pack.exercises, PlaceKind.HOME, Limits.NONE)
        assertTrue(counts.getValue("kettlebell") >= 2)
        assertEquals(0, counts.getValue("sled"))
    }

    @Test fun pickingSearchingAndAddingYourOwn() {
        var kit by mutableStateOf(setOf("dumbbell"))
        rule.setContent { EquipmentPicker(kit, { kit = it }, catalog, PlaceKind.HOME, pack.exercises, Limits.NONE) }
        // Popular at home, one tap.
        rule.onNodeWithText("+ Treadmill").performClick()
        assertEquals(setOf("dumbbell", "treadmill"), kit)
        // Search by a synonym.
        rule.onNodeWithContentDescription("Search kit").performTextInput("kettle")
        rule.onNodeWithText("Kettlebell").performClick()
        assertTrue("kettlebell" in kit)
        // Nothing matches: add it as their own.
        rule.onNodeWithContentDescription("Search kit").performTextReplacement("Vibration plate")
        rule.onNodeWithText("Add 'Vibration plate' as your own").performClick()
        assertTrue("custom:vibration_plate" in kit)
        rule.onNodeWithText("Vibration plate").assertIsDisplayed()
        // Remove with ×.
        rule.onNodeWithContentDescription("Remove Dumbbells").performClick()
        assertEquals(setOf("treadmill", "kettlebell", "custom:vibration_plate"), kit)
    }

    @Test fun theFullListHasGroupHeadingsAndCounts() {
        rule.setContent { EquipmentPicker(emptySet(), {}, catalog, PlaceKind.HOME, pack.exercises, Limits.NONE) }
        rule.onNodeWithText("Show all kit").performClick()
        rule.onNodeWithText("FREE WEIGHTS").assertExists()
        rule.onNodeWithText("RECOVERY").assertExists()
        rule.onNodeWithText("Sled").assertExists()
    }

    @Test fun placeEditsAddRemoveAndKeepOne() {
        val gym = Place("gym", "Gym", PlaceKind.GYM, setOf("dumbbell"))
        val home = Place("home", "Home", PlaceKind.HOME, emptySet())
        val add = PlaceEdits.toggleKind(listOf(gym, home), PlaceKind.HOTEL) { "h1" }
        assertEquals(listOf(Place("h1", "Hotel", PlaceKind.HOTEL, emptySet())), add.save)
        assertEquals(listOf("home"), PlaceEdits.toggleKind(listOf(gym, home), PlaceKind.HOME) { "x" }.delete)
        // Never the last place.
        assertEquals(PlaceEdits.Change(), PlaceEdits.toggleKind(listOf(gym), PlaceKind.GYM) { "x" })
        assertEquals(listOf(gym.copy(kit = setOf("leg_press"))), PlaceEdits.setKit(gym, setOf("leg_press")).save)
        assertTrue(PlaceEdits.canDelete(listOf(gym, home), "gym"))
        assertTrue(!PlaceEdits.canDelete(listOf(gym), "gym"))
    }

    @Test fun onboardingPlacesSaveWhatIsTicked() {
        var places by mutableStateOf(listOf(Place("gym", "Gym", PlaceKind.GYM, emptySet()), Place("home", "Home", PlaceKind.HOME, emptySet())))
        val saved = mutableListOf<Place>()
        rule.setContent {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                PlacesSetupEditor(
                    places, dev.avijit.orbithealth.coach.engine.Where.HOME, {}, catalog, pack.exercises, Limits.NONE, { "park1" },
                    onSave = { p -> saved += p; places = places.filter { it.id != p.id } + p },
                    onDelete = { id -> places = places.filter { it.id != id } },
                )
            }
        }
        rule.onNodeWithText("Outdoor/park").performClick()
        assertEquals(PlaceKind.OUTDOOR, saved.last().kind)
        rule.onNodeWithText("WHERE DO YOU TRAIN MOST?").assertExists()
        rule.onAllNodesWithText("Home")[0].performClick() // untick: Home goes
        assertEquals(listOf("gym", "park1"), places.map { it.id })
    }

    @Test fun placesScreenAsksBeforeRemoving() {
        val deleted = mutableListOf<String>()
        val list = listOf(Place("gym", "City Gym", PlaceKind.GYM, setOf("dumbbell")), Place("home", "Home", PlaceKind.HOME, emptySet()))
        rule.setContent { PlacesContent(list, catalog, pack.exercises, Limits.NONE, { "n1" }, {}, { deleted += it }, {}) }
        rule.onNodeWithText("City Gym").performClick()
        rule.onNodeWithText("Remove this place").performClick()
        assertTrue(deleted.isEmpty())
        rule.onNodeWithText("Remove").performClick()
        assertEquals(listOf("gym"), deleted)
    }
}

