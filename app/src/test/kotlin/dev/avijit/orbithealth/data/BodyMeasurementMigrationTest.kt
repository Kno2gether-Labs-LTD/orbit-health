package dev.avijit.orbithealth.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.StoredWeighIn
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v3 → v4 adds `body_measurements` and keeps every v3 row (samples, sleep, network log, sleep estimates), built from
 * the committed v3 schema; Room validates the migrated database against the v4 schema on open. Also v1 → v4.
 */
@RunWith(RobolectricTestRunner::class)
class BodyMeasurementMigrationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "body-migration-test.db"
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

    @Test fun migrate3To4KeepsEveryV3RowAndAddsWeighIns() = runBlocking {
        create(3) {
            execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 61.0, 'HISTORY')")
            execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('STEPS', 2000, 420.0, 'HISTORY')")
            execSQL("INSERT INTO sleep_sessions(startMs, endMs) VALUES (5000, 9000)")
            execSQL("INSERT INTO network_log(atMs, host, purpose, bytesUp, bytesDown, ok) VALUES (1, 'h', 'state', 10, 20, 1)")
            execSQL(
                "INSERT INTO sleep_estimates(kind, status, startMs, endMs, detectedStartMs, detectedEndMs, lowestHr, lowestSpo2, " +
                    "confidence, createdAtMs, decidedAtMs) VALUES ('NIGHT', 'CONFIRMED', 1, 2, 1, 2, 50, NULL, 0.8, 3, 4)",
            )
        }
        val db = open()
        try {
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(61.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)
            assertEquals(420.0, db.sampleDao().latest("STEPS")!!.value, 0.0)
            assertEquals(1, db.sleepDao().sessionCount())
            assertEquals(30L, db.networkLogDao().bytesSince(0).first())
            assertEquals(1, db.sleepEstimateDao().count())
            assertEquals("CONFIRMED", db.sleepEstimateDao().decided().single().status)

            val repo = BodyMeasurementRepository(db.bodyMeasurementDao(), clock)
            repo.saveFinal(ScaleEvent.Final(70.3, 537, 23.8, 16.9, 9), "renpho55:test")
            val m = repo.latest().first()!!
            assertEquals(70.3, m.kg, 0.0)
            assertEquals(537, m.impedanceOhm)
            assertEquals(clock.instant(), m.at)
            assertEquals(1, db.bodyMeasurementDao().count())
        } finally {
            db.close()
        }
    }

    @Test fun migrate1To4() = runBlocking {
        create(1) { execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 61.0, 'HISTORY')") }
        val db = open()
        try {
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(61.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)
            assertEquals(0, db.bodyMeasurementDao().count())
        } finally {
            db.close()
        }
    }

    @Test fun theFourRecordsOfARealSessionAreAllKept() = runBlocking {
        // The stored records from a real ES-CS20M session: two share 69.80 kg 98 s apart with different impedance.
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val repo = BodyMeasurementRepository(db.bodyMeasurementDao(), clock)
            val now = clock.instant()
            val records = listOf(
                StoredWeighIn(now.minusSeconds(1293), 69.80, 556, slot = 0),
                StoredWeighIn(now.minusSeconds(1244), 70.00, 556, slot = 0),
                StoredWeighIn(now.minusSeconds(1195), 69.80, 550, slot = 0),
                StoredWeighIn(now.minusSeconds(1146), 70.50, 549, slot = 0),
            )
            assertEquals(4, repo.saveStored(records, "d"))
            // The scale resends them a few seconds later (not acked last time): nothing new.
            assertEquals(0, repo.saveStored(records.map { it.copy(at = it.at.plusSeconds(3)) }, "d"))
            // Same weight and impedance but another slot is someone else's weigh-in.
            assertEquals(1, repo.saveStored(listOf(records[0].copy(slot = 2)), "d"))
            assertEquals(5, db.bodyMeasurementDao().count())
        } finally {
            db.close()
        }
    }

    @Test fun implausibleWeightsAreNeverStored() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val repo = BodyMeasurementRepository(db.bodyMeasurementDao(), clock)
            val at = clock.instant().minusSeconds(60)
            assertEquals(0, repo.saveStored(listOf(StoredWeighIn(at, 0.4, null), StoredWeighIn(at, 412.0, 500)), "d"))
            assertEquals(0, db.bodyMeasurementDao().count())
            // A stray row already in the table never reaches the screens.
            db.bodyMeasurementDao().insert(BodyMeasurementEntity(timestampMs = 1, weightKg = 0.0, impedanceOhm = null, vendorBmi = null,
                vendorFatPct = null, source = "LIVE", deviceId = null, slot = null, isOffline = false, memberId = null))
            assertEquals(0, repo.measurements(Instant.EPOCH, clock.instant()).first().size)
            assertNull(repo.latest().first())
        } finally {
            db.close()
        }
    }

    @Test fun storedRecordsAreDeduplicated() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val repo = BodyMeasurementRepository(db.bodyMeasurementDao(), clock)
            val at = Instant.parse("2027-01-14T07:00:00Z")
            val rec = StoredWeighIn(at, 64.2, 560)
            assertEquals(1, repo.saveStored(listOf(rec), "d"))
            // Sent again next session: "seconds ago" puts it a few seconds off.
            assertEquals(0, repo.saveStored(listOf(rec.copy(at = at.plusSeconds(4))), "d"))
            // A different weight at the same time is a different weigh-in.
            assertEquals(1, repo.saveStored(listOf(rec.copy(kg = 66.0)), "d"))
            val all = repo.measurements(Instant.EPOCH, clock.instant()).first()
            assertEquals(2, all.size)
            assertEquals(true, all.first().isOffline)
            assertEquals(BodyMeasurementRepository.SOURCE_OFFLINE, all.first().source)
            assertNull(all.first().vendorFatPct)
            repo.delete(all.first().id)
            assertEquals(1, db.bodyMeasurementDao().count())
        } finally {
            db.close()
        }
    }
}
