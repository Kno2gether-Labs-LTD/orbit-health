package dev.avijit.orbithealth.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.Meal
import java.time.LocalDate
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v5 → v6 adds `source`, `grams`, `gramsBasis` and `estimatedGrams` to `food_entries` and keeps every row; barcode rows
 * become BARCODE, the rest MANUAL. Built from the committed v5 schema; Room validates against v6 on open.
 */
@RunWith(RobolectricTestRunner::class)
class FoodSourceMigrationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "food-source-migration-test.db"
    private val clock = Clock.fixed(Instant.parse("2027-01-15T07:30:00Z"), ZoneOffset.UTC)

    @Before @After fun clean() { ctx.deleteDatabase(name) }

    private fun schema(version: Int) = JSONObject(File("schemas/dev.avijit.orbithealth.data.OrbitDatabase/$version.json").readText())
        .getJSONObject("database")

    private fun create(version: Int, rows: SQLiteDatabase.() -> Unit) {
        val v = schema(version)
        SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use { db ->
            val entities = v.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = e.optJSONArray("indices")
                if (indices != null) for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = v.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.rows()
            db.version = version
        }
    }

    private fun open() = Room.databaseBuilder(ctx, OrbitDatabase::class.java, name)
        .addMigrations(*OrbitDatabase.MIGRATIONS)
        .allowMainThreadQueries()
        .build()

    @Test fun migrate5To6KeepsTheFoodLogAndMarksItsSource() = runBlocking {
        create(5) {
            execSQL("INSERT INTO food_entries(day, atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, barcode) VALUES (20412, 1, 'LUNCH', 'Soup', '1 bowl', 210, NULL, NULL, NULL, NULL, NULL)")
            execSQL("INSERT INTO food_entries(day, atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, barcode) VALUES (20412, 2, 'SNACK', 'Oat bar', '1 bar', 180, 4, 25, 7, NULL, '5000000000000')")
            execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 61.0, 'HISTORY')")
        }
        val db = open()
        try {
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            val rows = db.foodDao().daysNow(20412, 20412)
            assertEquals(listOf("MANUAL", "BARCODE"), rows.map { it.source })
            assertNull(rows.first().grams)
            assertEquals(61.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)

            val repo = FoodRepository(db.foodDao(), clock)
            val day = LocalDate.ofEpochDay(20412)
            repo.logPhoto(listOf(
                PhotoLogItem(FoodItem("Rice", "180 g", 234, 4.9, 50.4, 0.5), 180.0, "ESTIMATED", 180.0),
                PhotoLogItem(FoodItem("Chicken curry", "250 g", 375, 35.0, 12.5, 20.0), 250.0, "WEIGHED", 220.0),
            ), Meal.DINNER, day)
            val photo = db.foodDao().daysNow(20412, 20412).filter { it.source == "PHOTO_ESTIMATE" }
            assertEquals(listOf("ESTIMATED", "WEIGHED"), photo.map { it.gramsBasis })
            assertEquals(listOf(180.0, 220.0), photo.map { it.estimatedGrams })
            assertEquals(4, db.foodDao().maxId()!!.toInt())
            assertEquals(20412L, db.foodDao().minDayAfter(2))
        } finally {
            db.close()
        }
    }

    @Test fun migrate6To7GivesEveryRowAUidAndAddsTombstones() = runBlocking {
        create(6) {
            execSQL("INSERT INTO food_entries(day, atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, barcode, source) VALUES (20412, 1, 'LUNCH', 'Soup', '1 bowl', 210, NULL, NULL, NULL, NULL, NULL, 'MANUAL')")
            execSQL("INSERT INTO food_entries(day, atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, barcode, source) VALUES (20412, 2, 'SNACK', 'Apple', '1', 80, NULL, NULL, NULL, NULL, NULL, 'MANUAL')")
            execSQL("INSERT INTO body_measurements(timestampMs, weightKg, impedanceOhm, vendorBmi, vendorFatPct, source, deviceId, slot, isOffline, memberId) VALUES (1000, 72.4, 480, NULL, NULL, 'LIVE', NULL, NULL, 0, NULL)")
        }
        val db = open()
        try {
            assertEquals(10, OrbitDatabase.VERSION)
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            val food = db.foodDao().daysNow(20412, 20412)
            assertEquals(listOf("Soup", "Apple"), food.map { it.name })
            assertTrue(food.all { it.uid.matches(Regex("[0-9a-f]{32}")) })
            assertEquals(2, food.map { it.uid }.toSet().size)
            val w = db.bodyMeasurementDao().from(0).single()
            assertTrue(w.uid.matches(Regex("[0-9a-f]{32}")))
            assertEquals(0, db.tombstoneDao().count())

            // Deleting leaves a tombstone with the row's uid, for the next push.
            val repo = FoodRepository(db.foodDao(), clock, db.tombstoneDao())
            assertTrue(repo.delete(food[0].id))
            val t = db.tombstoneDao().oldest(10).single()
            assertEquals("food", t.kind); assertEquals(food[0].uid, t.uid)
            val body = BodyMeasurementRepository(db.bodyMeasurementDao(), clock, db.tombstoneDao())
            assertTrue(body.delete(w.id))
            assertEquals(listOf("food", "weigh_in"), db.tombstoneDao().oldest(10).map { it.kind })
        } finally {
            db.close()
        }
    }
}
