package dev.avijit.orbithealth.healthconnect

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Mass
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.data.CanonicalSamples
import dev.avijit.orbithealth.data.ExternalMetric
import dev.avijit.orbithealth.data.ExternalSampleEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.SampleRepository
import dev.avijit.orbithealth.ring.HistoryBatch
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SampleSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Health Connect read: mapping, the ring-wins dedupe (Review Focus 5), the reader and the merged view. Synthetic data. */
@RunWith(RobolectricTestRunner::class)
class HealthConnectReadTest {
    private val t0 = Instant.parse("2026-11-23T09:00:00Z")
    private fun at(min: Long, sec: Long = 0) = t0.plusSeconds(min * 60 + sec)
    private val watch = "com.example.watch"

    @Test fun recordsMapToCanonicalSamplesWithTheirSourceApp() {
        val steps = StepsRecord(at(0), ZoneOffset.UTC, at(10), ZoneOffset.UTC, 420, Metadata.manualEntry())
        assertEquals(listOf(HcRead(ExternalMetric.STEPS, at(0).toEpochMilli(), at(10).toEpochMilli(), 420.0, watch)), HcRecordMapper.map(steps, watch))
        val hr = HeartRateRecord(at(0), ZoneOffset.UTC, at(2), ZoneOffset.UTC, listOf(HeartRateRecord.Sample(at(0, 10), 64), HeartRateRecord.Sample(at(1, 10), 300)), Metadata.manualEntry())
        assertEquals(listOf(64.0), HcRecordMapper.map(hr, watch).map { it.value }) // 300 bpm: implausible, dropped
        val weight = WeightRecord(at(0), ZoneOffset.UTC, Mass.kilograms(82.4), Metadata.manualEntry())
        assertEquals(82.4, HcRecordMapper.map(weight, watch).single().value, 1e-9)
        val night = SleepSessionRecord(
            at(0), ZoneOffset.UTC, at(480), ZoneOffset.UTC, Metadata.manualEntry(),
            stages = listOf(
                SleepSessionRecord.Stage(at(0), at(30), SleepSessionRecord.STAGE_TYPE_AWAKE),
                SleepSessionRecord.Stage(at(30), at(480), SleepSessionRecord.STAGE_TYPE_LIGHT),
            ),
        )
        assertEquals(450.0, HcRecordMapper.map(night, watch).single().value, 0.0)
    }

    @Test fun theRingWinsTheSameMinuteForHeartRate() {
        val ring = CanonicalSamples.coverage(Metric.HEART_RATE, listOf(Sample(Metric.HEART_RATE, at(5, 20), 61.0, SampleSource.HISTORY)))
        val candidates = listOf(
            HcRead(ExternalMetric.HEART_RATE, at(5, 50).toEpochMilli(), null, 63.0, watch), // same minute as the ring: dropped
            HcRead(ExternalMetric.HEART_RATE, at(6, 1).toEpochMilli(), null, 64.0, watch), // the next minute: kept
            HcRead(ExternalMetric.HEART_RATE, at(4, 59).toEpochMilli(), null, 60.0, watch), // the minute before: kept
        )
        assertEquals(listOf(64.0, 60.0), RingWins.keep(candidates, ring).map { it.value })
    }

    @Test fun theRingsStepBucketCoversItsHalfHour() {
        val ring = CanonicalSamples.coverage(Metric.STEPS, listOf(Sample(Metric.STEPS, at(0), 900.0, SampleSource.HISTORY)))
        val candidates = listOf(
            HcRead(ExternalMetric.STEPS, at(10).toEpochMilli(), at(11).toEpochMilli(), 80.0, watch), // inside the bucket
            HcRead(ExternalMetric.STEPS, at(25).toEpochMilli(), at(35).toEpochMilli(), 300.0, watch), // straddles its end
            HcRead(ExternalMetric.STEPS, at(30).toEpochMilli(), at(40).toEpochMilli(), 500.0, watch), // after it
        )
        assertEquals(listOf(500.0), RingWins.keep(candidates, ring).map { it.value })
        assertEquals(candidates, RingWins.keep(candidates, emptyList()))
    }

    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()

    @After fun close() { db.close() }

    private class FakeGateway(var granted: Set<String>, val records: Map<HcReadType, List<HcRead>>) : HcReadGateway {
        val asked = mutableListOf<Pair<HcReadType, Instant>>()
        var cap: Int? = null
        val changed = mutableMapOf<HcReadType, MutableList<HcRead>>()
        var expired = false
        var tokens = 0
        override suspend fun granted() = granted
        override suspend fun read(type: HcReadType, from: Instant, to: Instant, ownPackage: String): HcPage {
            asked += type to from
            val all = records[type].orEmpty().filter { it.pkg != ownPackage && it.startMs in from.toEpochMilli()..to.toEpochMilli() }.sortedBy { it.startMs }
            val limit = cap ?: return HcPage(all)
            return if (all.size <= limit) HcPage(all) else HcPage(all.take(limit), complete = false)
        }
        override suspend fun changesToken(type: HcReadType) = "token-${type.key}-${++tokens}"
        override suspend fun changes(type: HcReadType, token: String, ownPackage: String): HcChanges {
            if (expired) return HcChanges.Expired
            val out = changed.remove(type).orEmpty()
            return HcChanges.Page(out, token + "+", more = false)
        }
    }

    private class MemPrefs : HcReadPrefsStore {
        val state = MutableStateFlow(HcReadPrefs())
        override val values: Flow<HcReadPrefs> = state
        override suspend fun update(f: (HcReadPrefs) -> HcReadPrefs) { state.value = f(state.value) }
    }

    @Test fun readingStoresOnlyWhatTheRingDidNotMeasureAndNeverCountsTwice() = runBlocking {
        val repo = SampleRepository(db)
        // The ring: heart rate at 09:05 and a step bucket 09:00-09:30.
        repo.store(HistoryBatch(listOf(Sample(Metric.HEART_RATE, at(5), 61.0, SampleSource.HISTORY), Sample(Metric.STEPS, at(0), 900.0, SampleSource.HISTORY)), emptyList(), emptyList()))
        val canonical = CanonicalSamples(repo, db.externalSampleDao())
        val gateway = FakeGateway(
            setOf(HcReadType.STEPS.permission, HcReadType.HEART_RATE.permission),
            mapOf(
                HcReadType.HEART_RATE to listOf(
                    HcRead(ExternalMetric.HEART_RATE, at(5, 30).toEpochMilli(), null, 62.0, watch),
                    HcRead(ExternalMetric.HEART_RATE, at(40).toEpochMilli(), null, 70.0, watch),
                    HcRead(ExternalMetric.HEART_RATE, at(41).toEpochMilli(), null, 99.0, "dev.avijit.orbithealth"), // our own export
                ),
                HcReadType.STEPS to listOf(
                    HcRead(ExternalMetric.STEPS, at(12).toEpochMilli(), at(13).toEpochMilli(), 100.0, watch),
                    HcRead(ExternalMetric.STEPS, at(45).toEpochMilli(), at(55).toEpochMilli(), 600.0, watch),
                ),
                HcReadType.WEIGHT to listOf(HcRead(ExternalMetric.WEIGHT_KG, at(1).toEpochMilli(), null, 82.0, watch)),
            ),
        )
        val prefs = MemPrefs()
        val clock = Clock.fixed(at(60), ZoneOffset.UTC)
        val reader = HealthConnectReader(gateway, prefs, db.externalSampleDao(), canonical::ringCoverage, "dev.avijit.orbithealth", clock)
        assertEquals(0, reader.readNow().stored) // nothing switched on: nothing read
        reader.setEnabled(setOf(HcReadType.STEPS, HcReadType.HEART_RATE, HcReadType.WEIGHT))
        val r = reader.readNow()
        assertEquals(2, r.stored) // HR 09:40 and steps 09:45; weight has no permission yet
        assertEquals(2, r.skippedForRing)
        assertEquals(setOf(HcReadType.STEPS, HcReadType.HEART_RATE), prefs.state.value.cursors.keys)
        // Read again: repeats are ignored, nothing doubles.
        assertEquals(0, reader.readNow().stored)
        assertEquals(2, db.externalSampleDao().count())
        assertEquals("hc:$watch", db.externalSampleDao().latest(ExternalMetric.STEPS.name)!!.source)

        // The merged view: ring + the external rows the ring doesn't cover, even when the ring syncs later.
        val steps = canonical.samples(Metric.STEPS, at(0), at(60)).first()
        assertEquals(1500.0, steps.sumOf { it.value }, 0.0)
        repo.store(HistoryBatch(listOf(Sample(Metric.STEPS, at(30), 640.0, SampleSource.HISTORY)), emptyList(), emptyList()))
        // The ring's 09:30 bucket now covers the watch's 09:45 steps: the ring wins.
        assertEquals(1540.0, canonical.samples(Metric.STEPS, at(0), at(60)).first().sumOf { it.value }, 0.0)
        assertEquals(listOf(61.0, 70.0), canonical.samples(Metric.HEART_RATE, at(0), at(60)).first().map { it.value })
        assertTrue(canonical.hasOtherSteps(0))
        assertEquals(ExternalSampleEntity::class, db.externalSampleDao().latest(ExternalMetric.HEART_RATE.name)!!::class)
    }

    private fun reader(gateway: HcReadGateway, prefs: HcReadPrefsStore, clock: Clock) =
        HealthConnectReader(gateway, prefs, db.externalSampleDao(), { _, _, _ -> emptyList() }, "dev.avijit.orbithealth", clock)

    @Test fun afterTheFirstReadChangesComeFromTheTokenAndUpdatesReplaceTheValue() = runBlocking {
        val first = HcRead(ExternalMetric.STEPS, at(0).toEpochMilli(), at(10).toEpochMilli(), 100.0, watch)
        val gateway = FakeGateway(setOf(HcReadType.STEPS.permission), mapOf(HcReadType.STEPS to listOf(first)))
        val prefs = MemPrefs()
        val r = reader(gateway, prefs, Clock.fixed(at(60), ZoneOffset.UTC))
        r.setEnabled(setOf(HcReadType.STEPS))
        assertEquals(1, r.readNow().stored)
        assertEquals("token-steps-1", prefs.state.value.tokens[HcReadType.STEPS])
        // The watch corrects the same record, and adds one.
        gateway.changed[HcReadType.STEPS] = mutableListOf(first.copy(value = 140.0), HcRead(ExternalMetric.STEPS, at(20).toEpochMilli(), at(30).toEpochMilli(), 50.0, watch))
        assertEquals(1, r.readNow().stored)
        assertEquals(1, gateway.asked.size) // no time-range read while the token works
        assertEquals(listOf(140.0, 50.0), db.externalSampleDao().betweenNow(ExternalMetric.STEPS.name, 0, Long.MAX_VALUE).map { it.value })
        assertEquals("token-steps-1+", prefs.state.value.tokens[HcReadType.STEPS])
    }

    @Test fun aReadCutShortByThePageCapCarriesOnFromTheLastRecord() = runBlocking {
        val reads = (0L until 5L).map { HcRead(ExternalMetric.HEART_RATE, at(it * 10).toEpochMilli(), null, 60.0 + it, watch) }
        val gateway = FakeGateway(setOf(HcReadType.HEART_RATE.permission), mapOf(HcReadType.HEART_RATE to reads)).apply { cap = 3 }
        val prefs = MemPrefs()
        val r = reader(gateway, prefs, Clock.fixed(at(60), ZoneOffset.UTC))
        r.setEnabled(setOf(HcReadType.HEART_RATE))
        assertEquals(3, r.readNow().stored)
        assertNull(prefs.state.value.tokens[HcReadType.HEART_RATE]) // not caught up: no token yet
        assertEquals(at(20).toEpochMilli() + HealthConnectReader.OVERLAP_MS, prefs.state.value.cursors[HcReadType.HEART_RATE])
        gateway.cap = null
        assertEquals(2, r.readNow().stored)
        assertEquals(at(20), gateway.asked.last().second) // carried on from the newest record read
        assertNotNull(prefs.state.value.tokens[HcReadType.HEART_RATE])
    }

    @Test fun anExpiredTokenFallsBackToReadingTheLastWeekAgain() = runBlocking {
        val now = at(60)
        val late = HcRead(ExternalMetric.WEIGHT_KG, now.minus(java.time.Duration.ofDays(3)).toEpochMilli(), null, 81.0, watch)
        val gateway = FakeGateway(setOf(HcReadType.WEIGHT.permission), mapOf(HcReadType.WEIGHT to listOf(late)))
        val prefs = MemPrefs()
        prefs.state.value = HcReadPrefs(setOf(HcReadType.WEIGHT), cursors = mapOf(HcReadType.WEIGHT to now.toEpochMilli() - 60_000), tokens = mapOf(HcReadType.WEIGHT to "old"))
        gateway.expired = true
        val r = reader(gateway, prefs, Clock.fixed(now, ZoneOffset.UTC))
        assertEquals(1, r.readNow().stored)
        assertEquals(now.toEpochMilli() - 60_000 - HealthConnectReader.EXPIRED_OVERLAP_MS, gateway.asked.single().second.toEpochMilli())
        assertEquals("token-weight-1", prefs.state.value.tokens[HcReadType.WEIGHT])
    }

    private fun ext(src: String, fromMin: Long, toMin: Long, v: Double) = ExternalSampleEntity(
        metric = ExternalMetric.STEPS.name, epochMs = at(fromMin).toEpochMilli(), endMs = at(toMin).toEpochMilli(), minute = 0, value = v, source = src,
    )

    @Test fun otherSourcesNeverCountTheSameMinutesTwice() {
        val rows = listOf(
            ext("phone", 0, 10, 500.0), // the phone counter: last
            ext("hc:com.example.old", 0, 10, 480.0), // an older Health Connect writer
            ext("hc:$watch", 2, 8, 470.0),
            ext("phone", 20, 30, 90.0), // no one else covers these minutes: kept
            ext("hc:$watch", 40, 41, 10.0), // makes the watch the most recent writer
        )
        val merged = CanonicalSamples.merge(Metric.STEPS, emptyList(), rows)
        assertEquals(listOf(470.0, 90.0, 10.0), merged.map { it.value })
        // The user's preferred app wins over the most recent writer.
        assertEquals(listOf(480.0, 90.0), CanonicalSamples.merge(Metric.STEPS, emptyList(), rows.dropLast(1), "com.example.old").map { it.value })
        // A Bluetooth device beats Health Connect.
        assertEquals(listOf(30.0, 90.0), CanonicalSamples.merge(Metric.STEPS, emptyList(), rows.dropLast(1) + ext("ble:ble_hrs", 0, 10, 30.0)).map { it.value })
    }
}
