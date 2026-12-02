package dev.avijit.orbithealth.healthconnect

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.units.Length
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
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Power
import androidx.health.connect.client.units.Volume
import dev.avijit.orbithealth.data.BodyMeasurementEntity
import dev.avijit.orbithealth.data.FoodEntryEntity
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SleepSession
import dev.avijit.orbithealth.ring.SleepStage
import dev.avijit.orbithealth.scale.BodyCompositionModel
import dev.avijit.orbithealth.scale.OpenBiaModel
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** One Health Connect record and the switch it belongs to. */
data class HcRecord(val type: HcType, val record: Record)

/**
 * Orbit rows → Health Connect records, for the [types] the user switched on. Pure (no Android calls), so it is
 * unit-tested. Every record carries a clientRecordId from [HcIds] and the export's [version] (the export time, so a
 * re-run with changed values, e.g. after a profile edit, replaces the earlier copy).
 *
 * - Weigh-ins: weight always; body fat and lean body mass only when the scale measured impedance (a BMI-only estimate is
 *   an equation, not a measurement); BMR from the profile's equation. Scale data is "automatically recorded" by a scale.
 * - Food log: each meal row as a nutrition record (kcal, protein, carbs, fat, name, meal); water rows as hydration.
 *   Manual entries.
 * - Ring: sleep sessions with stages, heart rate grouped into one series record per hour, and SpO₂ readings.
 *   Blood pressure and stress are never mapped, and nothing estimated by the phone (sleep estimates) is passed in.
 */
class HealthConnectMapper(
    private val zone: ZoneId,
    private val version: Long,
    private val model: BodyCompositionModel = OpenBiaModel,
) {
    private fun offset(at: Instant): ZoneOffset = zone.rules.getOffset(at)

    private fun scale(id: String) = Metadata.autoRecorded(Device(type = Device.TYPE_SCALE), id, version)
    private fun ring(id: String) = Metadata.autoRecorded(Device(type = Device.TYPE_RING), id, version)
    private fun manual(id: String) = Metadata.manualEntry(id, version)

    fun weighIns(rows: List<BodyMeasurementEntity>, profile: BodyProfile?, types: Set<HcType>): List<HcRecord> {
        if (types.none { it.group == HcGroup.SCALE }) return emptyList()
        val out = ArrayList<HcRecord>()
        for (m in rows) {
            // Never someone else's, and never the developer seeder's synthetic weigh-ins.
            if (m.uid.isEmpty() || m.memberId != null || m.weightKg !in 2.0..300.0) continue
            if (m.deviceId == dev.avijit.orbithealth.devtools.SampleDataSeeder.FAKE_SCALE_ID) continue
            val at = Instant.ofEpochMilli(m.timestampMs)
            val off = offset(at)
            if (HcType.WEIGHT in types) out += HcRecord(HcType.WEIGHT, WeightRecord(at, off, Mass.kilograms(m.weightKg), scale(HcIds.weight(m.uid))))
            val c = profile?.let { p -> runCatching { model.estimate(p.input(m.weightKg, m.impedanceOhm, at.atZone(zone).toLocalDate())) }.getOrNull() }
                ?: continue
            if (c.usedImpedance) {
                if (HcType.BODY_FAT in types) {
                    out += HcRecord(HcType.BODY_FAT, BodyFatRecord(at, off, Percentage(c.fatPct.value.coerceIn(0.0, 100.0)), scale(HcIds.bodyFat(m.uid))))
                }
                if (HcType.LEAN_MASS in types) {
                    out += HcRecord(HcType.LEAN_MASS, LeanBodyMassRecord(at, off, Mass.kilograms(c.fatFreeMassKg.value.coerceIn(0.0, 1000.0)), scale(HcIds.leanMass(m.uid))))
                }
            }
            if (HcType.BMR in types && c.bmrKcal.value in 1.0..10_000.0) {
                out += HcRecord(HcType.BMR, BasalMetabolicRateRecord(at, off, Power.kilocaloriesPerDay(c.bmrKcal.value), scale(HcIds.bmr(m.uid))))
            }
        }
        return out
    }

    fun food(rows: List<FoodEntryEntity>, types: Set<HcType>): List<HcRecord> {
        val out = ArrayList<HcRecord>()
        for (e in rows) {
            if (e.uid.isEmpty()) continue
            val start = Instant.ofEpochMilli(e.atMs)
            val end = start.plus(ENTRY_SPAN)
            if (e.meal == "WATER") {
                val ml = e.waterMl ?: continue
                if (HcType.HYDRATION in types && ml in 1..5000) {
                    out += HcRecord(HcType.HYDRATION, HydrationRecord(start, offset(start), end, offset(end), Volume.milliliters(ml.toDouble()), manual(HcIds.water(e.uid))))
                }
                continue
            }
            if (HcType.NUTRITION !in types) continue
            out += HcRecord(
                HcType.NUTRITION,
                NutritionRecord(
                    startTime = start, startZoneOffset = offset(start), endTime = end, endZoneOffset = offset(end),
                    metadata = manual(HcIds.food(e.uid)),
                    energy = e.kcal?.takeIf { it in 0..10_000 }?.let { Energy.kilocalories(it.toDouble()) },
                    protein = e.proteinG?.grams(),
                    totalCarbohydrate = e.carbsG?.grams(),
                    totalFat = e.fatG?.grams(),
                    name = e.name.trim().take(MAX_NAME).ifEmpty { null },
                    mealType = mealType(e.meal),
                ),
            )
        }
        return out
    }

    fun sleep(sessions: List<SleepSession>, types: Set<HcType>): List<HcRecord> {
        if (HcType.SLEEP !in types) return emptyList()
        return sessions.filter { it.end.isAfter(it.start) }.map { s ->
            HcRecord(
                HcType.SLEEP,
                SleepSessionRecord(
                    startTime = s.start, startZoneOffset = offset(s.start), endTime = s.end, endZoneOffset = offset(s.end),
                    metadata = ring(HcIds.sleep(s.start.toEpochMilli())), stages = stages(s),
                ),
            )
        }
    }

    /**
     * Heart rate as one series per clock hour (so later readings in the same hour update that hour's record). Pass
     * every reading of each hour: a record rewritten from part of an hour would replace the whole hour with that part.
     */
    fun heartRate(samples: List<Sample>, types: Set<HcType>): List<HcRecord> {
        if (HcType.HEART_RATE !in types) return emptyList()
        return samples.filter { it.metric == Metric.HEART_RATE && it.value in 1.0..300.0 }
            .groupBy { it.time.toEpochMilli() / HOUR_MS }.toSortedMap().map { (hour, list) ->
                val sorted = list.sortedBy { it.time }.distinctBy { it.time }
                val start = sorted.first().time
                val end = sorted.last().time.plusSeconds(1)
                HcRecord(
                    HcType.HEART_RATE,
                    HeartRateRecord(
                        start, offset(start), end, offset(end),
                        sorted.map { HeartRateRecord.Sample(it.time, Math.round(it.value)) }, ring(HcIds.heartRateHour(hour * HOUR_MS)),
                    ),
                )
            }
    }

    fun spo2(samples: List<Sample>, types: Set<HcType>): List<HcRecord> {
        if (HcType.SPO2 !in types) return emptyList()
        return samples.filter { it.metric == Metric.SPO2 && it.value in 50.0..100.0 }.distinctBy { it.time }.map {
            HcRecord(HcType.SPO2, OxygenSaturationRecord(it.time, offset(it.time), Percentage(it.value), ring(HcIds.spo2(it.time.toEpochMilli()))))
        }
    }

    private fun stages(s: SleepSession): List<SleepSessionRecord.Stage> {
        val out = ArrayList<SleepSessionRecord.Stage>()
        var cursor = s.start
        for (seg in s.segments.sortedBy { it.start }) {
            val start = maxOf(seg.start, cursor, s.start)
            val end = minOf(seg.start.plusSeconds(seg.durationSec.toLong()), s.end)
            if (!end.isAfter(start)) continue
            out += SleepSessionRecord.Stage(start, end, stage(seg.stage))
            cursor = end
        }
        return out
    }

    private fun walked(id: String) = Metadata.activelyRecorded(Device(type = Device.TYPE_PHONE), id, version)

    /** A value Orbit worked out rather than the treadmill counting it: never presented as a recording. */
    private fun estimated(id: String) = Metadata.unknownRecordingMethod(id, version, Device(type = Device.TYPE_PHONE))

    /**
     * Finished treadmill sessions: an exercise session (walking, or treadmill running above 8 km/h), its distance,
     * steps and active energy. Health Connect has no "estimate" flag, so every record Orbit estimated (distance from
     * the belt speed, steps from height, energy from weight) carries the "unknown" recording method instead of
     * "actively recorded", whichever switches are on; the session's notes also name them. Active energy is only ever
     * the active figure (a console's gross count less the resting part), never gross energy.
     */
    fun treadmill(rows: List<dev.avijit.orbithealth.treadmill.CardioSummary>, types: Set<HcType>): List<HcRecord> {
        val out = ArrayList<HcRecord>()
        for (r in rows) {
            val end = Instant.ofEpochMilli(r.endedAtMs)
            val start = Instant.ofEpochMilli(r.startedAtMs ?: (r.endedAtMs - r.elapsedSec * 1000L))
            if (!end.isAfter(start) || r.elapsedSec <= 0) continue
            val so = offset(start); val eo = offset(end)
            if (HcType.TREADMILL_WALKS in types) {
                val estimated = listOfNotNull("steps" .takeIf { r.stepsEstimated && r.steps > 0 }, "energy".takeIf { r.kcalEstimated && r.kcal != null })
                out += HcRecord(
                    HcType.TREADMILL_WALKS,
                    ExerciseSessionRecord(
                        startTime = start, startZoneOffset = so, endTime = end, endZoneOffset = eo, metadata = walked(HcIds.walk(r.sessionUid)),
                        exerciseType = if (r.maxKmh >= 8.0) ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL else ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
                        title = (r.name ?: if (r.kind == "desk") "Desk walk" else "Treadmill walk").take(MAX_NAME),
                        notes = if (estimated.isEmpty()) "Recorded with Orbit Health." else "Recorded with Orbit Health. Estimated: ${estimated.joinToString(" and ")}.",
                    ),
                )
            }
            if (HcType.TREADMILL_DISTANCE in types && r.distanceM > 0) {
                val id = HcIds.walkDistance(r.sessionUid)
                out += HcRecord(HcType.TREADMILL_DISTANCE, DistanceRecord(start, so, end, eo, Length.meters(r.distanceM.toDouble()), if (r.distanceFromMachine) walked(id) else estimated(id)))
            }
            if (HcType.TREADMILL_STEPS in types && r.steps > 0) {
                val id = HcIds.walkSteps(r.sessionUid)
                out += HcRecord(HcType.TREADMILL_STEPS, StepsRecord(start, so, end, eo, r.steps.toLong(), if (r.stepsEstimated) estimated(id) else walked(id)))
            }
            // Active only: a console's gross figure (r.kcal) is never exported as active calories.
            val active = r.activeKcal
            if (HcType.TREADMILL_ENERGY in types && active != null && active > 0) {
                val id = HcIds.walkEnergy(r.sessionUid)
                // Always partly worked out: ACSM from weight, or the console's gross less an estimated resting part.
                out += HcRecord(HcType.TREADMILL_ENERGY, ActiveCaloriesBurnedRecord(start, so, end, eo, Energy.kilocalories(active.toDouble()), estimated(id)))
            }
        }
        return out
    }

    private fun Double.grams(): Mass? = takeIf { it.isFinite() && it in 0.0..1000.0 }?.let { Mass.grams(it) }

    companion object {
        /** A food-log row is a moment; Health Connect needs a span. */
        val ENTRY_SPAN: Duration = Duration.ofMinutes(1)
        const val HOUR_MS = 3_600_000L
        const val MAX_NAME = 100

        fun stage(s: SleepStage): Int = when (s) {
            SleepStage.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
            SleepStage.REM -> SleepSessionRecord.STAGE_TYPE_REM
            SleepStage.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
            SleepStage.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
        }

        fun mealType(meal: String): Int = when (meal) {
            "BREAKFAST" -> MealType.MEAL_TYPE_BREAKFAST
            "LUNCH" -> MealType.MEAL_TYPE_LUNCH
            "DINNER" -> MealType.MEAL_TYPE_DINNER
            "SNACK" -> MealType.MEAL_TYPE_SNACK
            else -> MealType.MEAL_TYPE_UNKNOWN
        }
    }
}
