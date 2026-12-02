package dev.avijit.orbithealth.insights

import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SampleSource
import dev.avijit.orbithealth.ring.SleepSession
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic nights for Sam: SpO₂ every 30 minutes, like the ring. */
class NightBreathingTest {
    private val t0 = Instant.parse("2026-10-01T22:30:00Z")

    private fun night(i: Int, values: List<Double>): Pair<SleepSession, List<Sample>> {
        val start = t0.plus(Duration.ofDays(i.toLong()))
        val s = SleepSession(start, start.plus(Duration.ofHours(8)), emptyList())
        val samples = values.mapIndexed { k, v -> Sample(Metric.SPO2, start.plus(Duration.ofMinutes(30L * (k + 1))), v, SampleSource.HISTORY) }
        return s to samples
    }

    private fun build(nights: List<List<Double>>): Pair<List<SleepSession>, List<Sample>> {
        val all = nights.mapIndexed { i, v -> night(i, v) }
        return all.map { it.first } to all.flatMap { it.second }
    }

    @Test fun nightlyMeanAndLowest() {
        val (s, x) = night(0, listOf(96.0, 95.0, 97.0, 92.0))
        val n = NightBreathing.night(s, x)!!
        assertEquals(95.0, n.mean, 1e-9)
        assertEquals(92.0, n.lowest, 0.0)
        assertEquals(4, n.samples)
        // Outside the session or implausible: ignored; too few: no night.
        val out = Sample(Metric.SPO2, s.end.plusSeconds(60), 80.0, SampleSource.HISTORY)
        val junk = Sample(Metric.SPO2, s.start.plusSeconds(60), 0.0, SampleSource.HISTORY)
        assertEquals(92.0, NightBreathing.night(s, x + out + junk)!!.lowest, 0.0)
        assertEquals(null, NightBreathing.night(s, x.take(2)))
    }

    @Test fun saysNothingBeforeTenNights() {
        val (s, x) = build(List(9) { listOf(96.0, 95.0, 96.0, 97.0) })
        assertEquals(NightBreathing.Result.NotEnough(9), NightBreathing.summarise(s, x))
        // A night with too few readings doesn't count towards the ten.
        val (s2, x2) = build(List(9) { listOf(96.0, 95.0, 96.0) } + listOf(listOf(96.0)))
        assertEquals(NightBreathing.Result.NotEnough(9), NightBreathing.summarise(s2, x2))
        assertTrue(NightBreathing.headline(NightBreathing.Result.NotEnough(9)).contains("9 so far"))
    }

    @Test fun steadyNightsFlagNothing() {
        val (s, x) = build(List(14) { i -> listOf(96.0, 95.0 + (i % 2), 96.0, 97.0) })
        val r = NightBreathing.summarise(s, x) as NightBreathing.Result.Summary
        assertEquals(14, r.nights.size)
        assertEquals(0, r.lowerNights)
        assertFalse(r.lastNightLower)
        assertEquals(0.0, r.shareUnder90, 0.0)
        assertTrue(NightBreathing.headline(r).startsWith("Your overnight blood-oxygen readings have stayed close"))
    }

    @Test fun lowerNightsAgainstTheUsualAndPooledShare() {
        val normal = List(12) { listOf(96.0, 96.0, 95.0, 97.0) } // mean 96
        val low = listOf(listOf(93.0, 92.0, 89.0, 94.0), listOf(91.0, 88.0, 93.0, 92.0)) // means 92, 91
        val (s, x) = build(normal + low)
        val r = NightBreathing.summarise(s, x) as NightBreathing.Result.Summary
        assertEquals(96.0, r.usualMean, 1e-9)
        assertEquals(2, r.lowerNights)
        assertTrue(r.lastNightLower)
        assertEquals(88.0, r.lowest, 0.0)
        // 89 and 88: 2 of 56 pooled samples under 90.
        assertEquals(2.0 / 56, r.shareUnder90, 1e-9)
        val h = NightBreathing.headline(r)
        assertTrue(h.contains("lower than your usual on 2 of the last 14 nights"))
        for (banned in listOf("ODI", "AHI", "severity", "severe", "mild", "moderate")) assertFalse(h.contains(banned, ignoreCase = true))
    }

    @Test fun poolsOnlyTheLatestThirtyNights() {
        val (s, x) = build(List(40) { listOf(96.0, 96.0, 96.0) })
        val r = NightBreathing.summarise(s, x) as NightBreathing.Result.Summary
        assertEquals(NightBreathing.WINDOW_NIGHTS, r.nights.size)
        assertEquals(s.last().start, r.nights.last().start)
    }

    @Test fun medianAndSmallDropsAreNotFlagged() {
        assertEquals(2.5, NightBreathing.median(listOf(4.0, 1.0, 2.0, 3.0)), 0.0)
        // A 0.5-point dip is inside the 1-point floor.
        val (s, x) = build(List(12) { listOf(96.0, 96.0, 96.0) } + listOf(listOf(95.5, 95.5, 95.5)))
        assertEquals(0, (NightBreathing.summarise(s, x) as NightBreathing.Result.Summary).lowerNights)
    }

    @Test fun splitNightsCountOnceAndNapsNotAtAll() {
        val z = java.time.ZoneOffset.UTC
        val all = mutableListOf<SleepSession>()
        val x = mutableListOf<Sample>()
        for (i in 0 until 9) {
            val (s, v) = night(i, listOf(96.0, 96.0, 96.0, 96.0))
            // The ring split each night in two: 22:30-02:30 and 02:30-06:30.
            val mid = s.start.plus(Duration.ofHours(4))
            all += SleepSession(s.start, mid, emptyList()); all += SleepSession(mid, s.end, emptyList()); x += v
            // And an afternoon nap with readings.
            val nap = s.start.plus(Duration.ofHours(16)) // 14:30
            all += SleepSession(nap, nap.plus(Duration.ofMinutes(90)), emptyList())
            x += (1..3).map { k -> Sample(Metric.SPO2, nap.plus(Duration.ofMinutes(20L * k)), 95.0, SampleSource.HISTORY) }
        }
        assertEquals(9, NightBreathing.nightsOf(all, z).size)
        assertEquals(NightBreathing.Result.NotEnough(9), NightBreathing.summarise(all, x, z))
    }

    @Test fun normalVariationIsNotFlagged() {
        // 30 healthy nights: means wander ±1 point around 96 (a fixed pseudo-random walk, no real person).
        val rnd = java.util.Random(42)
        val (s, x) = build(List(30) { List(14) { (96.0 + rnd.nextGaussian() * 0.6).coerceIn(93.0, 99.0) } }
            .mapIndexed { i, v -> v.map { it + listOf(-0.8, -0.4, 0.0, 0.4, 0.8)[i % 5] } })
        val r = NightBreathing.summarise(s, x, java.time.ZoneOffset.UTC) as NightBreathing.Result.Summary
        assertEquals(30, r.nights.size)
        assertEquals(0, r.lowerNights)
    }
}
