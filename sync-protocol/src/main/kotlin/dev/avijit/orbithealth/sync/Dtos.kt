package dev.avijit.orbithealth.sync

import kotlinx.serialization.Serializable

// Wire contract between the Orbit Health app and the Orbit server. Keep plain and stable.
//
// Compatibility rules: every field added after protocol 1 has a default, so older JSON still decodes; both sides decode
// with ignoreUnknownKeys, so an older peer ignores newer fields; and a phone sends protocol-2 sections only for scopes
// the server granted, which a protocol-1 server never does (it refuses unknown scope names).

/** The wire protocol. 1: ring samples, sleep and device info. 2: adds body, nutrition, coach and breathing, and the food estimate. */
object SyncProtocol {
    const val VERSION = 2
}

@Serializable data class SampleDto(val metric: String, val epochMs: Long, val value: Double, val source: String)
@Serializable data class SegmentDto(val stage: String, val startMs: Long, val durationSec: Int)
@Serializable data class SleepDto(val startMs: Long, val endMs: Long, val segments: List<SegmentDto>)
@Serializable data class DeviceInfoDto(val deviceId: Int, val firmware: String, val batteryPct: Int)

/**
 * One push from the phone. [zone] is the phone's IANA time zone id (e.g. "Europe/London"); the server uses it, when valid,
 * for local days ("today", "last night"). Null for older clients.
 */
@Serializable data class IngestBatch(
    val samples: List<SampleDto>,
    val sleep: List<SleepDto>,
    val device: DeviceInfoDto? = null,
    val zone: String? = null,
    /** Protocol 2, `body` scope. */
    val body: BodySection? = null,
    /** Protocol 2, `nutrition` scope. */
    val nutrition: NutritionSection? = null,
    /** Protocol 2, `coach` scope. */
    val coach: CoachSection? = null,
    /** Protocol 2, `breathing` scope. */
    val breathing: BreathingSection? = null,
    /** Protocol 2: entries deleted on the phone (tombstones), each needing the scope of its kind. */
    val deletions: List<DeletionDto>? = null,
    /** 0.9, `training` scope: workouts, sets and the active programme. */
    val training: TrainingSection? = null,
    /** 0.9, `coach_memory` scope: facts the user added, edited or forgot on the phone. */
    val memory: MemorySection? = null,
    /** 0.9, `insights` scope: the behaviour record (append-only events). */
    val insights: InsightsSection? = null,
)

/**
 * An entry deleted on the phone, by its [uid]: [kind] `weigh_in` (body scope), `food` (nutrition), `workout_session`
 * (training; its sets go with it), `workout_set` (training) or `memory_fact` (coach_memory; the fact is forgotten).
 */
@Serializable data class DeletionDto(val kind: String, val uid: String) {
    companion object {
        const val WEIGH_IN = "weigh_in"
        const val FOOD = "food"
        const val WORKOUT_SESSION = "workout_session"
        const val WORKOUT_SET = "workout_set"
        const val MEMORY_FACT = "memory_fact"
    }
}

// ---- protocol 2: body ----

/**
 * The phone's body-composition estimates for one weigh-in ([model]: e.g. "open-bia-2"; [fatMethod]: IMPEDANCE, WAIST or
 * BMI). Derived, never measured: the raw weight and impedance travel beside them so a better model can recompute.
 */
@Serializable data class BodyEstimatesDto(
    val model: String,
    val fatMethod: String,
    val bmi: Double,
    val fatPct: Double,
    val fatMassKg: Double,
    val fatFreeMassKg: Double,
    val waterPct: Double,
    val muscleMassKg: Double? = null,
    val bmrKcal: Double,
    val waistToHeight: Double? = null,
)

/**
 * One weigh-in: what the scale measured ([source]: LIVE or OFFLINE) and, when the phone has a profile, its estimates.
 * [uid]: the phone's stable id for the row (a UUID); [localId] its row id, the fallback key when there is no uid.
 * The server keys rows by (device, uid), so phones never overwrite or delete each other's data.
 */
@Serializable data class WeighInDto(
    val epochMs: Long,
    val weightKg: Double,
    val impedanceOhm: Int? = null,
    val vendorBmi: Double? = null,
    val vendorFatPct: Double? = null,
    val source: String = "LIVE",
    val offline: Boolean = false,
    val estimates: BodyEstimatesDto? = null,
    val uid: String? = null,
    val localId: Long? = null,
)

/** The waist check-in: [cm] measured on local [date] (ISO, YYYY-MM-DD). */
@Serializable data class WaistDto(val date: String, val cm: Double)

/**
 * Weigh-ins whose time lies in [fromMs]..[toMs] (inclusive). The server upserts them by uid and, unless [additive],
 * removes this device's own other rows in that range (never another device's). [waist]: the current waist check-in.
 */
@Serializable data class BodySection(
    val fromMs: Long,
    val toMs: Long,
    val weighIns: List<WeighInDto> = emptyList(),
    val waist: WaistDto? = null,
    val additive: Boolean = false,
)

// ---- protocol 2: nutrition ----

/**
 * One food-log row. [date]: the local day it counts towards (ISO). [meal]: BREAKFAST, LUNCH, DINNER, SNACK or WATER (then
 * [waterMl] is set and the nutrition fields are null). [source]: MANUAL, BARCODE or PHOTO_ESTIMATE.
 * Photo estimates also carry [grams] as logged, [gramsBasis] (ESTIMATED: the model's guess kept, EDITED: changed by the
 * user, WEIGHED: typed from a scale) and the model's [estimatedGrams], so estimate error can be learned later.
 */
@Serializable data class FoodEntryDto(
    val date: String,
    val atMs: Long,
    val meal: String,
    val name: String,
    val portion: String = "",
    val kcal: Int? = null,
    val proteinG: Double? = null,
    val carbsG: Double? = null,
    val fatG: Double? = null,
    val waterMl: Int? = null,
    val source: String = "MANUAL",
    val grams: Double? = null,
    val gramsBasis: String? = null,
    val estimatedGrams: Double? = null,
    /** The phone's stable id for the row (a UUID); [localId] its row id, the fallback key. */
    val uid: String? = null,
    val localId: Long? = null,
)

/**
 * Entries for local days [fromDate]..[toDate] (ISO, inclusive). The server upserts them by uid and, unless [additive],
 * removes this device's own other rows on those days (never another device's).
 */
@Serializable data class NutritionSection(
    val fromDate: String,
    val toDate: String,
    val entries: List<FoodEntryDto> = emptyList(),
    val additive: Boolean = false,
)

// ---- protocol 2: coach ----

/**
 * The user's goals and targets. [goals]: LOSE_FAT, BUILD_MUSCLE, MAINTAIN, SLEEP_BETTER, MOVE_MORE. [kcalTarget]: the
 * phone's daily kcal guide (an estimate). [bedtime], [wakeTime]: local HH:MM.
 */
@Serializable data class CoachGoalsDto(
    val goals: List<String>,
    val targetWeightKg: Double? = null,
    val kcalTarget: Int? = null,
    val stepGoal: Int? = null,
    val sleepGoalMin: Int? = null,
    val bedtime: String? = null,
    val wakeTime: String? = null,
)

/** A plan action done on local [date]: [kind] is WEIGH_IN, LOG_FOOD, WAIST, WIND_DOWN, STEPS, ... */
@Serializable data class CompletionDto(val kind: String, val date: String, val atMs: Long)

/** A plan action's streak: [current] days (weeks when [weekly]) in a row ending on [lastDate], and the [best] ever. */
@Serializable data class StreakDto(val kind: String, val current: Int, val best: Int, val lastDate: String, val weekly: Boolean = false)

/** The coach snapshot ([goals], [streaks] replace the server's) plus completions (added, never removed). */
@Serializable data class CoachSection(
    val updatedMs: Long,
    val goals: CoachGoalsDto? = null,
    val completions: List<CompletionDto> = emptyList(),
    val streaks: List<StreakDto> = emptyList(),
)

// ---- protocol 2: breathing ----

/** One night's overnight SpO₂ (sampled about every 30 minutes): mean, lowest and whether it fell below the usual. */
@Serializable data class BreathingNightDto(
    val startMs: Long,
    val meanSpo2: Double,
    val lowestSpo2: Double,
    val samples: Int,
    val belowUsual: Boolean = false,
)

/**
 * The phone's night-breathing summary, computed at [computedMs]. With fewer than [nightsNeeded] nights only
 * [nightsCounted] is set. Never a diagnosis: no event counts, no severity.
 */
@Serializable data class BreathingSection(
    val computedMs: Long,
    val nightsCounted: Int,
    val nightsNeeded: Int,
    val usualMeanSpo2: Double? = null,
    val lowestSpo2: Double? = null,
    val shareUnder90: Double? = null,
    val lowerNights: Int? = null,
    val lastNightLower: Boolean? = null,
    val nights: List<BreathingNightDto> = emptyList(),
)
/**
 * Counts for one ingest. `*Skipped` items were not stored: unknown metric/stage/source, invalid values or timestamps,
 * or outside the device's scopes. They default to 0 so older JSON without them still decodes.
 */
@Serializable data class IngestResult(
    val samplesNew: Int, val samplesDup: Int, val sleepNew: Int, val sleepDup: Int,
    val samplesSkipped: Int = 0, val sleepSkipped: Int = 0,
    /** Protocol 2: rows stored from the body, nutrition, coach and breathing sections. */
    val weighInsStored: Int = 0, val foodStored: Int = 0, val completionsNew: Int = 0, val breathingNights: Int = 0,
    /** Protocol 2: items or sections not stored (outside the device's scopes, or invalid). */
    val extrasSkipped: Int = 0,
    /** Protocol 2: tombstones applied (rows of this device removed). */
    val deletionsApplied: Int = 0,
    /** 0.9: workouts, sets and memory facts stored. */
    val workoutSessionsStored: Int = 0, val workoutSetsStored: Int = 0, val memoryStored: Int = 0,
    val insightsStored: Int = 0,
)

@Serializable data class PairRequest(val token: String, val deviceName: String)
@Serializable data class PairResponse(val deviceToken: String, val deviceId: String, val serverName: String, val scopes: Set<String>)

/** Body and response of `PATCH /v1/devices/me/scopes`: the complete new scope set (wire names, e.g. "heart"). */
@Serializable data class ScopesUpdate(val scopes: Set<String>)

/**
 * The server's watermarks, limited to the device's scopes. [protocol] is 1 from a server that predates the field.
 * Protocol 2 adds [supportedScopes] and a watermark for each new kind of data (null: nothing stored yet, or not shared).
 */
@Serializable data class StateResponse(
    val lastEpochMsByMetric: Map<String, Long>,
    val lastSleepStartMs: Long? = null,
    val protocol: Int = 1,
    val supportedScopes: Set<String> = emptySet(),
    val lastWeighInMs: Long? = null,
    /** The latest local day (ISO) with food stored. */
    val lastFoodDate: String? = null,
    val lastCompletionDate: String? = null,
    val coachUpdatedMs: Long? = null,
    val breathingComputedMs: Long? = null,
    /** 0.9 (training scope): the latest workout start stored from any phone. */
    val lastWorkoutMs: Long? = null,
    /** 0.9 (coach_memory scope): the server's latest memory change sequence (pull `GET /v1/coach/memory?since=` when it moved). */
    val memorySeq: Long? = null,
    /** 0.9 (training scope): the latest proposal change sequence (pull `GET /v1/coach/proposals?since=` when it moved). */
    val proposalsSeq: Long? = null,
)

@Serializable data class ChatTurn(val role: String, val text: String)
/** [zone]: the phone's IANA time zone id, so "today" and "last night" mean the user's local day. Null for older clients. */
/**
 * [learn]: the phone's "Learn from our chats" setting. Absent (an older phone) means false: the agent may read what it
 * remembers but never writes new facts (fails closed).
 */
@Serializable data class AskRequest(val question: String, val history: List<ChatTurn> = emptyList(), val zone: String? = null, val learn: Boolean = false, val mode: CoachModeDto? = null, val topic: String? = null)
@Serializable data class ToolUse(val tool: String, val args: Map<String, String>)
@Serializable data class AskResponse(val answer: String, val provenance: List<ToolUse>, val model: String)

@Serializable data class AccessLogEntry(val atMs: Long, val actor: String, val action: String, val detail: String, val rows: Int)

// ---- protocol 2: food-photo estimate (`POST /v1/food/estimate`, device token) ----

/** A meal photo: base64 JPEG (downscaled, no EXIF), an optional [hint] the model treats as true, and the [meal]. */
@Serializable data class FoodEstimateRequest(val imageBase64: String, val hint: String? = null, val meal: String? = null)

/**
 * `POST /v1/food/estimate-text` (device token; servers from 0.3, older ones answer 404): a meal described in words
 * ("two eggs on toast with butter and a latte") and the [meal]. Answered with the same [FoodEstimateResponse] as a
 * photo; its imageQuality is "ok", or "not_food" when the text describes no food.
 */
@Serializable data class FoodEstimateTextRequest(val description: String, val meal: String? = null)

@Serializable data class Per100gDto(val kcal: Double, val proteinG: Double, val carbsG: Double, val fatG: Double)

/**
 * One estimated item. [visible] false: a hidden fat or sauce the dish implies (the user can toggle it). [per100g] came from
 * [per100gSource] ("model" or "usda"); [kcal] and the macros are grams × per-100 g, computed by the server.
 */
@Serializable data class EstimatedItemDto(
    val name: String,
    val visible: Boolean = true,
    val grams: Double,
    val gramsLow: Double,
    val gramsHigh: Double,
    val basis: String = "",
    val per100g: Per100gDto,
    val per100gSource: String = "model",
    val confidence: String = "medium",
    val kcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
)

@Serializable data class ClarifyingQuestionDto(val text: String, val options: List<String> = emptyList())

/** Totals over all items: [kcal] the best guess, [kcalLow]..[kcalHigh] from the gram bounds. */
@Serializable data class EstimateTotalsDto(
    val kcal: Double,
    val kcalLow: Double,
    val kcalHigh: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
)

/** [imageQuality]: ok, blurry, dark or not_food. Nothing is stored on the server: the phone saves only what the user logs. */
@Serializable data class FoodEstimateResponse(
    val imageQuality: String,
    val items: List<EstimatedItemDto>,
    val clarifyingQuestion: ClarifyingQuestionDto? = null,
    val overallConfidence: String = "medium",
    val totals: EstimateTotalsDto,
    val model: String,
    /** The server can look renamed or added items up (`POST /v1/food/lookup`, USDA FoodData Central). */
    val lookupAvailable: Boolean = false,
)

/** `POST /v1/food/lookup` (device token): per-100 g values for a food [name], only when the server has a USDA key. */
@Serializable data class FoodLookupRequest(val name: String)

/** [found] false: no confident match. [source] is "usda"; [name] is the matched database description. */
@Serializable data class FoodLookupResponse(val found: Boolean, val name: String? = null, val per100g: Per100gDto? = null, val source: String = "usda")
