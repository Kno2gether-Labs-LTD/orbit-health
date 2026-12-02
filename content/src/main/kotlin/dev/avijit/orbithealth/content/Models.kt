package dev.avijit.orbithealth.content

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Which athlete a loop or still shows. Wire names match the exercise library's file names (`<id>__female.mp4`). */
@Serializable
enum class Gender {
    @SerialName("female") FEMALE,
    @SerialName("male") MALE,
}

@Serializable
enum class Level {
    @SerialName("beginner") BEGINNER,
    @SerialName("intermediate") INTERMEDIATE,
    @SerialName("advanced") ADVANCED,
}

@Serializable
enum class Impact {
    @SerialName("low") LOW,
    @SerialName("high") HIGH,
}

/**
 * One athlete's media for an exercise, as paths relative to the pack root (`media/<id>__<gender>.mp4`).
 * [bytes] and [sha256] describe the [loop] (0 and "" when there is no loop yet); [stillBytes] and [stillSha256]
 * describe the [still]. A missing loop is normal while the library grows: the app shows the still.
 */
@Serializable
data class MediaRef(
    val loop: String?,
    val still: String,
    val bytes: Long,
    val sha256: String,
    val stillBytes: Long = 0,
    val stillSha256: String = "",
)

/**
 * A catalogue exercise with the tags the coach engine selects by. [equipment] uses the library's names ("none",
 * "mat", "dumbbell", …); [locations] are "gym", "home", "outdoor". [media] may lack a gender (or be empty).
 * [station] is where in a gym it is done ("leg_press", "cable_stack", "machine:<id>", "rack", "bench", or "free" for
 * anywhere); packs without it are fine (null: the coach engine derives it from the id and equipment).
 */
@Serializable
data class ExerciseDef(
    val id: String,
    val name: String,
    val category: String,
    val pattern: String,
    val muscles: List<String>,
    val equipment: Set<String>,
    val locations: Set<String>,
    val level: Level,
    val impact: Impact,
    val kneeFriendly: Boolean,
    val backFriendly: Boolean,
    val wristFriendly: Boolean,
    val cues: List<String>,
    val media: Map<Gender, MediaRef>,
    val station: String? = null,
)

/** One slot of a session: any eligible exercise of [pattern]; [reps] is "8-12", "10" or a hold such as "30s". */
@Serializable
data class Slot(val pattern: String, val sets: Int, val reps: String, val restSec: Int)

@Serializable
data class SessionTemplate(val name: String, val slots: List<Slot>)

/** A programme shape; the coach engine fills its slots from the user's eligible exercises. */
@Serializable
data class ProgramTemplate(
    val id: String,
    val name: String,
    val goal: String,
    val weeks: Int,
    val minDays: Int,
    val maxDays: Int,
    val sessions: List<SessionTemplate>,
)

/**
 * A meal idea for the meal plan. [meal] is "breakfast", "lunch", "dinner" or "snack". Values are estimates.
 * Optional: [portionGrams] is the portion the plan names (Commander portion proof only fires when it is set); [diet]
 * adds diet tags ("vegan", "no_beef", …) to [tags] for the meal filters. Packs without them are fine.
 */
@Serializable
data class MealTemplate(
    val id: String,
    val name: String,
    val meal: String,
    val kcal: Int,
    val proteinG: Int,
    val carbsG: Int,
    val fatG: Int,
    val tags: Set<String>,
    val prepMin: Int,
    val portionGrams: Int? = null,
    val diet: Set<String> = emptySet(),
)

/** A device card for pairing and the Devices hub. [tier]: 1 partner/open, 2 Orbit-branded, 3 premium via Health Connect. */
@Serializable
data class StorefrontItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val deviceKind: String,
    val url: String,
    val tier: Int,
)

/**
 * One piece of kit the user can tick for a place. [id] matches the catalogue's equipment names where one exists
 * ("dumbbell", "kettlebell", …); [group] is the picker's heading ("Free weights", "Machines", "Cardio",
 * "Bodyweight & bars", "Small kit", "Recovery"); [synonyms] are other words people search with ("kb", "running
 * machine"); [popularAt] the place kinds it is offered as a quick chip at ("gym", "home", "outdoor"); [order] sorts it.
 */
@Serializable
data class EquipmentDef(
    val id: String,
    val name: String,
    val group: String,
    val synonyms: List<String> = emptyList(),
    val popularAt: Set<String> = emptySet(),
    val order: Int = 0,
)

/** One timed part of a cardio programme: [speedKmh] for [durationSec], named by [label] ("Brisk"). */
@Serializable
data class CardioSegment(val durationSec: Int, val speedKmh: Double, val label: String)

/**
 * A guided cardio programme: timed [segments] the player suggests one at a time ("Next: 4.5 km/h · Brisk", Accept or
 * Stay; never changed by itself). [kind] is the machine ("treadmill"); [minutes] is the segments' total, rounded.
 */
@Serializable
data class CardioProgramme(
    val id: String,
    val name: String,
    val kind: String,
    val segments: List<CardioSegment>,
    val minutes: Int,
) {
    val totalSec: Int get() = segments.sumOf { it.durationSec }

    /** A safe id and name, 1..60 segments of 10 s to 1 h each at 0.5..25 km/h, and [minutes] matching them. */
    fun isValid(): Boolean =
        ID.matches(id) && name.isNotBlank() && name.length <= 60 && kind in KINDS && segments.size in 1..60 &&
            segments.all { it.durationSec in 10..3600 && it.speedKmh.isFinite() && it.speedKmh in 0.5..25.0 && it.label.isNotBlank() && it.label.length <= 24 } &&
            minutesOf(totalSec) == minutes

    companion object {
        const val TREADMILL = "treadmill"

        /** Whole minutes, a half minute rounding up: `(sec + 30) / 60`, exactly as tools/build_content_pack.py does. */
        fun minutesOf(totalSec: Int): Int = (totalSec + 30) / 60
        val KINDS = setOf(TREADMILL)
        private val ID = Regex("[a-z0-9_]{1,64}")
    }
}

/** A versioned content pack (`manifest.json`). Newer [version] wins. */
@Serializable
data class ContentPack(
    val version: Int,
    val createdAt: String,
    val exercises: List<ExerciseDef>,
    val programs: List<ProgramTemplate>,
    val meals: List<MealTemplate>,
    val storefront: List<StorefrontItem>,
    /** The equipment catalogue for the kit pickers; packs without one are fine (the app uses the starter's). */
    val equipment: List<EquipmentDef> = emptyList(),
    /** Guided cardio programmes (treadmill first); packs without them are fine. */
    val cardioProgrammes: List<CardioProgramme> = emptyList(),
) {
    fun exercise(id: String): ExerciseDef? = exercises.firstOrNull { it.id == id }

    /** The valid cardio programmes of [kind], in pack order (an invalid one is never offered). */
    fun cardio(kind: String): List<CardioProgramme> = cardioProgrammes.filter { it.kind == kind && it.isValid() }

    companion object {
        /** Parses a manifest; unknown fields are ignored so older apps read newer packs. */
        fun parse(text: String): ContentPack = ContentJson.decodeFromString(serializer(), text)

        val EMPTY = ContentPack(0, "", emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/** The JSON settings every reader and writer of packs uses. */
val ContentJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = true
}
