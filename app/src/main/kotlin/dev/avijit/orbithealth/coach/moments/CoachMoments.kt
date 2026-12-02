package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.platform.CheckIn
import dev.avijit.orbithealth.coach.platform.InsightLog
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.MomentRequest as K
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the moment rules read, over the app's stores (AppGraph) or fakes. */
interface MomentSources {
    /** With the rules that apply now (modeRules), so never Commander while it's blocked. */
    suspend fun mode(): ModeState
    /** What's hidden now, from a fresh read. If it can't be read, it throws or gives [MomentLimits.UNREADABLE]. */
    suspend fun limits(): MomentLimits
    suspend fun todaySession(today: LocalDate): SessionPlan?
    suspend fun places(): List<Place>
    suspend fun sessionsOn(today: LocalDate): List<WorkoutSessionRow>
    suspend fun checkIn(today: LocalDate): CheckIn?
    suspend fun mealsLogged(today: LocalDate): Set<String>
    suspend fun mealTimes(): Map<String, String>
    suspend fun answeredTopics(): Set<String>
    /** A scope the paired server supports but can't see (nutrition, training, coach_memory); null when none or unpaired. */
    suspend fun permissionScope(): String?
    /** Whether [scope] can be asked for now: paired, supported by the server and not yet granted. */
    suspend fun canAsk(scope: String): Boolean
    suspend fun weekFacts(today: LocalDate): Map<String, String>
}

/** Words a moment on the paired server; null (not paired, offline, an error or a 204) means: use the template. */
fun interface MomentWording {
    suspend fun word(d: DueMoment, mode: ModeState): String?
}

/** Wakes the moment check at [epochMs] (an inexact, idle-allowed alarm), besides the 15-minute worker. */
fun interface MomentWaker {
    fun wakeAt(epochMs: Long)
}

/** Posts and clears coach notifications ("Coach" channel). [allowed] is POST_NOTIFICATIONS. */
interface MomentNotifier {
    fun allowed(): Boolean
    fun show(m: CoachMoment)
    fun cancel(m: CoachMoment)
}

/**
 * The proactive coach on the phone: [check] (every 15 minutes, and when the app opens) creates the moments
 * [MomentRules] says are due, worded by the server when it can, else by [MomentCopy]; each lands in the chat thread
 * and, when allowed, as a notification. [answer] applies a reply ([MomentEffects]) from the chat or a notification
 * action, collapsing the moment to the chosen reply. The behaviour record gets moment_shown, moment_answered,
 * moment_snoozed and moment_less (attribute `momentKind`).
 */
class CoachMoments(
    val store: CoachThreadStore,
    private val sources: MomentSources,
    private val actions: MomentActions,
    private val wording: MomentWording,
    private val notifier: MomentNotifier,
    private val insights: InsightLog,
    private val clock: Clock,
    private val zone: () -> ZoneId = { clock.zone },
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
    private val waker: MomentWaker = MomentWaker { },
    /** How long the server may take to word a moment before the template is used. */
    private val wordingTimeoutMs: Long = WORDING_TIMEOUT_MS,
) {
    private val effects = MomentEffects(actions)
    private val lock = Mutex()

    private fun now(): ZonedDateTime = ZonedDateTime.now(clock.withZone(zone()))

    /**
     * Posts at most one due moment (the rest are queued for the next run, woken a few minutes later) and re-posts
     * snoozed moments whose hour is up. The server words it outside the lock, for at most [wordingTimeoutMs]. Returns
     * the moments created. Never throws.
     */
    suspend fun check(): List<CoachMoment> {
        try {
            val (due, mode) = lock.withLock {
                val now = now()
                val input = input(now)
                renotifySnoozed(now, input)
                val all = MomentRules.due(input)
                runCatching { waker.wakeAt(MomentRules.nextWake(input, queued = all.size > 1).toInstant().toEpochMilli()) }
                all.firstOrNull() to sources.mode()
            }
            due ?: return emptyList()
            // Read again just before anything is sent, and again before it's posted.
            if (noLongerApplies(due, mode)) return emptyList()
            val worded = word(due, mode)
            return lock.withLock {
                // Another run may have posted it meanwhile.
                if (store.current().moments.any { it.key == due.key } || noLongerApplies(due, mode)) emptyList() else listOf(create(due, mode, notify = true, worded = worded))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return emptyList()
        }
    }

    /** If protection can't be read, it counts as on. Never logged. */
    private suspend fun limits(): MomentLimits = try {
        sources.limits()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        MomentLimits.UNREADABLE
    }

    private suspend fun noLongerApplies(d: DueMoment, mode: ModeState): Boolean = limits().hides(d.kind, d.facts) || sources.mode().mode != mode.mode

    private suspend fun input(now: ZonedDateTime): MomentInput {
        val today = now.toLocalDate()
        var thread = store.current()
        if (thread.firstDay == null) thread = store.update { it.copy(firstDay = today.toString()) }
        val mode = sources.mode()
        val checkIn = sources.checkIn(today)
        return MomentInput(
            now = now, mode = mode.mode, paused = mode.paused, prefs = thread.prefs, history = thread.moments,
            firstDay = thread.firstDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today,
            session = sources.todaySession(today), places = sources.places(), sessionsToday = sources.sessionsOn(today),
            unwellToday = checkIn?.unwell == true, checkInDone = checkIn?.feeling != null || checkIn?.mood != null,
            mealsLogged = sources.mealsLogged(today), mealTimes = sources.mealTimes(), answeredTopics = sources.answeredTopics(),
            permissionScope = sources.permissionScope(), permissionAsked = thread.permissionAsked,
            weekFacts = if (today.dayOfWeek == java.time.DayOfWeek.SUNDAY) sources.weekFacts(today) else emptyMap(),
            limits = limits(),
        )
    }

    /** Snoozed moments whose hour is up, posted again: only while still open, outside quiet hours and no workout is on. */
    private fun renotifySnoozed(now: ZonedDateTime, input: MomentInput) {
        if (MomentRules.inQuiet(now.toLocalTime(), input.prefs) || MomentRules.workoutRunning(input.sessionsToday, now)) return
        val ms = now.toInstant().toEpochMilli()
        val today = now.toLocalDate()
        val due = store.current().moments.filter { it.snoozedUntil != null && it.snoozedUntil <= ms && it.open(today) && !input.limits.hides(it.kind, it.facts) }
        if (due.isEmpty()) return
        val ids = due.map { it.id }.toSet()
        store.update { t -> t.copy(moments = t.moments.map { if (it.id in ids) it.copy(snoozedUntil = null, notified = notifier.allowed(), createdAt = ms) else it }) }
        if (notifier.allowed()) store.current().moments.filter { it.id in ids }.forEach(notifier::show)
    }

    /** The server's wording, or null (follow-up steps are always the phone's own short line). */
    private suspend fun word(d: DueMoment, mode: ModeState): String? {
        if (d.step != null) return null
        return try {
            kotlinx.coroutines.withTimeoutOrNull(wordingTimeoutMs) { wording.word(d, mode) }?.trim()?.take(K.MAX_TEXT)?.ifBlank { null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun create(d: DueMoment, mode: ModeState, notify: Boolean, worded: String? = null): CoachMoment {
        val now = now()
        val places = sources.places()
        val m = CoachMoment(
            id = newId(), kind = d.kind, topic = d.topic, createdAt = now.toInstant().toEpochMilli(),
            text = worded ?: MomentCopy.text(d, mode.mode, now.toLocalTime()), replies = MomentCopy.replies(d, places, mode.mode),
            key = d.key, day = now.toLocalDate().toString(), facts = d.facts, step = d.step,
            notified = notify && notifier.allowed(), model = worded != null,
        )
        val scope = d.facts[MomentFacts.SCOPE]
        store.update { t ->
            t.copy(
                moments = t.moments + m,
                permissionAsked = if (d.kind == K.PERMISSION_ASK && scope != null) t.permissionAsked + (scope to m.createdAt) else t.permissionAsked,
            )
        }
        if (m.notified) notifier.show(m)
        if (d.step == null) insights.log(InsightEventDto.MOMENT_SHOWN, mapOf(ATTR_KIND to d.kind))
        return m
    }

    /**
     * Applies [replyId] to moment [momentId] (a chip or a notification action). Null when the moment is gone, already
     * answered, expired, or hidden now (it's kept for later). A follow-up step comes as a new moment (notified when [fromNotification]).
     */
    suspend fun answer(momentId: String, replyId: String, fromNotification: Boolean = false): MomentOutcome? = lock.withLock {
        val today = now().toLocalDate()
        val m = store.current().moments.firstOrNull { it.id == momentId } ?: return@withLock null
        // Answered elsewhere, expired or an unknown reply: the notification is stale, so it goes.
        if (!m.open(today)) { notifier.cancel(m); return@withLock null }
        if (limits().hides(m.kind, m.facts)) return@withLock null
        val reply = m.replies.firstOrNull { it.id == replyId } ?: run { notifier.cancel(m); return@withLock null }
        markAnswered(m, reply, null)
        notifier.cancel(m)
        val outcome = try {
            effects.apply(m, reply, today)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MomentOutcome("That didn't work. Try again from the app.")
        }
        if (outcome.outcome != null) store.update { t -> t.copy(moments = t.moments.map { if (it.id == m.id) it.copy(outcome = outcome.outcome) else it }) }
        insights.log(InsightEventDto.MOMENT_ANSWERED, mapOf(ATTR_KIND to m.kind, "choice" to choiceCode(replyId, m.kind)))
        outcome.followUp?.let { create(it, sources.mode(), notify = fromNotification) }
        outcome
    }

    /** Free text typed while [momentId] is open: kept where it belongs (a get-to-know answer); the moment collapses to it. */
    suspend fun answerText(momentId: String, text: String): MomentOutcome? = lock.withLock {
        val today = now().toLocalDate()
        val m = store.current().moments.firstOrNull { it.id == momentId } ?: return@withLock null
        if (!m.open(today)) { notifier.cancel(m); return@withLock null }
        val outcome = effects.applyText(m, text)
        markAnswered(m, MomentReply("text", text.trim().take(80)), outcome.outcome)
        notifier.cancel(m)
        insights.log(InsightEventDto.MOMENT_ANSWERED, mapOf(ATTR_KIND to m.kind, "choice" to choiceCode("text", m.kind)))
        outcome
    }

    private fun markAnswered(m: CoachMoment, reply: MomentReply, outcome: String?) {
        val at = clock.millis()
        store.update { t -> t.copy(moments = t.moments.map { if (it.id == m.id) it.copy(answeredReply = reply, answeredAt = at, snoozedUntil = null, outcome = outcome ?: it.outcome) else it }) }
    }

    /** "Snooze 1 h": hidden from the chat and posted again an hour from now (or after quiet hours). */
    suspend fun snooze(momentId: String) {
        val m = store.current().moments.firstOrNull { it.id == momentId } ?: return
        val until = clock.millis() + SNOOZE_MS
        store.update { t -> t.copy(moments = t.moments.map { if (it.id == momentId) it.copy(snoozedUntil = until, notified = false) else it }) }
        notifier.cancel(m)
        insights.log(InsightEventDto.MOMENT_SNOOZED, mapOf(ATTR_KIND to m.kind))
    }

    /** "Less of this": half as often; a second time turns the kind off (both undone in You › Coach › Check-ins). */
    suspend fun less(momentId: String) {
        val m = store.current().moments.firstOrNull { it.id == momentId } ?: return
        store.update { t -> t.copy(prefs = t.prefs.copy(less = t.prefs.less + (m.kind to ((t.prefs.less[m.kind] ?: 0) + 1).coerceAtMost(MomentPrefs.LESS_OFF)))) }
        insights.log(InsightEventDto.MOMENT_LESS, mapOf(ATTR_KIND to m.kind))
    }

    fun setKind(kind: String, on: Boolean) = store.update { t ->
        t.copy(prefs = t.prefs.copy(off = if (on) t.prefs.off - kind else t.prefs.off + kind, less = if (on) t.prefs.less - kind else t.prefs.less))
    }

    fun resetLess() = store.update { t -> t.copy(prefs = t.prefs.copy(less = emptyMap())) }

    fun setQuietHours(start: String, end: String) = store.update { t -> t.copy(prefs = t.prefs.copy(quietStart = start, quietEnd = end)) }

    /** The newest moment the user can still answer today (typing replies to it), or null. */
    fun openMoment(): CoachMoment? {
        val today = now().toLocalDate()
        val ms = clock.millis()
        return store.current().moments.lastOrNull { it.open(today) && (it.snoozedUntil ?: 0) <= ms }
    }

    /**
     * The chat needs [scope] the server can't see: an inline PERMISSION_ASK (not notified), at most once per scope
     * in 14 days and only for a scope the server lists. Returns it, or null.
     */
    suspend fun askForScope(scope: String): CoachMoment? = lock.withLock {
        val now = now()
        val t = store.current()
        if (!t.prefs.on(K.PERMISSION_ASK) || !sources.canAsk(scope)) return@withLock null
        val last = t.permissionAsked[scope]
        if (last != null && now.toInstant().toEpochMilli() - last < java.time.Duration.ofDays(MomentRules.PERMISSION_EVERY_DAYS).toMillis()) return@withLock null
        val d = DueMoment(K.PERMISSION_ASK, key = MomentRules.key(K.PERMISSION_ASK, now.toLocalDate(), scope), facts = mapOf(MomentFacts.SCOPE to scope))
        if (t.moments.any { it.key == d.key }) return@withLock null
        // The phone's own line: an inline card never waits on the server under the lock.
        create(d, sources.mode(), notify = false)
    }

    companion object {
        const val SNOOZE_MS = 3_600_000L
        const val WORDING_TIMEOUT_MS = 8_000L
        const val ATTR_KIND = "momentKind"

        /** Choice codes the behaviour record may carry as they are: none says anything about health, diet or body. */
        val SAFE_CHOICES = setOf(
            "place", "not_today", "short", "move", "skip", "elsewhere", "photo", "type", "skipped_meal",
            "easy", "solid", "brutal", "see_plan", "turn_on", "not_now",
        )
        /** Categories a sensitive reply collapses to (never its value: "limit:knees" is logged as "limit"). */
        private val CATEGORIES = mapOf(
            "limit" to "limit", "food" to "food", "sore" to "sore", "pain" to "sore", "feel" to "feel", "goal" to "goal",
            "time" to "schedule", "days" to "schedule",
        )

        /**
         * The reply as a code for the record (it reaches the server with INSIGHTS, outside the nutrition and coach
         * scopes): an allowlisted code, else its category, else "other". No value after a colon is ever logged.
         */
        fun choiceCode(replyId: String, kind: String? = null): String {
            val head = replyId.substringBefore(':')
            val code = when {
                head == "place" -> "place"
                replyId == MomentCopy.SKIPPED -> "skipped_meal"
                replyId == MomentCopy.PROOF -> "photo"
                kind == K.POST_WORKOUT && head == "feel" -> replyId.substringAfter(':')
                else -> replyId
            }
            return when {
                code in SAFE_CHOICES -> code
                else -> CATEGORIES[head] ?: "other"
            }
        }
    }
}
