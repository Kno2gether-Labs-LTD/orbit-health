package dev.avijit.orbithealth.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// 0.9 coach platform: the contract between the phone (which owns the plan) and the server's coach brain (which owns
// memory and AI planning and only ever *proposes*). Same compatibility rules as Dtos.kt: every optional field has a
// default and both sides decode with ignoreUnknownKeys. Training needs the `training` scope, memory `coach_memory`.

// ---- ingest: training ----

/**
 * One workout the user did. [uid]: the phone's stable id. [startedAt]/[endedAt]: epoch ms. [where]: GYM, HOME or
 * OUTDOOR. [programId]/[sessionId]: the planned session it came from, if any. [feeling]: the user's tap at the end
 * (an upper-case code such as EASY, GOOD, HARD), or null.
 */
@Serializable data class WorkoutSessionDto(
    val uid: String,
    val startedAt: Long,
    val endedAt: Long,
    val programId: String? = null,
    val sessionId: String? = null,
    val where: String = "HOME",
    val feeling: String? = null,
) {
    /** Training (a guided treadmill walk too); a treadmill desk walk is activity only and never counts as a workout. */
    val countsAsTraining: Boolean get() = sessionId != DESK_WALK_SESSION_ID

    companion object {
        /** The session id a treadmill desk walk is saved and synced under. */
        const val DESK_WALK_SESSION_ID = "treadmill:desk"
    }
}

/** One logged set of [exerciseId] in the workout [sessionUid]. [rpe] 1..10; [durationSec] for timed holds. */
@Serializable data class WorkoutSetDto(
    val uid: String,
    val sessionUid: String,
    val exerciseId: String,
    val setIndex: Int,
    val reps: Int,
    val loadKg: Double? = null,
    val rpe: Int? = null,
    val durationSec: Int? = null,
)

/**
 * Workouts and sets, upserted per device by uid (never touching another phone's rows); removals travel as
 * [DeletionDto] tombstones. [program]: the phone's active programme (replaces the server's copy), so the coach can
 * talk about the plan.
 */
@Serializable data class TrainingSection(
    val sessions: List<WorkoutSessionDto> = emptyList(),
    val sets: List<WorkoutSetDto> = emptyList(),
    val program: ProgramDto? = null,
)

// ---- ingest and API: coach memory ----

/**
 * A fact about the user the coach keeps ("knees don't like jumping", "trains before work"). [kind]: an upper-case
 * code ([KINDS]); [source]: USER (typed or edited on the phone), CHAT (the coach remembered it in a chat) or REVIEW.
 * Memory is one shared store keyed by [uid], newest [updatedAt] wins, except that a tombstone ([forgotten], text wiped)
 * always wins: forgetting is final. [seq]: the server's change sequence for this row (0 from the phone).
 */
@Serializable data class MemoryFactDto(
    val uid: String,
    val text: String,
    val kind: String = OTHER,
    val source: String = SOURCE_USER,
    val createdAt: Long,
    val updatedAt: Long,
    val forgotten: Boolean = false,
    val seq: Long = 0,
) {
    companion object {
        const val PREFERENCE = "PREFERENCE"
        const val LIMITATION = "LIMITATION"
        const val GOAL = "GOAL"
        const val SCHEDULE = "SCHEDULE"
        const val EQUIPMENT = "EQUIPMENT"
        const val OTHER = "OTHER"
        /** Something the coach noticed over weeks ("skips Friday sessions"); shown under Patterns. */
        const val PATTERN = "PATTERN"
        val KINDS = setOf(PREFERENCE, LIMITATION, GOAL, SCHEDULE, EQUIPMENT, OTHER, PATTERN)
        const val SOURCE_USER = "USER"
        const val SOURCE_CHAT = "CHAT"
        const val SOURCE_REVIEW = "REVIEW"
        val SOURCES = setOf(SOURCE_USER, SOURCE_CHAT, SOURCE_REVIEW)
        const val MAX_TEXT = 200
    }
}

/** Facts added, edited or forgotten on the phone since its last push. */
@Serializable data class MemorySection(val facts: List<MemoryFactDto> = emptyList())

/** `POST /v1/coach/memory`: add a fact ([uid] null: the server makes one) or edit one by [uid]. Answered with the stored fact. */
@Serializable data class MemoryFactUpsert(val text: String, val kind: String = MemoryFactDto.OTHER, val uid: String? = null)

/**
 * `GET /v1/coach/memory?since=seq`: facts whose server change sequence is above `since` (tombstones included), in
 * sequence order. Pass [cursor] as the next `since`; [hasMore]: more changes wait, ask again at once.
 */
@Serializable data class MemoryFactsResponse(val facts: List<MemoryFactDto>, val serverTimeMs: Long, val cursor: Long = 0, val hasMore: Boolean = false)

// ---- programmes (the `:coach-engine` Program shape) ----

/** One exercise in a planned session. [reps]: "8-12", "10" or a hold such as "30s". [loadKg]: null for bodyweight. */
@Serializable data class PlannedExerciseDto(
    val exerciseId: String,
    val sets: Int,
    val reps: String,
    val restSec: Int,
    val loadKg: Double? = null,
)

/** A planned session on ISO [dayOfWeek] (1 = Monday .. 7 = Sunday), at [where] (GYM, HOME or OUTDOOR). */
@Serializable data class SessionPlanDto(
    val id: String,
    val name: String,
    val dayOfWeek: Int,
    val where: String,
    val items: List<PlannedExerciseDto>,
)

/** A programme. [startDate]: ISO date. [version]: bumped by every applied change on the phone. */
@Serializable data class ProgramDto(
    val id: String,
    val templateId: String,
    val name: String,
    val startDate: String,
    val weeks: Int,
    val sessions: List<SessionPlanDto>,
    val version: Int = 1,
)

/**
 * `POST /v1/coach/program` → a draft the phone validates again before offering it. [source]: "ai" (the model wrote
 * it, then the server validated it) or "fallback" (no model configured or it failed: a deterministic template fill).
 * [dropped]: items the server removed (unknown or ineligible exercise, absurd sets or reps). [notes]: plain-English
 * remarks for the user (e.g. that loads were left for the first session to set).
 */
@Serializable data class ProgramDraftDto(
    val program: ProgramDto,
    val source: String,
    val model: String? = null,
    val dropped: Int = 0,
    val notes: List<String> = emptyList(),
) {
    companion object {
        const val SOURCE_AI = "ai"
        const val SOURCE_FALLBACK = "fallback"
    }
}

// ---- coach context (what the phone tells the brain; only within the granted scopes) ----

/**
 * The user's coaching profile. [goals]: the CoachGoalsDto codes. [level]: BEGINNER, INTERMEDIATE or ADVANCED.
 * [trainingDays]: ISO days of week the user trains on (empty: spread [daysPerWeek] over the week). [where]: the
 * usual place (GYM, HOME, OUTDOOR). [sessionMin]: preferred minutes per session.
 */
@Serializable data class CoachProfileDto(
    val goals: List<String> = emptyList(),
    val level: String = "BEGINNER",
    val daysPerWeek: Int = 3,
    val trainingDays: List<Int> = emptyList(),
    val where: String = "HOME",
    val sessionMin: Int? = null,
)

/**
 * Equipment the user has at the gym and at home: the pack's equipment ids ("dumbbell", "band", "treadmill") and the
 * user's own items as `custom:<slug>` (lower case, at most 40 characters).
 */
@Serializable data class KitDto(val gym: Set<String> = emptySet(), val home: Set<String> = emptySet())

/** Body areas to protect. [noJumping]: no high-impact moves. */
@Serializable data class LimitsDto(
    val knees: Boolean = false,
    val back: Boolean = false,
    val wrists: Boolean = false,
    val noJumping: Boolean = false,
)

/** An exercise the phone's eligibility rules allow for this user (kit, place and limits already applied). */
@Serializable data class EligibleExerciseDto(
    val id: String,
    val pattern: String,
    val equipment: List<String> = emptyList(),
    val level: String = "BEGINNER",
    /** 0.9: the station it is done at ("leg_press", "cable_stack", "rack", "bench", or "free"). */
    val station: String? = null,
)

/** What the user trained lately, summarised on the phone. */
@Serializable data class RecentTrainingDto(
    val sessions28d: Int = 0,
    val sets28d: Int = 0,
    val avgRpe: Double? = null,
    val lastSessionDate: String? = null,
)

/** Health context (only what the user shares; all optional). [readiness]: the phone's 0..100 score, an estimate. */
@Serializable data class HealthSummaryDto(
    val readiness: Int? = null,
    val restingHr: Double? = null,
    val sleepAvgMin7d: Int? = null,
    val stepsAvg7d: Int? = null,
)

/**
 * Everything the brain may use to plan. Programmes may reference only [eligible] ids (plus [eligibleExerciseIds],
 * for ids the phone allows without pattern detail); the server drops anything else.
 */
@Serializable data class CoachContextDto(
    val profile: CoachProfileDto = CoachProfileDto(),
    val kit: KitDto = KitDto(),
    val limits: LimitsDto = LimitsDto(),
    val eligible: List<EligibleExerciseDto> = emptyList(),
    val eligibleExerciseIds: List<String> = emptyList(),
    val recent: RecentTrainingDto? = null,
    val health: HealthSummaryDto? = null,
    /** 0.9 modes: the coach mode (explain-only for the brain; the phone enforces the rules). */
    val mode: CoachModeDto? = null,
    /** 0.9 places: today's pre-session context, when planning or reviewing a session. */
    val session: SessionContextDto? = null,
    /** 0.9: food preferences and diet rules as short codes ("vegetarian", "halal", "cuisine:bengali"). */
    val diet: List<String> = emptyList(),
) {
    /** Every exercise id a draft may use. */
    fun allowedIds(): Set<String> = (eligible.map { it.id } + eligibleExerciseIds).toCollection(LinkedHashSet())
}

/** One slot of a template: fill it with an eligible exercise of [pattern]. Same shape as the content pack's `Slot`. */
@Serializable data class SlotDto(val pattern: String, val sets: Int, val reps: String, val restSec: Int)

@Serializable data class SessionTemplateDto(val name: String, val slots: List<SlotDto>)

/** A programme template (the content pack's `ProgramTemplate`), sent so the fallback can fill it. */
@Serializable data class ProgramTemplateDto(
    val id: String,
    val name: String,
    val goal: String = "",
    val weeks: Int = 8,
    val minDays: Int = 2,
    val maxDays: Int = 5,
    val sessions: List<SessionTemplateDto>,
)

/**
 * `POST /v1/coach/program`. [templateHint]: a template id or a few words ("home strength, short sessions");
 * [template]: the template itself, which the fallback fills (without it the server uses a full-body default).
 * [startDate]: ISO date (default: the next Monday). [seed]: makes the fallback's choices repeatable.
 */
@Serializable data class CoachProgramRequest(
    val context: CoachContextDto,
    val templateHint: String? = null,
    val template: ProgramTemplateDto? = null,
    val startDate: String? = null,
    val seed: Long = 0,
    val zone: String? = null,
)

// ---- proposals ----

/**
 * A change the brain suggests. Nothing on the server is ever applied: the phone validates it, auto-applies small ones
 * per the user's setting, asks for [big] ones, and can undo any. [kind] (see [KINDS]) fixes the [payload] shape:
 * - SWAP_SESSION `{fromDate, toDate}` (ISO dates)
 * - REPLACE_EXERCISE `{sessionId, fromId, toId}`
 * - CHANGE_LOAD `{exerciseId, loadKg}`
 * - ADD_REST_DAY `{date}`
 * - REPLACE_PROGRAM `{program}` (a [ProgramDto])
 * - MOVE_MEAL `{date, meal, mealTemplateId}`
 * - REMEMBER_FACT `{text}`
 * - UPDATE_KIT `{placeId?, placeKind, add, remove}`: kit gained or lost at a place. [placeKind] GYM, HOME, OUTDOOR or
 *   HOTEL; [placeId] the phone's place id (never a name), else the first place of that kind (created when missing);
 *   `add`/`remove` equipment ids from the pack's equipment list or `custom:<slug>` (lower case, ≤ 40 characters), at
 *   most 20 together. Always big: the phone never applies it without a tap.
 * - ADD_TREADMILL_SESSION `{date, programmeId}`: a guided treadmill walk from the content pack's cardio programmes
 *   (`programmeId` as in `cardioProgrammes`). Always big. Applying it only plans the walk: the belt is never started
 *   from the server or the agent, only by the user's tap on the phone.
 * [status]: PENDING until the phone acks it: PENDING → APPLIED or DECLINED, APPLIED → UNDONE (anything else is 409).
 * [big] is decided by the server's copy of the engine's policy and again by the phone. REMEMBER_FACT proposals are only
 * shown to devices that also share coach_memory. [seq]: the server's change sequence (the `since` cursor).
 */
@Serializable data class ProposalDto(
    val id: String,
    val kind: String,
    val summary: String,
    val big: Boolean,
    val payload: JsonObject,
    val createdAt: Long,
    val status: String = PENDING,
    /** The last status change. */
    val updatedAt: Long = createdAt,
    /** Why: CHAT (asked in a chat), REVIEW (weekly review). */
    val origin: String = ORIGIN_REVIEW,
    val seq: Long = 0,
) {
    companion object {
        const val SWAP_SESSION = "SWAP_SESSION"
        const val REPLACE_EXERCISE = "REPLACE_EXERCISE"
        const val CHANGE_LOAD = "CHANGE_LOAD"
        const val ADD_REST_DAY = "ADD_REST_DAY"
        const val REPLACE_PROGRAM = "REPLACE_PROGRAM"
        const val MOVE_MEAL = "MOVE_MEAL"
        const val REMEMBER_FACT = "REMEMBER_FACT"
        const val UPDATE_KIT = "UPDATE_KIT"
        const val ADD_TREADMILL_SESSION = "ADD_TREADMILL_SESSION"
        val KINDS = setOf(SWAP_SESSION, REPLACE_EXERCISE, CHANGE_LOAD, ADD_REST_DAY, REPLACE_PROGRAM, MOVE_MEAL, REMEMBER_FACT, UPDATE_KIT, ADD_TREADMILL_SESSION)
        /** UPDATE_KIT's place kinds. */
        val PLACE_KINDS = setOf("GYM", "HOME", "OUTDOOR", "HOTEL")
        /** UPDATE_KIT: at most this many ids added and removed together. */
        const val MAX_KIT_CHANGES = 20

        const val PENDING = "PENDING"
        const val APPLIED = "APPLIED"
        const val DECLINED = "DECLINED"
        const val UNDONE = "UNDONE"
        /** What `POST /v1/coach/proposals/{id}/ack` accepts. */
        val ACK_STATUSES = setOf(APPLIED, DECLINED, UNDONE)

        const val ORIGIN_CHAT = "CHAT"
        const val ORIGIN_REVIEW = "REVIEW"
    }
}

/** `POST /v1/coach/review` (a weekly review): the context is optional; without it the server reviews what it stores. */
@Serializable data class CoachReviewRequest(val context: CoachContextDto? = null, val zone: String? = null)

/** The proposals this review created (also listed by `GET /v1/coach/proposals`). [source]: "ai" or "rules". */
@Serializable data class CoachReviewResponse(val proposals: List<ProposalDto>, val source: String, val model: String? = null)

/** `GET /v1/coach/proposals?since=seq`: proposals created or changed after `since`, in sequence order; see [MemoryFactsResponse]. */
@Serializable data class ProposalsResponse(val proposals: List<ProposalDto>, val serverTimeMs: Long, val cursor: Long = 0, val hasMore: Boolean = false)

/** `POST /v1/coach/proposals/{id}/ack`: what the phone did with it ([ProposalDto.ACK_STATUSES]). */
@Serializable data class ProposalAck(val status: String)
