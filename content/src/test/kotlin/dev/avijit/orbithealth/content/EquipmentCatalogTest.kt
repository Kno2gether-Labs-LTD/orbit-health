package dev.avijit.orbithealth.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EquipmentCatalogTest {
    private val cat = EquipmentCatalog.BUILT_IN

    @Test fun theBuiltInListIsCuratedAndKeepsTheCatalogueIds() {
        assertTrue(cat.items.size in 55..70)
        val old = setOf("none", "mat", "dumbbell", "barbell", "rack", "bench", "machine", "cable", "kettlebell", "band", "box", "pullup_bar", "bar", "ab_wheel", "jump_rope", "foam_roller", "rower", "bike")
        assertTrue((old - cat.ids).toString(), cat.ids.containsAll(old))
        assertTrue(cat.ids.containsAll(setOf("treadmill", "leg_press", "lat_pulldown", "trx", "battle_bars", "smith_machine")))
        for (e in cat.items) {
            assertTrue(e.id, EquipmentCatalog.EQUIPMENT_ID.matches(e.id))
            assertTrue(e.id, e.group in EquipmentCatalog.GROUPS)
            assertTrue(e.id, e.popularAt.all { it in setOf("gym", "home", "outdoor") })
        }
        assertEquals(EquipmentCatalog.GROUPS, cat.grouped().map { it.first })
    }

    @Test fun theResourceCopyMatchesTools() {
        val tools = File(System.getProperty("orbit.equipmentJson") ?: return)
        if (!tools.exists()) return
        assertEquals(tools.readText(), EquipmentCatalog::class.java.getResourceAsStream("/orbit/equipment.json")!!.bufferedReader().readText())
    }

    @Test fun searchMatchesNamesAndSynonyms() {
        assertEquals("kettlebell", cat.search("kettle").first().id)
        assertEquals("kettlebell", cat.search("KB").first().id)
        assertEquals("treadmill", cat.search("running machine").first().id)
        assertEquals("bike", cat.search("spin bike").first().id)
        assertEquals("cross_trainer", cat.search("elliptical").first().id)
        assertEquals("cable", cat.search("cable machine").first().id)
        assertTrue(cat.search("tread").any { it.id == "treadmill" })
        assertTrue(cat.search("zzqx").isEmpty())
        assertEquals(cat.items, cat.search("  "))
    }

    @Test fun popularChipsPerKind() {
        val home = cat.popular("home").map { it.id }
        assertTrue("treadmill" in home && "kettlebell" in home)
        assertTrue("leg_press" in cat.popular("gym").map { it.id })
        assertEquals(cat.popular("home"), cat.popular("HOTEL"))
        assertFalse("leg_press" in home)
    }

    @Test fun customItemsGetASlugAndAName() {
        assertEquals("custom:peloton_tread", EquipmentCatalog.customId("Peloton Tread+"))
        assertEquals("Peloton tread", cat.nameOf("custom:peloton_tread"))
        assertNull(EquipmentCatalog.customId("!!!"))
        val long = EquipmentCatalog.customId("a".repeat(80))!!
        assertTrue(long.length <= 40 && EquipmentCatalog.isCustom(long))
        assertTrue(cat.accepts("custom:sandbag_2"))
        assertFalse(cat.accepts("custom:Bad Slug"))
        assertFalse(cat.accepts("custom:"))
        assertFalse(cat.accepts("rocket"))
        assertEquals("treadmill", cat.exact("Running machine")?.id)
        assertNull(cat.exact("running"))
    }
}
