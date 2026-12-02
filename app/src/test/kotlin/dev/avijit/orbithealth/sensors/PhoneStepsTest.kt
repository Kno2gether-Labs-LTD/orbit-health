package dev.avijit.orbithealth.sensors

import dev.avijit.orbithealth.data.ExternalMetric
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneStepsTest {
    private val t = 1_800_000_000_000L

    @Test fun theFirstReadingOnlySetsTheBaseline() {
        assertNull(StepCounterMath.sample(null, StepReading(5_000, t), ringPaired = false))
    }

    @Test fun stepsSinceTheLastReadingBecomeOneIntervalSample() {
        val s = StepCounterMath.sample(StepReading(5_000, t), StepReading(5_420, t + 900_000), ringPaired = false)!!
        assertEquals(ExternalMetric.STEPS.name, s.metric)
        assertEquals(420.0, s.value, 0.0)
        assertEquals(t, s.epochMs)
        assertEquals(t + 900_000, s.endMs)
        assertEquals("phone", s.source)
    }

    @Test fun aRebootRestartsTheCounterFromZero() {
        // The counter counts since boot: lower than before means the phone restarted; what it shows was walked since.
        assertEquals(300.0, StepCounterMath.sample(StepReading(5_000, t), StepReading(300, t + 60_000), ringPaired = false)!!.value, 0.0)
    }

    @Test fun nothingWhileARingCountsOrWhenTheNumbersMakeNoSense() {
        assertNull(StepCounterMath.sample(StepReading(5_000, t), StepReading(5_420, t + 60_000), ringPaired = true))
        assertNull(StepCounterMath.sample(StepReading(5_000, t), StepReading(5_000, t + 60_000), ringPaired = false))
        // More than a person could walk in the gap (clock change, a broken sensor): dropped.
        assertNull(StepCounterMath.sample(StepReading(0, t), StepReading(90_000, t + 60_000), ringPaired = false))
        assertNull(StepCounterMath.sample(StepReading(0, t), StepReading(100, t - 1), ringPaired = false))
    }

    @Test fun aDifferentBootCountMeansARebootEvenWhenTheCounterIsHigher() {
        val s = StepCounterMath.sample(StepReading(5_000, t, bootCount = 7), StepReading(6_000, t + 3_600_000, bootCount = 8), ringPaired = false)!!
        assertEquals(6_000.0, s.value, 0.0)
        assertEquals(1_000.0, StepCounterMath.sample(StepReading(5_000, t, 7), StepReading(6_000, t + 3_600_000, 7), ringPaired = false)!!.value, 0.0)
    }

    @Test fun aGapAcrossMidnightIsSplitInProportion() {
        val zone = java.time.ZoneId.of("Europe/London")
        val from = java.time.ZonedDateTime.of(2026, 11, 22, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        val to = from + 4 * 3_600_000L // 03:00 the next day
        val rows = StepCounterMath.samples(StepReading(0, from), StepReading(1_001, to), ringPaired = false, zone = zone)
        assertEquals(2, rows.size)
        assertEquals(250.0, rows[0].value, 0.0) // 23:00-00:00: a quarter
        assertEquals(751.0, rows[1].value, 0.0)
        assertEquals(from + 3_600_000L, rows[1].epochMs)
        assertEquals(1_001.0, rows.sumOf { it.value }, 0.0)
        // Within one day: one row, as before.
        assertEquals(1, StepCounterMath.samples(StepReading(0, from - 7_200_000), StepReading(100, from), false, zone).size)
    }
}
