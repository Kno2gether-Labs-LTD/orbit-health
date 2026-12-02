package dev.avijit.orbithealth.ftms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionAccumulatorTest {
    private val sam = BodyStats(weightKg = 70.0, heightCm = 175.0, sex = BodySex.MALE)

    /** A walking-pad frame with the live test's flags (0x2584). */
    private fun frame(kmh: Double, distanceM: Int = 0, kcal: Int = 0, elapsedSec: Int = 0, steps: Int = 0) =
        TreadmillDataParser.parse(buildFrame(0x2584) {
            u16(Math.round(kmh * 100).toInt()); u24(distanceM); u16(kcal); u16(0xFFFF); u8(0xFF); u8(0); u16(elapsedSec); u24(steps)
        })!!

    @Test fun countersAtZeroAreIntegratedFromSpeed() {
        val acc = SessionAccumulator(sam)
        // 10 minutes at 3.0 km/h, a frame every 500 ms, the counters stuck at 0 (the live test, nobody on the belt).
        var t = 0L
        repeat(1201) { acc.onData(t, frame(3.0)); t += 500 }
        val s = acc.totals()
        assertEquals(500.0, s.distanceM, 0.5)
        assertEquals(Source.INTEGRATED, s.distanceSource)
        assertEquals(600, s.elapsedSec)
        assertEquals(Source.INTEGRATED, s.elapsedSource)
        assertEquals(Source.ESTIMATED, s.stepsSource)
        assertEquals(Source.ESTIMATED, s.kcalSource)
        // ACSM walking: (0.1 * 50 m/min + 3.5) ml/kg/min * 70 kg * 5 kcal/L = 2.975 kcal/min.
        assertEquals(29.75, s.kcal!!, 0.1)
        assertTrue(s.activeKcal!! < s.kcal!!)
        val stride = Stride.stepLengthM(175.0, BodySex.MALE, 3.0)
        assertEquals((500.0 / stride).toInt().toDouble(), s.steps.toDouble(), 2.0)
        assertEquals(3.0, s.speedKmh, 1e-9)
        assertEquals(3.0, s.maxSpeedKmh, 1e-9)
    }

    @Test fun noTimeOrDistanceWhileTheBeltIsStill() {
        val acc = SessionAccumulator(sam)
        var t = 0L
        repeat(20) { acc.onData(t, frame(0.0)); t += 500 }
        val s = acc.totals()
        assertEquals(0.0, s.distanceM, 0.0)
        assertEquals(0, s.elapsedSec)
        assertEquals(0, s.steps)
    }

    @Test fun aLinkGapIsNotCountedAsWalking() {
        val acc = SessionAccumulator(sam)
        acc.onData(0, frame(3.6))
        acc.onData(60_000, frame(3.6)) // a minute without frames: at most MAX_GAP_MS is counted
        assertEquals(SessionAccumulator.MAX_GAP_MS / 1000.0, acc.totals().distanceM, 0.01)
    }

    @Test fun machineCountersArePreferredOnceNonZero() {
        val acc = SessionAccumulator(sam)
        acc.onData(0, frame(2.5))
        acc.onData(500, frame(2.5, distanceM = 123, kcal = 9, elapsedSec = 75, steps = 140))
        val s = acc.totals()
        assertEquals(123.0, s.distanceM, 0.0)
        assertEquals(Source.MACHINE, s.distanceSource)
        assertEquals(9.0, s.kcal!!, 0.0)
        assertEquals(Source.MACHINE, s.kcalSource)
        assertEquals(75, s.elapsedSec)
        assertEquals(Source.MACHINE, s.elapsedSource)
        assertEquals(140, s.steps)
        assertEquals(Source.MACHINE, s.stepsSource)
    }

    @Test fun aMachinesGrossEnergyBecomesActiveWithoutTheRestingPart() {
        val acc = SessionAccumulator(sam)
        var t = 0L
        // Ten minutes at 3 km/h; the console says 30 kcal (gross).
        repeat(1200) { acc.onData(t, frame(3.0)); t += 500 }
        acc.onData(t, frame(3.0, kcal = 30))
        val s = acc.totals()
        assertEquals(30.0, s.kcal!!, 0.0)
        // Resting: 3.5 ml/kg/min * 70 kg * 5 kcal/L = 1.225 kcal/min over 10 min.
        assertEquals(30.0 - 12.25, s.activeKcal!!, 0.05)
        // Without a weight the resting part is unknown: no active figure.
        val anon = SessionAccumulator(BodyStats(null, null, null))
        anon.onData(0, frame(3.0)); anon.onData(500, frame(3.0, kcal = 30))
        assertEquals(30.0, anon.totals().kcal!!, 0.0)
        assertNull(anon.totals().activeKcal)
    }

    @Test fun totalsNeverGoBackwardsWhenTheMachineStartsCountingLate() {
        val acc = SessionAccumulator(sam)
        var t = 0L
        repeat(121) { acc.onData(t, frame(3.6)); t += 500 } // 60 s integrated: 60 m
        acc.onData(t, frame(3.6, distanceM = 2, elapsedSec = 2))
        val s = acc.totals()
        assertEquals(60.5, s.distanceM, 0.6)
        assertEquals(60, s.elapsedSec)
    }

    @Test fun rolloversAreAdded() {
        val acc = SessionAccumulator(sam)
        acc.onData(0, frame(5.0, distanceM = 9000, kcal = 998, elapsedSec = 5998, steps = 9998))
        acc.onData(500, frame(5.0, distanceM = 9001, kcal = 1, elapsedSec = 1, steps = 3))
        val s = acc.totals()
        assertEquals(6001, s.elapsedSec)
        assertEquals(10003, s.steps)
        assertEquals(1001.0, s.kcal!!, 0.0)
        assertEquals(9001.0, s.distanceM, 0.0)
    }

    @Test fun aCounterResetKeepsWhatWasCounted() {
        // The console restarts its counters (a resume after a pause): the session keeps going from its total.
        val acc = SessionAccumulator(sam)
        acc.onData(0, frame(3.0, distanceM = 300, elapsedSec = 360, steps = 500))
        acc.onData(500, frame(3.0, distanceM = 0, elapsedSec = 0, steps = 0))
        acc.onData(1000, frame(3.0, distanceM = 5, elapsedSec = 4, steps = 8))
        val s = acc.totals()
        assertEquals(305.0, s.distanceM, 0.0)
        assertEquals(364, s.elapsedSec)
        assertEquals(508, s.steps)
    }

    @Test fun withoutWeightThereIsNoKcalEstimate() {
        val acc = SessionAccumulator(BodyStats(weightKg = null, heightCm = null, sex = null))
        acc.onData(0, frame(3.0)); acc.onData(500, frame(3.0))
        val s = acc.totals()
        assertNull(s.kcal)
        assertNull(s.kcalSource)
        assertTrue(s.steps >= 0) // steps still estimated from a default height
    }

    @Test fun framesWithoutSpeedKeepThePreviousSpeed() {
        val acc = SessionAccumulator(sam)
        acc.onData(0, frame(3.6))
        acc.onData(500, TreadmillDataParser.parse(buildFrame(0x0001) { })!!) // "more data": no speed
        acc.onData(1000, frame(3.6))
        assertEquals(1.0, acc.totals().distanceM, 0.01)
    }

    @Test fun replayOfTheLiveTestIntegratesSpeed() {
        val acc = SessionAccumulator(sam)
        val events = Replay.load()
        for (e in events.filter { it.uuid == "2acd" }) acc.onData((e.t * 1000).toLong(), TreadmillDataParser.parse(e.bytes)!!)
        val s = acc.totals()
        // About 12 s at 1.0 km/h, 6 s at 1.5 km/h, 6 + 3 s at 1.0 km/h and the ramp-downs: roughly 8 to 12 m.
        assertTrue("${s.distanceM}", s.distanceM in 7.0..13.0)
        assertEquals(Source.INTEGRATED, s.distanceSource)
        assertEquals(1.5, s.maxSpeedKmh, 1e-9)
        assertEquals(0.0, s.speedKmh, 1e-9)
    }
}
