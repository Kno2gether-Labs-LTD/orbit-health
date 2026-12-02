package dev.avijit.orbithealth.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.Meal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A guessed manual entry is marked like a photo estimate (gramsBasis ESTIMATED), with no schema change. */
@RunWith(RobolectricTestRunner::class)
class FoodEstimatedFlagTest {
    @Test fun estimatedManualEntriesAreMarked() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FoodRepository(db.foodDao(), Clock.fixed(Instant.parse("2026-11-21T08:00:00Z"), ZoneOffset.UTC))
            val day = LocalDate.of(2026, 11, 21)
            repo.log(FoodItem("Toast with butter", "2 slices", 262, 7.1, 32.0, 10.5), Meal.BREAKFAST, day, estimated = true)
            repo.log(FoodItem("Porridge", "1 bowl", 220), Meal.BREAKFAST, day)
            val rows = repo.dayNow(day).associateBy { it.item.name }
            assertTrue(rows.getValue("Toast with butter").estimated)
            assertEquals(FoodEntryEntity.MANUAL, rows.getValue("Toast with butter").source)
            assertNull(rows.getValue("Toast with butter").grams)
            assertFalse(rows.getValue("Porridge").estimated)
        } finally {
            db.close()
        }
    }
}
