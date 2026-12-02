package dev.avijit.orbithealth.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "samples", indices = [Index(value = ["metric", "epochMs"], unique = true)])
data class SampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val metric: String,
    val epochMs: Long,
    val value: Double,
    val source: String,
)

@Entity(tableName = "sleep_sessions")
data class SleepSessionEntity(@PrimaryKey val startMs: Long, val endMs: Long)

@Entity(
    tableName = "sleep_segments",
    indices = [Index(value = ["sessionStartMs", "startMs"], unique = true)],
)
data class SleepSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionStartMs: Long,
    val stage: String,
    val startMs: Long,
    val durationSec: Int,
)

@Entity(tableName = "workouts")
data class WorkoutEntity(
    @PrimaryKey val startMs: Long,
    val endMs: Long,
    val steps: Int,
    val distanceM: Int,
    val kcal: Int,
    val mode: Int?,
    val avgHr: Int?,
)

/**
 * One request the app made over the internet (to the user's paired Orbit Server, or to GitHub for app updates): when,
 * to which host, why ([purpose]: pair, state, ingest, ask, access_log, scopes, revoke; update_check, update_checksum,
 * update_download), HTTP bytes each way, and whether it succeeded.
 * Feeds Data & privacy ("Sent to the internet this month").
 */
@Entity(tableName = "network_log")
data class NetworkLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val atMs: Long,
    val host: String,
    val purpose: String,
    val bytesUp: Long,
    val bytesDown: Long,
    val ok: Boolean,
)

/**
 * A sleep the app estimated because the ring recorded none (see insights/SleepEstimator), and what the user made of it.
 * [startMs]..[endMs] are shown (the user's times once adjusted); [detectedStartMs]..[detectedEndMs] were suggested.
 * [kind]: NIGHT or NAP. [status]: SUGGESTED, CONFIRMED or DISMISSED. [decidedAtMs]: when the user answered (null while
 * suggested). Never exported: the ring's own sleep tables are what the server receives.
 */
@Entity(tableName = "sleep_estimates", indices = [Index(value = ["endMs"])])
data class SleepEstimateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val status: String,
    val startMs: Long,
    val endMs: Long,
    val detectedStartMs: Long,
    val detectedEndMs: Long,
    val lowestHr: Int?,
    val lowestSpo2: Int?,
    val confidence: Double,
    val createdAtMs: Long,
    val decidedAtMs: Long?,
)

/**
 * One weigh-in from a body-composition scale: what the scale measured (weight, foot-to-foot impedance) and, when it
 * sent them, its own BMI and body fat. Orbit's estimates (fat, muscle, water, …) are computed from these when shown
 * (scale-core BodyCompositionModel), so a better model later re-reads the same raw rows.
 * [source]: LIVE (weighed with the app open), OFFLINE (a record the scale kept and sent later; [isOffline])
 * (simulator weigh-ins are never stored). [deviceId]: the scale's family and address; [slot]: the scale's user slot;
 * [memberId]: who it belongs to, null = the phone's owner (reserved for family members). Never sent to the server yet.
 */
@Entity(tableName = "body_measurements", indices = [Index(value = ["timestampMs"])])
data class BodyMeasurementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val weightKg: Double,
    val impedanceOhm: Int?,
    val vendorBmi: Double?,
    val vendorFatPct: Double?,
    val source: String,
    val deviceId: String?,
    val slot: Int?,
    val isOffline: Boolean,
    val memberId: String?,
    /** A stable random id the server keys this row by (per phone), so pushes and deletions never touch other rows. */
    @ColumnInfo(defaultValue = "") val uid: String = newUid(),
)

/**
 * A weigh-in the scale stored offline that didn't fit the owner's weight (scale-core StoredAssignment), waiting on
 * Weight & body for "This was me" (moved into `body_measurements`) or "Not me". [status]: PENDING, or REJECTED after
 * "Not me": then the row stays as a tombstone (time, weight, slot and scale only; impedance and the scale's own numbers
 * are cleared) so the record is never brought back by a re-sync. Never sent to the server or Health Connect.
 */
@Entity(tableName = "unassigned_weigh_ins", indices = [Index(value = ["timestampMs"])])
data class UnassignedWeighInEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val weightKg: Double,
    val impedanceOhm: Int?,
    val vendorBmi: Double?,
    val vendorFatPct: Double?,
    val deviceId: String?,
    val slot: Int?,
    val status: String,
    val receivedAtMs: Long,
    val decidedAtMs: Long? = null,
) {
    companion object {
        const val PENDING = "PENDING"
        const val REJECTED = "REJECTED"
    }
}

/** A fresh row uid: 32 lowercase hex characters, like the v7 migration's. */
fun newUid(): String = java.util.UUID.randomUUID().toString().replace("-", "")

/**
 * A row deleted on the phone, kept until the paired server acknowledges it so the deletion reaches the server even when
 * it is older than the push's re-send window. [kind]: `weigh_in` or `food`; [uid] the deleted row's uid.
 */
@Entity(tableName = "sync_tombstones")
data class SyncTombstoneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val uid: String,
    val deletedAtMs: Long,
)

/**
 * One thing eaten or drunk (Food log). [day]: the local day it counts towards (epoch day), so a late snack after
 * midnight can still be logged against yesterday. [meal]: BREAKFAST, LUNCH, DINNER, SNACK or WATER (then [waterMl] is
 * set and the nutrition fields are null). [kcal], [proteinG], [carbsG], [fatG] are optional: a name and portion is a
 * complete entry. [barcode]: set when it came from an Open Food Facts lookup. [source]: MANUAL, BARCODE or PHOTO_ESTIMATE.
 * For a photo estimate (one row per confirmed item): [grams] as logged, [gramsBasis] ESTIMATED (the model's guess kept),
 * EDITED (changed by the user) or WEIGHED (typed from a kitchen scale), and the model's [estimatedGrams], so how far off
 * estimates are for this user can be learned later. Sent to the paired server only with the nutrition scope.
 */
@Entity(tableName = "food_entries", indices = [Index(value = ["day"]), Index(value = ["atMs"])])
data class FoodEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val day: Long,
    val atMs: Long,
    val meal: String,
    val name: String,
    val portion: String,
    val kcal: Int?,
    val proteinG: Double?,
    val carbsG: Double?,
    val fatG: Double?,
    val waterMl: Int?,
    val barcode: String?,
    @ColumnInfo(defaultValue = "MANUAL") val source: String = FoodEntryEntity.MANUAL,
    val grams: Double? = null,
    val gramsBasis: String? = null,
    val estimatedGrams: Double? = null,
    /** A stable random id the server keys this row by (per phone). */
    @ColumnInfo(defaultValue = "") val uid: String = newUid(),
) {
    companion object {
        const val MANUAL = "MANUAL"
        const val BARCODE = "BARCODE"
        const val PHOTO_ESTIMATE = "PHOTO_ESTIMATE"
    }
}

/** A food the user starred, for one-tap re-logging. One per (name, portion). */
@Entity(tableName = "food_favourites", indices = [Index(value = ["name", "portion"], unique = true)])
data class FoodFavouriteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val portion: String,
    val kcal: Int?,
    val proteinG: Double?,
    val carbsG: Double?,
    val fatG: Double?,
    val createdAtMs: Long,
)

/**
 * A plan action done on a day (Today's plan): [kind] is a coach ActionKind name, [day] the local epoch day (for the
 * weekly waist check-in, the day it was done). Written when the action's data arrives; one row per kind and day.
 */
@Entity(tableName = "action_completions", indices = [Index(value = ["kind", "day"], unique = true)])
data class ActionCompletionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val day: Long,
    val atMs: Long,
)

/**
 * The streak of a plan action, kept up to date as completions arrive: [current] days (weeks for the waist check-in)
 * in a row ending on [lastDay], and the [best] ever. Derived from `action_completions`; stored so milestones and the
 * best survive even if old completions are pruned.
 */
@Entity(tableName = "streaks")
data class StreakEntity(
    @PrimaryKey val kind: String,
    val current: Int,
    val best: Int,
    val lastDay: Long,
)
