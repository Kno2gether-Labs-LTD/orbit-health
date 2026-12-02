package dev.avijit.orbithealth.scale

import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeighInTrendTest {
    private val t0 = Instant.parse("2027-01-01T07:00:00Z")
    private fun day(n: Long, kg: Double, ohm: Int? = 500) = RawWeighIn(t0.plus(Duration.ofDays(n)), kg, ohm)

    @Test fun median() {
        assertEquals(2.0, WeighInTrend.median(listOf(3.0, 1.0, 2.0))!!, 0.0)
        assertEquals(2.5, WeighInTrend.median(listOf(4.0, 1.0, 2.0, 3.0))!!, 0.0)
        assertNull(WeighInTrend.median(emptyList()))
    }

    @Test fun rollingSevenDayMedianOfRawValues() {
        val s = WeighInTrend.smooth(listOf(day(0, 70.0, 500), day(1, 71.0, 520), day(2, 70.4, 510), day(9, 69.0, 480)))
        assertEquals(70.0, s[0].kg, 0.0)
        assertEquals(70.5, s[1].kg, 1e-9)
        assertEquals(70.4, s[2].kg, 1e-9)
        assertEquals(510.0, s[2].impedanceOhm!!, 1e-9)
        // Day 9: the first three are outside the window.
        assertEquals(69.0, s[3].kg, 1e-9)
    }

    @Test fun outliersAreFlaggedAndLeftOutOfTheMedian() {
        val s = WeighInTrend.smooth(listOf(day(0, 70.0), day(1, 70.2), day(2, 69.9), day(3, 80.0), day(4, 70.1)))
        assertTrue(s[3].outlier)
        assertEquals(70.0, s[3].kg, 1e-9) // its median ignores it
        assertFalse(s[4].outlier)
        assertEquals(70.05, s[4].kg, 1e-9)
        // Impedance alone can make an outlier (e.g. wet feet).
        val z = WeighInTrend.smooth(listOf(day(0, 70.0, 500), day(1, 70.0, 505), day(2, 70.0, 495), day(3, 70.0, 380)))
        assertTrue(z[3].outlier)
    }

    @Test fun tooFewReadingsNeverFlag() {
        val s = WeighInTrend.smooth(listOf(day(0, 70.0), day(1, 90.0)))
        assertFalse(s[1].outlier)
    }

    @Test fun inputOrderDoesNotMatter() {
        val a = listOf(day(2, 70.4), day(0, 70.0), day(1, 71.0))
        assertEquals(listOf(day(0, 70.0), day(1, 71.0), day(2, 70.4)), WeighInTrend.smooth(a).map { it.raw })
    }

    @Test fun noiseFloors() {
        assertFalse(WeighInTrend.meaningfulFatChange(1.1, weekly = false))
        assertTrue(WeighInTrend.meaningfulFatChange(-1.2, weekly = false))
        assertFalse(WeighInTrend.meaningfulFatChange(0.4, weekly = true))
        assertTrue(WeighInTrend.meaningfulFatChange(0.5, weekly = true))
    }
}
