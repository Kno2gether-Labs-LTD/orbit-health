package dev.avijit.orbithealth.ftms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreadmillDataTest {
    private fun parse(hex: String) = TreadmillDataParser.parse(hex.hexBytes())!!

    @Test fun idleFrameFromTheLiveTestIsAllZero() {
        // Flags 0x2584: distance, energy, heart rate, elapsed time and the vendor steps (bits 2, 7, 8, 10, 13).
        val d = parse("842500000000000000000000000000000000")
        assertEquals(0x2584, d.flags)
        assertEquals(0.0, d.speedKmh!!, 0.0)
        assertEquals(0, d.distanceM)
        assertEquals(0, d.energy!!.totalKcal)
        assertNull("0 bpm means no reading", d.heartRate)
        assertEquals(0, d.elapsedSec)
        assertEquals(0, d.steps)
        assertNull(d.averageSpeedKmh)
        assertNull(d.incline)
        assertNull(d.remainingSec)
    }

    @Test fun speedOnlyFramesFromTheLiveTest() {
        assertEquals(1.00, parse("842564000000000000000000000000000000").speedKmh!!, 1e-9)
        assertEquals(1.50, parse("842596000000000000000000000000000000").speedKmh!!, 1e-9)
        assertEquals(0.10, parse("84250a000000000000000000000000000000").speedKmh!!, 1e-9)
    }

    @Test fun movingExampleFromTheFindings() {
        // 2.50 km/h, 123 m, 9 kcal (per hour and per minute not available), 75 s, 140 steps.
        val d = parse("8425FA007B00000900FFFFFF004B008C0000")
        assertEquals(2.50, d.speedKmh!!, 1e-9)
        assertEquals(123, d.distanceM)
        assertEquals(9, d.energy!!.totalKcal)
        assertNull(d.energy!!.perHourKcal)
        assertNull(d.energy!!.perMinuteKcal)
        assertNull(d.heartRate)
        assertEquals(75, d.elapsedSec)
        assertEquals(140, d.steps)
    }

    @Test fun everyFlagFieldDecodes() {
        // All of bits 1..13 set, bit 0 clear (speed present).
        val frame = buildFrame(0x3FFE) {
            u16(0x0226) // speed 5.50
            u16(0x01F4) // average speed 5.00
            u24(0x012345) // distance 74565 m
            s16(-15); s16(25) // incline -1.5 %, ramp 2.5 deg
            u16(120); u16(80) // elevation +12.0 m, -8.0 m
            u8(9); u8(8) // pace 0.9, average 0.8 km/min
            u16(321); u16(450); u8(7) // energy
            u8(142) // heart rate
            u8(55) // MET 5.5
            u16(1800) // elapsed
            u16(600) // remaining
            s16(-12); s16(240) // force on belt, power
            u24(12345) // vendor steps
        }
        val d = TreadmillDataParser.parse(frame)!!
        assertEquals(5.50, d.speedKmh!!, 1e-9)
        assertEquals(5.00, d.averageSpeedKmh!!, 1e-9)
        assertEquals(74565, d.distanceM)
        assertEquals(-1.5, d.incline!!.inclinePct, 1e-9)
        assertEquals(2.5, d.incline!!.rampDeg, 1e-9)
        assertEquals(12.0, d.elevation!!.positiveM, 1e-9)
        assertEquals(8.0, d.elevation!!.negativeM, 1e-9)
        assertEquals(0.9, d.paceKmPerMin!!, 1e-9)
        assertEquals(0.8, d.averagePaceKmPerMin!!, 1e-9)
        assertEquals(321, d.energy!!.totalKcal)
        assertEquals(450, d.energy!!.perHourKcal)
        assertEquals(7, d.energy!!.perMinuteKcal)
        assertEquals(142, d.heartRate)
        assertEquals(5.5, d.met!!, 1e-9)
        assertEquals(1800, d.elapsedSec)
        assertEquals(600, d.remainingSec)
        assertEquals(-12, d.forceOnBeltN)
        assertEquals(240, d.powerW)
        assertEquals(12345, d.steps)
    }

    @Test fun moreDataBitMeansNoSpeedInThisFrame() {
        val d = TreadmillDataParser.parse(buildFrame(0x0405) { u24(500); u16(300) })!!
        assertNull(d.speedKmh)
        assertEquals(500, d.distanceM)
        assertEquals(300, d.elapsedSec)
    }

    @Test fun notAvailableEnergyIsNull() {
        val d = TreadmillDataParser.parse(buildFrame(0x0080) { u16(100); u16(0xFFFF); u16(0xFFFF); u8(0xFF) })!!
        assertNull(d.energy!!.totalKcal)
    }

    @Test fun truncatedFramesKeepWhatWasComplete() {
        assertNull(TreadmillDataParser.parse(byteArrayOf(0x84.toByte())))
        assertNull(TreadmillDataParser.parse(ByteArray(0)))
        // Flags say distance and elapsed follow, but the frame ends inside the distance.
        val d = TreadmillDataParser.parse("0404FA007B00".hexBytes())!!
        assertEquals(2.5, d.speedKmh!!, 1e-9)
        assertNull(d.distanceM)
        assertNull(d.elapsedSec)
        assertTrue(d.truncated)
    }

    @Test fun parserIsRegisteredForTheTreadmillCharacteristic() {
        assertEquals(MachineKind.TREADMILL, TreadmillDataParser.kind)
        assertEquals(FtmsUuids.TREADMILL_DATA, TreadmillDataParser.characteristic)
        assertEquals(TreadmillDataParser, MachineDataParsers.forCharacteristic(FtmsUuids.TREADMILL_DATA))
        assertNull(MachineDataParsers.forCharacteristic(FtmsUuids.CONTROL_POINT))
    }

    @Test fun everyDataFrameInTheReplayParses() {
        val frames = Replay.load().filter { it.uuid == "2acd" }
        assertTrue(frames.size > 80)
        for (f in frames) {
            val d = TreadmillDataParser.parse(f.bytes)
            assertTrue(f.hex, d != null && !d.truncated && d.speedKmh!! in 0.0..6.0)
        }
    }
}
