package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.EquipmentCatalog
import dev.avijit.orbithealth.content.ExerciseDef

/*
 * The picker's specific kit and what it means for eligibility. The catalogue names equipment broadly ("machine",
 * "cable", "dumbbell"); the picker offers specific items ("leg_press", "adjustable_dumbbells", "treadmill"). A
 * specific gym machine counts as "machine"; a machine or cardio item also unlocks the exercises done at its station
 * (leg_press → the "leg_press" station, treadmill → "machine:treadmill_walk"). Custom items (`custom:<slug>`) mean
 * nothing here: they are shown and sent to the brain only.
 */

/** Specific gym machines: each counts as the catalogue's "machine". */
val SPECIFIC_MACHINES: Set<String> = setOf(
    "leg_press", "leg_curl", "leg_extension", "lat_pulldown", "chest_press", "seated_row", "pec_deck", "hack_squat",
    "smith_machine", "shoulder_press_machine",
)

/** Other items that count as catalogue equipment. */
private val ALIASES: Map<String, Set<String>> = SPECIFIC_MACHINES.associateWith { setOf("machine") } + mapOf(
    "adjustable_dumbbells" to setOf("dumbbell"),
    "smith_machine" to setOf("machine", "bar"),
    "rings" to setOf("bar"),
    "trx" to setOf("bar"),
)

/** Stations an item unlocks beyond its own id (cardio machines are named by the exercise in the catalogue). */
private val STATIONS: Map<String, Set<String>> = mapOf(
    "treadmill" to setOf("machine:treadmill_walk", "machine:treadmill"),
    "rower" to setOf("machine:rowing_machine", "machine:rower"),
    "bike" to setOf("machine:stationary_bike", "machine:bike"),
    "assault_bike" to setOf("machine:stationary_bike", "machine:assault_bike"),
    "cable" to setOf(CABLE_STACK),
)

/** [kit] plus what its specific items count as ("leg_press" → also "machine"). Custom items are dropped. */
fun kitExpands(kit: Set<String>): Set<String> {
    val out = LinkedHashSet<String>()
    for (k in kit) {
        if (EquipmentCatalog.isCustom(k)) continue
        out += k
        ALIASES[k]?.let { out += it }
    }
    return out
}

/** The stations [kit] unlocks: each specific machine's own ("leg_press"), "machine:<id>" and cardio stations. */
fun kitStations(kit: Set<String>): Set<String> {
    val out = LinkedHashSet<String>()
    for (k in kit) {
        if (EquipmentCatalog.isCustom(k)) continue
        if (k in SPECIFIC_MACHINES) out += k
        out += "machine:$k"
        STATIONS[k]?.let { out += it }
    }
    return out
}

/** Equipment a station's own machine stands for, so ticking the machine is enough for exercises done there. */
private val STATION_KIT = setOf("machine", "cable")

/**
 * Whether [kit] (plus bodyweight and a mat) covers [ex]: every piece of its equipment, after [kitExpands]; or its
 * station is one [kit] unlocks ([kitStations]) and the rest of its equipment (bar the machine or cable itself) is there.
 */
fun hasKitFor(ex: ExerciseDef, kit: Set<String>): Boolean = covers(ex, kitExpands(kit) + Kit.ALWAYS, kitStations(kit))

private fun covers(ex: ExerciseDef, have: Set<String>, stations: Set<String>): Boolean {
    if (have.containsAll(ex.equipment)) return true
    if (stations.isEmpty() || stationOf(ex) !in stations) return false
    return have.containsAll(ex.equipment - STATION_KIT)
}

/**
 * For the kit picker: how many more of [catalog]'s exercises are doable at [where] (with [limits]) with [item] than
 * without it, given the rest of [kit]. 0 for an item no exercise uses yet ("Coach will know").
 */
fun exercisesAddedBy(item: String, kit: Set<String>, catalog: List<ExerciseDef>, where: Where, limits: Limits): Int =
    exercisesAddedBy(listOf(item), kit, catalog, where, limits).getValue(item)

/** [exercisesAddedBy] for each of [items] at once (the picker precomputes its whole list with this). */
fun exercisesAddedBy(items: Collection<String>, kit: Set<String>, catalog: List<ExerciseDef>, where: Where, limits: Limits): Map<String, Int> {
    val pool = catalog.filter { where.wire in it.locations && suits(it, limits) }
    return items.associateWith { item ->
        if (EquipmentCatalog.isCustom(item)) return@associateWith 0
        val without = kit - item
        val with = kit + item
        val haveW = kitExpands(with) + Kit.ALWAYS
        val stW = kitStations(with)
        val haveO = kitExpands(without) + Kit.ALWAYS
        val stO = kitStations(without)
        pool.count { covers(it, haveW, stW) && !covers(it, haveO, stO) }
    }
}

/**
 * The kit the programme builder sees from saved places: the first gym's kit, and the first home's (else hotel's,
 * else outdoor's). A kind with no place keeps [fallback]'s kit.
 */
fun kitFromPlaces(places: List<Place>, fallback: Kit): Kit {
    val gym = places.firstOrNull { it.kind == PlaceKind.GYM }?.kit ?: fallback.gym
    val home = (places.firstOrNull { it.kind == PlaceKind.HOME } ?: places.firstOrNull { it.kind == PlaceKind.HOTEL }
        ?: places.firstOrNull { it.kind == PlaceKind.OUTDOOR })?.kit ?: fallback.home
    return Kit(gym, home)
}
