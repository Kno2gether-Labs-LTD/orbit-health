package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesShapingTest {
    private val catalog = Fixtures.catalog
    private fun ex(id: String): ExerciseDef = catalog.first { it.id == id }
    private val gym = Place("gym", "Gym", PlaceKind.GYM, Kit.FULL_GYM.gym)
    private fun item(id: String, sets: Int = 3, reps: String = "8-12", rest: Int = 90, load: Double? = null) =
        PlannedExercise(id, sets, reps, rest, load)
    private fun ctx(free: Set<String>, minutes: Int = 60, busy: Boolean = false, stations: Map<String, Int> = emptyMap()) =
        SessionContext(gym, free, minutes, busy, stations)
    private fun doable(e: ExerciseDef, free: Set<String>) = (free + Kit.ALWAYS).containsAll(e.equipment)

    // ---- places ----

    @Test fun placeKindToWhere() {
        assertEquals(Where.GYM, PlaceKind.GYM.where())
        assertEquals(Where.HOME, PlaceKind.HOME.where())
        assertEquals(Where.HOME, PlaceKind.HOTEL.where())
        assertEquals(Where.OUTDOOR, PlaceKind.OUTDOOR.where())
    }

    @Test fun kitUpgradesToTwoPlaces() {
        val kit = Kit(gym = setOf("barbell", "rack"), home = setOf("band"))
        val places = placesFromKit(kit)
        assertEquals(listOf("gym", "home"), places.map { it.id })
        assertEquals(Place("gym", "Gym", PlaceKind.GYM, setOf("barbell", "rack")), places[0])
        assertEquals(Place("home", "Home", PlaceKind.HOME, setOf("band")), places[1])
        assertEquals(45, places[0].usualMinutes)
        assertNull(places[0].usualHour)
        assertEquals(2, placesFromKit(Kit.NONE).size)
    }

    // ---- stations ----

    @Test fun stationOfDerivesLikeTheBuilder() {
        for (e in catalog) assertEquals(e.id, e.station, stationOf(e.copy(station = null)))
        assertEquals("smith", stationOf(ex("leg_press").copy(station = "smith")))
        assertEquals("leg_press", stationOf(ex("leg_press")))
        assertEquals("cable_stack", stationOf(ex("face_pull").copy(station = null)))
        assertEquals("rack", stationOf(ex("back_squat").copy(station = null)))
    }

    @Test fun machinesAndSetups() {
        assertTrue(isMachine(ex("leg_press")))
        assertTrue(isMachine(ex("seated_cable_row")))
        assertTrue(isMachine(ex("treadmill_walk")))
        assertFalse(isMachine(ex("db_bench_press")))
        assertFalse(isMachine(ex("push_up")))
        assertTrue(needsSetup(ex("db_bench_press")))
        assertTrue(needsSetup(ex("back_squat")))
        assertTrue(needsSetup(ex("band_row")))
        assertTrue(needsSetup(ex("kb_swing")))
        assertTrue(needsSetup(ex("step_up")))
        assertFalse(needsSetup(ex("push_up")))
        assertFalse(needsSetup(ex("leg_press")))
        assertFalse(needsSetup(ex("plank")))
    }

    @Test fun setupListNamesWhatToCollect() {
        assertEquals(listOf("2 × 12 kg dumbbells", "Bench"), setupList(item("db_bench_press", load = 12.0), ex("db_bench_press")))
        assertEquals(listOf("2 dumbbells", "Bench"), setupList(item("db_bench_press"), ex("db_bench_press")))
        assertEquals(listOf("2 × 7.5 kg dumbbells"), setupList(item("lateral_raise", load = 7.5), ex("lateral_raise")))
        assertEquals(listOf("Band"), setupList(item("band_row"), ex("band_row")))
        assertEquals(listOf("16 kg kettlebell"), setupList(item("kb_swing", load = 16.0), ex("kb_swing")))
        assertEquals(listOf("Barbell · 60 kg", "Rack"), setupList(item("back_squat", load = 60.0), ex("back_squat")))
        assertEquals(listOf("Box"), setupList(item("step_up"), ex("step_up")))
        assertEquals(emptyList<String>(), setupList(item("push_up"), ex("push_up")))
    }

    // ---- busy history ----

    private val zone = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-11-21T18:30:00Z")

    @Test fun busyStationsCountsAroundTheHourInTheLast28Days() {
        val history = listOf(
            BusyEvent("gym", "leg_press", Instant.parse("2026-11-20T18:05:00Z")),
            BusyEvent("gym", "leg_press", Instant.parse("2026-11-13T17:10:00Z")),
            BusyEvent("gym", "leg_press", Instant.parse("2026-11-06T19:55:00Z")),
            BusyEvent("gym", "leg_press", Instant.parse("2026-11-19T21:00:00Z")), // 21:00, outside ±1 h
            BusyEvent("gym", "leg_press", now.minus(29, ChronoUnit.DAYS)), // too old
            BusyEvent("other", "leg_press", Instant.parse("2026-11-20T18:05:00Z")), // another place
            BusyEvent("gym", "rack", Instant.parse("2026-11-20T18:15:00Z")),
        )
        assertEquals(mapOf("leg_press" to 3, "rack" to 1), busyStations(history, "gym", 18, now, zone))
        assertEquals(emptyMap<String, Int>(), busyStations(history, "gym", 8, now, zone))
    }

    @Test fun busyHourWrapsAroundMidnight() {
        val history = listOf(BusyEvent("gym", "rack", Instant.parse("2026-11-20T23:30:00Z")))
        assertEquals(mapOf("rack" to 1), busyStations(history, "gym", 0, now, zone))
    }

    @Test fun busyWhenTickedOrTwoEventsAtOneStation() {
        assertTrue(isBusy(ctx(emptySet(), busy = true)))
        assertTrue(isBusy(ctx(emptySet(), stations = mapOf("rack" to 2))))
        assertFalse(isBusy(ctx(emptySet(), stations = mapOf("rack" to 1, "bench" to 1))))
    }

    // ---- minutes ----

    @Test fun estimateMinutes() {
        // 3 × (45 s work + 60 s rest) = 315 s → 6 min, plus 1 min setup.
        assertEquals(7, estimateMinutes(item("bodyweight_squat", 3, "10", 60)))
        // 3 × (30 s hold + 45 s rest) = 225 s → 4 min + 1.
        assertEquals(5, estimateMinutes(item("plank", 3, "30s", 45)))
        assertEquals(3, estimateMinutes(item("box_breathing", 1, "120s", 0)))
    }

    // ---- equivalents and fillers ----

    @Test fun equivalentKeepsThePatternAndNeverGetsHarder() {
        val free = setOf("dumbbell", "bench")
        val e = equivalent("lat_pulldown", free, Limits.NONE, catalog)!!
        assertEquals("pull", e.pattern)
        assertTrue(doable(e, free))
        assertTrue(e.level <= ex("lat_pulldown").level)
        assertTrue(e.id != "lat_pulldown")
        val other = equivalent("lat_pulldown", free, Limits.NONE, catalog, exclude = setOf(e.id))!!
        assertTrue(other.id != e.id)
        assertNull(equivalent("leg_curl", emptySet(), Limits.NONE, catalog))
        assertNull(equivalent("nope", free, Limits.NONE, catalog))
    }

    @Test fun equivalentRespectsLimits() {
        val e = equivalent("back_squat", emptySet(), Limits(knees = true), catalog)!!
        assertTrue(e.kneeFriendly)
        assertEquals("squat", e.pattern)
    }

    @Test fun fillerIsGentleBodyweight() {
        val f = filler(catalog, Limits(knees = true, back = true, wrists = true, noJumping = true))!!
        assertTrue(Kit.ALWAYS.containsAll(f.equipment))
        assertEquals(Impact.LOW, f.impact)
        assertTrue(f.kneeFriendly && f.backFriendly && f.wristFriendly)
        assertEquals("mobility", f.category)
        assertNull(filler(emptyList(), Limits.NONE))
    }

    // ---- shaping (Review Focus 3) ----

    private val upper = SessionPlan(
        "s1", "Upper A", 1, Where.GYM,
        listOf(item("bb_bench_press", 4, "5-8", 120, 60.0), item("lat_pulldown", 4, "5-8", 120, 50.0),
            item("db_shoulder_press", 3, "8-12", 90, 14.0), item("seated_cable_row", 3, "8-12", 90), item("leg_curl", 3, "10-15", 60)),
    )

    @Test fun nothingFreeAndThirtyMinutesStillGivesThreeDoableExercises() {
        val shaped = shapeSession(upper, ctx(emptySet(), minutes = 30), Limits.NONE, catalog)
        val doableItems = shaped.plan.items.filter { doable(ex(it.exerciseId), emptySet()) }
        assertTrue(shaped.plan.items.toString(), doableItems.size >= 3)
        assertTrue(shaped.minutes <= 30)
        assertEquals(doableItems.sumOf { estimateMinutes(it) }, shaped.minutes)
        // Swaps are bodyweight moves of the same pattern.
        for ((from, to) in shaped.swapped) {
            assertEquals(ex(from).pattern, ex(to).pattern)
            assertTrue(Kit.ALWAYS.containsAll(ex(to).equipment))
        }
        assertTrue("bb_bench_press" in shaped.swapped)
        // Leg curl has no bodyweight equivalent: kept at the end for "do later", never silently dropped.
        assertEquals("leg_curl", shaped.plan.items.last().exerciseId)
        assertFalse("leg_curl" in shaped.dropped)
        assertFalse("leg_curl" in shaped.swapped)
    }

    @Test fun anEmptyishSessionIsFilledToThree() {
        val tiny = SessionPlan("s", "Tiny", 1, Where.GYM, listOf(item("leg_press")))
        val shaped = shapeSession(tiny, ctx(emptySet(), minutes = 30), Limits.NONE, catalog)
        val doableItems = shaped.plan.items.filter { doable(ex(it.exerciseId), emptySet()) }
        assertTrue(doableItems.size >= 3)
        assertEquals(doableItems.size, doableItems.map { it.exerciseId }.toSet().size)
        val empty = shapeSession(tiny.copy(items = emptyList()), ctx(emptySet(), minutes = 30), Limits.NONE, catalog)
        assertTrue(empty.plan.items.size >= 3)
    }

    @Test fun everythingFreeAndEnoughTimeChangesNothing() {
        val shaped = shapeSession(upper, ctx(Kit.FULL_GYM.gym, minutes = 120), Limits.NONE, catalog)
        assertEquals(upper, shaped.plan)
        assertEquals(emptyMap<String, String>(), shaped.swapped)
        assertEquals(emptyList<String>(), shaped.dropped)
        assertEquals(upper.items.sumOf { estimateMinutes(it) }, shaped.minutes)
    }

    @Test fun shortTimeTrimsTheLastItemsFirst() {
        val shaped = shapeSession(upper, ctx(Kit.FULL_GYM.gym, minutes = 45), Limits.NONE, catalog)
        assertTrue(shaped.minutes <= 45)
        assertTrue(shaped.dropped.isNotEmpty())
        assertEquals(upper.items.map { it.exerciseId }.takeLast(shaped.dropped.size).reversed(), shaped.dropped)
        assertEquals(upper.items.map { it.exerciseId }.take(shaped.plan.items.size), shaped.plan.items.map { it.exerciseId })
        assertTrue(shaped.plan.items.size >= 3)
    }

    @Test fun swapsOnlyWhatIsNotFree() {
        val free = Kit.FULL_GYM.gym - "machine"
        val shaped = shapeSession(upper, ctx(free, minutes = 120), Limits.NONE, catalog)
        assertEquals(setOf("lat_pulldown", "leg_curl").filter { equivalent(it, free, Limits.NONE, catalog) != null }.toSet(), shaped.swapped.keys)
        val swappedTo = shaped.swapped.getValue("lat_pulldown")
        assertTrue(doable(ex(swappedTo), free))
        assertEquals(shaped.plan.items[1].exerciseId, swappedTo)
        assertNull(shaped.plan.items[1].loadKg)
    }

    @Test fun busyDayGroupsStationsAndPutsContendedOnesLast() {
        val plan = SessionPlan(
            "s", "Mixed", 1, Where.GYM,
            listOf(item("leg_press"), item("db_bench_press"), item("push_up"), item("db_row"), item("lat_pulldown")),
        )
        val shaped = shapeSession(plan, ctx(Kit.FULL_GYM.gym, minutes = 120, stations = mapOf("leg_press" to 3, "lat_pulldown" to 1)), Limits.NONE, catalog)
        val stations = shaped.plan.items.map { stationOf(ex(it.exerciseId)) }
        assertEquals(listOf("bench", "bench", "free", "lat_pulldown", "leg_press"), stations)
        // Not busy: the order stays.
        val calm = shapeSession(plan, ctx(Kit.FULL_GYM.gym, minutes = 120), Limits.NONE, catalog)
        assertEquals(plan.items, calm.plan.items)
    }

    @Test fun shapingWithSyntheticPatternWithoutEquivalent() {
        val cat = listOf(
            Fixtures.ex("sled_push", "sled", equipment = setOf("machine")),
            Fixtures.ex("squat_a", "squat"),
            Fixtures.ex("hinge_a", "hinge"),
            Fixtures.ex("stretch_a", "mobility", category = "mobility"),
            Fixtures.ex("hard_squat", "squat", level = Level.ADVANCED),
        )
        val plan = SessionPlan("s", "S", 1, Where.GYM, listOf(item("sled_push"), item("squat_a")))
        val shaped = shapeSession(plan, ctx(emptySet(), minutes = 30), Limits.NONE, cat)
        assertEquals("sled_push", shaped.plan.items.last().exerciseId)
        assertEquals(4, shaped.plan.items.size)
        assertNotNull(shaped.plan.items.firstOrNull { it.exerciseId == "stretch_a" || it.exerciseId == "hinge_a" })
    }
}
