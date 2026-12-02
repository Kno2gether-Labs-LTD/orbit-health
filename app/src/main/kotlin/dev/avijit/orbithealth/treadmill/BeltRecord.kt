package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.coach.engine.PREGNANCY_MAX_KMH
import dev.avijit.orbithealth.ftms.BeltPhase
import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.TrainingStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What one link knows about the belt, whether protection is on or off (R79, R82, R84, R86). The link updates it as each
 * message arrives and each command is written, in that order. It only keeps a record: it never sends or waits for
 * anything. Each link has a new one that starts as unknown, so nothing carries over from an old connection.
 *
 * Some machines go back to their old speed after a pause. So a walk only starts with a clean record after a **full
 * stop**, and anything unknown counts as fast. These are full stops:
 * - The machine reports Stopped (Machine Status), or idle or post-workout (Training Status, including when connecting).
 *   If its last reading was moving, it must then reach 0.
 * - Our Stop is confirmed, and a 0 reading arrives after that Stop was written.
 *
 * Before the full stop is complete, a faster reading, or a report that it's running, started or paused, cancels that
 * stop. Once it's complete, a report that it's paused cancels it. Otherwise the belt's next start uses it up, even if
 * it's from the console. A pause, a 0 reading, a resume, the safety key and errors are never full stops, and nothing
 * times out into one.
 *
 * Without Training Status, connecting doesn't show whether the belt was paused. So the first walk can't be resumed
 * during protection until there's a full stop. A machine that wrongly reports idle while it's paused, or never reports
 * a pause, can't be told apart from one that's stopped. Check this on real treadmills.
 */
class BeltRecord(private val now: () -> Long) {
    private enum class Stop { NONE, SLOWING, FULL }
    private class Reading(val kmh: Double, val atMs: Long)
    private class OurStop(val id: Int) { var confirmed = false; var still = false }

    private var trainingStatus = false
    private var latest: Reading? = null
    private var stop = Stop.NONE
    private var ourStop: OurStop? = null
    private var stopIds = 0

    /** The belt or its target was above the limit since it last started from a full stop, or that's unknown. */
    private var wasFast = true
    /** A moving reading arrived while it wasn't slowing down. */
    private var speedRead = false
    /** We sent Pause, so the readings may just be it slowing down. */
    private var pausing = false
    /** Without Training Status: the machine reported Started after the pause. */
    private var startedAgain = false

    /** The latest known target is above the limit. It's kept after a full stop, until there's a new target. */
    private var fastTarget = false
    /** The last speed we sent, unless the machine has reported a target since. */
    private var sentTarget: Double? = null

    private val _paused = MutableStateFlow(false)
    /** Whether the machine last reported that it's paused. Only a full stop or the belt running again clears it. */
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    val mayHaveBeenFast: Boolean @Synchronized get() = wasFast || !speedRead

    /** The latest belt speed if it's at most [FRESH_MS] old, else null. */
    val freshKmh: Double? @Synchronized get() = latest?.takeIf { now() - it.atMs in 0..FRESH_MS }?.kmh

    /** This machine has Training Status, even if it can't be read yet. */
    @Synchronized
    fun hasTrainingStatus() { trainingStatus = true }

    @Synchronized
    fun reading(kmh: Double) {
        val before = latest
        latest = Reading(kmh, now())
        if (kmh <= 0.0) {
            if (stop == Stop.SLOWING) fullStop()
            ourStop?.let {
                it.still = true
                if (it.confirmed) fullStop()
            }
            return
        }
        if (before != null && kmh > before.kmh) cancelUnfinishedStops()
        if (stop == Stop.FULL) started()
        if (kmh > PREGNANCY_MAX_KMH) wasFast = true
        if (startedAgain) runningAgain()
        if (!_paused.value && !pausing && stop == Stop.NONE && ourStop == null) speedRead = true
    }

    @Synchronized
    fun training(status: TrainingStatus) {
        trainingStatus = true
        when (status.phase) {
            BeltPhase.IDLE, BeltPhase.POST_WORKOUT -> stopReported()
            BeltPhase.PAUSING, BeltPhase.PAUSED -> pauseReported()
            BeltPhase.RUNNING -> {
                cancelUnfinishedStops()
                if (stop == Stop.FULL) started()
                runningAgain()
            }
            // The belt isn't moving yet, and it may never start.
            BeltPhase.COUNTDOWN, BeltPhase.OTHER -> Unit
        }
    }

    @Synchronized
    fun machine(status: MachineStatus) {
        when (status) {
            MachineStatus.Stopped -> stopReported()
            MachineStatus.Paused -> pauseReported()
            MachineStatus.Started -> {
                // It may only be counting down, so without Training Status, "running again" also needs a moving reading.
                cancelUnfinishedStops()
                if (!trainingStatus && (_paused.value || pausing)) {
                    startedAgain = true
                    speedRead = false
                }
            }
            is MachineStatus.TargetSpeed -> {
                sentTarget = null
                target(status.kmh)
            }
            else -> Unit
        }
    }

    /** Pause is about to be written. */
    @Synchronized
    fun pauseSent() {
        pausing = true
        startedAgain = false
    }

    /** Stop has just been written. Use the id for [stopConfirmed]. Only the latest Stop counts. */
    @Synchronized
    fun stopSent(): Int = OurStop(++stopIds).also { ourStop = it }.id

    @Synchronized
    fun stopConfirmed(id: Int) {
        val sent = ourStop?.takeIf { it.id == id } ?: return
        sent.confirmed = true
        if (sent.still) fullStop()
    }

    /** A speed is about to be written. A fast one counts even with no answer, because it may have arrived. */
    @Synchronized
    fun speedSent(kmh: Double) {
        sentTarget = kmh
        if (kmh > PREGNANCY_MAX_KMH) target(kmh)
    }

    /** The machine accepted [kmh]. Ignored if it has reported a target since. */
    @Synchronized
    fun speedAccepted(kmh: Double) {
        if (sentTarget == kmh) target(kmh)
    }

    private fun target(kmh: Double) {
        fastTarget = kmh > PREGNANCY_MAX_KMH
        if (fastTarget) wasFast = true
    }

    private fun stopReported() {
        if ((latest?.kmh ?: 0.0) > 0.0) stop = Stop.SLOWING else fullStop()
    }

    private fun fullStop() {
        stop = Stop.FULL
        ourStop = null
        pausing = false
        startedAgain = false
        _paused.value = false
    }

    private fun pauseReported() {
        stop = Stop.NONE
        ourStop = null
        startedAgain = false
        _paused.value = true
    }

    private fun cancelUnfinishedStops() {
        if (stop == Stop.SLOWING) stop = Stop.NONE
        ourStop = null
    }

    /** The belt started from a full stop: the only thing that gives a clean record. It uses up that stop. */
    private fun started() {
        stop = Stop.NONE
        ourStop = null
        wasFast = fastTarget
        speedRead = false
    }

    /** After a pause, its speed is unknown until a reading. It never clears [wasFast]. */
    private fun runningAgain() {
        if (_paused.value || pausing) speedRead = false
        pausing = false
        startedAgain = false
        _paused.value = false
    }

    companion object {
        /** How old a reading can be and still show the belt's speed now. This is our judgement (R84). */
        const val FRESH_MS = 5_000L
    }
}
