package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.data.OrbitDatabase
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Food you love": what the form saves (the row, the diet codes and the coach memory facts). Synthetic ("Sam"). */
@RunWith(RobolectricTestRunner::class)
class FoodPrefsTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
    private val clock = Clock.fixed(Instant.parse("2026-11-23T08:00:00Z"), ZoneOffset.UTC)

    class FakeMemory : MemoryStore {
        private var n = 0
        val state = MutableStateFlow<List<MemoryFact>>(emptyList())
        override val facts: Flow<List<MemoryFact>> = state
        override suspend fun remember(text: String, kind: String) {
            state.value = listOf(MemoryFact("f${++n}", text, kind, "user", Instant.EPOCH)) + state.value
        }
        override suspend fun forget(uid: String) { state.value = state.value.filter { it.uid != uid } }
        override suspend fun forgetAll() { state.value = emptyList() }
    }

    private val memory = FakeMemory()
    private val store = RoomFoodPrefsStore(db, memory, clock)

    @After fun close() { db.close() }

    private val sam = FoodPrefs(
        cuisines = setOf("bengali", "south_asian", "other"), cuisineOther = "Thai",
        rules = setOf("halal", "allergies"), allergies = "Peanuts, tree nuts",
        loved = "fish curry, dal", avoided = "mushrooms",
        mealTimes = mapOf("dinner" to "19:30", "breakfast" to "07:00", "snack" to "15:00", "lunch" to "25:00"),
    )

    @Test fun theFormIsSavedAndReadBackAsTyped() = runBlocking {
        assertFalse(store.saved.first())
        store.save(sam)
        assertTrue(store.saved.first())
        val back = store.prefs.first()
        assertEquals(setOf("bengali", "south_asian", "other"), back.cuisines)
        assertEquals("Thai", back.cuisineOther)
        assertEquals("Peanuts, tree nuts", back.allergies)
        // Only the main meals with real times are kept.
        assertEquals(mapOf("breakfast" to "07:00", "dinner" to "19:30"), back.mealTimes)
    }

    @Test fun theDietCodesAreShortCodesOnly() {
        assertEquals(
            listOf("allergy:peanuts", "allergy:tree_nuts", "cuisine:bengali", "cuisine:other", "cuisine:south_asian", "halal"),
            sam.dietCodes(),
        )
        assertEquals(listOf("vegan", "vegetarian"), FoodPrefs(rules = setOf("vegan")).dietCodes())
    }

    @Test fun savingWritesPreferenceAndLimitationFactsAndReplacesThemNextTime() = runBlocking {
        store.save(sam)
        val facts = memory.state.value
        assertEquals(
            setOf(
                "Food they love cooking and eating: South Asian, Bengali, Thai" to "preference",
                "Favourite foods: fish curry, dal" to "preference",
                "Diet rules: halal" to "limitation",
                "Food allergies: Peanuts, tree nuts" to "limitation",
                "Foods they avoid: mushrooms" to "limitation",
                "Usual meal times: breakfast 07:00, dinner 19:30" to "preference",
            ),
            facts.map { it.text to it.kind }.toSet(),
        )
        store.save(sam.copy(rules = setOf("vegetarian"), allergies = "", avoided = "", loved = "", cuisines = emptySet(), mealTimes = emptyMap()))
        assertEquals(listOf("Diet rules: vegetarian" to "limitation"), memory.state.value.map { it.text to it.kind })
    }
}
