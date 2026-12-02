package dev.avijit.orbithealth.data

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v9 was never released, so it is edited in place: MIGRATION_8_9 must create exactly what the exported v9 schema
 * (9.json) has beyond v8, statement for statement, or an upgraded phone and a fresh install would differ.
 */
@RunWith(RobolectricTestRunner::class)
class V9SchemaTest {
    private fun schema(version: Int) = JSONObject(File("schemas/dev.avijit.orbithealth.data.OrbitDatabase/$version.json").readText())
        .getJSONObject("database")

    private fun tables(version: Int): Map<String, List<String>> {
        val entities = schema(version).getJSONArray("entities")
        return (0 until entities.length()).associate { i ->
            val e = entities.getJSONObject(i)
            val table = e.getString("tableName")
            val sql = mutableListOf(e.getString("createSql").replace("\${TABLE_NAME}", table))
            val indices = e.optJSONArray("indices")
            if (indices != null) for (j in 0 until indices.length()) {
                sql += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
            }
            table to sql
        }
    }

    @Test fun migration8To9IsExactlyTheV9SchemaBeyondV8() {
        val v8 = tables(8)
        val v9 = tables(9)
        val added = v9.filterKeys { it !in v8 }
        assertEquals(added.values.flatten().toSet(), V9_SQL.toSet())
        assertEquals(V9_SQL.size, V9_SQL.toSet().size)
        // Every v8 table is unchanged in v9.
        for ((t, sql) in v8) assertEquals(t, sql, v9[t])
    }

    @Test fun theModesAndPlacesTablesAreInV9() {
        val v9 = tables(9)
        for (t in listOf("coach_mode", "places", "machine_settings", "busy_events", "proofs", "insight_events", "diet_prefs")) {
            assertTrue("$t missing from 9.json", t in v9)
        }
        assertTrue(v9.getValue("checkins").first().contains("`feeling` TEXT"))
        assertTrue(v9.getValue("checkins").first().contains("`pain` INTEGER NOT NULL"))
    }
}
