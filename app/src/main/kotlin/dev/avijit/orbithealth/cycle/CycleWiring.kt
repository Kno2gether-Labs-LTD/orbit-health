package dev.avijit.orbithealth.cycle

import dev.avijit.orbithealth.ui.cycle.reminderOn
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen

/** Implemented by the app, so the receivers can reach [CycleWiring] (tests use their own application). */
interface CycleWiringHost {
    val cycleWiring: CycleWiring
}

/**
 * The cycle's Android wiring, kept out of AppGraph so it can be tested on a real database: the private period reminder
 * (its alarm, what the receiver does when it fires, and the re-arm after a reboot, an update or a clock change) and
 * saving the Today suggestion's dismissal. Nothing here is ever logged, not even a failure.
 *
 * Protection comes from [gate]; unknown counts as on, so the reminder is cancelled. [quiet] is the quiet hours in force.
 */
class CycleWiring(
    private val repo: suspend () -> CycleRepository,
    private val gate: CareGate,
    private val reminder: CycleReminder,
    private val quiet: Flow<QuietHours?>,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    /**
     * After a reboot, an app update, or a clock or time-zone change: if it's due now (09:00 passed while the phone was off,
     * or she landed where it's later), it's sent now, once per period. Otherwise it's re-armed, or cancelled.
     */
    suspend fun rearm() = check()

    /** The reminder's alarm went off: everything is checked again, it's sent at most once per period, then re-armed. */
    suspend fun fired() = check()

    private suspend fun check() {
        val r = repo()
        apply(r, r.settings.first(), r.view().first(), gate.current(), quiet.first())
    }

    /** Sent now if it's due (the claim keeps it to once per period), never cancelled just because 09:00 has passed. */
    private suspend fun apply(r: CycleRepository, s: CycleSettings, v: CycleView, care: CareState?, q: QuietHours?) {
        val on = care != null && reminderOn(s, care)
        val at = now()
        if (CycleReminder.due(v, on, at, q)) reminder.fired(v, on, at, q, r::claimReminder) else reminder.reschedule(v, on, at, q)
    }

    /**
     * Keeps the reminder in step with her log, cycle settings, protection, the date (the view reloads at midnight and
     * after a time-zone change) and the quiet hours. Runs until cancelled; a failed read is tried again after a minute.
     */
    suspend fun follow() {
        flow { val r = repo(); emitAll(combine(r.settings, r.view(), gate.known, quiet) { s, v, c, q -> Input(r, s, v, c, q) }) }
            .retryWhen { _, _ -> delay(RETRY_MS); true }
            .collect { (r, s, v, c, q) -> runCatching { apply(r, s, v, c, q) } }
    }

    /** Today's one-time suggestion was opened or put off: it doesn't come back. */
    suspend fun dismissSuggestion() = repo().update { it.copy(suggestionDismissed = true) }

    private data class Input(val r: CycleRepository, val s: CycleSettings, val v: CycleView, val c: CareState?, val q: QuietHours?)

    private companion object {
        const val RETRY_MS = 60_000L
    }
}
