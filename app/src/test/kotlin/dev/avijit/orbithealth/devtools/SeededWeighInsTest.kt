package dev.avijit.orbithealth.devtools

import dev.avijit.orbithealth.scale.OpenBiaModel
import dev.avijit.orbithealth.scale.RawWeighIn
import dev.avijit.orbithealth.scale.WeighInTrend
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeededWeighInsTest {
    private val now = Instant.parse("2027-01-15T12:00:00Z")
    private val zone = ZoneId.of("Europe/London")
    private val rows = SampleDataSeeder.weighIns(now, zone)

    @Test fun aboutAMonthOfMorningsNeverInTheFuture() {
        assertTrue(rows.size in 24..31)
        assertTrue(rows.all { it.timestampMs <= now.toEpochMilli() })
        assertEquals(rows.map { it.timestampMs }.sorted(), rows.map { it.timestampMs })
        assertTrue(rows.all { it.timestampMs > now.minusSeconds(31L * 86_400).toEpochMilli() })
    }

    @Test fun slowDownwardTrendWithRealisticImpedance() {
        val smooth = WeighInTrend.smooth(rows.map { RawWeighIn(Instant.ofEpochMilli(it.timestampMs), it.weightKg, it.impedanceOhm) })
        assertTrue(smooth.none { it.outlier })
        val drop = smooth.first().kg - smooth.last().kg
        assertTrue("about a kilo over the month, was $drop", drop in 0.6..2.0)
        val ohms = rows.mapNotNull { it.impedanceOhm }
        assertTrue(ohms.all { it in OpenBiaModel.PLAUSIBLE_OHMS && it in 480..560 })
        assertEquals("one morning in socks", 1, rows.count { it.impedanceOhm == null })
        assertTrue(rows.all { it.deviceId == SampleDataSeeder.FAKE_SCALE_ID && !it.isOffline })
    }

    @Test fun deterministic() {
        assertEquals(rows.map { it.weightKg }, SampleDataSeeder.weighIns(now, zone).map { it.weightKg })
    }
}
