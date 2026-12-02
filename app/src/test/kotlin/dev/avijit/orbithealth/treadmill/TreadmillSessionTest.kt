package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.ftms.BodySex
import dev.avijit.orbithealth.ftms.BodyStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TreadmillSessionTest {
    private val sam = BodyStats(70.0, 175.0, BodySex.MALE)
    private val programme = CardioProgramme(
        "test_walk", "Test walk", CardioProgramme.TREADMILL,
        listOf(CardioSegment(60, 2.5, "Warm-up"), CardioSegment(60, 4.0, "Brisk"), CardioSegment(60, 4.0, "Steady"), CardioSegment(60, 2.5, "Cool-down")),
        4,
    )

    private class Rig(val session: TreadmillSession, val link: FakeTreadmillLink, val connector: FakeConnector, val recorder: FakeRecorder)

    private fun TestScope.rig(stretchMin: Int = 60, vararg more: FakeTreadmillLink): Rig {
        val link = FakeTreadmillLink()
        val connector = FakeConnector(link, *more)
        val recorder = FakeRecorder()
        val s = TreadmillSession(connector, recorder, backgroundScope, now = { testScheduler.currentTime }, body = { sam }, stretchEveryMin = { stretchMin }, care = FakeCareGate())
        s.connect("treadmill-1")
        runCurrent()
        return Rig(s, link, connector, recorder)
    }

    /** Tap Start, then the console's countdown and running status, as in the live test. */
    private fun TestScope.started(r: Rig, desk: Double? = 2.0) {
        if (desk != null) r.session.startDesk(desk) else r.session.startGuided(programme)
        runCurrent()
        r.link.training(0x0E)
        runCurrent()
        r.link.training(0x0D)
        runCurrent()
    }

    /** Frames every 2 s at [kmh] for [seconds], from [fromMs]. */
    private fun TestScope.walk(r: Rig, kmh: Double, seconds: Int, fromMs: Long = 0): Long {
        var t = fromMs
        repeat(seconds / 2 + 1) { r.link.speed(t, kmh); t += 2_000 }
        runCurrent()
        return t - 2_000
    }

    @Test fun connectingSendsNothing() = runTest {
        val r = rig()
        assertEquals(Phase.READY, r.session.state.value.phase)
        assertTrue(r.link.commands.isEmpty())
        // Speed buttons do nothing without a session; Stop is always sent.
        r.session.faster(); r.session.slower(); runCurrent()
        assertTrue(r.link.commands.isEmpty())
        r.session.stop(); runCurrent()
        assertEquals(listOf("stop"), r.link.commands)
    }

    @Test fun deskWalkStartsOnlyOnTheTapThenSetsTheDeskSpeedAfterTheCountdown() = runTest {
        val r = rig()
        r.session.startDesk(2.0)
        runCurrent()
        assertEquals(listOf("control", "start"), r.link.commands)
        assertEquals(Phase.STARTING, r.session.state.value.phase)
        r.link.training(0x0E); runCurrent()
        assertEquals(Phase.COUNTDOWN, r.session.state.value.phase)
        assertEquals(listOf("control", "start"), r.link.commands)
        r.link.training(0x0D); runCurrent()
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
        assertEquals(listOf("control", "start", "speed 2.0"), r.link.commands)
        assertEquals(listOf<TreadmillMode>(TreadmillMode.Desk(2.0)), r.recorder.started)
        assertEquals(2.0, r.session.state.value.targetKmh!!, 0.0)
    }

    @Test fun plusAndMinusMoveHalfAKmhWithinTheMachineAndTopSpeed() = runTest {
        val r = rig()
        started(r)
        r.link.speed(0, 2.0); runCurrent()
        r.session.setTopSpeed(3.0)
        repeat(5) { r.session.faster() }
        runCurrent()
        // A tap at the cap sends nothing more.
        assertEquals(listOf("speed 2.0", "speed 2.5", "speed 3.0"), r.link.commands.drop(2))
        repeat(6) { r.session.slower() }
        runCurrent()
        assertEquals("speed 1.0", r.link.commands.last())
        assertEquals(1.0, r.session.state.value.targetKmh!!, 0.0)
    }

    @Test fun programmeSuggestsButNeverChangesSpeedByItself() = runTest {
        val r = rig()
        started(r, desk = null)
        assertEquals("speed 2.5", r.link.commands.last())
        val before = r.link.commands.size
        var t = walk(r, 2.5, 64)
        val s1 = r.session.state.value
        assertEquals(Suggestion(1, 4.0, "Brisk"), s1.suggestion)
        assertEquals(1, s1.guided!!.segmentIndex)
        assertEquals("no speed change until Accept", before, r.link.commands.size)
        r.session.stay(); runCurrent()
        assertNull(r.session.state.value.suggestion)
        assertEquals(before, r.link.commands.size)
        // The next segment is also 4.0: still a change from the 2.5 kept, so it is suggested again.
        t = walk(r, 2.5, 60, t + 2_000)
        assertEquals(Suggestion(2, 4.0, "Steady"), r.session.state.value.suggestion)
        r.session.accept(); runCurrent()
        assertEquals("speed 4.0", r.link.commands.last())
        assertEquals(before + 1, r.link.commands.size)
        t = walk(r, 4.0, 60, t + 2_000)
        assertEquals(Suggestion(3, 2.5, "Cool-down"), r.session.state.value.suggestion)
        // The programme ends: the app asks, and only asks.
        walk(r, 4.0, 62, t + 2_000)
        val end = r.session.state.value
        assertTrue(end.askStop)
        assertNull(end.suggestion)
        assertEquals(Phase.RUNNING, end.phase)
        assertEquals(before + 1, r.link.commands.size)
        r.session.keepWalking(); runCurrent()
        assertFalse(r.session.state.value.askStop)
        assertTrue(r.session.state.value.guided!!.done)
        assertEquals(before + 1, r.link.commands.size)
        r.session.stop(); runCurrent()
        assertEquals("stop", r.link.commands.last())
        // The acknowledgement alone doesn't end it: the machine's "stopped" does.
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
        assertTrue(r.session.state.value.stopping)
        r.link.machine("0201"); runCurrent()
        assertEquals(Phase.ENDED, r.session.state.value.phase)
        assertEquals(EndReason.USER_STOP, r.recorder.finished.single().third)
    }

    @Test fun suggestionsRespectTheTopSpeed() = runTest {
        val r = rig()
        r.session.setTopSpeed(3.0)
        started(r, desk = null)
        walk(r, 2.5, 64)
        assertEquals(3.0, r.session.state.value.suggestion!!.speedKmh, 0.0)
    }

    @Test fun cuesAccompanyEachCard() = runTest {
        val r = rig()
        val cues = mutableListOf<Cue>()
        backgroundScope.launch { r.session.cues.toList(cues) }
        started(r, desk = null)
        walk(r, 2.5, 64)
        runCurrent()
        assertEquals(listOf(Cue.SUGGESTION), cues)
    }

    @Test fun safetyKeyFromMachineStatusEndsTheSessionAtOnce() = runTest {
        val r = rig()
        started(r)
        walk(r, 2.0, 30)
        val sent = r.link.commands.size
        r.link.machine("03"); runCurrent()
        val s = r.session.state.value
        assertEquals(SafetyAlert.SafetyKey, s.alert)
        assertEquals(Phase.ENDED, s.phase)
        assertEquals(EndReason.SAFETY_KEY, r.recorder.finished.single().third)
        assertTrue("what was recorded is kept", r.recorder.finished.single().second.distanceM > 15)
        assertEquals("nothing sent after the key", sent, r.link.commands.size)
    }

    @Test fun vendorErrorSevenIsTheSafetyKey() = runTest {
        val r = rig()
        started(r)
        r.link.error(7); runCurrent()
        assertEquals(SafetyAlert.SafetyKey, r.session.state.value.alert)
        assertEquals(EndReason.SAFETY_KEY, r.recorder.finished.single().third)
    }

    @Test fun otherMachineErrorsAlsoEndIt() = runTest {
        val r = rig()
        started(r)
        r.link.error(15); runCurrent()
        assertEquals(SafetyAlert.MachineError(15), r.session.state.value.alert)
        assertEquals(EndReason.MACHINE_ERROR, r.recorder.finished.single().third)
        r.session.dismissAlert(); runCurrent()
        assertNull(r.session.state.value.alert)
    }

    @Test fun safetyKeyWhileIdleIsShownButNothingIsSaved() = runTest {
        val r = rig()
        r.link.error(7); runCurrent()
        assertEquals(SafetyAlert.SafetyKey, r.session.state.value.alert)
        assertTrue(r.recorder.finished.isEmpty())
        assertTrue(r.link.commands.isEmpty())
    }

    @Test fun linkLossShowsTheBannerAndReconnectsWithoutResuming() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r)
        r.link.connected.value = false
        runCurrent()
        assertTrue(r.session.state.value.linkLost)
        advanceTimeBy(60_000); runCurrent()
        val s = r.session.state.value
        assertFalse(s.linkLost)
        assertEquals(Phase.RUNNING, s.phase)
        assertEquals(2, r.connector.attempts)
        assertTrue("no start or speed sent after a reconnect", second.commands.isEmpty())
        // The user is back in charge on the new link, once it reports the belt.
        second.speed(70_000, 2.0); runCurrent()
        r.session.faster(); runCurrent()
        assertEquals(listOf("speed 2.5"), second.commands)
    }

    @Test fun linkLossGivesUpAfterThreeAttemptsAndKeepsTheRecord() = runTest {
        val r = rig()
        started(r)
        walk(r, 2.0, 20)
        r.connector.fail = true
        r.link.connected.value = false
        advanceTimeBy(60_000); runCurrent()
        val s = r.session.state.value
        assertEquals(1 + TreadmillSession.RECONNECT_ATTEMPTS, r.connector.attempts)
        assertEquals(Phase.ENDED, s.phase)
        assertFalse("given up: the banner flag clears so Forget shows again", s.linkLost)
        assertEquals(EndReason.LINK_LOST, s.endReason)
        assertEquals(EndReason.LINK_LOST, r.recorder.finished.single().third)
    }

    @Test fun stopTappedWhileTheLinkIsDownIsSentOnReconnect() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r)
        r.link.connected.value = false
        runCurrent()
        r.session.stop(); runCurrent()
        assertTrue(r.session.state.value.stopLatched)
        assertTrue(r.session.state.value.showStop)
        advanceTimeBy(60_000); runCurrent()
        assertEquals("the latched Stop goes out first on the new link", listOf("stop"), second.commands)
        assertFalse(r.session.state.value.stopLatched)
        second.machine("0201"); runCurrent()
        assertEquals(Phase.ENDED, r.session.state.value.phase)
        assertEquals(EndReason.USER_STOP, r.recorder.finished.single().third)
    }

    @Test fun anUnconfirmedStopKeepsTheSessionSoStopCanBeTappedAgain() = runTest {
        val r = rig()
        started(r)
        r.link.answer = false
        r.session.stop(); runCurrent()
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
        assertTrue(r.session.state.value.message!!.contains("stop button"))
        r.link.answer = true
        r.session.stop(); runCurrent()
        r.link.speed(5_000, 0.0); runCurrent()
        assertEquals("speed 0 ends it too", Phase.ENDED, r.session.state.value.phase)
    }

    @Test fun stoppedOnTheConsoleEndsAndSaves() = runTest {
        val r = rig()
        started(r)
        r.link.machine("0201"); runCurrent()
        assertEquals(Phase.ENDED, r.session.state.value.phase)
        assertEquals(EndReason.MACHINE_STOP, r.recorder.finished.single().third)
    }

    @Test fun pauseAndResumeNeedTapsAndResumeAtTheChosenSpeed() = runTest {
        val r = rig()
        started(r, desk = 2.5)
        r.session.pause(); runCurrent()
        assertEquals("pause", r.link.commands.last())
        r.link.machine("0202"); r.link.training(0x10); r.link.training(0x11); runCurrent()
        assertEquals(Phase.PAUSED, r.session.state.value.phase)
        val n = r.link.commands.size
        advanceTimeBy(60_000); runCurrent()
        assertEquals("never resumes by itself", n, r.link.commands.size)
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
        r.link.training(0x0E); runCurrent()
        assertEquals(Phase.COUNTDOWN, r.session.state.value.phase)
        r.link.training(0x0D); runCurrent()
        assertEquals("speed 2.5", r.link.commands.last())
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
        assertEquals("one stored session across the pause", 1, r.recorder.started.size)
    }

    @Test fun aStartThatNeverRunsGoesBackToReady() = runTest {
        val r = rig()
        r.session.startDesk(2.0); runCurrent()
        advanceTimeBy(TreadmillSession.START_TIMEOUT_MS + 1); runCurrent()
        assertEquals(Phase.READY, r.session.state.value.phase)
        assertTrue(r.session.state.value.message != null)
        assertTrue(r.recorder.started.isEmpty())
    }

    @Test fun aMachineWithoutTrainingStatusRunsOnceTheBeltMoves() = runTest {
        val r = rig()
        r.session.startDesk(2.0); runCurrent()
        r.link.speed(0, 1.0); runCurrent()
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
        assertEquals("speed 2.0", r.link.commands.last())
    }

    @Test fun deskWalkNudgesAStretchEveryInterval() = runTest {
        val r = rig(stretchMin = 1)
        val cues = mutableListOf<Cue>()
        backgroundScope.launch { r.session.cues.toList(cues) }
        started(r)
        val t = walk(r, 2.0, 50)
        assertFalse(r.session.state.value.stretchDue)
        walk(r, 2.0, 14, t + 2_000)
        assertTrue(r.session.state.value.stretchDue)
        assertEquals(listOf(Cue.STRETCH), cues)
        r.session.dismissStretch(); runCurrent()
        assertFalse(r.session.state.value.stretchDue)
        assertTrue("a nudge is only a nudge", r.link.commands.none { it == "stop" })
    }

    @Test fun totalsAreIntegratedWhileTheCountersReadZero() = runTest {
        val r = rig()
        started(r)
        walk(r, 3.6, 100)
        val t = r.session.state.value.totals
        assertEquals(100.0, t.distanceM, 0.5)
        assertEquals(100, t.elapsedSec)
        assertTrue(t.steps > 0)
    }

    @Test fun aSecondSessionCanStartAfterTheFirstEnds() = runTest {
        val r = rig()
        started(r)
        r.session.stop(); runCurrent()
        r.link.machine("0201"); runCurrent()
        started(r)
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
        assertEquals(2, r.recorder.started.size)
        assertEquals(0.0, r.session.state.value.totals.distanceM, 0.0)
    }

    // ---- the safety review ----

    @Test fun targetFollowsMachineStatusAndSlowerNeverSpeedsUpAfterAConsoleResume() = runTest {
        val r = rig()
        started(r, desk = 5.0)
        r.link.machine("05f401"); runCurrent()
        assertEquals(5.0, r.session.state.value.targetKmh!!, 0.0)
        r.session.pause(); runCurrent()
        r.link.machine("0202"); r.link.training(0x11); runCurrent()
        assertNull("no target while paused", r.session.state.value.targetKmh)
        // Resumed on the console: the belt comes back at 1.0 (FINDINGS §9).
        r.link.training(0x0D); r.link.speed(0, 1.0); runCurrent()
        assertNull(r.session.state.value.targetKmh)
        val before = r.link.commands.size
        r.session.slower(); runCurrent()
        val sent = r.link.commands.drop(before)
        assertTrue("slower never asks for more than the belt's 1.0: $sent", sent.all { it == "speed 1.0" })
        r.link.machine("056400"); runCurrent()
        r.session.faster(); runCurrent()
        assertEquals("speed 1.5", r.link.commands.last())
    }

    @Test fun slowerWhileTheBeltIsStillSpeedingUpGoesBelowTheBelt() = runTest {
        val r = rig()
        started(r, desk = 5.0) // target 5.0
        r.link.speed(0, 3.0); runCurrent()
        r.session.slower(); runCurrent()
        assertEquals("speed 2.5", r.link.commands.last())
    }

    @Test fun stopIsShownAndSentWheneverTheBeltMovesEvenWithoutASession() = runTest {
        val r = rig()
        // A relaunch with the belt already running.
        r.link.speed(0, 2.0); runCurrent()
        assertFalse(r.session.state.value.active)
        assertTrue(r.session.state.value.showStop)
        assertFalse("never started while moving", r.session.state.value.beltStill)
        r.session.startDesk(2.0); runCurrent()
        assertTrue("no start on a moving belt", r.link.commands.isEmpty())
        r.session.stop(); runCurrent()
        assertEquals(listOf("stop"), r.link.commands)
        r.link.speed(2_000, 0.0); runCurrent()
        assertFalse(r.session.state.value.stopping)
        assertFalse(r.session.state.value.showStop)
    }

    @Test fun stopStaysAfterAMachineErrorWhileTheBeltMoves() = runTest {
        val r = rig()
        started(r)
        r.link.speed(0, 3.0); runCurrent()
        r.link.error(15); runCurrent()
        assertEquals(Phase.ENDED, r.session.state.value.phase)
        assertTrue(r.session.state.value.showStop)
        r.session.stop(); runCurrent()
        assertEquals("stop", r.link.commands.last())
    }

    @Test fun stopAfterFailedReconnectsTriesAgainAndSendsIt() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r)
        r.connector.fail = true
        r.link.connected.value = false
        advanceTimeBy(60_000); runCurrent()
        assertEquals(Phase.ENDED, r.session.state.value.phase)
        assertFalse(r.session.state.value.linkLost)
        assertTrue("the belt may still be moving: Stop stays", r.session.state.value.showStop)
        r.connector.fail = false
        // One tap: it reconnects and sends 08 01, no separate Connect.
        r.session.stop(); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(listOf("stop"), second.commands)
        second.machine("0201"); runCurrent()
        assertFalse("stopped: nothing left pending", r.session.state.value.showStop)
    }

    @Test fun aLateStartLeavesStopOnScreenAndSendsNoSpeed() = runTest {
        val r = rig()
        r.session.startDesk(2.0); runCurrent()
        advanceTimeBy(TreadmillSession.START_TIMEOUT_MS + 1); runCurrent()
        assertEquals(Phase.READY, r.session.state.value.phase)
        r.link.training(0x0D); r.link.speed(0, 1.0); runCurrent()
        assertTrue(r.session.state.value.showStop)
        assertEquals(listOf("control", "start"), r.link.commands)
    }

    @Test fun resumeAndStartWaitForTheBeltToStop() = runTest {
        val r = rig()
        started(r, desk = 3.0)
        r.session.pause(); runCurrent()
        r.link.machine("0202"); runCurrent()
        r.link.speed(0, 2.0); runCurrent() // still ramping down
        r.session.resume(); runCurrent()
        assertEquals("pause", r.link.commands.last())
        assertTrue(r.session.state.value.message!!.contains("Wait"))
        r.link.speed(3_000, 0.0); runCurrent()
        r.session.resume(); runCurrent()
        assertEquals("start", r.link.commands.last())
    }

    @Test fun withTrainingStatusAMovingBeltIsNotTakenForRunning() = runTest {
        val link = FakeTreadmillLink(MachineInfo(dev.avijit.orbithealth.ftms.SpeedRange(1.0, 6.0, 0.5), hasTrainingStatus = true))
        val s = TreadmillSession(FakeConnector(link), FakeRecorder(), backgroundScope, now = { testScheduler.currentTime }, body = { sam }, stretchEveryMin = { 0 }, care = FakeCareGate())
        s.connect("treadmill-1"); runCurrent()
        s.startDesk(4.0); runCurrent()
        link.speed(0, 1.0); runCurrent()
        assertEquals(Phase.STARTING, s.state.value.phase)
        assertEquals(listOf("control", "start"), link.commands)
    }

    @Test fun aPendingSpeedIsDroppedWhenTheLinkDrops() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r, desk = 4.0)
        r.session.pause(); runCurrent()
        r.link.machine("0202"); r.link.training(0x11); runCurrent()
        r.session.resume(); runCurrent()
        r.link.connected.value = false
        advanceTimeBy(10_000); runCurrent()
        second.training(0x0E); second.training(0x0D); runCurrent()
        assertTrue("no speed on the new link without a new tap", second.commands.none { it.startsWith("speed") })
    }

    @Test fun aDoubleTapStartsOnce() = runTest {
        val r = rig()
        r.session.startDesk(2.0); r.session.startDesk(2.0); runCurrent()
        assertEquals(listOf("control", "start"), r.link.commands)
    }

    @Test fun theTopSpeedIsSixUntilRaisedAndNeverAboveTheHardCap() = runTest {
        val fast = FakeTreadmillLink(MachineInfo(dev.avijit.orbithealth.ftms.SpeedRange(1.0, 22.0, 0.5)))
        val s = TreadmillSession(FakeConnector(fast), FakeRecorder(), backgroundScope, now = { testScheduler.currentTime }, body = { sam }, stretchEveryMin = { 0 }, care = FakeCareGate())
        s.connect("treadmill-1"); runCurrent()
        s.startDesk(9.0); runCurrent()
        fast.training(0x0E); fast.training(0x0D); runCurrent()
        assertEquals("speed 6.0", fast.commands.last())
        repeat(3) { s.faster() }; runCurrent()
        assertTrue(fast.commands.none { it.startsWith("speed") && it.removePrefix("speed ").toDouble() > 6.0 })
        fast.speed(0, 6.0); runCurrent()
        s.setTopSpeed(30.0); runCurrent()
        assertEquals(TreadmillSession.HARD_MAX_KMH, s.state.value.capKmh, 0.0)
        s.setSpeed(21.5); runCurrent()
        assertEquals("speed ${TreadmillSession.HARD_MAX_KMH}", fast.commands.last())
    }

    @Test fun theWalkIsCheckpointedAtTheStartAndEachMinute() = runTest {
        val r = rig()
        started(r)
        walk(r, 2.0, 150)
        assertEquals(3, r.recorder.checkpoints.size)
        assertTrue(r.recorder.checkpoints.last().second.elapsedSec >= 120)
    }

    @Test fun leavingTheScreenReleasesAnIdleLinkButNotAMovingOne() = runTest {
        val r = rig()
        r.link.speed(0, 1.0); runCurrent()
        r.session.disconnect(); runCurrent()
        assertTrue("kept while the belt moves", r.link.connected.value)
        r.link.speed(1_000, 0.0); runCurrent()
        r.session.disconnect(); runCurrent()
        assertFalse(r.link.connected.value)
        assertEquals(Phase.DISCONNECTED, r.session.state.value.phase)
    }

    @Test fun aMachineWhoseMinimumIsAboveTheTopSpeedGetsNoSpeedAtAll() = runTest {
        val link = FakeTreadmillLink(MachineInfo(dev.avijit.orbithealth.ftms.SpeedRange(8.0, 20.0, 0.5)))
        val s = TreadmillSession(FakeConnector(link), FakeRecorder(), backgroundScope, now = { testScheduler.currentTime }, body = { sam }, stretchEveryMin = { 0 }, care = FakeCareGate())
        s.connect("treadmill-1"); runCurrent()
        assertTrue(s.state.value.minAboveCap)
        s.startDesk(2.0); runCurrent()
        assertTrue("no start", link.commands.isEmpty())
        assertEquals(TreadmillSession.MIN_ABOVE_CAP, s.state.value.message)
        // Stop still works.
        s.stop(); runCurrent()
        assertEquals(listOf("stop"), link.commands)
    }

    // ---- the re-review: N1-N3 and the latch ----

    /** A session over the real FTMS link and a fake GATT per connection (delays and failures injected there). */
    private fun TestScope.realLinks(vararg gatts: FakeFtmsGatt): TreadmillSession {
        val queue = ArrayDeque(gatts.toList())
        val connector = TreadmillConnector { FtmsTreadmillLink.open(queue.removeFirstOrNull() ?: throw java.io.IOException("gone"), backgroundScope, now = { testScheduler.currentTime }) }
        return TreadmillSession(connector, FakeRecorder(), backgroundScope, now = { testScheduler.currentTime }, body = { sam }, stretchEveryMin = { 0 }, care = FakeCareGate())
    }

    @Test fun n1AStopWhileControlIsPendingMeansStartIsNeverWritten() = runTest {
        val gatt = FakeFtmsGatt()
        val s = realLinks(gatt)
        s.connect("treadmill-1"); runCurrent()
        gatt.hold = { it[0].toInt() == 0x00 } // a slow link: the control answer is late
        s.startDesk(2.0); runCurrent()
        assertEquals(listOf("00"), gatt.writes)
        s.stop(); runCurrent()
        gatt.release(); runCurrent()
        advanceTimeBy(30_000); runCurrent()
        assertEquals("00, 08 01 and never 07", listOf("00", "0801"), gatt.writes)
        assertFalse(s.state.value.active)
    }

    @Test fun n2AStopThatFailsAsTheLinkDiesIsSentFirstOnReconnect() = runTest {
        val first = FakeFtmsGatt()
        val second = FakeFtmsGatt()
        val s = realLinks(first, second)
        s.connect("treadmill-1"); runCurrent()
        s.startDesk(2.0); runCurrent()
        first.notify(dev.avijit.orbithealth.ftms.FtmsUuids.TRAINING_STATUS, "000d"); runCurrent()
        first.failWrite = { it[0].toInt() == 0x08 }
        s.stop(); runCurrent()
        assertTrue("latched after the failed write", s.state.value.stopLatched)
        advanceTimeBy(10_000); runCurrent()
        assertEquals("the first write on the new link is Stop", "0801", second.writes.first())
        assertFalse(s.state.value.stopLatched)
    }

    @Test fun n3AfterAReconnectPlusAndMinusSendNothingUntilTheBeltIsKnown() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r, desk = 3.0)
        walk(r, 3.0, 10)
        r.link.connected.value = false
        advanceTimeBy(10_000); runCurrent()
        assertFalse(r.session.state.value.beltKnown)
        r.session.faster(); r.session.slower(); runCurrent()
        assertTrue("no 02 on the new link", second.commands.none { it.startsWith("speed") })
        assertEquals(TreadmillSession.BELT_STOPPED, r.session.state.value.message)
        // Known and still: still nothing.
        second.speed(20_000, 0.0); runCurrent()
        r.session.slower(); runCurrent()
        assertTrue(second.commands.none { it.startsWith("speed") })
    }

    @Test fun n3AReconnectToAnIdleBeltRefreshesThePhaseFromTrainingStatus() = runTest {
        val idle = FakeTreadmillLink(MachineInfo(dev.avijit.orbithealth.ftms.SpeedRange(1.0, 6.0, 0.5), hasTrainingStatus = true, initialTraining = dev.avijit.orbithealth.ftms.TrainingStatus(0x01)))
        val r = rig(60, idle)
        started(r)
        r.link.connected.value = false
        advanceTimeBy(10_000); runCurrent()
        assertEquals("the console stopped meanwhile: the session ends", Phase.ENDED, r.session.state.value.phase)
        assertEquals(EndReason.MACHINE_STOP, r.recorder.finished.single().third)
        assertTrue(idle.commands.isEmpty())
    }

    @Test fun aLatchedStopLapsesAfterTwoMinutesOrWhenTheMachineReportsStopped() = runTest {
        val r = rig()
        r.connector.fail = true
        r.link.speed(0, 1.0); runCurrent()
        r.link.connected.value = false; runCurrent()
        r.session.stop(); runCurrent()
        assertTrue(r.session.state.value.stopLatched)
        advanceTimeBy(TreadmillSession.LATCH_MS + 1); runCurrent()
        assertFalse(r.session.state.value.stopLatched)
        // Never silently: the belt's state is unknown, so it says so and Stop stays tappable.
        assertEquals(TreadmillSession.LATCH_EXPIRED, r.session.state.value.message)
        assertTrue(r.session.state.value.showStop)
    }

    // ---- round 3 ----

    @Test fun aStopThatFailsDuringTheCountdownKeepsTheSessionAndIsSentFirstOnReconnect() = runTest {
        val first = FakeFtmsGatt()
        val second = FakeFtmsGatt()
        val s = realLinks(first, second)
        s.connect("treadmill-1"); runCurrent()
        s.startDesk(2.0); runCurrent()
        first.notify(dev.avijit.orbithealth.ftms.FtmsUuids.TRAINING_STATUS, "000e"); runCurrent()
        assertEquals(Phase.COUNTDOWN, s.state.value.phase)
        first.failWrite = { it[0].toInt() == 0x08 }
        s.stop(); runCurrent()
        assertTrue("not ended on an unconfirmed Stop", s.state.value.active)
        assertTrue(s.state.value.stopLatched)
        advanceTimeBy(10_000); runCurrent()
        assertEquals("08 01 is the first write on the new link", "0801", second.writes.first())
    }

    @Test fun speedZeroDuringTheCountdownNeverClearsALatchedStop() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        r.session.startDesk(2.0); runCurrent()
        r.link.training(0x0E); runCurrent()
        r.link.answer = false // the Stop isn't confirmed
        r.session.stop(); runCurrent()
        r.link.speed(0, 0.0); r.link.speed(500, 0.0); runCurrent()
        assertTrue("the belt reads 0 while counting down: still latched", r.session.state.value.stopLatched)
        assertEquals(Phase.COUNTDOWN, r.session.state.value.phase)
        r.link.connected.value = false
        advanceTimeBy(10_000); runCurrent()
        assertEquals("stop", second.commands.first())
        // Training Status idle clears it.
        second.training(0x01); runCurrent()
        assertFalse(r.session.state.value.stopLatched)
        assertFalse(r.session.state.value.active)
    }

    @Test fun acceptAndSetSpeedNeedAMovingBelt() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r, desk = null)
        walk(r, 2.5, 64) // a "Next" card is up
        r.link.connected.value = false
        advanceTimeBy(10_000); runCurrent()
        r.session.accept(); r.session.setSpeed(3.0); runCurrent()
        assertTrue("nothing until the belt is heard from", second.commands.none { it.startsWith("speed") })
        assertEquals(TreadmillSession.BELT_STOPPED, r.session.state.value.message)
    }

    // ---- round 4 ----

    @Test fun forgetIsRefusedWhileTheBeltMayMoveOrAStopIsLatched() = runTest {
        assertTrue(TreadmillState(phase = Phase.READY, linkUp = true).canForget)
        assertFalse(TreadmillState(phase = Phase.ENDED, mayBeMoving = true).canForget)
        assertFalse(TreadmillState(phase = Phase.DISCONNECTED, stopLatched = true).canForget)
        assertFalse(TreadmillState(phase = Phase.READY, linkUp = true, beltKmh = 1.0).canForget)
        // After reconnecting gives up mid-walk.
        val r = rig()
        started(r)
        r.connector.fail = true
        r.link.connected.value = false
        advanceTimeBy(60_000); runCurrent()
        assertFalse(r.session.state.value.canForget)
        assertTrue("the notification (and its Stop) stays", r.session.state.value.needsForeground)
    }

    @Test fun aLatchedStopKeepsRetryingAfterTheFirstRoundUntilTheLinkIsBack() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r)
        r.connector.fail = true
        r.link.connected.value = false; runCurrent()
        r.session.stop(); runCurrent()
        advanceTimeBy(40_000); runCurrent() // the first round (2 + 4 + 6 s) is long over
        val tried = r.connector.attempts
        assertTrue("still trying after round one: $tried", tried > 1 + TreadmillSession.RECONNECT_ATTEMPTS)
        assertTrue(r.session.state.value.stopLatched)
        r.connector.fail = false
        advanceTimeBy(20_000); runCurrent()
        assertEquals("08 01 when it comes back within 120 s", "stop", second.commands.first())
        assertFalse(r.session.state.value.stopLatched)
    }

    @Test fun aLatchedStopThatNeverGetsThroughEndsWithTheConsoleMessage() = runTest {
        val r = rig()
        started(r)
        r.connector.fail = true
        r.link.connected.value = false; runCurrent()
        r.session.stop(); runCurrent()
        advanceTimeBy(TreadmillSession.LATCH_MS + 30_000); runCurrent()
        assertFalse(r.session.state.value.stopLatched)
        assertEquals(TreadmillSession.LATCH_EXPIRED, r.session.state.value.message)
        assertTrue(r.session.state.value.showStop)
    }

    @Test fun aNewWalkNeverShowsAnOldLatchsExpiry() = runTest {
        val second = FakeTreadmillLink()
        val r = rig(60, second)
        started(r)
        r.connector.fail = true
        r.link.connected.value = false; runCurrent()
        r.session.stop(); runCurrent()
        r.connector.fail = false
        advanceTimeBy(10_000); runCurrent()
        second.machine("0201"); runCurrent()
        // A new walk on the same link, past the old latch's 120 s.
        r.session.startDesk(2.0); runCurrent()
        second.training(0x0E); second.training(0x0D); runCurrent()
        var t = 20_000L
        repeat(80) { second.speed(t, 2.0); t += 2_000 }
        advanceTimeBy(TreadmillSession.LATCH_MS + 10_000); runCurrent()
        assertTrue(r.session.state.value.message != TreadmillSession.LATCH_EXPIRED)
        assertEquals(Phase.RUNNING, r.session.state.value.phase)
    }

    @Test fun aConfirmedStopDuringTheCountdownFinishesOnSpeedZero() = runTest {
        val r = rig()
        r.session.startDesk(2.0); runCurrent()
        r.link.training(0x0E); runCurrent()
        r.link.speed(0, 1.0); runCurrent() // the belt already moving while the console still says countdown
        r.session.stop(); runCurrent()
        assertTrue(r.session.state.value.active)
        r.link.speed(2_000, 0.0); runCurrent()
        assertFalse(r.session.state.value.active)
        assertFalse(r.session.state.value.stopping)
    }

    // ---- UX follow-ups ----

    @Test fun iveStoppedItAtTheConsoleClearsAStuckStateAndKeepsTheRecord() = runTest {
        val r = rig()
        started(r)
        walk(r, 2.0, 30)
        r.connector.fail = true
        r.link.connected.value = false; runCurrent()
        r.session.stop(); runCurrent() // latched, unreachable
        val stuck = r.session.state.value
        assertTrue(stuck.unreachable && stuck.canClearStuck && !stuck.canForget)
        r.session.clearStuck(); runCurrent()
        val s = r.session.state.value
        assertFalse(s.mayBeMoving || s.stopLatched || s.stopping || s.linkLost)
        assertFalse("the notification can go", s.needsForeground)
        assertTrue("Forget shows again", s.canForget)
        assertEquals(Phase.ENDED, s.phase)
        assertTrue("what was recorded is kept", r.recorder.finished.single().second.distanceM > 15)
        val tries = r.connector.attempts
        advanceTimeBy(TreadmillSession.LATCH_MS + 10_000); runCurrent()
        assertEquals("no more reconnecting", tries, r.connector.attempts)
        assertTrue(s.message != TreadmillSession.LATCH_EXPIRED && r.session.state.value.message != TreadmillSession.LATCH_EXPIRED)
    }

    @Test fun clearingIsRefusedWhileTheTreadmillCanSayForItself() = runTest {
        val r = rig()
        r.link.speed(0, 2.0); runCurrent()
        assertFalse(r.session.state.value.canClearStuck)
        r.session.clearStuck(); runCurrent()
        assertTrue("still moving, still Stop", r.session.state.value.showStop)
    }

    @Test fun pastTheFirstRoundTheCounterNeverReadsFourOfThree() = runTest {
        val r = rig()
        started(r)
        r.connector.fail = true
        r.link.connected.value = false; runCurrent()
        r.session.stop(); runCurrent()
        advanceTimeBy(40_000); runCurrent()
        assertTrue(r.session.state.value.reconnectAttempt > TreadmillSession.RECONNECT_ATTEMPTS)
    }
}
