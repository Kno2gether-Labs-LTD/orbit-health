package dev.avijit.orbithealth.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v8 → v9 (0.9 coach platform) adds programmes, workouts, sets, proposals, memory, check-ins and external samples, and
 * keeps every v8 row (Review Focus 4: an upgrade from 0.8.0-beta3 loses nothing). Built from the committed v8 schema;
 * Room validates the migrated database against the current version on open. Synthetic data only ("Sam").
 */
@RunWith(RobolectricTestRunner::class)
class CoachPlatformMigrationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "coach-platform-migration-test.db"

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

    @Test fun migrate8To9KeepsEveryV8RowAndAddsTheCoachTables() = runBlocking {
        create(8) {
            execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 58.0, 'HISTORY')")
            execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('STEPS', 1800000, 640.0, 'HISTORY')")
            execSQL("INSERT INTO sleep_sessions(startMs, endMs) VALUES (5000, 9000)")
            execSQL("INSERT INTO sleep_segments(sessionStartMs, stage, startMs, durationSec) VALUES (5000, 'DEEP', 5000, 4)")
            execSQL("INSERT INTO workouts(startMs, endMs, steps, distanceM, kcal, mode, avgHr) VALUES (1, 2, 30, 20, 5, NULL, 110)")
            execSQL(
                "INSERT INTO body_measurements(timestampMs, weightKg, impedanceOhm, vendorBmi, vendorFatPct, source, deviceId, slot, " +
                    "isOffline, memberId, uid) VALUES (1800000000000, 82.4, 520, NULL, NULL, 'LIVE', NULL, 9, 0, NULL, 'aaaabbbbccccdddd')",
            )
            execSQL(
                "INSERT INTO food_entries(day, atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, barcode, source, uid) " +
                    "VALUES (20410, 1, 'LUNCH', 'Soup', '1 bowl', 210, NULL, NULL, NULL, NULL, NULL, 'MANUAL', 'eeeeffff00001111')",
            )
            execSQL("INSERT INTO action_completions(kind, day, atMs) VALUES ('WIND_DOWN', 20410, 7)")
            execSQL("INSERT INTO streaks(kind, current, best, lastDay) VALUES ('WIND_DOWN', 4, 9, 20410)")
            execSQL("INSERT INTO sync_tombstones(kind, uid, deletedAtMs) VALUES ('food', 'gone0000gone0000', 3)")
            execSQL(
                "INSERT INTO unassigned_weigh_ins(timestampMs, weightKg, impedanceOhm, vendorBmi, vendorFatPct, deviceId, slot, status, " +
                    "receivedAtMs, decidedAtMs) VALUES (1, 64.0, NULL, NULL, NULL, NULL, 2, 'PENDING', 2, NULL)",
            )
        }
        val db = open()
        try {
            assertEquals(10, OrbitDatabase.VERSION)
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(58.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)
            assertEquals(640.0, db.sampleDao().latest("STEPS")!!.value, 0.0)
            assertEquals(1, db.sleepDao().sessionCount())
            assertEquals(1, db.sleepDao().segmentCount())
            assertEquals(1, db.workoutDao().count())
            assertEquals("aaaabbbbccccdddd", db.bodyMeasurementDao().latest().first()!!.uid)
            assertEquals("Soup", db.foodDao().daysNow(20410, 20410).single().name)
            assertEquals(1, db.coachDao().completionCount())
            assertEquals(9, db.coachDao().streak("WIND_DOWN")!!.best)
            assertEquals(1, db.tombstoneDao().count())
            assertEquals(1, db.unassignedWeighInDao().count("PENDING"))

            // The new tables are empty and usable.
            val training = db.trainingDao()
            assertNull(training.activeProgramNow())
            training.upsertProgram(ProgramEntity("p1", "{}", 1, true, 1, 1))
            assertEquals("p1", training.activeProgram().first()!!.id)
            training.upsertSession(WorkoutSessionEntity("s0000001", "p1", "s1", "Full body", "HOME", 10, null, null, 10))
            training.upsertSet(WorkoutSetEntity("t0000001", "s0000001", "goblet_squat", 0, 10, 12.0, 7, null, 11, 11))
            assertEquals(1, training.setsFor("s0000001").first().size)
            db.proposalDao().insert(ProposalEntity("prop-1", "{}", "add_rest_day", "Rest", false, "PENDING", "brain", 1, 1))
            assertEquals(1, db.proposalDao().pending().first().size)
            db.memoryDao().upsert(CoachMemoryEntity("fact0001", "Trains before work", "SCHEDULE", "USER", false, 1, 1, true))
            assertEquals(1, db.memoryDao().activeNow().size)
            db.checkInDao().upsert(CheckInEntity(20410, "good", 2, null, 1))
            assertEquals(2, db.checkInDao().forDay(20410).first()!!.soreness)
            db.externalSampleDao().insertAll(listOf(ExternalSampleEntity(metric = "STEPS", epochMs = 60_000, endMs = 120_000, minute = 1, value = 30.0, source = "hc:com.example")))
            assertEquals(1, db.externalSampleDao().count())

            // 0.9 modes and places: empty after the upgrade (GUIDE, unlocked; places seeded on first read) and usable.
            assertNull(db.coachModeDao().rowNow())
            db.coachModeDao().upsert(CoachModeEntity(stateJson = null, pregnant = false, eatingDisorderHistory = true, updatedAtMs = 1))
            assertEquals(true, db.coachModeDao().rowNow()!!.eatingDisorderHistory)
            assertEquals(0, db.placeDao().count())
            db.placeDao().upsert(PlaceEntity("gym", "Gym", "GYM", "bench,dumbbell", 18, 45, 0, 1, 1))
            db.placeDao().upsertSetting(MachineSettingEntity("gym", "leg_press", "seat 4", 1))
            db.placeDao().insertBusy(BusyEventEntity(placeId = "gym", station = "leg_press", atMs = 5))
            assertEquals(1, db.placeDao().busySince("gym", 0).size)
            db.proofDao().upsert(ProofEntity("proof001", "2026-11-23", "lunch", "MEAL", false, "UNCLEAR", 0.0, null, null, 1))
            assertEquals(1, db.proofDao().forDateNow("2026-11-23").size)
            db.insightDao().insert(InsightEventEntity("ev000001", 1, "check_in", "GUIDE", "{}", false))
            assertEquals(1, db.insightDao().unsynced(10).size)
            db.dietPrefsDao().upsert(DietPrefsEntity(cuisines = "bengali", cuisineOther = "", rules = "halal", allergies = "", loved = "", avoided = "", mealTimes = "", factUids = "", updatedAtMs = 1))
            assertEquals("halal", db.dietPrefsDao().rowNow()!!.rules)
            db.checkInDao().upsert(CheckInEntity(20411, null, null, null, 2, feeling = "unwell", pain = true))
            assertEquals("unwell", db.checkInDao().forDay(20411).first()!!.feeling)
        } finally {
            db.close()
        }
    }
}
