package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.ExerciseDef
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable

/** What kind of place a saved place is. Wire = name, matching `SessionContextDto.placeKind`. */
@Serializable
enum class PlaceKind { GYM, HOME, OUTDOOR, HOTEL }

/**
 * A saved place: its own copy of the kit (catalogue equipment names, as in [Kit]), and when and for how long the
 * user usually trains there ([usualHour] 0..23 local, null: not known yet).
 */
@Serializable
data class Place(
    val id: String,
    val name: String,
    val kind: PlaceKind,
    val kit: Set<String>,
    val usualHour: Int? = null,
    val usualMinutes: Int = 45,
)

/** The catalogue location a place trains as: a hotel is treated like home. */
fun PlaceKind.where(): Where = when (this) {
    PlaceKind.GYM -> Where.GYM
    PlaceKind.HOME, PlaceKind.HOTEL -> Where.HOME
    PlaceKind.OUTDOOR -> Where.OUTDOOR
}

/** The 0.8 upgrade: `Kit(gym, home)` becomes the places "gym" (Gym) and "home" (Home). */
fun placesFromKit(kit: Kit): List<Place> = listOf(
    Place("gym", "Gym", PlaceKind.GYM, kit.gym),
    Place("home", "Home", PlaceKind.HOME, kit.home),
)

// ---- stations ----

/** Machine stations named by id keyword (the pack builder's list, tools/build_content_pack.py). */
private val MACHINE_KEYWORDS = listOf("leg_press", "leg_curl", "leg_extension", "lat_pulldown", "chest_press", "seated_row")
const val CABLE_STACK = "cable_stack"
const val FREE_STATION = "free"

/**
 * Where in a gym [ex] is done: the pack's [ExerciseDef.station], else the builder's derivation. Machine or cable
 * equipment: a keyword station from the id, then "cable_stack" for cables, else "machine:<id>"; a barbell with a
 * rack: "rack"; a bench: "bench"; anything else: "free".
 */
fun stationOf(ex: ExerciseDef): String {
    ex.station?.let { return it }
    val eq = ex.equipment
    if ("machine" in eq || "cable" in eq) {
        MACHINE_KEYWORDS.firstOrNull { it in ex.id }?.let { return it }
        return if ("cable" in eq || "cable_" in ex.id) CABLE_STACK else "machine:${ex.id}"
    }
    if ("barbell" in eq && "rack" in eq) return "rack"
    if ("bench" in eq) return "bench"
    return FREE_STATION
}

/** Whether [ex] is done at a machine or cable stack ("Head to the …" + settings + Machine busy). */
fun isMachine(ex: ExerciseDef): Boolean {
    val s = stationOf(ex)
    return s in MACHINE_KEYWORDS || s == CABLE_STACK || s.startsWith("machine:") || "machine" in ex.equipment || "cable" in ex.equipment
}

/** Kit the player's Set up step lists, in the order it is collected. */
private val SETUP_KIT = listOf("dumbbell", "barbell", "plates", "kettlebell", "rack", "bench", "box", "band")

/** Whether [ex] needs a Set up step before Ready: free weights, a bench, box, band, kettlebell or barbell. */
fun needsSetup(ex: ExerciseDef): Boolean = !isMachine(ex) && ex.equipment.any { it in SETUP_KIT }

/** What to collect for [item] of [ex], e.g. "2 × 12 kg dumbbells", "Bench", "Band". Empty when nothing is needed. */
fun setupList(item: PlannedExercise, ex: ExerciseDef): List<String> {
    if (isMachine(ex)) return emptyList()
    val kg = item.loadKg?.takeIf { it > 0 }?.let(::formatKg)
    return SETUP_KIT.filter { it in ex.equipment }.map { k ->
        when (k) {
            "dumbbell" -> if (kg != null) "2 × $kg kg dumbbells" else "2 dumbbells"
            "barbell" -> if (kg != null) "Barbell · $kg kg" else "Barbell"
            "kettlebell" -> if (kg != null) "$kg kg kettlebell" else "Kettlebell"
            else -> k.replaceFirstChar { it.uppercase() }
        }
    }
}

private fun formatKg(kg: Double): String = if (kg % 1.0 == 0.0) kg.toLong().toString() else kg.toString()

// ---- busy history ----

/** The user tapped Machine busy at [station] of place [placeId]. */
data class BusyEvent(val placeId: String, val station: String, val at: Instant)

/**
 * Today's pre-session answers: the [place], what kit is [freeKit] today, the [minutes] available, whether the user
 * ticked "Gym is busy" ([busy]) and the [busyStations] history from [busyStations].
 */
data class SessionContext(val place: Place, val freeKit: Set<String>, val minutes: Int, val busy: Boolean, val busyStations: Map<String, Int>)

/** How far back busy history counts. */
const val BUSY_HISTORY_DAYS = 28L

/**
 * Busy events per station at [placeId] in the last 28 days before [now] whose local hour (in [zone]) is within one
 * hour of [hour] (wrapping at midnight).
 */
fun busyStations(history: List<BusyEvent>, placeId: String, hour: Int, now: Instant, zone: ZoneId): Map<String, Int> {
    val since = now.minus(BUSY_HISTORY_DAYS, ChronoUnit.DAYS)
    return history.asSequence()
        .filter { it.placeId == placeId && it.at >= since && it.at <= now }
        .filter { val h = it.at.atZone(zone).hour; val d = Math.floorMod(h - hour, 24); d <= 1 || d >= 23 }
        .groupingBy { it.station }.eachCount()
        .toSortedMap()
}

/** A busy day: the user said so, or some station was busy at least twice around this hour lately. */
fun isBusy(ctx: SessionContext): Boolean = ctx.busy || ctx.busyStations.values.any { it >= 2 }
