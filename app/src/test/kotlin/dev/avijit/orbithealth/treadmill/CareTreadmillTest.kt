package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.ftms.BodyStats
import dev.avijit.orbithealth.ftms.FtmsUuids
import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.ftms.TrainingStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The treadmill while protection is on or can't be read (R77 to R79). Made-up walks only. */
@OptIn(ExperimentalCoroutinesApi::class)
class CareTreadmillTest {
    private val off = FakeCareGate.OFF
    private val on = FakeCareGate.ON
    private val unknown = CareState.UNKNOWN

    private inner class Rig(val session: TreadmillSession, val link: FakeTreadmillLink, val gate: FakeCareGate, val recorder: FakeRecorder, val connector: FakeConnector) {
        val s get() = session.state.value
        val speeds get() = link.commands.filter { it.startsWith("speed") }
    }

    private fun walk(vararg kmh: Double) = CardioProgramme("w", "Walk", CardioProgramme.TREADMILL, kmh.map { CardioSegment(60, it, "Part") }, kmh.size)

    /** A treadmill with Training Status that reports [status] (idle) when connecting; without it, [status] is null. */
    private fun TestScope.newLink(range: SpeedRange = SpeedRange(1.0, 10.0, 0.5), status: Int? = 0x01) = FakeTreadmillLink(
        MachineInfo(range, hasTrainingStatus = status != null, initialTraining = status?.let { TrainingStatus(it) }),
        now = { testScheduler.currentTime },
    )

    private fun TestScope.rig(
        care: CareState = off, range: SpeedRange = SpeedRange(1.0, 10.0, 0.5), vararg more: FakeTreadmillLink, status: Int? = 0x01,
    ): Rig {
        val link = newLink(range, status)
        val connector = FakeConnector(link, *more)
        val gate = FakeCareGate(care)
        val recorder = FakeRecorder()
        val session = TreadmillSession(
            connector, recorder, backgroundScope, now = { testScheduler.currentTime }, body = { BodyStats(null, null, null) },
            stretchEveryMin = { 0 }, care = gate,
        )
        session.connect("treadmill-1"); runCurrent()
        return Rig(session, link, gate, recorder, connector)
    }

    private fun TestScope.countdownAndRun(r: Rig) {
        r.link.training(0x0E); runCurrent()
        r.link.training(0x0D); runCurrent()
    }

    /** A desk walk started at [kmh], with the belt at [belt]. */
    private fun TestScope.running(r: Rig, kmh: Double, belt: Double? = kmh) {
        r.session.startDesk(kmh); runCurrent()
        countdownAndRun(r)
        assertEquals(Phase.RUNNING, r.s.phase)
        if (belt != null) { r.link.speed(0, belt); runCurrent() }
    }

    private fun TestScope.pausedAndStill(r: Rig) {
        r.session.pause(); runCurrent()
        r.link.machine("0202"); r.link.training(0x11); runCurrent()
        r.link.speed(10_000, 2.0); r.link.speed(11_000, 0.0); runCurrent()
        assertEquals(Phase.PAUSED, r.s.phase)
    }

    /** Resume is refused, and nothing at all is sent. */
    private fun TestScope.assertResumeRefused(r: Rig, message: String = TreadmillText.RESUME_TOO_FAST) {
        val before = r.link.commands.toList()
        r.session.resume(); runCurrent()
        assertEquals(before, r.link.commands)
        assertEquals(Phase.PAUSED, r.s.phase)
        assertEquals(message, r.s.message)
        advanceTimeBy(60_000); runCurrent()
        assertEquals("no timeout was left running", Phase.PAUSED, r.s.phase)
        assertEquals(message, r.s.message)
    }

    // ---- starting ----

    @Test fun everyWalkNeedsExerciseToBeConfirmed() = runTest {
        for (start in listOf<(TreadmillSession) -> Unit>({ it.startDesk(2.0) }, { it.startGuided(walk(2.0, 3.0)) })) {
            val r = rig(unknown)
            start(r.session); runCurrent()
            assertEquals(emptyList<String>(), r.link.commands)
            assertEquals(Phase.READY, r.s.phase)
            assertEquals(TreadmillText.WALK_NOT_NOW, r.s.message)
            assertFalse("pregnan" in r.s.message!!.lowercase())
            r.gate.state.value = on
            start(r.session); runCurrent()
            assertEquals(listOf("control", "start"), r.link.commands)
        }
    }

    @Test fun aFreshReadIsUsedWhenSheTaps() = runTest {
        val r = rig(on)
        r.gate.now = unknown // the state hasn't caught up
        r.session.startDesk(2.0); runCurrent()
        assertEquals(emptyList<String>(), r.link.commands)
        assertEquals(TreadmillText.WALK_NOT_NOW, r.s.message)
    }

    @Test fun aReadThatTakesTooLongIsRefusedAndNeverStartsLater() = runTest {
        val r = rig(off)
        r.gate.slow = CompletableDeferred()
        r.session.startDesk(2.0); runCurrent()
        advanceTimeBy(5_000); runCurrent()
        assertEquals(TreadmillText.WALK_NOT_NOW, r.s.message)
        r.gate.slow!!.complete(Unit); runCurrent()
        assertEquals(emptyList<String>(), r.link.commands)
    }

    @Test fun aStopOrANewLinkDuringTheReadCancelsTheStart() = runTest {
        val r = rig(off)
        r.gate.slow = CompletableDeferred()
        r.session.startDesk(2.0); runCurrent()
        r.session.stop(); runCurrent()
        r.gate.slow!!.complete(Unit); runCurrent()
        assertEquals(listOf("stop"), r.link.commands)

        val second = FakeTreadmillLink()
        val q = rig(off, more = arrayOf(second))
        q.gate.slow = CompletableDeferred()
        q.session.startDesk(2.0); runCurrent()
        q.link.connected.value = false; runCurrent()
        q.session.connect("treadmill-1"); runCurrent()
        assertEquals(Phase.READY, q.s.phase)
        q.gate.slow!!.complete(Unit); runCurrent()
        assertEquals(emptyList<String>(), second.commands)
    }

    @Test fun aDoubleTapDuringTheReadStartsOnce() = runTest {
        val r = rig(on)
        r.gate.slow = CompletableDeferred()
        r.session.startDesk(2.0); r.session.startDesk(2.0); runCurrent()
        r.gate.slow!!.complete(Unit); runCurrent()
        assertEquals(listOf("control", "start"), r.link.commands)
    }

    @Test fun aWalkCanStartAtFiveButNotAbove() = runTest {
        for ((kmh, starts) in listOf(5.0 to true, 5.01 to false, 5.1 to false, 5.5 to false, 6.0 to false, Double.NaN to false)) {
            for (step in listOf(0.5, 0.1, 0.01, 0.0)) {
                for (start in listOf<(TreadmillSession) -> Unit>({ it.startDesk(kmh) }, { it.startGuided(walk(2.0, kmh, 2.0)) })) {
                    val r = rig(on, SpeedRange(1.0, 10.0, step))
                    start(r.session); runCurrent()
                    assertEquals("$kmh, step $step", if (starts) listOf("control", "start") else emptyList(), r.link.commands)
                    if (!starts) {
                        assertEquals(TreadmillText.WALK_TOO_FAST, r.s.message)
                        assertEquals(Phase.READY, r.s.phase)
                    }
                }
            }
        }
    }

    @Test fun theMachinesRoundingOrMinimumCantRaiseAStartAboveFive() = runTest {
        // Steps of 2 from 1.6: 5.0 would be sent as 5.6. A slowest speed of 5.5: 2.0 would be sent as 5.5.
        for ((range, kmh) in listOf(SpeedRange(1.6, 10.0, 2.0) to 5.0, SpeedRange(5.5, 10.0, 0.5) to 2.0, SpeedRange(5.01, 10.0, 0.01) to 2.0)) {
            val r = rig(on, range)
            r.session.startDesk(kmh); runCurrent()
            assertEquals("$range", emptyList<String>(), r.link.commands)
            assertEquals(TreadmillText.WALK_TOO_FAST, r.s.message)
            val g = rig(on, range)
            g.session.startGuided(walk(1.6, kmh)); runCurrent()
            assertEquals("$range", emptyList<String>(), g.link.commands)
        }
    }

    @Test fun protectionJustBeforeStartIsWrittenDropsItAndPutsEverythingBack() = runTest {
        for ((care, message) in listOf(unknown to TreadmillText.WALK_NOT_NOW, on to TreadmillText.WALK_TOO_FAST)) {
            val r = rig(off)
            // An earlier walk has ended, so its summary is on screen.
            running(r, 2.0)
            r.link.machine("0201"); r.link.speed(1_000, 0.0); runCurrent()
            assertEquals(Phase.ENDED, r.s.phase)
            val before = r.s
            val sent = r.link.commands.size
            r.link.beforeWrite = { r.gate.state.value = care }
            r.session.startGuided(walk(2.0, 6.0)); runCurrent()
            assertEquals("07 wasn't written", listOf("control"), r.link.commands.drop(sent))
            assertEquals(before.copy(message = message), r.s)
            advanceTimeBy(60_000); runCurrent()
            assertEquals("no timeout or safety key message", before.copy(message = message), r.s)
            // The console starts the belt: the dropped walk's speed is never sent.
            countdownAndRun(r)
            r.link.speed(90_000, 2.0); runCurrent()
            assertEquals(listOf("control"), r.link.commands.drop(sent))
            assertEquals(1, r.recorder.started.size)
        }
    }

    // ---- speeds ----

    @Test fun protectionSendsNothingToARunningBelt() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            running(r, 6.0)
            val before = r.link.commands.toList()
            val state = r.s
            r.gate.state.value = care; runCurrent()
            advanceTimeBy(60_000); runCurrent()
            r.gate.state.value = off; runCurrent()
            r.gate.state.value = unknown; runCurrent()
            assertEquals(before, r.link.commands)
            assertEquals("the walk carries on as it was", state, r.s)
            r.link.speed(70_000, 6.0); runCurrent()
            assertEquals(before, r.link.commands)
            assertEquals(Phase.RUNNING, r.s.phase)
        }
    }

    @Test fun aSpeedWaitingForTheBeltToRunIsntSentAboveFive() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            r.session.startDesk(6.0); runCurrent()
            r.link.training(0x0E); runCurrent()
            r.gate.state.value = care; runCurrent()
            assertEquals("nothing is sent because protection starts", listOf("control", "start"), r.link.commands)
            r.link.training(0x0D); runCurrent()
            r.link.speed(0, 1.0); runCurrent()
            assertEquals(listOf("control", "start"), r.link.commands)
            assertEquals(Phase.RUNNING, r.s.phase)
            assertEquals(TreadmillText.START_SPEED_NOT_SENT, r.s.message)
            assertEquals(1, r.recorder.started.size)
            // Never sent later either.
            r.gate.state.value = off; runCurrent()
            r.link.training(0x0D); r.link.speed(1_000, 1.0); runCurrent()
            assertEquals(listOf("control", "start"), r.link.commands)
        }
    }

    @Test fun aWaitingSpeedOfFiveIsStillSent() = runTest {
        val r = rig(on)
        running(r, 5.0)
        assertEquals(listOf("speed 5.0"), r.speeds)
    }

    @Test fun fasterPresetsAndAcceptNeverGoAboveFive() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off, SpeedRange(1.0, 10.0, 0.1))
            running(r, 4.6)
            r.gate.state.value = care
            r.session.faster(); runCurrent() // 5.1
            assertEquals(listOf("speed 4.6"), r.speeds)
            assertEquals(TreadmillText.SPEED_NOT_SENT, r.s.message)
            for (kmh in listOf(5.01, 5.1, 5.5, 6.0, 9.0, Double.NaN)) {
                r.session.clearMessage(); r.session.setSpeed(kmh); runCurrent()
                assertEquals("$kmh", listOf("speed 4.6"), r.speeds)
                assertEquals(TreadmillText.SPEED_NOT_SENT, r.s.message)
            }
            r.session.setSpeed(5.0); runCurrent()
            assertEquals("asked for exactly", listOf("speed 4.6", "speed 5.0"), r.speeds)
        }
    }

    @Test fun aFasterRequestIsntRoundedDownToFive() = runTest {
        val r = rig(on) // steps of 0.5, so 5.1 would round to 5.0
        running(r, 4.5, belt = 4.6)
        r.link.machine("05cc01"); runCurrent() // the console set 4.6
        r.session.faster(); r.session.setSpeed(5.1); runCurrent()
        assertEquals(listOf("speed 4.5"), r.speeds)
        assertEquals(TreadmillText.SPEED_NOT_SENT, r.s.message)
    }

    @Test fun theMachinesRoundingCantRaiseASpeedAboveFive() = runTest {
        val r = rig(on, SpeedRange(1.6, 10.0, 2.0)) // 5.0 would be sent as 5.6
        running(r, 3.6)
        r.session.setSpeed(5.0); runCurrent()
        assertEquals(listOf("speed 3.6"), r.speeds)
        assertEquals(TreadmillText.SPEED_NOT_SENT, r.s.message)
    }

    @Test fun acceptingAFasterPartSendsNothing() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            r.session.startGuided(walk(3.0, 5.5, 3.0)); runCurrent()
            countdownAndRun(r)
            for (t in 0L..62_000L step 2_000L) r.link.speed(t, 3.0)
            runCurrent()
            assertEquals(5.5, r.s.suggestion!!.speedKmh, 0.0)
            r.gate.state.value = care; runCurrent()
            r.session.accept(); runCurrent()
            assertEquals(listOf("speed 3.0"), r.speeds)
            assertEquals(TreadmillText.SPEED_NOT_SENT, r.s.message)
        }
    }

    @Test fun aQueuedSpeedIsDroppedIfProtectionStartsFirst() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            running(r, 3.0)
            r.link.beforeWrite = { r.gate.state.value = care }
            r.session.setSpeed(6.0); runCurrent()
            assertEquals(listOf("speed 3.0"), r.speeds)
            assertEquals("our own check, not the treadmill", TreadmillText.SPEED_NOT_SENT, r.s.message)
            assertEquals(3.0, r.s.targetKmh!!, 0.0)
        }
    }

    // ---- Slower ----

    @Test fun slowerWorksAboveFiveAndWhileUnknown() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            running(r, 6.0)
            r.gate.state.value = care
            r.session.slower(); runCurrent()
            assertEquals(listOf("speed 6.0", "speed 5.5"), r.speeds)
            r.link.speed(1_000, 5.5); runCurrent()
            r.session.slower(); runCurrent()
            assertEquals("speed 5.0", r.speeds.last())
            r.link.speed(2_000, 5.0); runCurrent()
            r.session.slower(); runCurrent()
            assertEquals("speed 4.5", r.speeds.last())
        }
    }

    @Test fun slowerStillStopsABeltThatsSpeedingUpFromItsSlowestSpeed() = runTest {
        val r = rig(on)
        running(r, 5.0, belt = 1.0) // on its way up to 5.0
        r.session.slower(); runCurrent()
        assertEquals(listOf("speed 5.0", "speed 1.0"), r.speeds)
    }

    @Test fun aQueuedSlowerIsDroppedUnlessItsStillSlowerThanTheBelt() = runTest {
        for (belt in listOf(5.5, 5.49, 5.0, 2.0, 0.0)) {
            for (care in listOf(unknown, on)) {
                val r = rig(off)
                running(r, 6.0)
                // Protection starts and the belt slows while it's queued. The session hasn't handled the new reading yet.
                r.link.beforeWrite = { r.gate.state.value = care; r.link.belt.reading(belt) }
                r.session.slower(); runCurrent()
                assertEquals("$belt", listOf("speed 6.0"), r.speeds)
                assertEquals(TreadmillText.SLOWER_NOT_SENT, r.s.message)
            }
        }
        val r = rig(off)
        running(r, 6.0)
        r.link.beforeWrite = { r.gate.state.value = on; r.link.belt.reading(5.51) }
        r.session.slower(); runCurrent()
        assertEquals("speed 5.5", r.speeds.last())
    }

    @Test fun slowerWithAnUnknownBeltSpeedSendsNothing() = runTest {
        val r = rig(off)
        running(r, 6.0, belt = null)
        r.gate.state.value = on
        r.session.slower(); runCurrent()
        assertEquals(listOf("speed 6.0"), r.speeds)
        // Known to the session, but too old when it's written.
        r.link.speed(0, 6.0); runCurrent()
        r.link.beforeWrite = { delay(BeltRecord.FRESH_MS + 1) }
        r.session.slower(); runCurrent()
        advanceTimeBy(BeltRecord.FRESH_MS + 2); runCurrent()
        assertEquals(listOf("speed 6.0"), r.speeds)
        assertEquals(TreadmillText.SLOWER_NOT_SENT, r.s.message)
    }

    @Test fun theUsersTopSpeedIsntChangedByProtection() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off, SpeedRange(5.2, 10.0, 0.1))
            running(r, 6.0)
            assertEquals(6.0, r.s.capKmh, 0.0)
            r.gate.state.value = care; runCurrent()
            assertEquals(6.0, r.s.capKmh, 0.0)
            assertFalse("Slower isn't blocked by the minimum speed check", r.s.minAboveCap)
            r.session.slower(); runCurrent()
            assertEquals("speed 5.5", r.speeds.last())
            r.session.setTopSpeed(8.0); runCurrent()
            assertEquals(8.0, r.s.capKmh, 0.0)
        }
    }

    @Test fun theLockScreenSlowerIsTheSameAndNeedsNoUnlock() = runTest {
        val r = rig(off)
        running(r, 6.0)
        r.gate.state.value = unknown
        val slower = TreadmillService.notificationActions(r.s).single { it.action == TreadmillService.ACTION_SLOWER }
        assertFalse(slower.needsUnlock)
        assertEquals(listOf("Stop", "−0.5", "+0.5"), TreadmillService.notificationActions(r.s).map { it.label })
        TreadmillService.handle(slower.action, r.session); runCurrent()
        assertEquals("speed 5.5", r.speeds.last())
        TreadmillService.handle(TreadmillService.ACTION_FASTER, r.session); runCurrent()
        assertEquals("speed 5.5", r.speeds.last())
        TreadmillService.handle(TreadmillService.ACTION_STOP, r.session); runCurrent()
        assertEquals("stop", r.link.commands.last())
    }

    // ---- Stop and Pause ----

    @Test fun stopAndPauseWorkInEveryState() = runTest {
        for (care in listOf(off, unknown, on)) {
            val r = rig(off)
            running(r, 6.0)
            r.gate.state.value = care
            r.gate.slow = CompletableDeferred() // and even if the read never finishes
            r.session.pause(); runCurrent()
            assertEquals("pause", r.link.commands.last())
            r.session.stop(); runCurrent()
            assertEquals("stop", r.link.commands.last())
            val idle = rig(care)
            idle.session.stop(); runCurrent()
            assertEquals(listOf("stop"), idle.link.commands)
        }
    }

    // ---- resuming ----

    @Test fun aSlowWalkCanResumeOnlyOnceExerciseIsConfirmed() = runTest {
        val r = rig(on)
        running(r, 5.0)
        pausedAndStill(r)
        r.gate.state.value = unknown
        assertResumeRefused(r, TreadmillText.WALK_NOT_NOW)
        r.gate.state.value = on
        r.gate.now = unknown
        assertResumeRefused(r, TreadmillText.WALK_NOT_NOW)
        r.gate.now = null
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
        countdownAndRun(r)
        assertEquals("speed 5.0", r.link.commands.last())
        r.link.speed(20_000, 5.0); runCurrent()
        pausedAndStill(r)
        r.session.resume(); runCurrent()
        assertEquals("a resumed slow walk can be resumed again", "start", r.link.commands.last())
    }

    @Test fun resumeIsRefusedIfTheBeltOrTargetWasAboveFiveEvenIfSheSlowedDown() = runTest {
        // The belt, then only the target (the belt never got there).
        for (belt in listOf(6.0, 1.0)) {
            val r = rig(off)
            running(r, 6.0, belt = belt)
            r.session.setSpeed(3.0); runCurrent()
            r.link.speed(1_000, 3.0); runCurrent()
            r.gate.state.value = on // only now, so it has to be recorded with protection off
            pausedAndStill(r)
            assertEquals(3.0, r.s.resumeKmh!!, 0.0)
            assertResumeRefused(r)
            r.gate.state.value = off
            r.session.resume(); runCurrent()
            assertEquals("with protection off it works as before", "start", r.link.commands.last())
        }
    }

    @Test fun aTargetOrReadingJustAboveFiveCounts() = runTest {
        for (event in listOf<(FakeTreadmillLink) -> Unit>({ it.speed(500, 5.01) }, { it.machine("05f501") })) {
            val r = rig(on)
            running(r, 4.0)
            event(r.link); runCurrent()
            r.link.machine("059001"); r.link.speed(1_000, 4.0); runCurrent()
            r.link.machine("05f401") // exactly 5.0 doesn't matter
            pausedAndStill(r)
            assertResumeRefused(r)
        }
    }

    @Test fun aSpeedThatWasSentCountsEvenWithoutAnAnswer() = runTest {
        val r = rig(off)
        running(r, 4.0)
        r.link.answer = false
        r.session.setSpeed(6.0); runCurrent() // it may have arrived
        r.link.answer = true
        r.gate.state.value = on
        pausedAndStill(r)
        assertResumeRefused(r)
    }

    @Test fun withNoReadingTheSpeedCountsAsAboveFive() = runTest {
        val r = rig(on)
        running(r, 3.0, belt = null)
        pausedAndStill(r) // readings while it slows to a stop don't count
        assertResumeRefused(r)
    }

    @Test fun aDroppedConnectionCountsAsAboveFive() = runTest {
        for (whilePaused in listOf(false, true)) {
            val second = FakeTreadmillLink(MachineInfo(SpeedRange(1.0, 10.0, 0.5)))
            val r = rig(on, more = arrayOf(second))
            running(r, 3.0)
            if (whilePaused) pausedAndStill(r)
            r.link.connected.value = false; runCurrent()
            advanceTimeBy(5_000); runCurrent()
            assertTrue(r.s.linkUp)
            if (!whilePaused) {
                second.speed(20_000, 3.0); runCurrent()
                r.session.pause(); runCurrent()
                second.machine("0202")
            }
            second.speed(21_000, 0.0); runCurrent()
            assertEquals(Phase.PAUSED, r.s.phase)
            val before = second.commands.toList()
            r.session.resume(); runCurrent()
            assertEquals(before, second.commands)
            assertEquals(TreadmillText.RESUME_TOO_FAST, r.s.message)
        }
    }

    @Test fun aDropDuringTheCountdownIsntClearedByTheBeltRunning() = runTest {
        val second = FakeTreadmillLink(MachineInfo(SpeedRange(1.0, 10.0, 0.5)))
        val r = rig(on, more = arrayOf(second))
        r.session.startDesk(3.0); runCurrent()
        r.link.training(0x0E); runCurrent()
        r.link.connected.value = false; runCurrent()
        advanceTimeBy(5_000); runCurrent()
        second.training(0x0D); second.speed(6_000, 3.0); runCurrent()
        assertEquals(Phase.RUNNING, r.s.phase)
        r.session.pause(); runCurrent()
        second.machine("0202"); second.speed(7_000, 0.0); runCurrent()
        r.session.resume(); runCurrent()
        assertFalse("start" in second.commands)
        assertEquals(TreadmillText.RESUME_TOO_FAST, r.s.message)
    }

    @Test fun aConsoleResumeStartsAgainAsUnknownUntilAReading() = runTest {
        // Paused again before any reading.
        val r = rig(on)
        running(r, 3.0)
        pausedAndStill(r)
        r.link.training(0x0D); runCurrent()
        assertEquals(Phase.RUNNING, r.s.phase)
        pausedAndStill(r)
        assertResumeRefused(r)
        // Then started on the console once more, this time with a slow reading.
        r.link.training(0x0D); r.link.speed(80_000, 3.0); runCurrent()
        pausedAndStill(r)
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
    }

    @Test fun aConsoleResumeBeforeTheBeltIsStillDoesntClearAFastSpeed() = runTest {
        val r = rig(off)
        running(r, 6.0)
        r.gate.state.value = on
        r.session.pause(); runCurrent()
        r.link.machine("0202"); r.link.speed(1_000, 4.0); runCurrent()
        r.link.training(0x0D); r.link.speed(2_000, 3.0); runCurrent() // it never stopped
        pausedAndStill(r)
        assertResumeRefused(r)
    }

    @Test fun aConsoleResumeBeforeTheBeltIsStillIsUnknownUntilAReading() = runTest {
        val r = rig(on)
        running(r, 3.0)
        r.session.pause(); runCurrent()
        r.link.machine("0202"); r.link.speed(1_000, 2.0); runCurrent()
        r.link.training(0x0D); runCurrent() // it never stopped, and there's no reading before it's paused again
        pausedAndStill(r)
        assertResumeRefused(r)
    }

    @Test fun ifTheConsoleStartsTheBeltAsOursIsDroppedTheWalkIsRecordedButOurSpeedIsntSent() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            r.link.beforeWrite = {
                r.link.beforeWrite = {} // only for the start
                r.link.training(0x0E)
                delay(10)
                assertEquals(Phase.COUNTDOWN, r.s.phase)
                r.gate.state.value = care
            }
            r.session.startGuided(walk(3.0, 6.0)); runCurrent()
            advanceTimeBy(20); runCurrent()
            assertEquals(listOf("control"), r.link.commands)
            r.link.training(0x0D); runCurrent()
            for (t in 0L..20_000L step 1_000L) r.link.speed(t, 2.0)
            runCurrent()
            assertEquals("our speed isn't sent, even though it's slow enough", listOf("control"), r.link.commands)
            assertEquals(Phase.RUNNING, r.s.phase)
            assertTrue("the time and distance are still recorded", r.s.totals.elapsedSec > 0 && r.s.totals.distanceM > 0)
        }
    }

    @Test fun aNewWalkClearsItButAStartThatNeverRanDoesnt() = runTest {
        val r = rig(off)
        running(r, 6.0)
        pausedAndStill(r)
        r.session.resume(); runCurrent()
        advanceTimeBy(TreadmillSession.START_TIMEOUT_MS + 1); runCurrent()
        assertEquals(Phase.PAUSED, r.s.phase)
        r.gate.state.value = on
        assertResumeRefused(r)
        r.session.stop(); runCurrent()
        r.link.machine("0201"); r.link.speed(90_000, 0.0); runCurrent()
        assertEquals(Phase.ENDED, r.s.phase)
        running(r, 3.0)
        pausedAndStill(r)
        assertResumeRefused(r) // the 6.0 target was left over when this walk started
        r.session.stop(); runCurrent()
        r.link.machine("0201"); runCurrent()
        assertEquals(Phase.ENDED, r.s.phase)
        running(r, 3.0) // the last target was 3.0
        pausedAndStill(r)
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
    }

    @Test fun aFastReadingBeforeTheRunningStatusIsKept() = runTest {
        val r = rig(off)
        r.link.speed(0, 0.0); runCurrent()
        r.session.startDesk(3.0); runCurrent()
        r.link.training(0x0E); r.link.speed(1_000, 5.5); runCurrent() // moving before it says so
        r.link.training(0x0D); r.link.speed(2_000, 3.0); runCurrent()
        r.gate.state.value = on
        pausedAndStill(r)
        assertResumeRefused(r)
    }

    @Test fun aResumeIsDroppedJustBeforeStartIsWritten() = runTest {
        for (care in listOf(unknown, on)) {
            val r = rig(off)
            running(r, if (care == on) 6.0 else 3.0)
            pausedAndStill(r)
            val before = r.s
            val sent = r.link.commands.toList()
            r.link.beforeWrite = { r.gate.state.value = care }
            r.session.resume(); runCurrent()
            assertEquals(sent, r.link.commands)
            val message = if (care == on) TreadmillText.RESUME_TOO_FAST else TreadmillText.WALK_NOT_NOW
            assertEquals(before.copy(message = message), r.s)
            advanceTimeBy(60_000); runCurrent()
            assertEquals(before.copy(message = message), r.s)
            // A console resume doesn't send the dropped speed.
            r.link.beforeWrite = {}
            countdownAndRun(r)
            assertEquals(sent, r.link.commands)
        }
    }

    @Test fun aStopDuringTheReadCancelsAResume() = runTest {
        val r = rig(on)
        running(r, 3.0)
        pausedAndStill(r)
        r.gate.slow = CompletableDeferred()
        r.session.resume(); runCurrent()
        r.session.stop(); runCurrent()
        r.gate.slow!!.complete(Unit); runCurrent()
        assertEquals("stop", r.link.commands.last())
        assertFalse(r.link.commands.drop(3).contains("start"))
        assertNull("the old tap doesn't show its own message", r.s.message)
    }

    // ---- full stops and paused machines (R82, R86) ----

    @Test fun aConsoleResumeNeverClearsAFastSpeed() = runTest {
        val r = rig(off)
        running(r, 6.0)
        r.gate.state.value = on
        pausedAndStill(r)
        r.link.training(0x0D); r.link.speed(20_000, 3.0); runCurrent()
        assertEquals(Phase.RUNNING, r.s.phase)
        pausedAndStill(r)
        assertResumeRefused(r)
        assertTrue("Stop is there", r.s.showStop)
    }

    @Test fun anAppResumeNeverClearsAFastSpeed() = runTest {
        val r = rig(off)
        running(r, 6.0)
        r.session.setSpeed(3.0); r.link.speed(1_000, 3.0); runCurrent()
        pausedAndStill(r)
        r.session.resume(); runCurrent() // sends 3.0, so it isn't fast again
        countdownAndRun(r)
        r.link.speed(20_000, 3.0); runCurrent()
        pausedAndStill(r)
        r.gate.state.value = on
        assertResumeRefused(r)
    }

    @Test fun resumeUsesTheLinksRecordEvenIfTheSessionHasntHandledTheMessage() = runTest {
        val r = rig(on)
        running(r, 3.0)
        pausedAndStill(r)
        r.link.belt.machine(MachineStatus.TargetSpeed(6.0)) // the session hasn't had its event
        assertResumeRefused(r)

        val q = rig(on)
        running(q, 3.0)
        pausedAndStill(q)
        val before = q.s
        val sent = q.link.commands.toList()
        q.link.beforeWrite = { q.link.belt.machine(MachineStatus.TargetSpeed(6.0)) }
        q.session.resume(); runCurrent()
        assertEquals(sent, q.link.commands)
        assertEquals(before.copy(message = TreadmillText.RESUME_TOO_FAST), q.s)
    }

    @Test fun aReconnectWhilePausedIsUnknownEvenIfItWasAFullStopBefore() = runTest {
        for (status in listOf(0x11, 0x0D, null)) {
            val second = newLink(status = status)
            val r = rig(on, more = arrayOf(second))
            running(r, 3.0)
            pausedAndStill(r)
            r.link.connected.value = false; runCurrent()
            advanceTimeBy(5_000); runCurrent()
            if (r.s.phase != Phase.PAUSED) { second.machine("0202"); runCurrent() }
            second.speed(20_000, 0.0); runCurrent()
            assertEquals("$status", Phase.PAUSED, r.s.phase)
            r.session.resume(); runCurrent()
            assertFalse("start" in second.commands)
            assertEquals(TreadmillText.RESUME_TOO_FAST, r.s.message)
            assertTrue(r.s.showStop)
        }
    }

    /** Without Training Status, the belt counts as running once it moves. */
    private fun TestScope.runningWithoutStatus(r: Rig, kmh: Double) {
        r.session.startDesk(kmh); runCurrent()
        assertEquals(Phase.STARTING, r.s.phase)
        r.link.machine("04"); r.link.speed(0, kmh); runCurrent()
        assertEquals(Phase.RUNNING, r.s.phase)
    }

    private fun TestScope.pausedWithoutStatus(r: Rig) {
        r.session.pause(); runCurrent()
        r.link.machine("0202"); r.link.speed(0, 1.0); r.link.speed(0, 0.0); runCurrent()
        assertEquals(Phase.PAUSED, r.s.phase)
    }

    @Test fun withoutTrainingStatusOnlyTheFirstWalkCantBeResumed() = runTest {
        val r = rig(on, status = null)
        runningWithoutStatus(r, 3.0)
        pausedWithoutStatus(r)
        assertResumeRefused(r)
        assertTrue("Stop is there, as the message says", r.s.showStop)
        r.session.stop(); runCurrent()
        assertEquals("stop", r.link.commands.last())
        r.link.speed(0, 0.0); runCurrent()
        assertEquals(Phase.ENDED, r.s.phase)
        runningWithoutStatus(r, 3.0)
        pausedWithoutStatus(r)
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
    }

    @Test fun withProtectionOffResumeIsUnchangedButTheRecordIsKept() = runTest {
        val r = rig(off, status = null)
        runningWithoutStatus(r, 6.0)
        pausedWithoutStatus(r)
        assertTrue(r.link.belt.mayHaveBeenFast)
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
        r.link.machine("04"); r.link.speed(0, 1.0); runCurrent()
        assertEquals("speed 6.0", r.link.commands.last())
        pausedWithoutStatus(r)
        r.gate.state.value = on
        assertResumeRefused(r)
    }

    private val starts = listOf<(TreadmillSession) -> Unit>({ it.startDesk(2.0) }, { it.startGuided(walk(2.0, 3.0)) })

    @Test fun aNewWalkCantStartWhileTheMachineSaysItsPaused() = runTest {
        for (start in starts) {
            for (care in listOf(on, unknown)) {
                // Paused when connecting, in READY, and in ENDED, with and without Training Status.
                val connecting = rig(care, status = 0x11)
                val pausing = rig(care, status = 0x10)
                val ready = rig(care).also { it.link.training(0x11) }
                val noStatus = rig(care, status = null).also { it.link.machine("0202") }
                val ended = rig(off).also {
                    running(it, 2.0)
                    it.link.speed(1_000, 0.0); it.link.machine("0201"); runCurrent()
                    it.link.machine("0202")
                    it.gate.state.value = care
                }
                for (r in listOf(connecting, pausing, ready, noStatus, ended)) {
                    r.link.speed(5_000, 0.0); runCurrent() // 0 doesn't clear it
                    assertTrue(r.s.phase == Phase.READY || r.s.phase == Phase.ENDED)
                    val sent = r.link.commands.toList()
                    val phase = r.s.phase
                    start(r.session); runCurrent()
                    assertEquals("nothing is sent, not even Stop", sent, r.link.commands)
                    assertEquals(phase, r.s.phase)
                    assertEquals(if (care == on) TreadmillText.START_PAUSED else TreadmillText.WALK_NOT_NOW, r.s.message)
                    assertTrue(r.s.showStop)
                }
            }
        }
    }

    @Test fun theMachinePausingIsCheckedAgainJustBeforeStartIsWritten() = runTest {
        for (start in starts) {
            val r = rig(on)
            val before = r.s
            r.link.beforeWrite = { r.link.belt.machine(MachineStatus.Paused) } // the session hasn't had its event
            start(r.session); runCurrent()
            assertEquals(listOf("control"), r.link.commands)
            assertEquals(before.copy(message = TreadmillText.START_PAUSED, machinePaused = true), r.s)
            r.link.beforeWrite = {}
            start(r.session); runCurrent()
            assertEquals("and before anything is sent", listOf("control"), r.link.commands)
        }
    }

    @Test fun stopShowsWhileTheMachineIsPausedThenANewWalkCanStart() = runTest {
        for (care in listOf(on, off, unknown)) {
            for (status in listOf(0x11, null)) {
                val r = rig(care, status = status)
                r.link.machine("0202"); runCurrent()
                assertTrue("for everyone", r.s.showStop)
                assertFalse("no service for a still belt", r.s.needsForeground)
                assertTrue(r.s.canForget)
                r.session.stop(); runCurrent()
                assertEquals(listOf("stop"), r.link.commands)
                assertTrue("until the machine confirms it's stopped", r.s.showStop)
                if (status == null) r.link.speed(0, 0.0) else r.link.machine("0201")
                runCurrent()
                assertFalse(r.s.showStop)
                r.gate.state.value = if (care == unknown) on else care
                r.session.startDesk(2.0); runCurrent()
                assertEquals(listOf("stop", "control", "start"), r.link.commands)
            }
        }
    }

    @Test fun withProtectionOffAPausedMachineCanStillBeStarted() = runTest {
        for (start in starts) {
            val r = rig(off, status = 0x11)
            start(r.session); runCurrent()
            assertEquals(listOf("control", "start"), r.link.commands)
            assertTrue("starting doesn't clear it", r.s.machinePaused)
        }
    }

    @Test fun eachRealLinkStartsWithItsOwnUnknownRecord() = runTest {
        val first = FakeFtmsGatt(values = FakeFtmsGatt.PAD_VALUES + (FtmsUuids.TRAINING_STATUS to "0001")) // idle
        val a = realLink(first)
        runCurrent()
        first.notify(FtmsUuids.TRAINING_STATUS, "000d"); first.notify(FtmsUuids.TREADMILL_DATA, frame(3.0)); runCurrent()
        assertFalse("idle when connecting was a full stop", a.belt.mayHaveBeenFast)
        first.notify(FtmsUuids.TREADMILL_DATA, frame(0.0)); first.notify(FtmsUuids.MACHINE_STATUS, "0201"); runCurrent()
        first.drop()

        val second = FakeFtmsGatt(values = FakeFtmsGatt.PAD_VALUES + (FtmsUuids.TRAINING_STATUS to "0011")) // paused
        val b = realLink(second)
        assertTrue("known as soon as it's connected", b.belt.paused.value)
        assertNull(b.belt.freshKmh)
        first.notify(FtmsUuids.MACHINE_STATUS, "0201"); runCurrent()
        assertTrue("the old link can't change it", b.belt.paused.value)
        second.notify(FtmsUuids.TRAINING_STATUS, "000d"); second.notify(FtmsUuids.TREADMILL_DATA, frame(3.0)); runCurrent()
        assertTrue("the old full stop isn't kept", b.belt.mayHaveBeenFast)
        assertTrue("connecting and reading send nothing", first.writes.isEmpty() && second.writes.isEmpty())
    }

    @Test fun onlyAZeroAfterARealStopIsWrittenProvesIt() = runTest {
        // A 0 only before it, one after it, and one after it with no answer to Stop.
        for ((zeroBefore, zeroAfter, answered) in listOf(Triple(true, false, true), Triple(false, true, true), Triple(true, true, true), Triple(false, true, false))) {
            val gatt = FakeFtmsGatt()
            val l = realLink(gatt)
            runCurrent()
            gatt.notify(FtmsUuids.TRAINING_STATUS, "000d"); gatt.notify(FtmsUuids.TREADMILL_DATA, frame(6.0)); runCurrent()
            if (zeroBefore) { gatt.notify(FtmsUuids.TREADMILL_DATA, frame(0.0)); runCurrent() }
            if (!answered) gatt.resultFor = { null }
            assertEquals(answered, l.stop())
            if (zeroAfter) { gatt.notify(FtmsUuids.TREADMILL_DATA, frame(0.0)); runCurrent() }
            gatt.notify(FtmsUuids.TRAINING_STATUS, "000d"); gatt.notify(FtmsUuids.TREADMILL_DATA, frame(3.0)); runCurrent()
            assertEquals("$zeroBefore $zeroAfter $answered", !(zeroAfter && answered), l.belt.mayHaveBeenFast)
        }
    }

    // ---- Slower: fresh readings and big steps (R84) ----

    @Test fun slowerAboveFiveNeedsAReadingAtMostFiveSecondsOld() = runTest {
        for (care in listOf(unknown, on)) {
            for ((age, sent) in listOf(5_000L to true, 5_001L to false)) {
                val r = rig(off)
                running(r, 6.0)
                r.gate.state.value = care
                advanceTimeBy(age); runCurrent()
                r.session.slower(); runCurrent()
                assertEquals("$age ms", sent, r.speeds.last() == "speed 5.5")
                if (!sent) assertEquals(TreadmillText.SLOWER_NOT_SENT, r.s.message)
            }
        }
    }

    @Test fun aSlowerRetryIsDroppedOnceTheReadingIsTooOld() = runTest {
        val gatt = FakeFtmsGatt()
        val gate = FakeCareGate(off)
        val s = TreadmillSession(
            { FtmsTreadmillLink.open(gatt, backgroundScope, now = { testScheduler.currentTime }) }, FakeRecorder(), backgroundScope,
            now = { testScheduler.currentTime }, body = { BodyStats(null, null, null) }, stretchEveryMin = { 0 }, care = gate,
        )
        s.connect("treadmill-1"); runCurrent()
        s.startDesk(6.0); runCurrent()
        gatt.notify(FtmsUuids.TRAINING_STATUS, "000d"); gatt.notify(FtmsUuids.TREADMILL_DATA, frame(6.0)); runCurrent()
        gate.state.value = on
        advanceTimeBy(4_000); runCurrent()
        gatt.resultFor = { if (it[0].toInt() == 0x02) 0x05 else 0x01 } // control isn't allowed, so it tries again
        gatt.hold = { it[0].toInt() == 0x02 }
        val before = gatt.writes.size
        s.slower(); runCurrent()
        advanceTimeBy(1_500); runCurrent()
        gatt.release(); runCurrent()
        assertEquals("sent once, then dropped", listOf("022602"), gatt.writes.drop(before))
        assertEquals(TreadmillText.SLOWER_NOT_SENT, s.state.value.message)
    }

    @Test fun aQueuedSlowerAtOrBelowFiveIsDroppedIfTheBeltIsAlreadySlower() = runTest {
        for (care in listOf(unknown, on)) {
            for ((belt, sent) in listOf(2.0 to false, 3.99 to false, 0.0 to false, 4.0 to true, 4.5 to true)) {
                val r = rig(off)
                running(r, 4.5)
                r.link.beforeWrite = { r.gate.state.value = care; r.link.belt.reading(belt) }
                r.session.slower(); runCurrent()
                assertEquals("$belt", sent, r.speeds.last() == "speed 4.0")
                if (!sent) assertEquals(TreadmillText.SLOWER_NOT_SENT, r.s.message)
            }
            // A reading that's too old can't show it's slower, so it's sent as before.
            val r = rig(off)
            running(r, 4.5)
            r.gate.state.value = care
            r.link.beforeWrite = { r.link.belt.reading(2.0); delay(BeltRecord.FRESH_MS + 1) }
            r.session.slower(); runCurrent()
            advanceTimeBy(BeltRecord.FRESH_MS + 2); runCurrent()
            assertEquals("speed 4.0", r.speeds.last())
        }
        val r = rig(off)
        running(r, 4.5)
        r.link.beforeWrite = { r.link.belt.reading(2.0) }
        r.session.slower(); runCurrent()
        assertEquals("with protection off it's as before", "speed 4.0", r.speeds.last())
    }

    @Test fun slowerUsesTheNextLowerStepWhenRoundingWouldStopIt() = runTest {
        for (care in listOf(off, unknown, on)) {
            // Range, belt, and what Slower sends (null: nothing).
            for ((range, belt, sent) in listOf(
                Triple(SpeedRange(1.0, 10.0, 1.0), 6.0, 5.0),
                Triple(SpeedRange(1.0, 10.0, 1.0), 3.0, 2.0),
                Triple(SpeedRange(1.0, 10.0, 1.0), 3.6, 3.0), // rounding already makes it slower
                Triple(SpeedRange(1.0, 10.0, 2.0), 4.6, 3.0),
                Triple(SpeedRange(0.8, 10.0, 1.2), 4.4, 3.2), // steps of 1.2 from 0.8: 3.2 then 4.4
                Triple(SpeedRange(1.0, 10.0, 0.1), 6.0, 5.5),
                Triple(SpeedRange(1.0, 10.0, 0.5), 6.0, 5.5),
            )) {
                val r = rig(off, range)
                running(r, belt)
                r.link.machine("05" + "%02x%02x".format(Math.round(belt * 100).toInt() and 0xFF, Math.round(belt * 100).toInt() shr 8)); runCurrent()
                r.gate.state.value = care
                r.link.commands.clear()
                r.session.slower(); runCurrent()
                assertEquals("$care $range $belt", listOf("speed $sent"), r.speeds)
                // Faster and preset speeds still round as before.
                r.link.commands.clear()
                r.gate.state.value = off
                r.session.setSpeed(belt - 0.5); runCurrent()
                assertTrue(r.speeds.all { it == "speed ${range.clamp(belt - 0.5, 6.0)}" })
            }
        }
    }

    @Test fun slowerAtTheSlowestSpeedIsAsBefore() = runTest {
        for (care in listOf(off, on)) {
            val r = rig(off, SpeedRange(1.0, 10.0, 1.0))
            running(r, 1.0)
            r.gate.state.value = care
            r.session.slower(); runCurrent()
            assertEquals("the target is already 1.0", listOf("speed 1.0"), r.speeds)
        }
    }

    // ---- the real link's final write ----

    private suspend fun TestScope.realLink(gatt: FakeFtmsGatt) = FtmsTreadmillLink.open(gatt, backgroundScope, now = { testScheduler.currentTime })

    @Test fun theSpeedGuardGetsTheExactValueWritten() = runTest {
        val gatt = FakeFtmsGatt() // 1.0 to 6.0 in steps of 0.5
        val l = realLink(gatt)
        val seen = mutableListOf<Double>()
        for (kmh in listOf(5.1, 5.3, 9.0, 0.2)) l.setSpeed(kmh) { seen += it; true }
        assertEquals(listOf(5.0, 5.5, 6.0, 1.0), seen)
        assertEquals(listOf("02f401", "022602", "025802", "026400"), gatt.writes)
        assertFalse(l.setSpeed(2.0) { false })
        assertEquals(4, gatt.writes.size)
    }

    @Test fun theSpeedGuardRunsWhenItsTurnComesAndAgainOnEachRetry() = runTest {
        val gatt = FakeFtmsGatt()
        val l = realLink(gatt)
        gatt.hold = { it[0].toInt() == 0x02 }
        var allowed = true
        val first = async { l.setSpeed(2.0) }
        runCurrent()
        val queued = async { l.setSpeed(6.0) { allowed } }
        runCurrent()
        allowed = false
        gatt.release(); runCurrent()
        assertTrue(first.await())
        assertFalse(queued.await())
        assertEquals(listOf("02c800"), gatt.writes)

        val retry = FakeFtmsGatt()
        val m = realLink(retry)
        var checks = 0
        retry.resultFor = { if (it[0].toInt() == 0x02) 0x05 else 0x01 } // control not permitted
        assertFalse(m.setSpeed(6.0) { ++checks == 1 })
        assertEquals("not written again, and control isn't asked for", listOf("025802"), retry.writes)

        // Blocked only after control was asked for again.
        val late = FakeFtmsGatt()
        val n = realLink(late)
        var ok = true
        late.resultFor = { if (it[0].toInt() == 0x02) 0x05 else { ok = false; 0x01 } }
        assertFalse(n.setSpeed(6.0) { ok })
        assertEquals(listOf("025802", "00"), late.writes)
    }

    @Test fun theLinkKeepsTheLatestBeltSpeed() = runTest {
        val gatt = FakeFtmsGatt()
        val l = realLink(gatt)
        runCurrent()
        assertNull(l.belt.freshKmh)
        gatt.notify(FtmsUuids.TREADMILL_DATA, "842596000000000000000000000000000000"); runCurrent()
        assertEquals(1.5, l.belt.freshKmh!!, 0.0)
        gatt.notify(FtmsUuids.TREADMILL_DATA, "84"); runCurrent() // malformed
        assertEquals(1.5, l.belt.freshKmh!!, 0.0)
    }

    private fun frame(kmh: Double): String {
        val v = Math.round(kmh * 100).toInt()
        return "8425%02x%02x0000000000000000000000000000".format(v and 0xFF, v shr 8)
    }

    @Test fun aSlowerQueuedOnTheRealLinkUsesTheReadingWhenItsWritten() = runTest {
        for ((belt, sent) in listOf(6.0 to true, 5.5 to false, 5.0 to false)) {
            val gatt = FakeFtmsGatt()
            val gate = FakeCareGate(off)
            val s = TreadmillSession(
                { FtmsTreadmillLink.open(gatt, backgroundScope, now = { testScheduler.currentTime }) }, FakeRecorder(), backgroundScope,
                now = { testScheduler.currentTime }, body = { BodyStats(null, null, null) }, stretchEveryMin = { 0 }, care = gate,
            )
            s.connect("treadmill-1"); runCurrent()
            s.startDesk(6.0); runCurrent()
            gatt.notify(FtmsUuids.TRAINING_STATUS, "000d"); runCurrent()
            gatt.notify(FtmsUuids.TREADMILL_DATA, frame(6.0)); runCurrent()
            gatt.hold = { it[0].toInt() == 0x02 }
            s.setSpeed(5.8); s.setSpeed(4.0); runCurrent() // waiting for their answers
            gate.state.value = unknown
            s.slower(); runCurrent()
            val before = gatt.writes.size
            gatt.notify(FtmsUuids.TREADMILL_DATA, frame(belt)); runCurrent()
            gatt.hold = { false }
            gatt.release(); runCurrent()
            assertEquals("$belt", sent, "022602" in gatt.writes.drop(before))
            s.stop(); runCurrent()
            assertEquals("0801", gatt.writes.last())
        }
    }
}
