package dev.avijit.orbithealth.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// v9 (0.9 coach platform). Programmes and proposals are stored as the coach engine's JSON (EngineJson), so the engine
// stays the single definition of their shape; the columns beside the JSON are what queries need.

/**
 * A training programme ([json]: an engine `Program`). At most one row is [active]; older ones are kept so a replaced
 * programme can be restored by Undo. [version] mirrors the JSON's version (bumped by every applied change).
 */
@Entity(tableName = "programs", indices = [Index(value = ["active"])])
data class ProgramEntity(
    @PrimaryKey val id: String,
    val json: String,
    val version: Int,
    val active: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

/**
 * A workout the user did (or is doing: [endedAtMs] null). [sessionId] names the programme session it came from.
 * [place]: GYM, HOME or OUTDOOR. [feeling]: "easy", "solid" or "brutal" (the end-of-workout tap). [updatedAtMs]
 * moves on every change so the server push can re-send it.
 */
@Entity(tableName = "workout_sessions", indices = [Index(value = ["startedAtMs"]), Index(value = ["updatedAtMs"])])
data class WorkoutSessionEntity(
    @PrimaryKey val uid: String,
    val programId: String?,
    val sessionId: String?,
    val name: String,
    val place: String,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val feeling: String?,
    val updatedAtMs: Long,
)

/** One logged set. [reps] is seconds for a timed hold (then [durationSec] is set too); [rpe] 1..10 when given. */
@Entity(
    tableName = "workout_sets",
    indices = [Index(value = ["sessionUid"]), Index(value = ["exerciseId", "loggedAtMs"]), Index(value = ["updatedAtMs"])],
)
data class WorkoutSetEntity(
    @PrimaryKey val uid: String,
    val sessionUid: String,
    val exerciseId: String,
    val setIndex: Int,
    val reps: Int,
    val loadKg: Double?,
    val rpe: Int?,
    val durationSec: Int?,
    val loggedAtMs: Long,
    val updatedAtMs: Long,
    /** 0.9 player: the user's own note on the set (never leaves the phone: not in the server push). */
    val note: String? = null,
)

/**
 * A proposal ([json]: the validated, normalised engine `Proposal`). [status]: PENDING, APPLIED, DECLINED or UNDONE.
 * [big] was decided on the phone. [source]: "brain" (the server) or "engine". When applied to the programme,
 * [appliedPreImageJson] is the programme before, [appliedVersion] the version and [appliedProgramId] the programme
 * the change produced (Undo needs all three).
 * [ackPending]: a status still to be told to the server (null once acknowledged, or for engine proposals).
 */
@Entity(tableName = "proposals", indices = [Index(value = ["status"]), Index(value = ["createdAtMs"])])
data class ProposalEntity(
    @PrimaryKey val id: String,
    val json: String,
    val kind: String,
    val summary: String,
    val big: Boolean,
    val status: String,
    val source: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val appliedPreImageJson: String? = null,
    val appliedVersion: Int? = null,
    val ackPending: String? = null,
    /** The programme (id) the applied change produced; Undo only on that programme, newest change first. */
    val appliedProgramId: String? = null,
)

/**
 * A fact the coach remembers. [kind] and [source] use the server's codes (MemoryFactDto). A forgotten fact stays as a
 * tombstone ([forgotten], text wiped) so a late copy from the server cannot bring it back. [dirty]: changed on the
 * phone and not yet pushed. [seq]: the server's change sequence (0 for rows the server has not echoed).
 */
@Entity(tableName = "coach_memory", indices = [Index(value = ["forgotten", "updatedAtMs"])])
data class CoachMemoryEntity(
    @PrimaryKey val uid: String,
    val text: String,
    val kind: String,
    val source: String,
    val forgotten: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val dirty: Boolean,
    val seq: Long = 0,
)

/**
 * The daily check-in: local [day] (epoch day), [mood], [soreness] 0..10 and a short [notes] line.
 * 0.9 modes: [feeling] "great", "ok", "low" or "unwell" ("How do you feel?"), [pain] the pain toggle. Unwell or pain
 * marks the day unwell (misses excused, no make-up).
 */
@Entity(tableName = "checkins")
data class CheckInEntity(
    @PrimaryKey val day: Long,
    val mood: String?,
    val soreness: Int?,
    val notes: String?,
    val updatedAtMs: Long,
    val feeling: String? = null,
    val pain: Boolean = false,
)

// ---- 0.9 coach modes, places and the behaviour record (spec 2026-11-21-coach-modes-and-places-design.md) ----

/**
 * The coach mode, a single row ([id] always [SINGLE]). [stateJson]: the mode state (mode, chosenOn, lockedUntil,
 * paused, pausedOn, misses, screenTargetMin), null until a mode is chosen (the phone then runs GUIDE, unlocked).
 * [pregnant] and [eatingDisorderHistory] are the private eligibility answers (age and BMI come from the profile).
 */
@Entity(tableName = "coach_mode")
data class CoachModeEntity(
    @PrimaryKey val id: Int = SINGLE,
    val stateJson: String?,
    val pregnant: Boolean,
    val eatingDisorderHistory: Boolean,
    val updatedAtMs: Long,
    /** The last local ISO date the daily mode check evaluated (it never evaluates a day twice). */
    val lastEvaluated: String? = null,
) {
    companion object { const val SINGLE = 1 }
}

/**
 * A saved place. [kind]: GYM, HOME, OUTDOOR or HOTEL. [kit]: equipment codes, comma-separated and sorted. [usualHour]
 * 0..23 and [usualMinutes] are the usual session time and length. [sortOrder]: list order (the default place first).
 */
@Entity(tableName = "places")
data class PlaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    val kit: String,
    val usualHour: Int?,
    val usualMinutes: Int,
    val sortOrder: Int,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    /** The last pre-session answer here ("Same as last time?"): minutes, kit unticked (comma-separated), busy. */
    val lastMinutes: Int? = null,
    val lastUnavailable: String? = null,
    val lastBusy: Boolean = false,
    val lastUsedAtMs: Long? = null,
)

/** The user's machine settings ("seat 4, back 2") for one exercise at one place. Never leaves the phone. */
@Entity(tableName = "machine_settings", primaryKeys = ["placeId", "exerciseId"])
data class MachineSettingEntity(
    val placeId: String,
    val exerciseId: String,
    val text: String,
    val updatedAt: Long,
)

/** A machine the user found busy: [station] at [placeId] at [atMs]; [choice] WAIT, SWAP or LATER when one was taken. */
@Entity(tableName = "busy_events", indices = [Index(value = ["placeId", "atMs"])])
data class BusyEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val placeId: String,
    val station: String,
    val atMs: Long,
    val choice: String? = null,
)

/**
 * A proof photo's outcome (the photo itself is never stored). [date]: the local ISO date it counts for; [meal]
 * "breakfast", "lunch", "dinner" or "snack"; [kind] MEAL or PORTION. [judged] false: submitted, unjudged (no model or
 * judging failed), which counts as logged. [verdict] FOOD, NOT_FOOD or UNCLEAR; [createdAt] epoch ms.
 */
@Entity(tableName = "proofs", indices = [Index(value = ["date"])])
data class ProofEntity(
    @PrimaryKey val uid: String,
    val date: String,
    val meal: String,
    val kind: String,
    val judged: Boolean,
    val verdict: String,
    val confidence: Double,
    val grams: Int?,
    val readingGrams: Int?,
    val createdAt: Long,
)

/**
 * One behaviour-record event (append-only). [kind]: an `InsightEventDto` kind; [mode] the coach mode then;
 * [attrsJson] small enum and number attributes (no names, free text or photos). [synced]: the server has it.
 */
@Entity(tableName = "insight_events", indices = [Index(value = ["synced", "atMs"]), Index(value = ["atMs"])])
data class InsightEventEntity(
    @PrimaryKey val uid: String,
    val atMs: Long,
    val kind: String,
    val mode: String,
    val attrsJson: String,
    val synced: Boolean,
)

/**
 * A reading from a source other than the ring (canonical sample store): Health Connect (`source = "hc:<package>"`),
 * the phone's step counter (`"phone"`) or a standard Bluetooth device (`"ble:<family>"`). [metric] is a
 * [ExternalMetric] name; interval records (steps, sleep, exercise) carry [endMs]. [minute] is epochMs / 60 000, the key
 * the ring-wins dedupe compares by. Kept apart from `samples` so it is never pushed to the server or exported back to
 * Health Connect as if the ring had measured it.
 */
@Entity(
    tableName = "external_samples",
    indices = [Index(value = ["metric", "epochMs", "source"], unique = true), Index(value = ["metric", "minute"])],
)
data class ExternalSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val metric: String,
    val epochMs: Long,
    val endMs: Long?,
    val minute: Long,
    val value: Double,
    val source: String,
)

/** What an [ExternalSampleEntity] measures. The first four share the ring's metric names (for the dedupe). */
enum class ExternalMetric(val ringMetric: String?) {
    STEPS("STEPS"),
    HEART_RATE("HEART_RATE"),
    BLOOD_PRESSURE_SYS("BLOOD_PRESSURE_SYS"),
    BLOOD_PRESSURE_DIA("BLOOD_PRESSURE_DIA"),
    RESTING_HR(null),
    WEIGHT_KG(null),
    BODY_FAT_PCT(null),
    /** Value: minutes asleep; [ExternalSampleEntity.endMs] the session end. */
    SLEEP_MIN(null),
    /** Value: the Health Connect exercise type; [ExternalSampleEntity.endMs] the session end. */
    EXERCISE(null),
}

/**
 * Food you love (a single row, [id] always 1): [cuisines] and [rules] are comma-separated codes; [cuisineOther],
 * [allergies], [loved] and [avoided] the user's own words (kept encrypted here, and as coach memory facts);
 * [mealTimes] "breakfast=07:30,lunch=12:30,dinner=19:00". [factUids]: the memory facts this form wrote (replaced on
 * every save).
 */
@Entity(tableName = "diet_prefs")
data class DietPrefsEntity(
    @PrimaryKey val id: Int = 1,
    val cuisines: String,
    val cuisineOther: String,
    val rules: String,
    val allergies: String,
    val loved: String,
    val avoided: String,
    val mealTimes: String,
    val factUids: String,
    val updatedAtMs: Long,
)
