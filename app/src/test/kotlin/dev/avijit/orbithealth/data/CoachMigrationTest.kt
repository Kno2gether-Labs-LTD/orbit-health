package dev.avijit.orbithealth.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v4 → v5 adds the food log and Today's plan tables and keeps every v4 row, weigh-ins included. Built from the
 * committed v4 schema; Room validates the migrated database against v5 on open. Synthetic data only.
 */
@RunWith(RobolectricTestRunner::class)
class CoachMigrationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "coach-migration-test.db"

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

    @Test fun migrate4To5KeepsEveryV4RowIncludingWeighIns() = runBlocking {
        create(4) {
            execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('SPO2', 1000, 96.0, 'HISTORY')")
            execSQL("INSERT INTO sleep_sessions(startMs, endMs) VALUES (5000, 9000)")
            execSQL("INSERT INTO network_log(atMs, host, purpose, bytesUp, bytesDown, ok) VALUES (1, 'h', 'state', 10, 20, 1)")
            execSQL(
                "INSERT INTO sleep_estimates(kind, status, startMs, endMs, detectedStartMs, detectedEndMs, lowestHr, lowestSpo2, " +
                    "confidence, createdAtMs, decidedAtMs) VALUES ('NIGHT', 'CONFIRMED', 1, 2, 1, 2, 50, NULL, 0.8, 3, 4)",
            )
            execSQL(
                "INSERT INTO body_measurements(timestampMs, weightKg, impedanceOhm, vendorBmi, vendorFatPct, source, deviceId, slot, " +
                    "isOffline, memberId) VALUES (1800000000000, 71.4, 541, 23.1, 18.2, 'LIVE', 'renpho55:test', 0, 0, NULL)",
            )
            execSQL(
                "INSERT INTO body_measurements(timestampMs, weightKg, impedanceOhm, vendorBmi, vendorFatPct, source, deviceId, slot, " +
                    "isOffline, memberId) VALUES (1800000100000, 71.1, NULL, NULL, NULL, 'OFFLINE', NULL, NULL, 1, NULL)",
            )
        }
        val db = open()
        try {
            assertEquals(10, OrbitDatabase.VERSION)
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(96.0, db.sampleDao().latest("SPO2")!!.value, 0.0)
            assertEquals(1, db.sleepDao().sessionCount())
            assertEquals(30L, db.networkLogDao().bytesSince(0).first())
            assertEquals(1, db.sleepEstimateDao().count())
            // Weigh-ins survive with every column.
            assertEquals(2, db.bodyMeasurementDao().count())
            val all = db.bodyMeasurementDao().between(0, Long.MAX_VALUE).first()
            assertEquals(71.4, all[0].weightKg, 0.0)
            assertEquals(541, all[0].impedanceOhm)
            assertEquals("renpho55:test", all[0].deviceId)
            assertEquals(true, all[1].isOffline)
            assertEquals(listOf(1800000000000L, 1800000100000L), db.bodyMeasurementDao().timesSince(0).sorted())

            // The new tables work.
            val food = db.foodDao()
            food.insert(FoodEntryEntity(day = 20000, atMs = 1, meal = "BREAKFAST", name = "Porridge", portion = "1 bowl", kcal = 320,
                proteinG = 11.0, carbsG = 54.0, fatG = 7.0, waterMl = null, barcode = null))
            food.insert(FoodEntryEntity(day = 20000, atMs = 2, meal = "WATER", name = "Water", portion = "250 ml", kcal = null,
                proteinG = null, carbsG = null, fatG = null, waterMl = 250, barcode = null))
            assertEquals(2, food.daysNow(20000, 20000).size)
            assertEquals(listOf(20000L), food.loggedDays(0))
            assertEquals("Porridge", food.recent(5).first().single().name)
            food.upsertFavourite(FoodFavouriteEntity(name = "Porridge", portion = "1 bowl", kcal = 320, proteinG = null, carbsG = null, fatG = null, createdAtMs = 1))
            food.upsertFavourite(FoodFavouriteEntity(name = "Porridge", portion = "1 bowl", kcal = 330, proteinG = null, carbsG = null, fatG = null, createdAtMs = 2))
            assertEquals(330, food.favourites().first().single().kcal)

            val coach = db.coachDao()
            assertTrue(coach.insertCompletion(ActionCompletionEntity(kind = "WEIGH_IN", day = 20000, atMs = 1)) > 0)
            assertEquals(-1L, coach.insertCompletion(ActionCompletionEntity(kind = "WEIGH_IN", day = 20000, atMs = 2)))
            coach.upsertStreak(StreakEntity("WEIGH_IN", current = 1, best = 4, lastDay = 20000))
            assertEquals(4, coach.streak("WEIGH_IN")!!.best)
        } finally {
            db.close()
        }
    }

    @Test fun migrate1To5() = runBlocking {
        create(1) { execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 61.0, 'HISTORY')") }
        val db = open()
        try {
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(61.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)
            assertEquals(0, db.foodDao().count())
            assertEquals(0, db.coachDao().completionCount())
            assertEquals(Instant.EPOCH, Instant.ofEpochMilli(0))
        } finally {
            db.close()
        }
    }
}
