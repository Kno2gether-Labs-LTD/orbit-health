package dev.avijit.orbithealth.coach.engine

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateKitTest {
    private val today = LocalDate.of(2026, 11, 23)
    private fun check(p: Proposal) = validate(p, Fixtures.catalog, Kit.NONE, Limits.NONE, null, today)
    private fun kit(add: List<String> = emptyList(), remove: List<String> = emptyList(), placeId: String? = null, kind: PlaceKind = PlaceKind.HOME) =
        UpdateKit("k1", "Add Treadmill to Home?", placeId, kind, add, remove)

    @Test fun roundTripsAndIsAlwaysBig() {
        val p = kit(listOf("treadmill", "custom:peloton"), listOf("band"), "home")
        val json = EngineJson.encodeToString(Proposal.serializer(), p)
        assertTrue(json, "\"kind\":\"update_kit\"" in json && "\"placeKind\":\"HOME\"" in json)
        assertEquals(p, decodeProposal(json))
        assertEquals(kit(listOf("kettlebell")), decodeProposal("""{"kind":"update_kit","id":"k1","summary":"Add Treadmill to Home?","placeKind":"HOME","add":["kettlebell"]}"""))
        assertTrue(isBig(p, null))
        val prog = Program("p", "t", "T", today, 4, emptyList(), 1)
        assertSame(prog, apply(prog, p))
    }

    @Test fun validatesIds() {
        assertTrue(check(kit(listOf("treadmill", "kettlebell", "custom:peloton_tread"))).ok)
        assertTrue(check(kit(remove = listOf("dumbbell"))).ok)
        // Duplicates are folded.
        assertEquals(listOf("treadmill"), ((check(kit(listOf("treadmill", "treadmill"))) as ValidationResult.Valid).proposal as UpdateKit).add)
        assertTrue(!check(kit()).ok)
        assertTrue(!check(kit(listOf("rocket_ship"))).ok)
        assertTrue(!check(kit(listOf("custom:Bad Slug"))).ok)
        assertTrue(!check(kit(listOf("custom:" + "a".repeat(40)))).ok)
        assertTrue(!check(kit(listOf("band"), listOf("band"))).ok)
        assertTrue(!check(kit((1..21).map { "custom:item$it" })).ok)
        assertTrue(check(kit((1..20).map { "custom:item$it" })).ok)
        assertTrue(!check(kit(listOf("band"), placeId = "../x")).ok)
        // A pack's own equipment list counts too.
        assertTrue(validate(kit(listOf("vibration_plate")), Fixtures.catalog, Kit.NONE, Limits.NONE, null, today, setOf("vibration_plate")).ok)
    }

    private val places = listOf(
        Place("gym", "Gym", PlaceKind.GYM, setOf("dumbbell")),
        Place("home", "Home", PlaceKind.HOME, setOf("band")),
        Place("flat", "Flat", PlaceKind.HOME, setOf("mat")),
    )

    @Test fun appliesToTheNamedPlaceElseTheFirstOfItsKindElseANewOne() {
        val a = applyKitUpdate(places, kit(listOf("treadmill"), listOf("band")), { "new1" }, { "Home" })
        assertEquals(setOf("treadmill"), a.after.kit)
        assertEquals("home", a.after.id)
        assertEquals(places[1], a.before)
        assertEquals(3, a.places.size)

        val b = applyKitUpdate(places, kit(listOf("kettlebell"), placeId = "flat"), { "new1" }, { "Home" })
        assertEquals(setOf("mat", "kettlebell"), b.places.single { it.id == "flat" }.kit)

        val c = applyKitUpdate(places, kit(listOf("bar"), kind = PlaceKind.OUTDOOR), { "new1" }, { "Outdoors" })
        assertNull(c.before)
        assertEquals(Place("new1", "Outdoors", PlaceKind.OUTDOOR, setOf("bar")), c.after)
        assertEquals(4, c.places.size)
    }

    @Test fun aPlaceIdMustNameAStoredPlaceOfThatKind() {
        assertEquals("unknown place", kitTargetProblem(places, kit(listOf("band"), placeId = "nowhere")))
        assertTrue(kitTargetProblem(places, kit(listOf("band"), placeId = "gym", kind = PlaceKind.HOME))!!.contains("GYM"))
        assertNull(kitTargetProblem(places, kit(listOf("band"), placeId = "flat")))
        assertNull(kitTargetProblem(places, kit(listOf("band"), kind = PlaceKind.HOTEL)))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { applyKitUpdate(places, kit(listOf("band"), placeId = "gym"), { "x" }, { "Home" }) }
        // The card's target is exactly the place apply changes.
        for (p in listOf(kit(listOf("bar")), kit(listOf("bar"), placeId = "flat"), kit(listOf("bar"), kind = PlaceKind.GYM))) {
            val target = kitTarget(places, p)!!
            val r = applyKitUpdate(places, p, { "x" }, { "?" })
            assertEquals(target.id, r.after.id)
            assertEquals(places.filter { it.id != target.id }, r.places.filter { it.id != target.id })
        }
        assertNull(kitTarget(places, kit(listOf("bar"), kind = PlaceKind.OUTDOOR)))
    }

    @Test fun undoRestoresTheKitOrRemovesACreatedPlace() {
        val a = applyKitUpdate(places, kit(listOf("treadmill")), { "new1" }, { "Home" })
        val renamed = a.after.copy(name = "My flat")
        assertEquals(renamed.copy(kit = setOf("band")), undoKitUpdate(renamed, a.before))
        assertNull(undoKitUpdate(a.after, null))
    }
}
