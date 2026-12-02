package dev.avijit.orbithealth.scale

import dev.avijit.orbithealth.ring.Sex
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * Talks to one connected scale. A scale has no history paging or settings like a ring: a session is a short handshake
 * (time, who is weighing, unit) followed by whatever the scale sends while someone stands on it.
 */
interface ScaleDriver {
    /**
     * Runs one weigh-in session for [user]: sends the family's handshake, then emits [ScaleEvent]s until the scale
     * disconnects (the flow completes) or the collector cancels. Stored (offline) records are acknowledged only when
     * the collector calls [ScaleEvent.Stored.ack] after saving them, so the scale never drops a record the phone
     * failed to keep.
     */
    fun session(user: ScaleUser): Flow<ScaleEvent>
}

/** What a scale reports during a session. */
sealed interface ScaleEvent {
    /** A moving reading while someone stands on the scale; [stable] once the scale says the number settled. */
    data class Live(val kg: Double, val stable: Boolean) : ScaleEvent

    /**
     * The settled result. [impedanceOhm] is null when the scale measured none (shoes on, or weight-only mode).
     * [vendorBmi] / [vendorFatPct] are the scale's own numbers when it sends them (null otherwise); Orbit computes its
     * own estimates from weight and impedance and only shows these for comparison. [slot] is the scale's user slot.
     */
    data class Final(
        val kg: Double,
        val impedanceOhm: Int?,
        val vendorBmi: Double? = null,
        val vendorFatPct: Double? = null,
        val slot: Int? = null,
    ) : ScaleEvent

    /**
     * Weigh-ins the scale kept while no phone was connected. Call [ack] once they are saved: the scale then deletes
     * them. Without an ack the scale keeps them and sends them again next time.
     */
    class Stored(val records: List<StoredWeighIn>, val ack: suspend () -> Unit = {}) : ScaleEvent {
        override fun toString() = "Stored($records)"
    }

    /** Battery level 0..100. */
    data class Battery(val pct: Int) : ScaleEvent

    /** The handshake was sent; the scale is ready for someone to step on. */
    data object Ready : ScaleEvent
}

/** One weigh-in the scale stored offline, with the time it happened (worked out from the scale's "seconds ago"). */
data class StoredWeighIn(
    val at: Instant,
    val kg: Double,
    val impedanceOhm: Int?,
    val vendorBmi: Double? = null,
    val vendorFatPct: Double? = null,
    val slot: Int? = null,
)

/**
 * Who is weighing, as the scale's handshake needs it. [slot] is the scale's user slot: [GUEST_SLOT] by default, so the
 * slots the vendor app set up (1..8) are never touched. [baseWeightKg] is the latest known weight (the scale uses it to
 * tell users apart).
 */
data class ScaleUser(
    val sex: Sex,
    val birthDate: LocalDate,
    val heightCm: Double,
    val baseWeightKg: Double,
    val slot: Int = GUEST_SLOT,
    val athlete: Boolean = false,
) {
    init {
        require(slot in 0..9) { "slot must be 0..9, was $slot" }
        require(heightCm > 0 && baseWeightKg > 0) { "height and weight must be positive" }
    }

    companion object {
        /** The guest slot: the scale measures without matching or storing a user. */
        const val GUEST_SLOT = 9
    }
}
