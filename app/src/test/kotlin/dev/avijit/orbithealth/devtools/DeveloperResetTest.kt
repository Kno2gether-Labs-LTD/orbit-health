package dev.avijit.orbithealth.devtools

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.BatteryAlerts
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.prefs.Settings
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Both developer resets (Me > Developer > Reset, and the debug build's DEBUG_RESET broadcast) wipe through
 * [DeveloperReset.wipeStores]. Run only here, under Robolectric, on an in-memory database and made-up data: never on a
 * device. Covers every table and key added for 0.10 (cycle, pregnancy, partner sharing and ring battery).
 */
@Config(application = Application::class)
@RunWith(RobolectricTestRunner::class)
class DeveloperResetTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(app, OrbitDatabase::class.java).allowMainThreadQueries().build()
    private val settings = Settings(app)
    private val t0 = Instant.parse("2026-11-30T04:43:00Z")

    @After fun close() {
        runBlocking { withContext(Dispatchers.IO) { settings.clearAll() } }
        db.close()
    }

    private fun count(table: String): Long =
        db.query("SELECT COUNT(*) FROM `$table`", null).use { c -> c.moveToFirst(); c.getLong(0) }

    /** Every app table Room created (its own bookkeeping excluded). */
    private fun allTables(): List<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }.filterNot { it == "room_master_table" || it == "android_metadata" || it.startsWith("sqlite_") }

    /** Made-up rows in each table added on this branch (raw SQL, so the test doesn't lean on any DAO). */
    private fun seedNewTables() {
        val w = db.openHelper.writableDatabase
        // cycle: a logged day and the cycle/pregnancy state (care mode on, a due date).
        w.execSQL("INSERT INTO cycle_days (day, flow, symptoms, bleedingBetween, test, temperatureC, note) VALUES (20787, 'MEDIUM', '[]', 0, NULL, 36.6, 'made up')")
        w.execSQL(
            "INSERT INTO cycle_state (id, enabled, goal, tryingSince, usualLength, declaredLastStart, fertileEstimates, ignoreBefore, " +
                "pregnancyEndedOn, paused, periodReminder, coachConsent, suggestionDismissed, dueDay, dueFromScan, careMode, exerciseCleared, " +
                "dismissedPrompts, reminderSentFor) VALUES (1, 1, 'PREGNANT', NULL, 28, 20760, 1, NULL, NULL, 0, 1, 1, 0, 21030, 1, 1, 0, '[]', NULL)",
        )
        // partner: one link with its key material (made-up bytes).
        w.execSQL(
            "INSERT INTO partner_links (role, linkId, secretKey, name, confirmed, shareFertile, sharePeriod, shareWeek, seq, lastUpdate, " +
                "lastSentAsOf, lastSentExpires, reminder) VALUES ('SHARER', X'0102030405060708', X'00112233445566778899AABBCCDDEEFF', 'Sam', 1, 1, 1, 1, 3, NULL, 20787, 20801, 1)",
        )
        // battery: two readings.
        w.execSQL("INSERT INTO ring_battery (atMs, pct) VALUES (${t0.toEpochMilli()}, 20)")
        w.execSQL("INSERT INTO ring_battery (atMs, pct) VALUES (${t0.plusSeconds(3_600).toEpochMilli()}, 18)")
        // and one older table, so the sweep below isn't only about the new ones.
        w.execSQL("INSERT INTO network_log (atMs, host, purpose, bytesUp, bytesDown, ok) VALUES (1, 'example.org', 'test', 0, 0, 1)")
    }

    /** Every ring-battery key this branch added, set to a non-default value. */
    private suspend fun seedBatteryKeys() {
        settings.setRingAlertState(
            BatteryAlerts.RingState(
                notified = true, held = true, heldUntil = t0.plusSeconds(10_000), flatNotified = true, lastAlertAt = t0,
                bedtimeSentAt = t0.minusSeconds(3_600), flatShowing = true, flatAt = t0.plusSeconds(7_200), lowAt = t0,
                replaceFlat = true,
            ),
        )
        settings.setRingUnlinkedSince(t0.plusSeconds(7_620))
        settings.setRingBattery(20, t0)
    }

    @Test fun wipeClearsEveryNewTableAndEveryOtherOne(): Unit = runBlocking {
        seedNewTables()
        val new = listOf("cycle_days", "cycle_state", "partner_links", "ring_battery")
        new.forEach { assertTrue("$it seeded", count(it) > 0) }
        assertTrue(allTables().containsAll(new))

        withContext(Dispatchers.IO) { DeveloperReset.wipeStores(db, settings) }

        new.forEach { assertEquals("$it after reset", 0L, count(it)) }
        allTables().forEach { assertEquals("$it after reset", 0L, count(it)) }
    }

    @Test fun wipeClearsEveryNewSettingsKey(): Unit = runBlocking {
        val fresh = settings.current()
        seedBatteryKeys()
        val seeded = settings.current()
        assertNotEquals(fresh, seeded)
        assertTrue(seeded.ringLowHeld && seeded.ringFlatNotified && seeded.ringFlatShowing && seeded.ringRestoreLow)

        withContext(Dispatchers.IO) { DeveloperReset.wipeStores(db, settings) }

        val after = settings.current()
        assertNull(after.ringLowHeldUntil)
        assertFalse(after.ringFlatNotified)
        assertNull(after.ringLastAlertAt)
        assertNull(after.ringBedtimeSentAt)
        assertFalse(after.ringFlatShowing)
        assertNull(after.ringFlatAt)
        assertNull(after.ringLowAt)
        assertFalse(after.ringRestoreLow)
        assertNull(after.ringUnlinkedSince)
        assertNull(after.ringBatteryAt)
        // Everything else too: the whole store is back to a first launch.
        assertEquals(fresh, after)
    }

    /** Both reset paths go through the one wipe, and neither clears stores its own way. */
    @Test fun bothResetPathsUseTheSharedWipe() {
        val paths = listOf(
            File("src/main/kotlin/dev/avijit/orbithealth/devtools/AppDeveloperTools.kt"),
            File("src/debug/kotlin/dev/avijit/orbithealth/debug/DebugBridgeReceiver.kt"),
        )
        for (f in paths) {
            val src = f.readText()
            val reset = src.substring(src.indexOf("fun reset("))
            val body = reset.substring(0, reset.indexOf("\n    }\n"))
            assertTrue("${f.name} resets through DeveloperReset", "DeveloperReset.wipeStores(graph.database, graph.settings)" in body)
            assertFalse("${f.name} clears tables itself", "clearAllTables" in src)
            assertFalse("${f.name} clears settings itself", "settings.clearAll" in src)
        }
    }
}
