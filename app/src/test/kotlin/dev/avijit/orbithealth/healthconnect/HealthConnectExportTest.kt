package dev.avijit.orbithealth.healthconnect

import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import dev.avijit.orbithealth.data.BodyMeasurementEntity
import dev.avijit.orbithealth.data.FoodEntryEntity
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SampleSource
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.ring.SleepSegment
import dev.avijit.orbithealth.ring.SleepSession
import dev.avijit.orbithealth.ring.SleepStage
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthConnectExportTest {
    private val now = Instant.parse("2027-01-15T09:00:00Z")
    private val zone = ZoneId.of("Europe/London")
    private val sam = BodyProfile(Sex.FEMALE, LocalDate.of(1990, 3, 1), 165.0, 62.0)

    private fun weighIn(uid: String, kg: Double, ohm: Int?, at: Instant = now.minusSeconds(3600)) = BodyMeasurementEntity(
        timestampMs = at.toEpochMilli(), weightKg = kg, impedanceOhm = ohm, vendorBmi = null, vendorFatPct = null, source = "LIVE",
        deviceId = "renpho55:x", slot = 9, isOffline = false, memberId = null, uid = uid,
    )

    private fun food(uid: String, meal: String, name: String, kcal: Int?, water: Int? = null) = FoodEntryEntity(
        day = 0, atMs = now.minusSeconds(7200).toEpochMilli(), meal = meal, name = name, portion = "1", kcal = kcal,
        proteinG = kcal?.let { 20.0 }, carbsG = kcal?.let { 30.0 }, fatG = kcal?.let { 10.0 }, waterMl = water, barcode = null, uid = uid,
    )

    private val all = HcType.entries.toSet()
    private val mapper = HealthConnectMapper(zone, version = now.toEpochMilli())

    @Test fun weighInsWriteWeightAndImpedanceBasedComposition() {
        val r = mapper.weighIns(listOf(weighIn("a1", 62.4, 540), weighIn("b2", 62.1, null)), sam, all)
        val byId = r.associateBy { it.record.metadata.clientRecordId }
        assertEquals(setOf("orbit.weight.a1", "orbit.bodyfat.a1", "orbit.lbm.a1", "orbit.bmr.a1", "orbit.weight.b2", "orbit.bmr.b2"), byId.keys)
        val w = byId.getValue("orbit.weight.a1").record as WeightRecord
        assertEquals(62.4, w.weight.inKilograms, 1e-9)
        assertEquals(ZoneOffset.UTC, w.zoneOffset) // London in January
        assertEquals(Device.TYPE_SCALE, w.metadata.device!!.type)
        assertEquals(Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED, w.metadata.recordingMethod)
        assertEquals(now.toEpochMilli(), w.metadata.clientRecordVersion)
        val fat = (byId.getValue("orbit.bodyfat.a1").record as BodyFatRecord).percentage.value
        assertTrue(fat in 15.0..45.0)
        val lbm = (byId.getValue("orbit.lbm.a1").record as LeanBodyMassRecord).mass.inKilograms
        assertEquals(62.4 * (1 - fat / 100), lbm, 0.01)
        assertTrue((byId.getValue("orbit.bmr.b2").record as BasalMetabolicRateRecord).basalMetabolicRate.inKilocaloriesPerDay in 1000.0..2000.0)
    }

    @Test fun weighInsOnlyForSwitchedOnTypesAndNeverSomeoneElses() {
        val other = weighIn("c3", 80.0, 500).copy(memberId = "guest")
        val r = mapper.weighIns(listOf(weighIn("a1", 62.4, 540), other), sam, setOf(HcType.WEIGHT))
        assertEquals(listOf("orbit.weight.a1"), r.map { it.record.metadata.clientRecordId })
        // No profile: weight only.
        assertEquals(listOf(HcType.WEIGHT), mapper.weighIns(listOf(weighIn("a1", 62.4, 540)), null, all).map { it.type })
        assertTrue(mapper.weighIns(listOf(weighIn("a1", 62.4, 540)), sam, setOf(HcType.SLEEP)).isEmpty())
    }

    @Test fun foodWritesMealsAndWater() {
        val rows = listOf(food("f1", "BREAKFAST", "Porridge", 310), food("f2", "WATER", "Water", null, water = 250), food("f3", "SNACK", "Apple", null))
        val r = mapper.food(rows, all)
        assertEquals(listOf("orbit.food.f1", "orbit.water.f2", "orbit.food.f3"), r.map { it.record.metadata.clientRecordId })
        val n = r[0].record as NutritionRecord
        assertEquals(310.0, n.energy!!.inKilocalories, 1e-9)
        assertEquals(20.0, n.protein!!.inGrams, 1e-9)
        assertEquals(30.0, n.totalCarbohydrate!!.inGrams, 1e-9)
        assertEquals(10.0, n.totalFat!!.inGrams, 1e-9)
        assertEquals("Porridge", n.name)
        assertEquals(MealType.MEAL_TYPE_BREAKFAST, n.mealType)
        assertEquals(Metadata.RECORDING_METHOD_MANUAL_ENTRY, n.metadata.recordingMethod)
        assertTrue(n.endTime.isAfter(n.startTime))
        assertEquals(250.0, (r[1].record as HydrationRecord).volume.inMilliliters, 1e-9)
        assertNull((r[2].record as NutritionRecord).energy)
        assertEquals(listOf(HcType.HYDRATION), mapper.food(rows, setOf(HcType.HYDRATION)).map { it.type })
    }

    @Test fun ringSleepHeartRateAndSpo2() {
        val start = Instant.parse("2027-01-14T23:00:00Z")
        val night = SleepSession(
            start, start.plusSeconds(7 * 3600),
            listOf(
                SleepSegment(SleepStage.LIGHT, start, 3600), SleepSegment(SleepStage.DEEP, start.plusSeconds(3000), 3600), // overlaps: clipped
                SleepSegment(SleepStage.REM, start.plusSeconds(6 * 3600 + 1800), 3600), // runs past the end: clipped
            ),
        )
        val sleep = mapper.sleep(listOf(night), all).single().record as SleepSessionRecord
        assertEquals("orbit.sleep.${start.toEpochMilli()}", sleep.metadata.clientRecordId)
        assertEquals(Device.TYPE_RING, sleep.metadata.device!!.type)
        assertEquals(listOf(SleepSessionRecord.STAGE_TYPE_LIGHT, SleepSessionRecord.STAGE_TYPE_DEEP, SleepSessionRecord.STAGE_TYPE_REM), sleep.stages.map { it.stage })
        assertEquals(start.plusSeconds(3600), sleep.stages[1].startTime)
        assertEquals(night.end, sleep.stages[2].endTime)

        val t0 = Instant.parse("2027-01-15T07:00:00Z")
        val hr = listOf(0L, 600L, 1200L, 3700L).map { Sample(Metric.HEART_RATE, t0.plusSeconds(it), 60.0 + it / 600, SampleSource.HISTORY) } +
            Sample(Metric.HEART_RATE, t0.plusSeconds(1800), 0.0, SampleSource.HISTORY) // not a reading
        val series = mapper.heartRate(hr, all).map { it.record as HeartRateRecord }
        assertEquals(2, series.size)
        assertEquals(3, series[0].samples.size)
        assertEquals("orbit.hr.${t0.toEpochMilli()}", series[0].metadata.clientRecordId)
        val spo2 = mapper.spo2(listOf(Sample(Metric.SPO2, t0, 97.0, SampleSource.HISTORY), Sample(Metric.SPO2, t0.plusSeconds(60), 0.0, SampleSource.HISTORY)), all)
        assertEquals(97.0, (spo2.single().record as OxygenSaturationRecord).percentage.value, 1e-9)
    }

    @Test fun neverBloodPressureOrStress() {
        val types = HcType.entries.map { it.record.simpleName.orEmpty() }
        assertFalse(types.any { "BloodPressure" in it || "Stress" in it })
        val bp = listOf(Metric.BLOOD_PRESSURE_SYS, Metric.BLOOD_PRESSURE_DIA, Metric.STRESS).map { Sample(it, now, 120.0, SampleSource.HISTORY) }
        assertTrue(mapper.heartRate(bp, all).isEmpty())
        assertTrue(mapper.spo2(bp, all).isEmpty())
    }

    // ---- the exporter ----

    private class FakeGateway(var availability: HcAvailability = HcAvailability.AVAILABLE, var granted: Set<String> = emptySet()) : HealthConnectGateway {
        /** clientRecordId → (version, record): what Health Connect holds. */
        val store = linkedMapOf<String, Pair<Long, Record>>()
        val deletes = mutableListOf<Pair<KClass<out Record>, List<String>>>()
        val deletedAll = mutableListOf<KClass<out Record>>()
        var calls = 0
        var fail = false
        var deleteFails: Exception? = null
        override fun availability(): HcAvailability { calls++; return availability }
        override suspend fun granted(): Set<String> { calls++; return granted }
        override suspend fun upsert(records: List<Record>) {
            calls++
            if (fail) throw SecurityException("revoked")
            for (r in records) {
                val id = r.metadata.clientRecordId!!
                val old = store[id]
                if (old == null || r.metadata.clientRecordVersion > old.first) store[id] = r.metadata.clientRecordVersion to r
            }
        }
        override suspend fun delete(type: KClass<out Record>, clientRecordIds: List<String>) {
            calls++
            deleteFails?.let { throw it }
            deletes += type to clientRecordIds
            clientRecordIds.forEach { store.remove(it) }
        }
        override suspend fun deleteAll(type: KClass<out Record>) {
            calls++
            deletedAll += type
            store.entries.removeIf { it.value.second::class == type }
        }
    }

    /** The phone's rows with insertion ids, as the DAOs page them. */
    private inner class Source : HcSource {
        val weighIns = mutableListOf(weighIn("a1", 62.4, 540).copy(id = 1), weighIn("b2", 62.0, 538, now.minusSeconds(86_400 * 3)).copy(id = 2))
        val food = mutableListOf(food("f1", "LUNCH", "Soup", 220).copy(id = 1), food("f2", "WATER", "Water", null, water = 300).copy(id = 2))
        val samples = mutableListOf<IdSample>()
        override suspend fun weighInsAfter(afterId: Long, limit: Int) = weighIns.filter { it.id > afterId }.sortedBy { it.id }.take(limit)
        override suspend fun profile() = sam
        override suspend fun foodAfter(afterId: Long, limit: Int) = food.filter { it.id > afterId }.sortedBy { it.id }.take(limit)
        override suspend fun sleep(from: Instant, to: Instant) = emptyList<SleepSession>()
        override suspend fun samplesAfter(metric: Metric, afterId: Long, limit: Int) =
            samples.filter { it.sample.metric == metric && it.id > afterId }.sortedBy { it.id }.take(limit)
        override suspend fun samples(metric: Metric, from: Instant, to: Instant) =
            samples.map { it.sample }.filter { it.metric == metric && !it.time.isBefore(from) && !it.time.isAfter(to) }
        fun addSample(metric: Metric, at: Instant, v: Double) { samples += IdSample(samples.size + 1L, Sample(metric, at, v, SampleSource.HISTORY)) }
        val walks = mutableListOf<dev.avijit.orbithealth.treadmill.CardioSummary>()
        override suspend fun treadmillAfter(afterMs: Long, limit: Int) = walks.filter { it.endedAtMs > afterMs }.sortedBy { it.endedAtMs }.take(limit)
    }

    private fun walk(uid: String, end: Instant, stepsEstimated: Boolean = true) = dev.avijit.orbithealth.treadmill.CardioSummary(
        uid, "desk", null, 1234, false, 2100, stepsEstimated, 95, true, 1800, 2.5, 3.0, "user_stop", end.toEpochMilli(),
        startedAtMs = end.minusSeconds(1900).toEpochMilli(), name = "Desk walk", activeKcal = 60,
    )

    @Test fun treadmillWalksWriteASessionDistanceStepsAndActiveEnergyWithTheEstimatesNamed() {
        val recs = mapper.treadmill(listOf(walk("w1", now)), all)
        val session = recs.single { it.type == HcType.TREADMILL_WALKS }.record as androidx.health.connect.client.records.ExerciseSessionRecord
        assertEquals(androidx.health.connect.client.records.ExerciseSessionRecord.EXERCISE_TYPE_WALKING, session.exerciseType)
        assertEquals("Desk walk", session.title)
        assertEquals("Recorded with Orbit Health. Estimated: steps and energy.", session.notes)
        assertEquals(now.minusSeconds(1900), session.startTime)
        assertEquals("orbit.walk.w1", session.metadata.clientRecordId)
        val dist = recs.single { it.type == HcType.TREADMILL_DISTANCE }.record as androidx.health.connect.client.records.DistanceRecord
        assertEquals(1234.0, dist.distance.inMeters, 0.01)
        assertEquals(2100L, (recs.single { it.type == HcType.TREADMILL_STEPS }.record as androidx.health.connect.client.records.StepsRecord).count)
        val kcal = recs.single { it.type == HcType.TREADMILL_ENERGY }.record as androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
        assertEquals(60.0, kcal.energy.inKilocalories, 0.01)
        // Estimated values are never "actively recorded", on every record type.
        val unknown = androidx.health.connect.client.records.metadata.Metadata.RECORDING_METHOD_UNKNOWN
        val active = androidx.health.connect.client.records.metadata.Metadata.RECORDING_METHOD_ACTIVELY_RECORDED
        assertEquals(unknown, dist.metadata.recordingMethod)
        assertEquals(unknown, recs.single { it.type == HcType.TREADMILL_STEPS }.record.metadata.recordingMethod)
        assertEquals(unknown, kcal.metadata.recordingMethod)
        assertEquals(active, session.metadata.recordingMethod)
        val counted = mapper.treadmill(listOf(walk("w3", now, stepsEstimated = false).copy(distanceFromMachine = true)), all)
        assertEquals(active, counted.single { it.type == HcType.TREADMILL_STEPS }.record.metadata.recordingMethod)
        assertEquals(active, counted.single { it.type == HcType.TREADMILL_DISTANCE }.record.metadata.recordingMethod)
        // Gross energy without an active figure is never exported as active calories.
        assertTrue(mapper.treadmill(listOf(walk("w4", now).copy(activeKcal = null, kcalEstimated = false)), all).none { it.type == HcType.TREADMILL_ENERGY })
        // Only switched-on types; nothing for a session without time.
        assertEquals(listOf(HcType.TREADMILL_STEPS), mapper.treadmill(listOf(walk("w1", now)), setOf(HcType.TREADMILL_STEPS)).map { it.type })
        assertTrue(mapper.treadmill(listOf(walk("w2", now).copy(elapsedSec = 0)), all).isEmpty())
    }

    @Test fun treadmillWalksAreExportedOnceEachByTheirEndTime() = runBlocking {
        val walkTypes = HcType.entries.filter { it.group == HcGroup.TREADMILL }.toTypedArray()
        val gw = FakeGateway(granted = perms(*walkTypes))
        val src = Source()
        src.walks += walk("w1", now.minusSeconds(7200))
        val ex = HealthConnectExporter(gw, MemoryHcPrefs(), src, MutableClock(now), { zone })
        ex.setEnabled(walkTypes.toSet())
        assertEquals(4, (ex.export() as HcExportResult.Written).records)
        assertEquals(HcExportResult.Written(0, 0), ex.export())
        src.walks += walk("w2", now.minusSeconds(60), stepsEstimated = false)
        assertEquals(4, (ex.export() as HcExportResult.Written).records)
        assertEquals(8, gw.store.size)
    }

    private class MutableClock(var at: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?) = this
        override fun instant() = at
    }

    private fun perms(vararg t: HcType) = t.map { it.permission }.toSet()

    @Test fun rerunsUpdateRatherThanDuplicate() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT, HcType.BODY_FAT, HcType.NUTRITION))
        val prefs = MemoryHcPrefs()
        val clock = MutableClock(now)
        val src = Source()
        val ex = HealthConnectExporter(gw, prefs, src, clock, { zone })
        ex.setEnabled(setOf(HcType.WEIGHT, HcType.BODY_FAT, HcType.NUTRITION, HcType.SLEEP)) // sleep: not permitted
        val first = ex.export() as HcExportResult.Written
        assertEquals(5, first.records) // 2 weights, 2 body fats, 1 meal (water: off)
        assertEquals(setOf("orbit.weight.a1", "orbit.bodyfat.a1", "orbit.weight.b2", "orbit.bodyfat.b2", "orbit.food.f1"), gw.store.keys)
        // Nothing new: nothing rewritten.
        clock.at = now.plusSeconds(600)
        assertEquals(HcExportResult.Written(0, 0), ex.export())
        // The same row written again (e.g. a type permitted again) replaces its record: still five.
        gw.granted = perms(HcType.WEIGHT, HcType.NUTRITION)
        ex.export()
        gw.granted = perms(HcType.WEIGHT, HcType.BODY_FAT, HcType.NUTRITION)
        clock.at = now.plusSeconds(1200)
        ex.export()
        assertEquals(5, gw.store.size)
        assertEquals("body fat permitted again: every weigh-in rewritten", now.plusSeconds(1200).toEpochMilli(), gw.store.getValue("orbit.bodyfat.b2").first)
    }

    @Test fun lateRowsAreExportedWhateverTheirTime() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT, HcType.SPO2))
        val src = Source()
        val ex = HealthConnectExporter(gw, MemoryHcPrefs(), src, MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.WEIGHT, HcType.SPO2))
        ex.export()
        // A stored scale record from 40 days ago ("This was me"), and ring readings from last week, arrive afterwards.
        src.weighIns += weighIn("old", 63.0, 541, now.minusSeconds(86_400L * 40)).copy(id = 3)
        src.addSample(Metric.SPO2, now.minusSeconds(86_400L * 6), 95.0)
        ex.export()
        assertTrue("orbit.weight.old" in gw.store)
        assertTrue(gw.store.keys.any { it.startsWith("orbit.spo2.") })
    }

    @Test fun heartRateHoursAreAlwaysRewrittenWhole() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.HEART_RATE))
        val src = Source()
        val ex = HealthConnectExporter(gw, MemoryHcPrefs(), src, MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.HEART_RATE))
        val hour = Instant.parse("2027-01-15T07:00:00Z")
        src.addSample(Metric.HEART_RATE, hour.plusSeconds(60), 61.0)
        src.addSample(Metric.HEART_RATE, hour.plusSeconds(1200), 63.0)
        ex.export()
        // A later reading in the same hour: the hour's record keeps all three, not just the new tail.
        src.addSample(Metric.HEART_RATE, hour.plusSeconds(3000), 66.0)
        ex.export()
        val rec = gw.store.getValue("orbit.hr.${hour.toEpochMilli()}").second as HeartRateRecord
        assertEquals(listOf(61L, 63L, 66L), rec.samples.map { it.beatsPerMinute })
        assertEquals(hour.plusSeconds(60), rec.startTime)
    }

    @Test fun deletionsRemoveTheMatchingRecords() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT, HcType.BODY_FAT, HcType.NUTRITION, HcType.HYDRATION))
        val prefs = MemoryHcPrefs()
        val src = Source()
        val ex = HealthConnectExporter(gw, prefs, src, MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.WEIGHT, HcType.BODY_FAT, HcType.NUTRITION, HcType.HYDRATION))
        ex.export()
        assertTrue("orbit.weight.a1" in gw.store && "orbit.water.f2" in gw.store)
        src.weighIns.removeAll { it.uid == "a1" }
        src.food.removeAll { it.uid == "f2" }
        ex.weighInDeleted("a1")
        ex.foodDeleted("f2")
        ex.export()
        assertFalse("orbit.weight.a1" in gw.store)
        assertFalse("orbit.bodyfat.a1" in gw.store)
        assertFalse("orbit.water.f2" in gw.store)
        // Lean mass and BMR aren't permitted: their deletions wait for the permission instead of being dropped.
        assertTrue(gw.deletes.none { it.first == LeanBodyMassRecord::class || it.first == BasalMetabolicRateRecord::class })
        assertEquals(setOf("lean_mass|orbit.lbm.a1", "bmr|orbit.bmr.a1"), prefs.values.first().pending)
        gw.granted = gw.granted + perms(HcType.LEAN_MASS, HcType.BMR)
        ex.export()
        assertTrue(prefs.values.first().pending.isEmpty())
        assertTrue(gw.deletes.any { it.first == LeanBodyMassRecord::class && it.second == listOf("orbit.lbm.a1") })
    }

    @Test fun aFailingDeleteBatchNeverBlocksLaterExports() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT))
        val prefs = MemoryHcPrefs()
        val src = Source()
        val ex = HealthConnectExporter(gw, prefs, src, MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.WEIGHT))
        ex.export()
        ex.weighInDeleted("nope")
        gw.deleteFails = IllegalArgumentException("unknown id")
        src.weighIns += weighIn("c3", 62.2, 539).copy(id = 3)
        assertTrue(ex.export() is HcExportResult.Written)
        assertTrue("orbit.weight.c3" in gw.store)
        assertTrue("the refused batch is dropped", prefs.values.first().pending.none { it.startsWith("weight|") })
        // A permission error keeps it for next time.
        ex.weighInDeleted("later")
        gw.deleteFails = SecurityException("not allowed")
        ex.export()
        assertTrue(prefs.values.first().pending.contains("weight|orbit.weight.later"))
    }

    @Test fun nothingSwitchedOnNeverTouchesHealthConnect() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT))
        val ex = HealthConnectExporter(gw, MemoryHcPrefs(), Source(), MutableClock(now), { zone })
        assertEquals(HcExportResult.NothingOn, ex.export())
        assertEquals(0, gw.calls)
    }

    @Test fun missingHealthConnectOrRevokedPermissionDoNothingAndNeverThrow() = runBlocking {
        val gw = FakeGateway(availability = HcAvailability.NEEDS_INSTALL)
        val prefs = MemoryHcPrefs()
        val ex = HealthConnectExporter(gw, prefs, Source(), MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.WEIGHT))
        assertEquals(HcExportResult.Unavailable, ex.export())
        gw.availability = HcAvailability.AVAILABLE
        assertEquals("permission not granted", HcExportResult.NothingOn, ex.export())
        gw.granted = perms(HcType.WEIGHT)
        gw.fail = true
        assertTrue(ex.export() is HcExportResult.Failed)
        assertTrue(gw.store.isEmpty())
        val fresh = MemoryHcPrefs()
        HealthConnectExporter(gw, fresh, Source(), MutableClock(now), { zone }).weighInDeleted("zz")
        assertTrue(fresh.values.first().pending.isEmpty())
    }

    @Test fun seededSyntheticDataIsNeverExported() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT))
        val prefs = MemoryHcPrefs()
        val src = Source()
        val ex = HealthConnectExporter(gw, prefs, src, MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.WEIGHT))
        // Seeded rows are tagged with the seeder's made-up scale...
        src.weighIns += weighIn("seed", 72.0, 520).copy(id = 3, deviceId = dev.avijit.orbithealth.devtools.SampleDataSeeder.FAKE_SCALE_ID)
        ex.export()
        assertFalse("orbit.weight.seed" in gw.store)
        // ...and once the seeder ran, nothing is exported at all.
        ex.pause()
        src.weighIns += weighIn("d4", 62.3, 540).copy(id = 4)
        val before = gw.calls
        assertEquals(HcExportResult.Paused, ex.export())
        assertEquals(before, gw.calls)
        assertFalse("orbit.weight.d4" in gw.store)
    }

    @Test fun deleteEverythingRemovesOrbitsRecordsAndForgetsTheSwitches() = runBlocking {
        val gw = FakeGateway(granted = perms(HcType.WEIGHT, HcType.NUTRITION))
        val prefs = MemoryHcPrefs()
        val ex = HealthConnectExporter(gw, prefs, Source(), MutableClock(now), { zone })
        ex.setEnabled(setOf(HcType.WEIGHT, HcType.NUTRITION))
        ex.export()
        ex.pause()
        assertTrue(gw.store.isNotEmpty())
        ex.forgetEverything()
        assertTrue(gw.store.isEmpty())
        assertEquals(setOf(WeightRecord::class, NutritionRecord::class), gw.deletedAll.toSet())
        assertEquals(HcPrefs(), prefs.values.first())
        // Health Connect missing: the switches are still forgotten, without a crash.
        val gone = FakeGateway(availability = HcAvailability.UNSUPPORTED)
        val p2 = MemoryHcPrefs(HcPrefs(enabled = setOf(HcType.WEIGHT)))
        HealthConnectExporter(gone, p2, Source(), MutableClock(now), { zone }).forgetEverything()
        assertEquals(HcPrefs(), p2.values.first())
    }
}
