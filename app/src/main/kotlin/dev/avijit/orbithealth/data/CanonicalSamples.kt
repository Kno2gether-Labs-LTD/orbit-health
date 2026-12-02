package dev.avijit.orbithealth.data

import dev.avijit.orbithealth.healthconnect.HcRead
import dev.avijit.orbithealth.healthconnect.RingWins
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SampleSource
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * One view of every source for the metrics several can measure (steps, heart rate, blood pressure): the ring's own
 * samples plus readings from Health Connect, the phone's step counter and standard Bluetooth devices, with the ring
 * winning wherever it covers the same minutes ([RingWins]), so nothing is counted twice (Review Focus 5). Used for
 * what the phone shows and plans with. Between the other sources one wins each metric-minute too ([rank]): a strap,
 * cuff or scale, then Health Connect (the preferred app, else the most recent writer first), then the phone counter;
 the server push and the Health Connect export keep reading the ring's table
 * alone ([SampleRepository]).
 */
class CanonicalSamples(
    private val ring: SampleRepository,
    private val external: ExternalSampleDao,
    /** The Health Connect app the user prefers for shared metrics (package), or null: the most recent writer wins. */
    private val preferredHcApp: suspend () -> String? = { null },
) {
    fun samples(metric: Metric, from: Instant, to: Instant): Flow<List<Sample>> {
        val ext = externalOf(metric) ?: return ring.samples(metric, from, to)
        // Step buckets that start before [from] may still cover it; external rows are read from that far back.
        return combine(
            ring.samples(metric, from.minusMillis(RingWins.STEP_BUCKET_MS), to),
            external.between(ext.name, from.toEpochMilli(), to.toEpochMilli()),
        ) { r, e -> merge(metric, r, e, preferredHcApp()).filter { !it.time.isBefore(from) } }
    }

    /** The ring's coverage of [metric] in [fromMs]..[toMs], for the reader's insert-time check. */
    suspend fun ringCoverage(metric: ExternalMetric, fromMs: Long, toMs: Long): List<RingWins.Span> {
        if (metric == ExternalMetric.SLEEP_MIN) {
            return ring.sleepSessions(Instant.ofEpochMilli(fromMs - 86_400_000L), Instant.ofEpochMilli(toMs)).first()
                .map { RingWins.Span(it.start.toEpochMilli(), it.end.toEpochMilli()) }
        }
        val m = metric.ringMetric?.let(Metric::valueOf) ?: return emptyList()
        return coverage(m, ring.samples(m, Instant.ofEpochMilli(fromMs), Instant.ofEpochMilli(toMs)).first())
    }

    /** Whether any non-ring source stored steps since [sinceMs] (the plan's steps row without a ring). */
    suspend fun hasOtherSteps(sinceMs: Long): Boolean = external.latest(ExternalMetric.STEPS.name)?.let { it.epochMs >= sinceMs } == true

    companion object {
        fun externalOf(metric: Metric): ExternalMetric? = when (metric) {
            Metric.STEPS -> ExternalMetric.STEPS
            Metric.HEART_RATE -> ExternalMetric.HEART_RATE
            Metric.BLOOD_PRESSURE_SYS -> ExternalMetric.BLOOD_PRESSURE_SYS
            Metric.BLOOD_PRESSURE_DIA -> ExternalMetric.BLOOD_PRESSURE_DIA
            else -> null
        }

        fun coverage(metric: Metric, ringSamples: List<Sample>): List<RingWins.Span> {
            // A step bucket covers the half hour from its start; any other reading its own minute.
            return ringSamples.map {
                val t = it.time.toEpochMilli()
                if (metric == Metric.STEPS) RingWins.Span(t, t + RingWins.STEP_BUCKET_MS)
                else RingWins.floorMinute(t).let { m -> RingWins.Span(m, m + RingWins.MINUTE_MS) }
            }
        }

        /**
         * The ring's samples plus the external rows the ring does not cover, by time; where external sources overlap,
         * the best-ranked source keeps the minutes ([rank]).
         */
        fun merge(metric: Metric, ringSamples: List<Sample>, ext: List<ExternalSampleEntity>, preferredHcApp: String? = null): List<Sample> {
            val candidates = ext.map { HcRead(ExternalMetric.valueOf(it.metric), it.epochMs, it.endMs, it.value, it.source) }
            val taken = coverage(metric, ringSamples).toMutableList()
            val kept = ArrayList<HcRead>()
            for (group in rank(candidates, preferredHcApp)) {
                val k = RingWins.keep(group, taken)
                kept += k
                taken += k.map { RingWins.Span(it.startMs, maxOf(it.endMs ?: (it.startMs + 1), it.startMs + 1)) }
            }
            return (ringSamples + kept.map { Sample(metric, Instant.ofEpochMilli(it.startMs), it.value, SampleSource.HISTORY) }).sortedBy { it.time }
        }

        /**
         * External rows grouped by source, best first: Bluetooth devices (`ble:`), Health Connect (`hc:`, the
         * [preferredHcApp] first, then by most recent row), anything else, the phone counter last.
         */
        fun rank(rows: List<HcRead>, preferredHcApp: String?): List<List<HcRead>> {
            val bySource = rows.groupBy { it.pkg }
            val newest = bySource.mapValues { (_, l) -> l.maxOf { it.startMs } }
            fun tier(src: String) = when {
                src.startsWith("ble:") -> 0
                src.startsWith("hc:") && preferredHcApp != null && src == "hc:$preferredHcApp" -> 1
                src.startsWith("hc:") -> 2
                src == dev.avijit.orbithealth.sensors.StepCounterMath.SOURCE -> 4
                else -> 3
            }
            return bySource.keys.sortedWith(compareBy<String> { tier(it) }.thenByDescending { newest.getValue(it) }.thenBy { it })
                .map { bySource.getValue(it) }
        }
    }
}
