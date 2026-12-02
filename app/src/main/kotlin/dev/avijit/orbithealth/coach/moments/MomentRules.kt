package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.where
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.sync.MomentRequest as K
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Keys in [CoachMoment.facts] / [DueMoment.facts]. */
object MomentFacts {
    const val PLACE_ID = "placeId"
    const val PLACE_KIND = "placeKind"
    const val SESSION_ID = "sessionId"
    const val SESSION = "session"
    const val SESSION_UID = "sessionUid"
    const val WEEKEND = "weekend"
    const val MEAL = "meal"
    const val PROOF = "proof"
    const val SCOPE = "scope"
    const val SESSIONS = "sessions"
    const val MEALS_LOGGED = "mealsLogged"
    const val STREAK = "streak"
    const val PENDING = "pending"
    /** The mode when the moment was made (copy that depends on it, e.g. Commander's skip). */
    const val MODE = "mode"

    /**
     * The facts the server may word with, given the scopes it has: training facts only with `training`, food facts
     * only with `nutrition`. Ids never leave the phone (nor a place's own name: only its kind).
     */
    fun forServer(facts: Map<String, String>, scopes: Set<String>): Map<String, String> {
        val training = "training" in scopes
        val food = "nutrition" in scopes
        return facts.filterKeys { k ->
            when (k) {
                PLACE_KIND, SESSION, SESSIONS, WEEKEND -> training || k == WEEKEND
                MEAL, PROOF, MEALS_LOGGED -> food || k == MEAL
                STREAK, PENDING, SCOPE -> true
                else -> false
            }
        }.entries.take(K.MAX_FACTS).associate { it.key to it.value }
    }
}

/** A moment the rules say is due now, before it is worded. */
data class DueMoment(
    val kind: String,
    val topic: String? = null,
    val key: String,
    val facts: Map<String, String> = emptyMap(),
    val step: String? = null,
)

/** Everything the rules read (all local; gathered by [CoachMoments]). */
data class MomentInput(
    val now: ZonedDateTime,
    val mode: CoachMode,
    val paused: Boolean,
    val prefs: MomentPrefs,
    val history: List<CoachMoment>,
    /** The first day the proactive coach ran (GET_TO_KNOW asks during its first 7 days). */
    val firstDay: LocalDate,
    /** Today's planned session; null on a rest day or with no programme. */
    val session: SessionPlan?,
    val places: List<Place>,
    /** Sessions started today (local), finished or not. */
    val sessionsToday: List<WorkoutSessionRow>,
    val unwellToday: Boolean,
    /** Today's check-in already has a feeling or mood. */
    val checkInDone: Boolean,
    /** Main meals ("breakfast", "lunch", "dinner") with any evidence today. */
    val mealsLogged: Set<String>,
    /** The usual meal times ("lunch" to "12:30"). */
    val mealTimes: Map<String, String>,
    /** GET_TO_KNOW topics already answered (in onboarding, the forms, or a moment). */
    val answeredTopics: Set<String>,
    /** A scope the paired server supports but can't see (nutrition, training, coach_memory), or null. */
    val permissionScope: String? = null,
    val permissionAsked: Map<String, Long> = emptyMap(),
    /** Extra facts for the weekly review (sessions, meals logged, streak, pending proposals). */
    val weekFacts: Map<String, String> = emptyMap(),
    /** Hidden moments are never due. [CoachMoments] always sets this. */
    val limits: MomentLimits = MomentLimits.NONE,
)

/**
 * When the coach speaks (the spec's moments table and limits). Pure: [due] reads only [MomentInput]; the caller runs
 * it every 15 minutes and when the app opens. A moment is due from its time until its window closes (so an inexact
 * run still finds it), once per kind and day ([key]); quiet hours, the daily cap, the unwell rule, a running workout,
 * the Check-ins switches and "Less of this" all hold moments back.
 */
object MomentRules {
    val DEFAULT_HOUR = 8
    val MEAL_DEFAULTS = mapOf("breakfast" to LocalTime.of(8, 0), "lunch" to LocalTime.of(12, 30), "dinner" to LocalTime.of(19, 0))
    val MEALS = listOf("breakfast", "lunch", "dinner")
    const val MEAL_AFTER_MIN = 90L
    val GUIDE_MEAL_AT: LocalTime = LocalTime.of(20, 0)
    val GET_TO_KNOW_AT: LocalTime = LocalTime.of(18, 30)
    val EVENING_AT: LocalTime = LocalTime.of(21, 0)
    val WEEKLY_AT: LocalTime = LocalTime.of(18, 0)
    val PERMISSION_AT: LocalTime = LocalTime.of(12, 0)
    const val GET_TO_KNOW_DAYS = 7L
    const val POST_WORKOUT_AFTER_MIN = 10L
    const val PERMISSION_EVERY_DAYS = 14L
    /** A queued moment comes this long after the one before. */
    const val QUEUE_GAP_MIN = 5L
    /** A session with no end that started longer ago than this is abandoned, not running. */
    const val RUNNING_MAX_HOURS = 4L
    val TOPICS = listOf("food", "schedule", "body", "goals")
    /** Guide's evening check-in days. */
    val GUIDE_EVENING_DAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY)

    fun cap(mode: CoachMode): Int = when (mode) {
        CoachMode.GUIDE -> 2
        CoachMode.PARTNER -> 4
        CoachMode.COMMANDER -> 6
    }

    /** Whether [kind] counts toward the daily cap (follow-up steps never do). */
    fun counts(kind: String, step: String? = null): Boolean = step == null && kind != K.MORNING_PLAN && kind != K.PERMISSION_ASK

    fun key(kind: String, day: LocalDate, sub: String? = null, step: String? = null): String =
        listOfNotNull(kind, day.toString(), sub, step).joinToString(":")

    fun inQuiet(t: LocalTime, prefs: MomentPrefs): Boolean {
        val start = prefs.quietStartTime()
        val end = prefs.quietEndTime()
        return if (start == end) false else if (start < end) t >= start && t < end else t >= start || t < end
    }

    fun workoutRunning(sessions: List<WorkoutSessionRow>, now: ZonedDateTime): Boolean =
        sessions.any { it.endedAt == null && Duration.between(it.startedAt, now.toInstant()).toHours() < RUNNING_MAX_HOURS }

    /**
     * MORNING_PLAN's window for a usual [hour]: from max(hour − 1 h, quiet end) until hour + 30 min, and at least 30
     * minutes from its start (an hour inside quiet hours asks as they end).
     */
    fun morningWindow(hour: Int, prefs: MomentPrefs): Pair<LocalTime, LocalTime> {
        val at = LocalTime.of(hour.coerceIn(0, 23), 0)
        val quietEnd = prefs.quietEndTime()
        val from = if (inQuiet(at, prefs)) quietEnd else maxOf(if (hour >= 1) at.minusHours(1) else LocalTime.MIN, quietEnd)
        val until = if (from >= at) from.plusMinutes(30) else at.plusMinutes(30)
        return from to until
    }

    /** The moment to post now: one per run, so two due together come a run apart (the next one is queued). */
    fun next(i: MomentInput): DueMoment? = due(i).firstOrNull()

    /**
     * When the check should next run to catch a window as it opens: the earliest window start after now today or
     * tomorrow (quiet hours push it to their end), or [soon] after now when something is still queued.
     */
    fun nextWake(i: MomentInput, queued: Boolean): ZonedDateTime {
        val now = i.now
        if (queued) return now.plusMinutes(QUEUE_GAP_MIN)
        val times = buildList {
            val hours = i.places.mapNotNull { it.usualHour }.ifEmpty { listOf(DEFAULT_HOUR) }
            hours.forEach { add(morningWindow(it, i.prefs).first) }
            add(GET_TO_KNOW_AT); add(GUIDE_MEAL_AT); add(EVENING_AT); add(WEEKLY_AT); add(PERMISSION_AT)
            for (m in MEALS) add((i.mealTimes[m]?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: MEAL_DEFAULTS.getValue(m)).plusMinutes(MEAL_AFTER_MIN))
        }
        val candidates = (0L..1L).flatMap { d -> times.map { now.toLocalDate().plusDays(d).atTime(it).atZone(now.zone) } } +
            i.sessionsToday.mapNotNull { it.endedAt?.plusSeconds(POST_WORKOUT_AFTER_MIN * 60)?.atZone(now.zone) }
        val next = candidates.filter { it.isAfter(now) }.minOrNull() ?: now.plusHours(1)
        return if (inQuiet(next.toLocalTime(), i.prefs)) {
            val end = i.prefs.quietEndTime()
            val day = if (next.toLocalTime() < end) next.toLocalDate() else next.toLocalDate().plusDays(1)
            day.atTime(end).atZone(now.zone)
        } else next
    }

    fun due(i: MomentInput): List<DueMoment> {
        val t = i.now.toLocalTime()
        if (inQuiet(t, i.prefs) || workoutRunning(i.sessionsToday, i.now)) return emptyList()
        val today = i.now.toLocalDate()
        val keys = i.history.map { it.key }.toSet()
        var used = i.history.count { it.day == today.toString() && counts(it.kind, it.step) }
        val cap = cap(i.mode)
        val out = mutableListOf<DueMoment>()
        for (c in candidates(i)) {
            // First, so a hidden moment never takes another's place, its daily slot or a place in the queue.
            if (i.limits.hides(c.kind, c.facts)) continue
            if (c.key in keys) continue
            if (!i.prefs.on(c.kind)) continue
            if (i.unwellToday && c.kind != K.EVENING_CHECK) continue
            if (!lessAllows(c.kind, i.prefs, i.history, today)) continue
            if (counts(c.kind, c.step)) {
                if (used >= cap) continue
                used++
            }
            out += c
        }
        return out
    }

    /** "Less of this" once: half as often (none if the same kind came within the last period). */
    private fun lessAllows(kind: String, prefs: MomentPrefs, history: List<CoachMoment>, today: LocalDate): Boolean {
        if ((prefs.less[kind] ?: 0) < MomentPrefs.LESS_HALF) return true
        val period = if (kind == K.WEEKLY_REVIEW) 7L else 1L
        val from = today.minusDays(2 * period - 1)
        return history.none { it.kind == kind && it.step == null && runCatching { it.date }.getOrNull()?.let { d -> d >= from && d < today } == true }
    }

    private fun candidates(i: MomentInput): List<DueMoment> = buildList {
        val now = i.now
        val today = now.toLocalDate()
        val t = now.toLocalTime()
        val quietStart = i.prefs.quietStartTime()
        fun window(from: LocalTime, until: LocalTime = quietStart) = t >= from && (until <= from || t < until)
        val started = i.sessionsToday.isNotEmpty()
        val weekend = today.dayOfWeek == DayOfWeek.SATURDAY || today.dayOfWeek == DayOfWeek.SUNDAY

        // MORNING_PLAN: from an hour before the place's usual hour (never before quiet hours end) until 30 minutes
        // after it; a usual hour inside quiet hours asks as they end. Weekends ask where, assuming nothing.
        val session = i.session
        if (session != null && !started && i.places.isNotEmpty()) {
            val place = i.places.firstOrNull { it.kind.where() == session.where } ?: i.places.first()
            val hour = if (weekend) i.places.mapNotNull { it.usualHour }.minOrNull() ?: DEFAULT_HOUR else place.usualHour ?: DEFAULT_HOUR
            val (from, until) = morningWindow(hour, i.prefs)
            if (t >= from && t < until) {
                val facts = mutableMapOf(MomentFacts.SESSION_ID to session.id, MomentFacts.SESSION to session.name)
                if (weekend) facts[MomentFacts.WEEKEND] = "true" else {
                    facts[MomentFacts.PLACE_ID] = place.id
                    facts[MomentFacts.PLACE_KIND] = place.kind.name
                }
                add(DueMoment(K.MORNING_PLAN, key = key(K.MORNING_PLAN, today), facts = facts))
            }
        }

        // GET_TO_KNOW: the first week, one topic a day at 18:30, never-asked topics first.
        val dayIndex = java.time.temporal.ChronoUnit.DAYS.between(i.firstDay, today)
        if (dayIndex in 0 until GET_TO_KNOW_DAYS && window(GET_TO_KNOW_AT)) {
            val answered = i.answeredTopics + i.history.filter { it.kind == K.GET_TO_KNOW && it.answered }.mapNotNull { it.topic }
            // A topic still open from yesterday isn't asked twice.
            val pending = i.history.filter { it.kind == K.GET_TO_KNOW && it.open(today) }.mapNotNull { it.topic }
            val open = TOPICS.filter { it !in answered && it !in pending }
            val asked = i.history.filter { it.kind == K.GET_TO_KNOW }.groupBy { it.topic }.mapValues { (_, l) -> l.maxOf { it.createdAt } }
            open.minByOrNull { asked[it] ?: Long.MIN_VALUE }?.let { topic ->
                add(DueMoment(K.GET_TO_KNOW, topic = topic, key = key(K.GET_TO_KNOW, today)))
            }
        }

        // MEAL_CHECK: Guide (and a paused Commander) once at 20:00 when nothing is logged; Partner and Commander per
        // meal, 90 minutes after its usual time, Commander asking for the proof photo.
        val skipped = i.history.filter { it.kind == K.MEAL_CHECK && it.day == today.toString() && it.answeredReply?.id == MomentCopy.SKIPPED }
            .mapNotNull { it.facts[MomentFacts.MEAL] ?: "all" }.toSet()
        val strict = i.mode != CoachMode.GUIDE && !i.paused
        if (!strict) {
            if (i.mealsLogged.isEmpty() && skipped.isEmpty() && window(GUIDE_MEAL_AT)) add(DueMoment(K.MEAL_CHECK, key = key(K.MEAL_CHECK, today)))
        } else for (meal in MEALS) {
            if (meal in i.mealsLogged || meal in skipped) continue
            val usual = i.mealTimes[meal]?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: MEAL_DEFAULTS.getValue(meal)
            val at = usual.plusMinutes(MEAL_AFTER_MIN)
            if (at.isBefore(usual)) continue // past midnight: not today
            if (window(at)) { // until quiet hours start (Commander's dinner proof too)
                val facts = mutableMapOf(MomentFacts.MEAL to meal)
                if (i.mode == CoachMode.COMMANDER) facts[MomentFacts.PROOF] = "true"
                add(DueMoment(K.MEAL_CHECK, key = key(K.MEAL_CHECK, today, meal), facts = facts))
            }
        }

        // EVENING_CHECK: 21:00 (Guide: Mondays and Thursdays), unless today's check-in is done.
        if (!i.checkInDone && window(EVENING_AT) && (i.mode != CoachMode.GUIDE || today.dayOfWeek in GUIDE_EVENING_DAYS)) {
            add(DueMoment(K.EVENING_CHECK, key = key(K.EVENING_CHECK, today)))
        }

        // POST_WORKOUT: 10 minutes after a session ends without a feeling (for 3 hours).
        for (s in i.sessionsToday) {
            val end = s.endedAt ?: continue
            if (s.feeling != null) continue
            val since = Duration.between(end, now.toInstant()).toMinutes()
            if (since in POST_WORKOUT_AFTER_MIN until 180) {
                add(DueMoment(K.POST_WORKOUT, key = key(K.POST_WORKOUT, today, s.uid), facts = mapOf(MomentFacts.SESSION_UID to s.uid, MomentFacts.SESSION to s.name)))
            }
        }

        // MISSED_SESSION: 21:00 on a training day with no session.
        if (session != null && !started && window(EVENING_AT)) {
            add(DueMoment(K.MISSED_SESSION, key = key(K.MISSED_SESSION, today), facts = mapOf(MomentFacts.SESSION_ID to session.id, MomentFacts.SESSION to session.name, MomentFacts.MODE to i.mode.name)))
        }

        // WEEKLY_REVIEW: Sunday 18:00.
        if (today.dayOfWeek == DayOfWeek.SUNDAY && window(WEEKLY_AT)) add(DueMoment(K.WEEKLY_REVIEW, key = key(K.WEEKLY_REVIEW, today), facts = i.weekFacts))

        // PERMISSION_ASK: a scope the server can't see, at most once per scope in 14 days.
        i.permissionScope?.let { scope ->
            val last = i.permissionAsked[scope]
            val recent = last != null && now.toInstant().toEpochMilli() - last < Duration.ofDays(PERMISSION_EVERY_DAYS).toMillis()
            // The scope travels in facts only: the server validates `topic` as a get-to-know topic.
            if (!recent && window(PERMISSION_AT)) add(DueMoment(K.PERMISSION_ASK, key = key(K.PERMISSION_ASK, today, scope), facts = mapOf(MomentFacts.SCOPE to scope)))
        }
    }
}
