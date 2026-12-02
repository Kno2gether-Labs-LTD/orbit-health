package dev.avijit.orbithealth.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/*
 * 0.9 coach modes, places and the behaviour record (spec: docs/superpowers/specs/2026-11-21-coach-modes-and-places-design.md).
 * Everything here is additive: older servers never see these fields unless they list the scopes, and older phones
 * ignore them.
 */

// ---- coach context additions (sent inside CoachContextDto.session / .mode) ----

/** The coach mode: GUIDE, PARTNER or COMMANDER. [lockedUntil]: ISO date the 7-day lock ends. [paused]: Commander pause. */
@Serializable data class CoachModeDto(
    val mode: String = GUIDE,
    val lockedUntil: String? = null,
    val paused: Boolean = false,
    val strikesThisWeek: Int = 0,
) {
    companion object {
        const val GUIDE = "GUIDE"
        const val PARTNER = "PARTNER"
        const val COMMANDER = "COMMANDER"
        val MODES = setOf(GUIDE, PARTNER, COMMANDER)
    }
}

/**
 * Today's session context from the pre-session check. [placeKind]: GYM, HOME, OUTDOOR or HOTEL; [placeId] is a phone
 * id, never a name. [freeKit]: equipment free today. [minutes]: time available. [busy]: the gym is busy now.
 * [busyStations]: stations the user found busy at this place around this hour in the last 4 weeks (counts).
 */
@Serializable data class SessionContextDto(
    val placeId: String,
    val placeKind: String = "GYM",
    val freeKit: Set<String> = emptySet(),
    val minutes: Int = 45,
    val hour: Int? = null,
    val busy: Boolean = false,
    val busyStations: Map<String, Int> = emptyMap(),
)

// ---- proof (Commander meal and portion photos) ----

/**
 * `POST /v1/coach/proof` (multipart: `photo` JPEG ≤ 4 MB, `meta` this JSON). Needs the `nutrition` scope.
 * [kind]: MEAL or PORTION. [planMeal]: the meal template id the plan asked for (feedback only).
 */
@Serializable data class ProofRequest(
    val kind: String = MEAL,
    val planMeal: String? = null,
    val portionGrams: Int? = null,
    val zone: String? = null,
) {
    companion object {
        const val MEAL = "MEAL"
        const val PORTION = "PORTION"
    }
}

/**
 * The judgement. [verdict]: FOOD, NOT_FOOD or UNCLEAR; [judged] false when no vision model is configured or judging
 * failed (the phone then counts the proof as submitted, unjudged, never a miss). [readingGrams]: a kitchen-scale
 * display reading when [ProofRequest.kind] is PORTION and one was read. [matchesPlan]: feedback only.
 */
@Serializable data class ProofResponse(
    val judged: Boolean,
    val verdict: String = UNCLEAR,
    val confidence: Double = 0.0,
    val items: List<String> = emptyList(),
    val grams: Int? = null,
    val readingGrams: Int? = null,
    val matchesPlan: Boolean? = null,
    val note: String? = null,
    val model: String? = null,
) {
    companion object {
        const val FOOD = "FOOD"
        const val NOT_FOOD = "NOT_FOOD"
        const val UNCLEAR = "UNCLEAR"
        /** Only NOT_FOOD at or above this confidence is a miss. */
        const val MISS_CONFIDENCE = 0.75
    }
}

// ---- behaviour record (scope INSIGHTS) ----

/**
 * One event in the behaviour record. No names, free text or photos: only ids, a [kind] from [KINDS], the [mode] at
 * the time and small enum/number [attrs]. [uid] makes ingest idempotent.
 */
@Serializable data class InsightEventDto(
    val uid: String,
    val atMs: Long,
    val kind: String,
    val mode: String = CoachModeDto.GUIDE,
    val attrs: JsonObject = JsonObject(emptyMap()),
) {
    companion object {
        const val MODE_CHOSEN = "mode_chosen"
        const val MODE_CHANGED = "mode_changed"
        const val MODE_LOCK_REFUSED = "mode_lock_refused"
        const val CHECK_IN = "check_in"
        const val UNWELL = "unwell"
        const val PROOF_REQUESTED = "proof_requested"
        const val PROOF_SUBMITTED = "proof_submitted"
        const val PROOF_JUDGED = "proof_judged"
        const val MISS = "miss"
        const val STRIKE = "strike"
        const val WARNING = "warning"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val MAKEUP_ADDED = "makeup_added"
        const val SESSION_STARTED = "session_started"
        const val SESSION_FINISHED = "session_finished"
        const val SESSION_SKIPPED = "session_skipped"
        const val PRECHECK = "precheck" // attrs: same (bool), minutes, busy, freeKitCount
        const val MACHINE_BUSY = "machine_busy" // attrs: station, choice = WAIT | SWAP | LATER
        const val SET_LOGGED = "set_logged"
        const val PROPOSAL = "proposal" // attrs: proposalKind, status, big, source
        const val AGENT_ANSWER = "agent_answer" // attrs: tools (count), latencyMs, model
        const val SCREEN_TIME = "screen_time" // attrs: minutes, targetMin
        const val MOMENT_SHOWN = "moment_shown" // attrs: momentKind
        const val MOMENT_ANSWERED = "moment_answered" // attrs: momentKind, choice
        const val MOMENT_SNOOZED = "moment_snoozed" // attrs: momentKind
        const val MOMENT_LESS = "moment_less" // attrs: momentKind
        const val OFF_PLAN = "off_plan" // attrs: where
        val KINDS = setOf(
            MODE_CHOSEN, MODE_CHANGED, MODE_LOCK_REFUSED, CHECK_IN, UNWELL, PROOF_REQUESTED, PROOF_SUBMITTED,
            PROOF_JUDGED, MISS, STRIKE, WARNING, PAUSE, RESUME, MAKEUP_ADDED, SESSION_STARTED, SESSION_FINISHED,
            SESSION_SKIPPED, PRECHECK, MACHINE_BUSY, SET_LOGGED, PROPOSAL, AGENT_ANSWER, SCREEN_TIME,
            MOMENT_SHOWN, MOMENT_ANSWERED, MOMENT_SNOOZED, MOMENT_LESS, OFF_PLAN,
        )
        const val MAX_ATTRS = 12
        const val MAX_PER_BATCH = 2000
    }
}

/** IngestBatch.insights (scope INSIGHTS). */
@Serializable data class InsightsSection(val events: List<InsightEventDto> = emptyList())

// ---- proactive coach moments (spec: docs/superpowers/specs/2026-11-22-proactive-coach-design.md) ----

/**
 * `POST /v1/coach/moment`: the phone decided a coach moment is due and asks the server to word it. [kind] from
 * [KINDS]; [topic] for GET_TO_KNOW ("food", "schedule", "body", "goals"). [facts]: short key/values the wording may
 * use (e.g. "place" to "Gym", "session" to "Lower body", "mealsLogged" to "1"); nothing else may be invented.
 */
@Serializable data class MomentRequest(
    val kind: String,
    val topic: String? = null,
    val context: CoachContextDto = CoachContextDto(),
    val facts: Map<String, String> = emptyMap(),
    val zone: String? = null,
) {
    companion object {
        const val MORNING_PLAN = "MORNING_PLAN"
        const val GET_TO_KNOW = "GET_TO_KNOW"
        const val MEAL_CHECK = "MEAL_CHECK"
        const val EVENING_CHECK = "EVENING_CHECK"
        const val POST_WORKOUT = "POST_WORKOUT"
        const val MISSED_SESSION = "MISSED_SESSION"
        const val WEEKLY_REVIEW = "WEEKLY_REVIEW"
        const val PERMISSION_ASK = "PERMISSION_ASK"
        val KINDS = setOf(MORNING_PLAN, GET_TO_KNOW, MEAL_CHECK, EVENING_CHECK, POST_WORKOUT, MISSED_SESSION, WEEKLY_REVIEW, PERMISSION_ASK)
        val TOPICS = setOf("food", "schedule", "body", "goals")
        const val MAX_FACTS = 12
        const val MAX_TEXT = 240
    }
}

/** The worded moment (≤ [MomentRequest.MAX_TEXT] chars). A 204 instead means: no model, use the phone's template. */
@Serializable data class MomentResponse(val text: String, val model: String? = null)
