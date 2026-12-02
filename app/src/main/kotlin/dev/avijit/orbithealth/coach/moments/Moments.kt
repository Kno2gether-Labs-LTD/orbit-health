package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.sync.MomentRequest
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.Serializable

/*
 * 0.9 proactive coach (docs/superpowers/specs/2026-11-22-proactive-coach-design.md): the phone decides when the coach
 * speaks (MomentRules), the paired server words it when it can (else MomentCopy's templates), and the tapped reply
 * changes the plan (MomentEffects). Everything here is kept in one sealed file on the phone (CoachThreadStore): no
 * Room schema change.
 */

/** One quick reply: [id] is what the effect reads ("place:gym", "not_today"); [label] what the chip shows. */
@Serializable data class MomentReply(val id: String, val label: String)

/**
 * A coach moment in the chat (and usually a notification).
 * - [kind]: one of [MomentRequest.KINDS]; [topic] for GET_TO_KNOW ("food", "schedule", "body", "goals") or the scope
 *   for PERMISSION_ASK.
 * - [key]: the de-duplication key, "KIND:date" plus a sub-key where a kind may come more than once a day (a meal, a
 *   session); a follow-up step adds ":step".
 * - [day]: the local date it belongs to; its replies expire with the day.
 * - [facts]: what the wording and the effects need (ids and short codes; the server sees only [MomentFacts.forServer]).
 * - [step]: a follow-up's step ("soreness", "days"); follow-ups never count toward the daily cap.
 * - [answeredReply]: the chosen reply (the bubble collapses to it); [outcome] a short line on what changed.
 */
@Serializable data class CoachMoment(
    val id: String,
    val kind: String,
    val topic: String? = null,
    val createdAt: Long,
    val text: String,
    val replies: List<MomentReply>,
    val answeredReply: MomentReply? = null,
    val snoozedUntil: Long? = null,
    val notified: Boolean = false,
    val key: String,
    val day: String,
    val facts: Map<String, String> = emptyMap(),
    val step: String? = null,
    val outcome: String? = null,
    val answeredAt: Long? = null,
    /** Worded by the server's model (else a template). */
    val model: Boolean = false,
) {
    val answered: Boolean get() = answeredReply != null
    val date: LocalDate get() = LocalDate.parse(day)

    /** The last day its replies work: the day itself; a get-to-know question 2 days (then re-asked later by the rules). */
    val lastDay: LocalDate get() = when (kind) {
        MomentRequest.GET_TO_KNOW -> date.plusDays(GET_TO_KNOW_OPEN_DAYS - 1)
        MomentRequest.PERMISSION_ASK -> date.plusDays(PERMISSION_OPEN_DAYS - 1)
        else -> date
    }

    /** Whether its replies still work on [today]. */
    fun open(today: LocalDate): Boolean = !answered && today >= date && today <= lastDay

    /** When its notification should go away on its own: the end of [lastDay]. */
    fun validUntil(zone: java.time.ZoneId): Long = lastDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    companion object {
        const val GET_TO_KNOW_OPEN_DAYS = 2L
        const val PERMISSION_OPEN_DAYS = 7L
    }
}

/**
 * You › Coach › Check-ins: kinds switched [off]; [less] per kind (1: half as often, 2: off, set by "Less of this");
 * quiet hours [quietStart]–[quietEnd] ("HH:mm", local, may wrap past midnight).
 */
@Serializable data class MomentPrefs(
    val off: Set<String> = emptySet(),
    val less: Map<String, Int> = emptyMap(),
    val quietStart: String = DEFAULT_QUIET_START,
    val quietEnd: String = DEFAULT_QUIET_END,
) {
    fun quietStartTime(): LocalTime = parse(quietStart) ?: LocalTime.of(21, 30)
    fun quietEndTime(): LocalTime = parse(quietEnd) ?: LocalTime.of(7, 30)

    /** Whether [kind] is on: not switched off and not turned off by a second "Less of this". */
    fun on(kind: String): Boolean = kind !in off && (less[kind] ?: 0) < LESS_OFF

    companion object {
        const val DEFAULT_QUIET_START = "21:30"
        const val DEFAULT_QUIET_END = "07:30"
        const val LESS_HALF = 1
        const val LESS_OFF = 2
        private fun parse(s: String) = runCatching { LocalTime.parse(s) }.getOrNull()
    }
}

/** One chat turn kept with the thread ([user] or the agent), bound to the pairing it was had with. */
@Serializable data class StoredTurn(val id: Long, val user: Boolean, val text: String, val provenance: String? = null, val at: Long = 0)

/**
 * The whole coach thread on the phone: the moments, the chat with the paired server ([chatPairing] the device id it
 * belongs to), the check-in settings, the first day the proactive coach ran (GET_TO_KNOW's first week) and when each
 * scope was last asked about.
 */
@Serializable data class CoachThread(
    val moments: List<CoachMoment> = emptyList(),
    val chatPairing: String? = null,
    val chat: List<StoredTurn> = emptyList(),
    val nextTurnId: Long = 0,
    val prefs: MomentPrefs = MomentPrefs(),
    val firstDay: String? = null,
    val permissionAsked: Map<String, Long> = emptyMap(),
) {
    companion object {
        /** Older moments are dropped (the newest kept): the thread stays small. */
        const val MAX_MOMENTS = 300
        const val MAX_TURNS = 200
    }
}

/** What the kinds are called in You › Coach › Check-ins. */
object MomentKinds {
    val ALL = listOf(
        MomentRequest.MORNING_PLAN, MomentRequest.GET_TO_KNOW, MomentRequest.MEAL_CHECK, MomentRequest.EVENING_CHECK,
        MomentRequest.POST_WORKOUT, MomentRequest.MISSED_SESSION, MomentRequest.WEEKLY_REVIEW, MomentRequest.PERMISSION_ASK,
    )

    fun label(kind: String): String = when (kind) {
        MomentRequest.MORNING_PLAN -> "Morning plan"
        MomentRequest.GET_TO_KNOW -> "Getting to know you"
        MomentRequest.MEAL_CHECK -> "Meal check"
        MomentRequest.EVENING_CHECK -> "Evening check-in"
        MomentRequest.POST_WORKOUT -> "After a workout"
        MomentRequest.MISSED_SESSION -> "Missed session"
        MomentRequest.WEEKLY_REVIEW -> "Weekly review"
        MomentRequest.PERMISSION_ASK -> "What your server can see"
        else -> kind
    }

    fun detail(kind: String): String = when (kind) {
        MomentRequest.MORNING_PLAN -> "Where you're training, before your usual time"
        MomentRequest.GET_TO_KNOW -> "One question a day in your first week"
        MomentRequest.MEAL_CHECK -> "When a meal isn't logged yet"
        MomentRequest.EVENING_CHECK -> "Mood and soreness at 21:00"
        MomentRequest.POST_WORKOUT -> "How the session felt"
        MomentRequest.MISSED_SESSION -> "Move it, skip it, or tell me you trained elsewhere"
        MomentRequest.WEEKLY_REVIEW -> "Sunday at 18:00"
        MomentRequest.PERMISSION_ASK -> "At most once per data group every 14 days"
        else -> ""
    }
}

/**
 * Moments are kept for days, so an old one may no longer apply. Commander's strike and proof ones are hidden while
 * Commander is blocked, and ones about a planned session are hidden while protection is on. Nothing is deleted.
 */
fun hiddenNow(kind: String, facts: Map<String, String>, commanderBlocked: Boolean, care: Boolean): Boolean =
    (commanderBlocked && (facts[MomentFacts.MODE] == "COMMANDER" || facts[MomentFacts.PROOF] == "true")) ||
        (care && (kind == MomentRequest.MORNING_PLAN || kind == MomentRequest.MISSED_SESSION))

/** What [hiddenNow] needs, read together. */
data class MomentLimits(val commanderBlocked: Boolean, val care: Boolean) {
    fun hides(kind: String, facts: Map<String, String>): Boolean = hiddenNow(kind, facts, commanderBlocked, care)

    companion object {
        val NONE = MomentLimits(commanderBlocked = false, care = false)
        /** Can't be read, so protected. */
        val UNREADABLE = MomentLimits(commanderBlocked = true, care = true)
    }
}
