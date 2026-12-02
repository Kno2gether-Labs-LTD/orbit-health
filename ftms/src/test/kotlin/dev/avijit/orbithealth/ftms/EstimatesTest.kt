package dev.avijit.orbithealth.ftms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EstimatesTest {
    @Test fun acsmWalking() {
        // 4.8 km/h = 80 m/min, level: VO2 = 0.1 * 80 + 3.5 = 11.5 ml/kg/min; 70 kg: 0.805 L/min * 5 = 4.025 kcal/min.
        assertEquals(4.025, Acsm.kcalPerMinute(4.8, 0.0, 70.0), 1e-9)
        // Active (net) leaves out the resting 3.5.
        assertEquals(0.1 * 80 * 70 / 1000.0 * 5, Acsm.activeKcalPerMinute(4.8, 0.0, 70.0), 1e-9)
        // Grade adds 1.8 * v * grade when walking.
        assertEquals((0.1 * 80 + 1.8 * 80 * 0.05 + 3.5) * 70 / 1000.0 * 5, Acsm.kcalPerMinute(4.8, 5.0, 70.0), 1e-9)
    }

    @Test fun acsmRunning() {
        // 9.6 km/h = 160 m/min: VO2 = 0.2 * 160 + 3.5 = 35.5.
        assertEquals(35.5 * 70 / 1000.0 * 5, Acsm.kcalPerMinute(9.6, 0.0, 70.0), 1e-9)
        assertTrue(Acsm.kcalPerMinute(9.6, 0.0, 70.0) > Acsm.kcalPerMinute(7.9, 0.0, 70.0))
    }

    @Test fun acsmStillBeltIsZero() {
        assertEquals(0.0, Acsm.kcalPerMinute(0.0, 0.0, 70.0), 0.0)
        assertEquals(0.0, Acsm.kcalPerMinute(3.0, 0.0, 0.0), 0.0)
        // Downhill grades are not credited below level walking.
        assertEquals(Acsm.kcalPerMinute(4.0, 0.0, 70.0), Acsm.kcalPerMinute(4.0, -3.0, 70.0), 1e-9)
    }

    @Test fun strideFromHeight() {
        // Brisk walking: the classic 0.415 (men) and 0.413 (women) of height.
        assertEquals(0.415 * 1.75, Stride.stepLengthM(175.0, BodySex.MALE, 5.0), 1e-9)
        assertEquals(0.413 * 1.65, Stride.stepLengthM(165.0, BodySex.FEMALE, 5.0), 1e-9)
        // Slow desk walking takes shorter steps, so more of them per metre.
        assertTrue(Stride.stepLengthM(175.0, BodySex.MALE, 2.0) < Stride.stepLengthM(175.0, BodySex.MALE, 5.0))
        assertTrue(Stride.stepLengthM(175.0, BodySex.MALE, 2.0) > 0.4)
        // Running strides are longer.
        assertTrue(Stride.stepLengthM(175.0, BodySex.MALE, 9.0) > Stride.stepLengthM(175.0, BodySex.MALE, 6.0))
        // No height: a default adult.
        assertEquals(Stride.stepLengthM(Stride.DEFAULT_HEIGHT_CM, null, 5.0), Stride.stepLengthM(null, null, 5.0), 1e-9)
        // A height that makes no sense is not used.
        assertEquals(Stride.stepLengthM(null, null, 5.0), Stride.stepLengthM(20.0, null, 5.0), 1e-9)
    }
}
