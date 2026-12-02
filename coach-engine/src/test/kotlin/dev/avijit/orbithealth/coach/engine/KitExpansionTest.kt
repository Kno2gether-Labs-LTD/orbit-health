package dev.avijit.orbithealth.coach.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KitExpansionTest {
    private val catalog = Fixtures.catalog
    private fun ex(id: String) = catalog.first { it.id == id }
    private fun at(where: Where, kit: Set<String>) = eligible(catalog, where, if (where == Where.GYM) Kit(gym = kit) else Kit(home = kit), Limits.NONE).map { it.id }

    @Test fun aSpecificMachineCountsAsMachine() {
        assertEquals(setOf("leg_press", "machine"), kitExpands(setOf("leg_press")))
        assertEquals(setOf("adjustable_dumbbells", "dumbbell"), kitExpands(setOf("adjustable_dumbbells")))
        assertEquals(setOf("dumbbell"), kitExpands(setOf("dumbbell")))
        assertTrue("leg_press" in at(Where.GYM, setOf("leg_press")))
        assertTrue("lat_pulldown" in at(Where.GYM, setOf("lat_pulldown")))
        assertFalse("leg_press" in at(Where.GYM, setOf("dumbbell")))
    }

    @Test fun adjustableDumbbellsUnlockDumbbellWorkAtHome() {
        val home = at(Where.HOME, setOf("adjustable_dumbbells"))
        assertTrue(catalog.filter { it.equipment == setOf("dumbbell") && "home" in it.locations }.all { it.id in home })
    }

    @Test fun aCardioMachineUnlocksItsStation() {
        assertTrue(hasKitFor(ex("treadmill_walk"), setOf("treadmill")))
        assertTrue(hasKitFor(ex("rowing_machine"), setOf("rower")))
        assertTrue(hasKitFor(ex("stationary_bike"), setOf("bike")))
        assertTrue("stationary_bike" in at(Where.HOME, setOf("bike")))
        // A treadmill is not a leg press.
        assertFalse(hasKitFor(ex("leg_press"), setOf("treadmill")))
        assertFalse(hasKitFor(ex("treadmill_walk"), setOf("rower")))
    }

    @Test fun customItemsAreIgnoredByEligibility() {
        assertEquals(emptySet<String>(), kitExpands(setOf("custom:peloton")))
        assertEquals(at(Where.HOME, emptySet()), at(Where.HOME, setOf("custom:peloton", "custom:machine")))
    }

    @Test fun theOldKitStillWorks() {
        val old = at(Where.GYM, Kit.FULL_GYM.gym)
        assertTrue(old.containsAll(listOf("leg_press", "back_squat", "cable_tricep_pushdown", "treadmill_walk")))
    }

    @Test fun exerciseCountsForThePicker() {
        assertTrue(exercisesAddedBy("kettlebell", emptySet(), catalog, Where.HOME, Limits.NONE) >= 2)
        // Already covered by the rest of the kit: nothing more.
        assertEquals(0, exercisesAddedBy("adjustable_dumbbells", setOf("dumbbell"), catalog, Where.HOME, Limits.NONE))
        // Nothing in the catalogue uses it yet.
        assertEquals(0, exercisesAddedBy("sled", emptySet(), catalog, Where.GYM, Limits.NONE))
        assertEquals(0, exercisesAddedBy("custom:peloton", emptySet(), catalog, Where.HOME, Limits.NONE))
        // A selected item counts what it brings too.
        assertEquals(exercisesAddedBy("kettlebell", emptySet(), catalog, Where.HOME, Limits.NONE), exercisesAddedBy("kettlebell", setOf("kettlebell"), catalog, Where.HOME, Limits.NONE))
    }

    @Test fun placesGiveTheProgrammeKit() {
        val places = listOf(
            Place("h", "Hotel", PlaceKind.HOTEL, setOf("band")),
            Place("g", "City", PlaceKind.GYM, setOf("leg_press")),
            Place("o", "Park", PlaceKind.OUTDOOR, setOf("bar")),
        )
        assertEquals(Kit(gym = setOf("leg_press"), home = setOf("band")), kitFromPlaces(places, Kit.NONE))
        assertEquals(Kit(gym = setOf("x"), home = setOf("bar")), kitFromPlaces(places.drop(1).drop(1), Kit(gym = setOf("x"))))
    }
}
