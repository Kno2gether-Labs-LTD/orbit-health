package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.BeltPhase
import dev.avijit.orbithealth.ftms.FtmsUuids
import dev.avijit.orbithealth.ftms.MachineStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FtmsTreadmillLinkTest {
    private suspend fun TestScope.link(gatt: FakeFtmsGatt) = FtmsTreadmillLink.open(gatt, backgroundScope, now = { testScheduler.currentTime })

    @Test fun startUpReadsThenSubscribesThenIndicationsAndWritesNothing() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        assertEquals(
            listOf(
                "open", "read 2ad3", "read 2acc", "read 2ad4", "read 2ad5", "read 2a29", "read 2a24", "read 2a26",
                "sub 2ada", "sub 2ad3", "sub 2acd", "sub ${FtmsUuids.VENDOR_ERROR}", "sub 2ad9",
            ),
            gatt.log,
        )
        assertTrue(gatt.writes.isEmpty())
        assertEquals(1.0, l.info.speed.minKmh, 0.0)
        assertEquals(6.0, l.info.speed.maxKmh, 0.0)
        assertEquals(0.5, l.info.speed.stepKmh, 0.0)
        assertFalse(l.info.incline!!.adjustable)
        assertEquals("0x8D", l.info.model)
        assertEquals("2.00.54", l.info.firmware)
        assertTrue(l.info.features!!.canSetSpeed)
        assertTrue(l.connected.value)
    }

    @Test fun optionalCharacteristicsAreSkipped() = runTest {
        val gatt = FakeFtmsGatt(values = mapOf(FtmsUuids.TRAINING_STATUS to "0001"), extra = setOf(FtmsUuids.TRAINING_STATUS))
        val l = link(gatt)
        assertTrue("no vendor error characteristic", gatt.log.none { FtmsUuids.VENDOR_ERROR in it })
        assertNull(l.info.incline)
        // No speed range: the conservative walking-pad range.
        assertEquals(FtmsTreadmillLink.DEFAULT_SPEED, l.info.speed)
    }

    @Test fun commandsAreTheFindingsBytes() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        assertTrue(l.requestControl())
        assertTrue(l.start())
        assertTrue(l.setSpeed(1.5))
        assertTrue(l.pause())
        assertTrue(l.stop())
        assertEquals(listOf("00", "07", "029600", "0802", "0801"), gatt.writes)
    }

    @Test fun speedIsClampedToTheMachine() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        l.setSpeed(9.0)
        l.setSpeed(0.3)
        l.setSpeed(2.7)
        assertEquals(listOf("025802", "026400", "02fa00"), gatt.writes)
    }

    @Test fun notPermittedReRequestsControlAtMostTwice() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.resultFor = { if (it[0].toInt() == 0x02) 0x05 else 0x01 }
        assertFalse(l.setSpeed(2.0))
        assertEquals(listOf("02c800", "00", "02c800", "00", "02c800"), gatt.writes)
    }

    @Test fun notPermittedOnceThenOk() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        var denied = false
        gatt.resultFor = { if (it[0].toInt() == 0x07 && !denied) { denied = true; 0x05 } else 0x01 }
        assertTrue(l.start())
        assertEquals(listOf("07", "00", "07"), gatt.writes)
    }

    @Test fun aMissingResponseFailsAfterTheWriteTimeout() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.resultFor = { null }
        val t0 = testScheduler.currentTime
        assertFalse(l.pause())
        assertEquals(FtmsTreadmillLink.RESPONSE_TIMEOUT_MS, testScheduler.currentTime - t0)
        // Stop tries again before giving up.
        val t1 = testScheduler.currentTime
        assertFalse(l.stop())
        assertEquals(FtmsTreadmillLink.STOP_ATTEMPTS * FtmsTreadmillLink.RESPONSE_TIMEOUT_MS, testScheduler.currentTime - t1)
    }

    @Test fun notificationsBecomeEvents() = runTest(UnconfinedTestDispatcher()) {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        val seen = mutableListOf<TreadmillEvent>()
        val job = launch { l.events.toList(seen) }
        gatt.notify(FtmsUuids.TREADMILL_DATA, "842596000000000000000000000000000000")
        gatt.notify(FtmsUuids.TRAINING_STATUS, "000e")
        gatt.notify(FtmsUuids.MACHINE_STATUS, "03")
        gatt.notify(FtmsUuids.VENDOR_ERROR, "07")
        gatt.notify(FtmsUuids.TREADMILL_DATA, "84") // malformed: dropped
        job.cancel()
        assertEquals(4, seen.size)
        assertEquals(1.5, (seen[0] as TreadmillEvent.Data).data.speedKmh!!, 0.0)
        assertEquals(BeltPhase.COUNTDOWN, (seen[1] as TreadmillEvent.Training).status.phase)
        assertEquals(MachineStatus.SafetyKey, (seen[2] as TreadmillEvent.Machine).status)
        assertTrue((seen[3] as TreadmillEvent.Error).error.safetyKey)
    }

    @Test fun aDroppedLinkFailsCommandsWithoutWriting() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.drop()
        assertFalse(l.connected.value)
        assertFalse(l.start())
        assertTrue(gatt.writes.isEmpty())
    }

    @Test fun stopJumpsTheQueueAndDropsQueuedSpeeds() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.resultFor = { if (it[0].toInt() == 0x02) null else 0x01 } // a flaky link: speed answers never come
        val first = async { l.setSpeed(2.0) }
        val queued = async { l.setSpeed(3.0) }
        runCurrent()
        assertEquals(listOf("02c800"), gatt.writes)
        val t0 = testScheduler.currentTime
        assertTrue(l.stop())
        assertEquals("Stop didn't wait for the queue", t0, testScheduler.currentTime)
        assertEquals(listOf("02c800", "0801"), gatt.writes)
        assertFalse(first.await())
        assertFalse(queued.await())
        assertEquals("the queued speed was never sent", listOf("02c800", "0801"), gatt.writes)
        // Commands after the Stop work again, once an unanswered write's late answer can no longer arrive.
        gatt.resultFor = { 0x01 }
        assertFalse("within the stale window an answer may be the old one's: not trusted", l.setSpeed(2.0))
        advanceTimeBy(FtmsTreadmillLink.STALE_MS + 1)
        assertTrue(l.setSpeed(2.0))
    }

    @Test fun stopIsRetried() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        var n = 0
        gatt.resultFor = { if (it[0].toInt() == 0x08 && n++ < 2) 0x04 else 0x01 }
        assertTrue(l.stop())
        assertEquals(listOf("0801", "0801", "0801"), gatt.writes)
        gatt.writes.let { }
        n = 0
        gatt.resultFor = { null }
        assertFalse(l.stop())
        assertEquals(3 + FtmsTreadmillLink.STOP_ATTEMPTS, gatt.writes.size)
    }

    @Test fun anImplausibleSpeedRangeIsReplacedByTheWalkingPads() = runTest {
        val spoofed = FakeFtmsGatt(values = FakeFtmsGatt.PAD_VALUES + (FtmsUuids.SPEED_RANGE to "6400b80b3200")) // 1..30 km/h
        assertEquals(FtmsTreadmillLink.DEFAULT_SPEED, link(spoofed).info.speed)
        val upsideDown = FakeFtmsGatt(values = FakeFtmsGatt.PAD_VALUES + (FtmsUuids.SPEED_RANGE to "580264003200"))
        assertEquals(FtmsTreadmillLink.DEFAULT_SPEED, link(upsideDown).info.speed)
        assertTrue(link(FakeFtmsGatt()).info.hasTrainingStatus)
    }

    @Test fun overlappingSetSpeedsEachGetTheirOwnAnswer() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.hold = { it[0].toInt() == 0x02 }
        var n = 0
        gatt.resultFor = { if (it[0].toInt() == 0x02 && n++ == 0) 0x04 else 0x01 } // the first speed fails, the second works
        val first = async { l.setSpeed(2.0) }
        runCurrent()
        advanceTimeBy(FtmsTreadmillLink.RESPONSE_TIMEOUT_MS + 1); runCurrent()
        assertFalse("no answer in time", first.await())
        val second = async { l.setSpeed(3.0) }
        runCurrent()
        assertEquals(listOf("02c800", "022c01"), gatt.writes)
        // The first's late "failed" arrives, then the second's "success": each goes to its own write.
        gatt.release(); runCurrent()
        assertTrue(second.await())
    }

    @Test fun aStopDuringAPendingSetSpeedGoesOutAtOnce() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.hold = { it[0].toInt() == 0x02 }
        val speed = async { l.setSpeed(2.0) }
        runCurrent()
        val t0 = testScheduler.currentTime
        assertTrue(l.stop())
        assertEquals(t0, testScheduler.currentTime)
        assertEquals(listOf("02c800", "0801"), gatt.writes)
        gatt.release(); runCurrent()
        assertFalse("a speed overtaken by Stop doesn't count as taken", speed.await())
    }

    @Test fun aLostStopAnswerNeverSwallowsTheNextAttempts() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        var n = 0
        gatt.resultFor = { if (it[0].toInt() == 0x08 && n++ == 0) null else 0x01 } // the first Stop's answer is lost
        assertTrue(l.stop())
        assertEquals(listOf("0801", "0801"), gatt.writes)
        // Later Stops are answered normally too.
        assertTrue(l.stop())
    }

    @Test fun machineStatusStoppedCountsAsTheStopsSuccess() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.resultFor = { if (it[0].toInt() == 0x08) null else 0x01 } // no answer at all
        val stop = async { l.stop() }
        runCurrent()
        gatt.notify(FtmsUuids.MACHINE_STATUS, "0201"); runCurrent()
        assertTrue(stop.await())
        assertEquals(listOf("0801"), gatt.writes)
    }

    @Test fun startWithControlDropsTheStartWhenItsGuardFails() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        assertFalse(l.startWithControl { false })
        assertEquals(listOf("00"), gatt.writes)
    }

    @Test fun aPausesAnswerIsNeverTakenForStopsSuccess() = runTest {
        val gatt = FakeFtmsGatt()
        val l = link(gatt)
        gatt.hold = { it.contentEquals(byteArrayOf(0x08, 0x02)) }
        gatt.resultFor = { if (it.contentEquals(byteArrayOf(0x08, 0x01))) null else 0x01 } // Stop is never answered
        val pause = async { l.pause() }
        runCurrent()
        val stop = async { l.stop() }
        runCurrent()
        gatt.release(); runCurrent() // the Pause's "80 08 01"
        assertFalse("a Pause's answer doesn't confirm the Stop", stop.await())
        assertEquals(FtmsTreadmillLink.STOP_ATTEMPTS, gatt.writes.count { it == "0801" })
        pause.await()
    }
}
