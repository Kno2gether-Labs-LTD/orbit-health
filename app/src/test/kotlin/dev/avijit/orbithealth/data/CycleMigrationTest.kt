package dev.avijit.orbithealth.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.util.TableInfo
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v9 → v10 (cycle, partner sharing, pregnancy, ring battery). A phone with real data is updated in place, so every v9
 * table is filled from the list in 9.json, and every value must be the same afterwards. Made-up data only.
 */
@RunWith(RobolectricTestRunner::class)
class CycleMigrationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "cycle-migration-test.db"
    private val freshName = "cycle-migration-fresh.db"
    private val newTables = setOf("cycle_days", "cycle_state", "partner_links", "ring_battery")

    @Before @After fun clean() { ctx.deleteDatabase(name); ctx.deleteDatabase(freshName) }

    private fun schema(version: Int) = JSONObject(File("schemas/dev.avijit.orbithealth.data.OrbitDatabase/$version.json").readText())
        .getJSONObject("database")

    private fun entities(version: Int): List<JSONObject> = schema(version).getJSONArray("entities").let { a -> List(a.length()) { a.getJSONObject(it) } }

    private fun JSONObject.table() = getString("tableName")

    /** The table's own CREATE statement, then its indices'. */
    private fun JSONObject.createStatements(): List<String> {
        val indices = optJSONArray("indices")
        val all = listOf(getString("createSql")) + List(indices?.length() ?: 0) { indices!!.getJSONObject(it).getString("createSql") }
        return all.map { it.replace("\${TABLE_NAME}", table()) }
    }

    private fun create(version: Int, file: String = name, rows: SQLiteDatabase.() -> Unit = {}) {
        SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(file).apply { parentFile?.mkdirs() }, null).use { db ->
            entities(version).flatMap { it.createStatements() }.forEach(db::execSQL)
            val setup = schema(version).getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.rows()
            db.version = version
        }
    }

    private fun open(vararg migrations: Migration = OrbitDatabase.MIGRATIONS) = Room.databaseBuilder(ctx, OrbitDatabase::class.java, name)
        .addMigrations(*migrations)
        .allowMainThreadQueries()
        .build()

    private fun <T> migrated(check: suspend (OrbitDatabase) -> T): T {
        val db = open()
        return try { runBlocking { check(db) } } finally { db.close() }
    }

    /** Two rows in every v9 table: one with a different value in every column, one with nulls wherever they're allowed. */
    private fun SQLiteDatabase.fillEveryV9Table() {
        var next = 1L
        for (e in entities(9)) {
            val fields = e.getJSONArray("fields").let { a -> List(a.length()) { a.getJSONObject(it) } }
            val names = fields.map { it.getString("columnName") }
            for (nulls in listOf(false, true)) {
                val values = fields.map { f ->
                    val n = next++
                    when {
                        e.table() == "coach_mode" && f.getString("columnName") == "id" -> if (nulls) 2L else 1L
                        nulls && !f.optBoolean("notNull") -> null
                        f.getString("affinity") == "REAL" -> n + 0.1
                        f.getString("affinity") == "TEXT" -> "${e.table()}.${f.getString("columnName")} $n 'quoted' é 🙂"
                        else -> 1_800_000_000_000L + n
                    }
                }
                execSQL(
                    "INSERT INTO `${e.table()}` (${names.joinToString { "`$it`" }}) VALUES (${names.joinToString { "?" }})",
                    values.toTypedArray(),
                )
            }
        }
    }

    private fun Cursor.allRows(): List<List<String>> = use {
        buildList {
            while (moveToNext()) {
                add(List(columnCount) { i ->
                    val value = when (getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> "null"
                        Cursor.FIELD_TYPE_INTEGER -> "int " + getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> "real " + getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> "text " + getString(i)
                        else -> "blob " + getBlob(i).toList()
                    }
                    "${getColumnName(i)} = $value"
                })
            }
        }
    }

    /** Every value in every v9 table, the row-id counters, and the SQL of every v9 table and index. */
    private fun snapshot(query: (String) -> Cursor): Map<String, List<List<String>>> {
        val tables = entities(9).map { it.table() }
        val inV9 = tables.joinToString { "'$it'" }
        return tables.associateWith { query("SELECT rowid AS rowid_, * FROM `$it` ORDER BY rowid").allRows() } +
            ("counters" to query("SELECT name, seq FROM sqlite_sequence ORDER BY name").allRows()) +
            ("sql" to query("SELECT type, name, sql FROM sqlite_master WHERE tbl_name IN ($inV9) ORDER BY type, name").allRows())
    }

    @Test fun everyV9RowAndColumnIsUnchanged() {
        assertEquals("98d53d7ffdfc9b049e6091846447f3cf", schema(9).getString("identityHash"))
        var before = emptyMap<String, List<List<String>>>()
        create(9) {
            fillEveryV9Table()
            before = snapshot { rawQuery(it, null) }
        }
        val tables = entities(9).map { it.table() }
        assertEquals(27, tables.size)
        for (table in tables) assertEquals(table, 2, before.getValue(table).size)

        migrated { db ->
            assertEquals(10, OrbitDatabase.VERSION)
            val raw = db.openHelper.writableDatabase
            assertEquals(10, raw.version)
            val after = snapshot { raw.query(it) }
            for ((part, rows) in before) assertEquals(part, rows, after[part])
        }
    }

    @Test fun theMigratedSchemaIsExactlyTheExportedV10() {
        assertEquals(newTables, entities(10).map { it.table() }.toSet() - entities(9).map { it.table() }.toSet())
        assertEquals(
            "v9 tables are the same in v10",
            entities(9).associate { it.table() to it.createStatements() },
            entities(10).filter { it.table() !in newTables }.associate { it.table() to it.createStatements() },
        )
        assertEquals(
            "the migration uses the exported SQL",
            entities(10).filter { it.table() in newTables }.flatMap { it.createStatements() }, V10_SQL,
        )
        create(9) { fillEveryV9Table() }
        create(10, freshName)
        val fresh = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(freshName).callback(object : SupportSQLiteOpenHelper.Callback(10) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build(),
        )
        try {
            migrated { db ->
                val raw = db.openHelper.writableDatabase
                for (table in entities(10).map { it.table() }) {
                    assertEquals(table, TableInfo.read(fresh.writableDatabase, table), TableInfo.read(raw, table))
                }
                val names = "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name"
                assertEquals(fresh.writableDatabase.query(names).allRows(), raw.query(names).allRows())
                assertEquals(
                    listOf(listOf("identity_hash = text " + schema(10).getString("identityHash"))),
                    raw.query("SELECT identity_hash FROM room_master_table WHERE id = 42").allRows(),
                )
            }
        } finally {
            fresh.close()
        }
    }

    @Test fun anUpgradeThatFailsPartwayLeavesV9AsItWas() {
        var before = emptyMap<String, List<List<String>>>()
        create(9) {
            fillEveryV9Table()
            before = snapshot { rawQuery(it, null) }
        }
        val failing = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                OrbitDatabase.MIGRATION_9_10.migrate(db)
                error("stopped partway")
            }
        }
        val db = open(failing)
        try {
            db.openHelper.writableDatabase
            fail("The upgrade should have failed")
        } catch (e: IllegalStateException) {
            assertEquals("stopped partway", e.message)
        } finally {
            db.close()
        }
        SQLiteDatabase.openDatabase(ctx.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { old ->
            assertEquals(9, old.version)
            assertEquals(before, snapshot { old.rawQuery(it, null) })
            for (table in newTables) {
                assertTrue(table, old.rawQuery("SELECT 1 FROM sqlite_master WHERE name = ?", arrayOf(table)).allRows().isEmpty())
            }
        }
        // The next start with the real upgrade works.
        migrated { assertEquals(before["samples"], snapshot { sql -> it.openHelper.writableDatabase.query(sql) }["samples"]) }
    }

    private fun SQLiteDatabase.coachMode(pregnant: Any) =
        execSQL("INSERT INTO coach_mode(id, pregnant, eatingDisorderHistory, updatedAtMs) VALUES (1, ?, 1, 5)", arrayOf(pregnant))

    private fun careAfterUpgrade(rows: SQLiteDatabase.() -> Unit): List<List<String>> {
        clean()
        create(9, rows = rows)
        return migrated { it.openHelper.writableDatabase.query("SELECT careMode, exerciseCleared FROM cycle_state").allRows() }
    }

    @Test fun protectionComesFromTheExistingAnswer() {
        val on = listOf(listOf("careMode = int 1", "exerciseCleared = int 0"))
        val off = listOf(listOf("careMode = int 0", "exerciseCleared = int 0"))
        assertEquals(on, careAfterUpgrade { coachMode(1) })
        assertEquals(off, careAfterUpgrade { coachMode(0) })
        assertEquals(off, careAfterUpgrade {})
        assertEquals("unreadable means protected", on, careAfterUpgrade { coachMode("?") })
    }

    @Test fun theRestOfTheNewStateStartsOffAndEmpty() {
        create(9) { coachMode(1) }
        migrated { db ->
            assertEquals(CycleStateEntity(careMode = true), db.cycleDao().rowNow().state)
            assertNull("no pregnancy has ended", db.cycleDao().rowNow().state!!.pregnancyEndedOn)
            val raw = db.openHelper.writableDatabase
            for (table in newTables - "cycle_state") assertEquals(table, emptyList<Any>(), raw.query("SELECT * FROM $table").allRows())
        }
    }

    @Test fun aV1DatabaseUpgradesAllTheWay() {
        create(1) { execSQL("INSERT INTO samples(metric, epochMs, value, source) VALUES ('HEART_RATE', 1000, 61.0, 'HISTORY')") }
        migrated { db ->
            assertEquals(10, db.openHelper.writableDatabase.version)
            assertEquals(61.0, db.sampleDao().latest("HEART_RATE")!!.value, 0.0)
            assertEquals(CycleStateEntity(), db.cycleDao().rowNow().state)
            assertNull(db.ringBatteryDao().latest())
        }
    }

    @Test fun ringBatteryStartsEmptyAndEveryFunctionWorks() {
        create(9) { fillEveryV9Table() }
        migrated { db ->
            val dao = db.ringBatteryDao()
            assertNull(dao.latest())
            assertEquals(emptyList<RingBatteryEntity>(), dao.since(0))
            for ((at, pct) in listOf(3_000L to 20, 1_000L to 80, 2_000L to 50)) dao.insert(RingBatteryEntity(at, pct))
            assertEquals(RingBatteryEntity(3_000, 20), dao.latest())
            assertEquals(listOf(RingBatteryEntity(2_000, 50), RingBatteryEntity(3_000, 20)), dao.since(2_000))
            dao.insert(RingBatteryEntity(3_000, 19)) // the same moment again: the newer reading replaces it
            assertEquals(RingBatteryEntity(3_000, 19), dao.latest())
            dao.deleteBefore(2_000)
            assertEquals(listOf(2_000L, 3_000L), dao.since(0).map { it.atMs })
            dao.clear()
            assertNull(dao.latest())
        }
    }
}
