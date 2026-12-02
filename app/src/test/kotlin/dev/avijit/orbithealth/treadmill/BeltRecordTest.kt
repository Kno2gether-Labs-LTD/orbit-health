package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.TrainingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as a full stop, a paused machine and a fast belt (R79, R82, R84, R86). */
class BeltRecordTest {
    private var time = 0L
    private val idle = 0x01
    private val countdown = 0x0E
    private val running = 0x0D
    private val postWorkout = 0x0F
    private val pausing = 0x10
    private val pausedCode = 0x11

    private fun BeltRecord.train(code: Int) = training(TrainingStatus(code))
    private fun BeltRecord.readings(vararg kmh: Double) = kmh.forEach { time += 1_000; reading(it) }
    private fun BeltRecord.stopTapped(confirmed: Boolean = true) { val id = stopSent(); if (confirmed) stopConfirmed(id) }

    private fun record(training: Boolean) = BeltRecord { time }.also { if (training) it.hasTrainingStatus() }

    /** Starts the belt (the machine says so if it can) and walks at [kmh]. */
    private fun BeltRecord.walk(kmh: Double, training: Boolean) {
        if (training) train(running) else machine(MachineStatus.Started)
        readings(kmh)
    }

    private fun BeltRecord.pause(training: Boolean) {
        pauseSent()
        machine(MachineStatus.Paused)
        if (training) train(pausedCode)
        readings(0.5, 0.0)
    }

    /** Every way to prove a full stop, from a moving belt. */
    private fun fullStops(training: Boolean): Map<String, (BeltRecord) -> Unit> = buildMap {
        put("Stopped, then 0") { it.machine(MachineStatus.Stopped); it.readings(0.5, 0.0) }
        put("0, then Stopped") { it.readings(0.0); it.machine(MachineStatus.Stopped) }
        put("our Stop, then 0") { it.stopTapped(); it.readings(0.5, 0.0) }
        put("our Stop, 0, then its answer") { val id = it.stopSent(); it.readings(0.0); it.stopConfirmed(id) }
        if (training) {
            put("idle") { it.readings(0.0); it.train(idle) }
            put("post-workout, then 0") { it.train(postWorkout); it.readings(0.5, 0.0) }
        }
    }

    private fun both(test: (training: Boolean) -> Unit) = listOf(true, false).forEach(test)

    @Test fun aNewRecordIsUnknown() = both { training ->
        val r = record(training)
        assertTrue(r.mayHaveBeenFast)
        assertFalse(r.paused.value)
        assertNull(r.freshKmh)
        r.walk(3.0, training)
        assertTrue("it may not have been idle", r.mayHaveBeenFast)
        r.pause(training)
        assertTrue(r.mayHaveBeenFast)
    }

    @Test fun idleWhenConnectingIsAFullStop() {
        for (code in listOf(idle, postWorkout)) {
            val r = record(training = true).apply { train(code) }
            assertTrue("until there's a reading", r.mayHaveBeenFast)
            r.walk(3.0, training = true)
            assertFalse(r.mayHaveBeenFast)
            r.pause(training = true)
            assertFalse("a normal pause keeps it", r.mayHaveBeenFast)
        }
        for (code in listOf(running, countdown, pausing, pausedCode, 0x7F)) {
            val r = record(training = true).apply { train(code) }
            r.walk(3.0, training = true)
            assertTrue("$code", r.mayHaveBeenFast)
        }
    }

    @Test fun eachFullStopGivesTheNextWalkACleanRecord() = both { training ->
        for ((name, stop) in fullStops(training)) {
            val r = record(training)
            r.walk(6.0, training)
            stop(r)
            r.walk(3.0, training)
            assertFalse("$name, training=$training", r.mayHaveBeenFast)
            assertFalse(r.paused.value)
            r.readings(5.0)
            assertFalse("exactly 5.0 isn't fast", r.mayHaveBeenFast)
            r.readings(5.01, 3.0)
            assertTrue(r.mayHaveBeenFast)
        }
    }

    @Test fun aZeroReadingOrPauseAloneNeverClearsIt() = both { training ->
        val r = record(training)
        r.machine(MachineStatus.Stopped)
        r.walk(6.0, training)
        r.readings(0.0, 3.0)
        assertTrue("a 0 reading", r.mayHaveBeenFast)
        r.pause(training)
        r.walk(3.0, training) // from the app or the console
        assertTrue("a resume", r.mayHaveBeenFast)
        r.pause(training)
        r.readings(3.0)
        assertTrue("moving with no message", r.mayHaveBeenFast)
    }

    @Test fun aSlowWalkStaysSlowThroughPausesAndResumes() = both { training ->
        val r = record(training)
        r.machine(MachineStatus.Stopped)
        r.walk(3.0, training)
        repeat(3) {
            r.pause(training)
            assertFalse(r.mayHaveBeenFast)
            r.walk(4.0, training)
            assertFalse(r.mayHaveBeenFast)
        }
    }

    @Test fun aZeroReadingBeforeOurStopDoesntCount() = both { training ->
        val r = record(training)
        r.walk(6.0, training)
        r.pause(training) // ends at 0
        r.stopTapped()
        r.walk(3.0, training)
        assertTrue("no later 0", r.mayHaveBeenFast)
        r.pause(training)
        r.stopTapped()
        r.readings(0.0)
        r.walk(3.0, training)
        assertFalse("a later 0", r.mayHaveBeenFast)
    }

    @Test fun anUnconfirmedStopDoesntCount() = both { training ->
        val r = record(training)
        r.walk(6.0, training)
        r.stopTapped(confirmed = false)
        r.readings(3.0, 0.0)
        r.walk(3.0, training)
        assertTrue(r.mayHaveBeenFast)
        // Each Stop is sent again if it fails, and only the latest one counts.
        val first = r.stopSent()
        r.readings(0.0)
        r.stopSent()
        r.stopConfirmed(first)
        r.walk(3.0, training)
        assertTrue("the 0 was before the latest Stop", r.mayHaveBeenFast)
        val earlier = r.stopSent()
        r.stopSent()
        r.readings(0.0)
        r.stopConfirmed(earlier)
        r.walk(3.0, training)
        assertTrue("a late answer to an earlier Stop", r.mayHaveBeenFast)
    }

    @Test fun ifTheBeltSpeedsUpOrStartsAfterAStopItDoesntCount() = both { training ->
        val changes = mapOf<String, (BeltRecord) -> Unit>(
            "faster" to { it.readings(4.0, 4.1) },
            "starts" to { if (training) it.train(running) else it.machine(MachineStatus.Started) },
            "pauses" to { it.machine(MachineStatus.Paused) },
        )
        for ((name, change) in changes) {
            for (stop in listOf<(BeltRecord) -> Unit>({ it.machine(MachineStatus.Stopped) }, { it.stopTapped() }, { it.stopSent() })) {
                val r = record(training)
                r.walk(6.0, training)
                stop(r)
                change(r)
                r.readings(1.0, 0.0)
                r.walk(3.0, training)
                assertTrue("$name, training=$training", r.mayHaveBeenFast)
            }
        }
    }

    @Test fun aPauseAfterAFullStopCancelsItAndAStopAfterAPauseCounts() = both { training ->
        for ((name, stop) in fullStops(training)) {
            val r = record(training)
            r.walk(6.0, training)
            stop(r)
            r.machine(MachineStatus.Paused)
            assertTrue(r.paused.value)
            r.walk(3.0, training)
            assertTrue("$name, then paused", r.mayHaveBeenFast)
            r.readings(2.0)
            r.pauseSent(); r.machine(MachineStatus.Paused)
            r.readings(1.0) // still slowing down
            assertTrue(r.paused.value)
            stop(r)
            assertFalse("$name clears paused", r.paused.value)
            r.walk(3.0, training)
            assertFalse("paused, then $name", r.mayHaveBeenFast)
        }
    }

    @Test fun eachFullStopIsOnlyUsedOnce() = both { training ->
        val r = record(training)
        r.machine(MachineStatus.Stopped)
        // Started on the console, with or without a message.
        r.readings(6.0, 0.0)
        r.walk(3.0, training)
        assertTrue("it was used by the first start", r.mayHaveBeenFast)
        r.readings(0.0)
        r.machine(MachineStatus.Stopped)
        r.walk(6.0, training)
        r.readings(0.0)
        r.walk(3.0, training)
        assertTrue(r.mayHaveBeenFast)
    }

    @Test fun aCountdownDoesntUseUpAFullStopAndAFastReadingBeforeRunningIsKept() {
        val r = record(training = true)
        r.train(idle)
        r.train(countdown)
        r.readings(0.0)
        r.machine(MachineStatus.Started)
        r.readings(0.0, 3.0)
        assertFalse(r.mayHaveBeenFast)
        r.train(postWorkout); r.readings(0.0)
        r.train(countdown); r.readings(5.5)
        r.train(running); r.readings(3.0)
        assertTrue("fast before it said it was running", r.mayHaveBeenFast)
    }

    @Test fun aBriefZeroWhileStartingChangesNothing() = both { training ->
        val r = record(training)
        r.machine(MachineStatus.Stopped)
        if (training) r.train(running) else r.machine(MachineStatus.Started)
        r.readings(0.0, 5.5, 0.0, 3.0)
        assertTrue(r.mayHaveBeenFast)
    }

    @Test fun aFastTargetLeftOverCountsUntilItsReplaced() = both { training ->
        val left = mapOf<String, (BeltRecord) -> Unit>(
            "reported" to { it.machine(MachineStatus.TargetSpeed(5.01)) },
            "sent with no answer" to { it.speedSent(5.5) },
            "accepted" to { it.speedSent(5.5); it.speedAccepted(5.5) },
            "reported after an older slow one was sent" to { it.speedSent(3.0); it.machine(MachineStatus.TargetSpeed(6.0)); it.speedAccepted(3.0) },
        )
        for ((name, set) in left) {
            for (beforeStop in listOf(true, false)) {
                val r = record(training)
                r.walk(3.0, training)
                if (beforeStop) set(r)
                r.readings(0.0); r.machine(MachineStatus.Stopped)
                if (!beforeStop) set(r)
                r.walk(3.0, training)
                assertTrue("$name, beforeStop=$beforeStop", r.mayHaveBeenFast)
            }
        }
        for (replace in listOf<(BeltRecord) -> Unit>({ it.machine(MachineStatus.TargetSpeed(5.0)) }, { it.speedSent(3.0); it.speedAccepted(3.0) })) {
            val r = record(training)
            r.walk(3.0, training)
            r.machine(MachineStatus.TargetSpeed(6.0))
            replace(r)
            assertTrue("not during the same walk", r.mayHaveBeenFast)
            r.readings(0.0); r.machine(MachineStatus.Stopped)
            r.walk(3.0, training)
            assertFalse(r.mayHaveBeenFast)
        }
    }

    @Test fun readingsWhileItSlowsDownDontCountAsTheWalksSpeed() = both { training ->
        for (slow in listOf<(BeltRecord) -> Unit>({ it.pauseSent() }, { it.machine(MachineStatus.Paused) })) {
            val r = record(training)
            r.machine(MachineStatus.Stopped)
            if (training) r.train(running) else r.machine(MachineStatus.Started)
            slow(r)
            r.readings(3.0, 2.0, 0.0)
            assertTrue(r.mayHaveBeenFast)
        }
    }

    @Test fun aRestartAfterAPauseIsUnknownUntilAReading() = both { training ->
        val r = record(training)
        r.machine(MachineStatus.Stopped)
        r.walk(3.0, training)
        r.pause(training)
        assertFalse(r.mayHaveBeenFast)
        if (training) r.train(running) else r.machine(MachineStatus.Started)
        assertTrue(r.mayHaveBeenFast)
        r.readings(3.0)
        assertFalse(r.mayHaveBeenFast)
    }

    @Test fun pausedIsClearedByRunningAndNotByZeroOrACountdown() {
        for (status in listOf<(BeltRecord) -> Unit>({ it.train(pausing) }, { it.train(pausedCode) }, { it.machine(MachineStatus.Paused) })) {
            val r = record(training = true)
            status(r)
            r.readings(0.0); r.train(countdown); r.machine(MachineStatus.Started); r.readings(2.0)
            assertTrue("with Training Status, only running or a full stop clears it", r.paused.value)
            r.train(running)
            assertFalse(r.paused.value)
        }
    }

    @Test fun withoutTrainingStatusPausedNeedsStartedThenAMovingReading() {
        val r = record(training = false)
        r.machine(MachineStatus.Stopped)
        r.walk(6.0, training = false)
        r.machine(MachineStatus.Started) // before the pause
        r.machine(MachineStatus.Paused)
        r.readings(3.0, 0.0, 2.0)
        assertTrue("a moving reading alone", r.paused.value)
        r.machine(MachineStatus.Started)
        r.readings(0.0)
        assertTrue("Started and 0", r.paused.value)
        r.machine(MachineStatus.Paused) // cancels that Started
        r.readings(2.0)
        assertTrue(r.paused.value)
        r.machine(MachineStatus.Started)
        r.readings(2.0)
        assertFalse(r.paused.value)
        assertTrue("it never clears a fast speed", r.mayHaveBeenFast)
    }

    @Test fun otherMessagesArentAFullStop() = both { training ->
        for (status in listOf(MachineStatus.SafetyKey, MachineStatus.Reset, MachineStatus.ControlLost, MachineStatus.Other(2, "09"))) {
            val r = record(training)
            r.walk(6.0, training)
            r.machine(status)
            r.readings(0.0)
            r.walk(3.0, training)
            assertTrue("$status", r.mayHaveBeenFast)
        }
    }

    @Test fun aReadingIsFreshForFiveSeconds() {
        val r = record(training = true)
        time = 10_000
        r.reading(6.0)
        time += 5_000
        assertEquals(6.0, r.freshKmh!!, 0.0)
        time += 1
        assertNull(r.freshKmh)
        r.reading(5.0)
        assertEquals(5.0, r.freshKmh!!, 0.0)
        time -= 1 // never from the future
        assertNull(r.freshKmh)
    }
}
