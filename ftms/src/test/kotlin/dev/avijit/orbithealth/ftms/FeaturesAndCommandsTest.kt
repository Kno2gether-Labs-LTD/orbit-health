package dev.avijit.orbithealth.ftms

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesAndCommandsTest {
    @Test fun featuresFromTheProbe() {
        val f = FtmsFeatures.parse("4d56000007000000".hexBytes())!!
        assertEquals(
            setOf(
                MachineFeature.AVERAGE_SPEED, MachineFeature.TOTAL_DISTANCE, MachineFeature.INCLINATION,
                MachineFeature.STEP_COUNT, MachineFeature.EXPENDED_ENERGY, MachineFeature.HEART_RATE,
                MachineFeature.ELAPSED_TIME, MachineFeature.POWER,
            ),
            f.machine,
        )
        assertEquals(setOf(TargetSetting.SPEED, TargetSetting.INCLINE, TargetSetting.RESISTANCE), f.targets)
        assertTrue(f.canSetSpeed)
        assertNull(FtmsFeatures.parse("4d5600".hexBytes()))
    }

    @Test fun speedRangeFromTheProbe() {
        val r = SpeedRange.parse("640058023200".hexBytes())!!
        assertEquals(1.0, r.minKmh, 1e-9)
        assertEquals(6.0, r.maxKmh, 1e-9)
        assertEquals(0.5, r.stepKmh, 1e-9)
        assertNull(SpeedRange.parse("6400".hexBytes()))
    }

    @Test fun speedRangeClampsAndSnaps() {
        val r = SpeedRange(1.0, 6.0, 0.5)
        assertEquals(1.0, r.clamp(0.2), 1e-9)
        assertEquals(6.0, r.clamp(9.0), 1e-9)
        assertEquals(2.5, r.clamp(2.6), 1e-9)
        assertEquals(3.0, r.clamp(2.76), 1e-9)
        // A lower user cap wins; it never goes below the machine's minimum.
        assertEquals(4.0, r.clamp(5.5, cap = 4.2), 1e-9)
        assertEquals(1.0, r.clamp(3.0, cap = 0.5), 1e-9)
        assertEquals(1.0, r.clamp(Double.NaN), 1e-9)
        // No step: only the limits apply.
        assertEquals(2.37, SpeedRange(1.0, 6.0, 0.0).clamp(2.37), 1e-9)
    }

    @Test fun implausibleRangesAreRejected() {
        assertTrue(SpeedRange(1.0, 6.0, 0.5).isPlausible)
        assertTrue(SpeedRange(0.8, 22.0, 0.1).isPlausible)
        assertFalse("too fast", SpeedRange(1.0, 30.0, 0.5).isPlausible)
        assertFalse("min not below max", SpeedRange(6.0, 6.0, 0.5).isPlausible)
        assertFalse(SpeedRange(6.0, 1.0, 0.5).isPlausible)
        assertFalse("step wider than the range", SpeedRange(1.0, 2.0, 5.0).isPlausible)
        assertFalse(SpeedRange(-1.0, 6.0, 0.5).isPlausible)
        assertFalse(SpeedRange(1.0, Double.POSITIVE_INFINITY, 0.5).isPlausible)
        assertFalse("a minimum that is already a run", SpeedRange(8.0, 20.0, 0.5).isPlausible)
        assertTrue(SpeedRange(3.0, 20.0, 0.5).isPlausible)
    }

    @Test fun inclineRangeFromTheProbeMeansNoIncline() {
        val r = InclineRange.parse("000000000a00".hexBytes())!!
        assertEquals(0.0, r.minPct, 1e-9)
        assertEquals(0.0, r.maxPct, 1e-9)
        assertEquals(1.0, r.stepPct, 1e-9)
        assertFalse(r.adjustable)
        assertTrue(InclineRange.parse("ceff96000500".hexBytes())!!.let { it.minPct == -5.0 && it.maxPct == 15.0 && it.adjustable })
    }

    @Test fun heartRateRangeFromTheProbe() {
        val r = HeartRateRange.parse("3ca001".hexBytes())!!
        assertEquals(60, r.min)
        assertEquals(160, r.max)
        assertEquals(1, r.step)
    }

    @Test fun commandsMatchTheLiveTest() {
        assertArrayEquals("00".hexBytes(), FtmsCommand.requestControl())
        assertArrayEquals("07".hexBytes(), FtmsCommand.startOrResume())
        assertArrayEquals("0801".hexBytes(), FtmsCommand.stop())
        assertArrayEquals("0802".hexBytes(), FtmsCommand.pause())
        assertArrayEquals("029600".hexBytes(), FtmsCommand.setTargetSpeed(1.5))
        assertArrayEquals("026400".hexBytes(), FtmsCommand.setTargetSpeed(1.0))
        assertArrayEquals("022c01".hexBytes(), FtmsCommand.setTargetSpeed(3.0))
        assertArrayEquals("01".hexBytes(), FtmsCommand.reset())
    }

    @Test fun speedEncodingRoundsToHundredths() {
        assertArrayEquals("02fa00".hexBytes(), FtmsCommand.setTargetSpeed(2.499999))
        assertArrayEquals("030f00".hexBytes(), FtmsCommand.setTargetIncline(1.5))
        assertArrayEquals("03f1ff".hexBytes(), FtmsCommand.setTargetIncline(-1.5))
    }

    @Test(expected = IllegalArgumentException::class) fun negativeSpeedIsRefused() { FtmsCommand.setTargetSpeed(-1.0) }

    @Test(expected = IllegalArgumentException::class) fun nanSpeedIsRefused() { FtmsCommand.setTargetSpeed(Double.NaN) }

    @Test fun everyWriteInTheReplayIsAKnownCommand() {
        val known = setOf("00", "07", "0801", "0802")
        for (e in Replay.load().filter { it.kind == "write" }) {
            assertEquals("2ad9", e.uuid)
            assertTrue(e.hex, e.hex in known || (e.hex.startsWith("02") && e.hex.length == 6))
        }
    }

    @Test fun commandOpsAreRecognised() {
        assertEquals(FtmsOp.SET_TARGET_SPEED, FtmsOp.of(0x02))
        assertNull(FtmsOp.of(0x55))
    }

    @Test fun advertisedMachineTypes() {
        assertEquals(setOf(MachineKind.TREADMILL), FtmsAdvertisement.machineKinds("010100".hexBytes()))
        assertEquals(setOf(MachineKind.ROWER), FtmsAdvertisement.machineKinds("011000".hexBytes()))
        assertEquals(setOf(MachineKind.INDOOR_BIKE), FtmsAdvertisement.machineKinds("012000".hexBytes()))
        // No service data (the walking pad's advert): treated as a treadmill, as the vendor app does.
        assertTrue(FtmsAdvertisement.mayBeTreadmill(null))
        assertTrue(FtmsAdvertisement.mayBeTreadmill("010100".hexBytes()))
        assertFalse(FtmsAdvertisement.mayBeTreadmill("012000".hexBytes()))
        assertTrue(FtmsAdvertisement.mayBeTreadmill("01".hexBytes()))
    }

    @Test fun forbiddenServicesAreNeverTouched() {
        for (s in listOf(
            "0000fff0-0000-1000-8000-00805f9b34fb", "0000ae00-0000-1000-8000-00805f9b34fb",
            "0000f8c0-0000-1000-8000-00805f9b34fb", "00010203-0405-0607-0809-0a0b0c0d1912",
            "59554c55-0000-1000-8000-00805f9b34fb",
        )) assertTrue(s, FtmsUuids.isForbiddenService(s))
        assertFalse(FtmsUuids.isForbiddenService(FtmsUuids.SERVICE))
        assertFalse(FtmsUuids.isForbiddenService(FtmsUuids.DEVICE_INFORMATION))
        assertEquals("00002ad9-0000-1000-8000-00805f9b34fb", FtmsUuids.CONTROL_POINT)
        assertEquals("2ad9", FtmsUuids.short(FtmsUuids.CONTROL_POINT))
    }
}
