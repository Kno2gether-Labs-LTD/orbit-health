package dev.avijit.orbithealth.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.StoredWeighIn
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v7 → v8 adds `unassigned_weigh_ins` and keeps every row; stored scale records go to the owner only when they fit the
 * owner's weight, the rest wait for "This was me" / "Not me", and a "Not me" never comes back on a re-sync.
 */
@RunWith(RobolectricTestRunner::class)
class ScaleAssignmentTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "assignment-migration-test.db"
    private val now = Instant.parse("2027-01-15T07:30:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Before @After fun clean() { ctx.deleteDatabase(name) }

    private fun schema(version: Int) = JSONObject(File("schemas/dev.avijit.orbithealth.data.OrbitDatabase/$version.json").readText())
        .getJSONObject("database")

    @Test fun migrate7To8KeepsEveryRowAndAddsTheUnassignedTable() = runBlocking {
        val v7 = schema(7)
        SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use { db ->
            val entities = v7.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = e.optJSONArray("indices")
                if (indices != null) for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = v7.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 61.0, 'HISTORY')")
            db.execSQL(
                "INSERT INTO body_measurements(timestampMs, weightKg, impedanceOhm, vendorBmi, vendorFatPct, source, deviceId, slot, " +
                    "isOffline, memberId, uid) VALUES (5000, 70.2, 530, NULL, NULL, 'LIVE', 'renpho55:x', 9, 0, NULL, 'abc')",
            )
            db.execSQL(
                "INSERT INTO food_entries(day, atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, barcode, source, uid) " +
                    "VALUES (1, 2000, 'LUNCH', 'Soup', '1 bowl', 210, 8.0, 20.0, 9.0, NULL, NULL, 'MANUAL', 'f1')",
            )
            db.execSQL("INSERT INTO sync_tombstones(kind, uid, deletedAtMs) VALUES ('food', 'gone', 3)")
            db.version = 7
        }
        val db = Room.databaseBuilder(ctx, OrbitDatabase::class.java, name).addMigrations(*OrbitDatabase.MIGRATIONS).allowMainThreadQueries().build()
        try {
            assertEquals(OrbitDatabase.VERSION, db.openHelper.readableDatabase.version)
            assertEquals(61.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)
            assertEquals(1, db.bodyMeasurementDao().count())
            assertEquals("abc", db.bodyMeasurementDao().uidOf(db.bodyMeasurementDao().maxId()!!))
            assertEquals(1, db.tombstoneDao().count())
            assertEquals(0, db.unassignedWeighInDao().count(UnassignedWeighInEntity.PENDING))
            db.unassignedWeighInDao().insert(
                UnassignedWeighInEntity(timestampMs = 1, weightKg = 80.0, impedanceOhm = 500, vendorBmi = null, vendorFatPct = null,
                    deviceId = null, slot = 0, status = UnassignedWeighInEntity.PENDING, receivedAtMs = 2),
            )
            assertEquals(1, db.unassignedWeighInDao().pending().first().size)
        } finally {
            db.close()
        }
    }

    @Test fun migrationIsAdditiveAndCanRunTwice() {
        // IF NOT EXISTS on every statement: a half-applied step can be re-run.
        val helper = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).build()
        try {
            val sql = helper.openHelper.writableDatabase
            OrbitDatabase.MIGRATION_7_8.migrate(sql)
            OrbitDatabase.MIGRATION_7_8.migrate(sql)
        } finally {
            helper.close()
        }
    }

    private fun repo(db: OrbitDatabase) = BodyMeasurementRepository(db.bodyMeasurementDao(), clock, db.tombstoneDao(), db.unassignedWeighInDao())

    /** Sam weighed in live every morning for two weeks, around [kg]. */
    private suspend fun history(r: BodyMeasurementRepository, kg: Double) {
        for (d in 14 downTo 1) {
            r.saveFinal(ScaleEvent.Final(kg + (d % 3) * 0.1, 540, slot = 9), "renpho55:x", at = now.minus(Duration.ofDays(d.toLong())))
        }
    }

    /** Four records minutes apart about 20 minutes ago, same slot, like a real offline batch (synthetic values). */
    private fun fourRecords(base: Double) = listOf(
        StoredWeighIn(now.minusSeconds(1290), base + 0.0, 548, slot = 0),
        StoredWeighIn(now.minusSeconds(1240), base + 0.2, 548, slot = 0),
        StoredWeighIn(now.minusSeconds(1190), base + 0.0, 542, slot = 0),
        StoredWeighIn(now.minusSeconds(1140), base + 0.7, 541, slot = 0),
    )

    @Test fun realCaptureStyleFourRecordsThatFitSamAreSams() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val r = repo(db)
            history(r, 71.0)
            assertEquals(StoredSaveResult(4, 0), r.saveStoredRecords(fourRecords(70.9), "renpho55:x", profileKg = 70.0))
            assertEquals(18, db.bodyMeasurementDao().count())
            assertTrue(r.unassigned().first().isEmpty())
            // Re-sent next session: nothing new anywhere.
            assertEquals(StoredSaveResult(0, 0), r.saveStoredRecords(fourRecords(70.9).map { it.copy(at = it.at.plusSeconds(3)) }, "renpho55:x"))
        } finally {
            db.close()
        }
    }

    @Test fun fourRecordsFromSomeoneElseWaitAndNotMeNeverComesBack() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val r = repo(db)
            history(r, 71.0)
            val other = fourRecords(84.6)
            assertEquals(StoredSaveResult(0, 4), r.saveStoredRecords(other, "renpho55:x"))
            assertEquals(14, db.bodyMeasurementDao().count())
            val waiting = r.unassigned().first()
            assertEquals(4, waiting.size)
            assertEquals(other.maxOf { it.at }, waiting.first().at) // newest first

            // Two are "Not me", one "This was me".
            assertTrue(r.reject(waiting[0].id))
            assertTrue(r.reject(waiting[1].id))
            assertFalse("already answered", r.reject(waiting[1].id))
            assertTrue(r.claim(waiting[2].id))
            assertFalse("already answered", r.claim(waiting[2].id))
            assertEquals(1, r.unassigned().first().size)
            assertEquals(15, db.bodyMeasurementDao().count())
            assertEquals(2, db.unassignedWeighInDao().count(UnassignedWeighInEntity.REJECTED))
            // The tombstone keeps no impedance.
            assertNull(db.unassignedWeighInDao().byId(waiting[0].id)!!.impedanceOhm)

            // The scale sends all four again (QN scales have no per-record ack): nothing comes back.
            assertEquals(StoredSaveResult(0, 0), r.saveStoredRecords(other.map { it.copy(at = it.at.plusSeconds(5)) }, "renpho55:x"))
            assertEquals(1, r.unassigned().first().size)
            assertEquals(15, db.bodyMeasurementDao().count())
        } finally {
            db.close()
        }
    }

    @Test fun aMixedBatchSplitsAndAssignedRecordsCountAsHistory() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val r = repo(db)
            // No history: the profile weight decides the first, which then counts for the rest.
            val batch = listOf(
                StoredWeighIn(now.minusSeconds(4000), 69.0, 530),
                StoredWeighIn(now.minusSeconds(3000), 52.4, 610),
                StoredWeighIn(now.minusSeconds(2000), 71.4, 531),
            )
            assertEquals(StoredSaveResult(2, 1), r.saveStoredRecords(batch, "qn:y", profileKg = 70.0))
            assertEquals(52.4, r.unassigned().first().single().kg, 1e-9)
            // Without any reference everything waits.
            val db2 = OrbitDatabase.inMemory(ctx)
            try {
                assertEquals(StoredSaveResult(0, 3), repo(db2).saveStoredRecords(batch, "qn:y", profileKg = null))
            } finally {
                db2.close()
            }
        } finally {
            db.close()
        }
    }

    @Test fun thisWasMeIsOneTransaction() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val plain = repo(db)
            history(plain, 71.0)
            plain.saveStoredRecords(fourRecords(84.6), "renpho55:x")
            val id = plain.unassigned().first().first().id
            // The commit fails after both writes: neither the delete nor the insert may survive.
            val failing = BodyMeasurementRepository(
                db.bodyMeasurementDao(), clock, db.tombstoneDao(), db.unassignedWeighInDao(),
                transaction = { block -> runCatching { db.withTransaction { block(); error("crash before commit") } } },
            )
            failing.claim(id)
            assertEquals(4, plain.unassigned().first().size)
            assertEquals(14, db.bodyMeasurementDao().count())
            // In a working transaction it moves exactly once.
            val tx = BodyMeasurementRepository(
                db.bodyMeasurementDao(), clock, db.tombstoneDao(), db.unassignedWeighInDao(),
                transaction = { block -> db.withTransaction { block() } },
            )
            assertTrue(tx.claim(id))
            assertEquals(3, plain.unassigned().first().size)
            assertEquals(15, db.bodyMeasurementDao().count())
        } finally {
            db.close()
        }
    }

    @Test fun liveWeighInsAreAlwaysTheOwners() = runBlocking {
        val db = OrbitDatabase.inMemory(ctx)
        try {
            val r = repo(db)
            history(r, 71.0)
            r.saveFinal(ScaleEvent.Final(95.0, 480), "renpho55:x")
            assertEquals(15, db.bodyMeasurementDao().count())
            assertTrue(r.unassigned().first().isEmpty())
        } finally {
            db.close()
        }
    }
}
