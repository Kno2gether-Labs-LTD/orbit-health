package dev.avijit.orbithealth.healthconnect

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.WeightRecord
import kotlin.reflect.KClass

/** Where a type's data comes from, for grouping the switches. */
enum class HcGroup(val label: String) { SCALE("From your scale"), FOOD("From your food log"), RING("From your ring"), TREADMILL("From your treadmill") }

/**
 * Every kind of data Orbit Health can write to Health Connect, each behind its own switch (all off until the user turns
 * them on; the permission is asked for at that moment). Reading other apps' data is separate: HcReadType.
 *
 * Never written, by design: blood pressure (the ring only estimates it, and Health Connect has no "estimate" flag, so
 * other apps would show it as a real reading), stress, and sleep the phone estimated when the ring recorded none.
 */
enum class HcType(val key: String, val label: String, val caption: String, val group: HcGroup, val record: KClass<out Record>) {
    WEIGHT("weight", "Weight", "Every weigh-in", HcGroup.SCALE, WeightRecord::class),
    BODY_FAT("body_fat", "Body fat", "Weigh-ins that measured impedance", HcGroup.SCALE, BodyFatRecord::class),
    LEAN_MASS("lean_mass", "Lean body mass", "Fat-free mass from the same weigh-ins", HcGroup.SCALE, LeanBodyMassRecord::class),
    BMR("bmr", "Basal metabolic rate", "Estimated from each weigh-in", HcGroup.SCALE, BasalMetabolicRateRecord::class),
    NUTRITION("nutrition", "Meals", "Each food you log, with kcal and macros", HcGroup.FOOD, NutritionRecord::class),
    HYDRATION("hydration", "Water", "Glasses of water you log", HcGroup.FOOD, HydrationRecord::class),
    SLEEP("sleep", "Sleep", "Nights your ring recorded, with stages", HcGroup.RING, SleepSessionRecord::class),
    HEART_RATE("heart_rate", "Heart rate", "Your ring's readings", HcGroup.RING, HeartRateRecord::class),
    SPO2("spo2", "Blood oxygen (SpO₂)", "Your ring's readings", HcGroup.RING, OxygenSaturationRecord::class),
    TREADMILL_WALKS("treadmill", "Treadmill walks", "Each desk walk and guided walk, as an exercise session", HcGroup.TREADMILL, ExerciseSessionRecord::class),
    TREADMILL_DISTANCE("treadmill_distance", "Walk distance", "From the treadmill, or worked out from its speed", HcGroup.TREADMILL, DistanceRecord::class),
    TREADMILL_STEPS("treadmill_steps", "Walk steps", "From the treadmill, or estimated from your height", HcGroup.TREADMILL, StepsRecord::class),
    TREADMILL_ENERGY("treadmill_energy", "Walk active energy", "From the treadmill, or estimated from your weight", HcGroup.TREADMILL, ActiveCaloriesBurnedRecord::class),
    ;

    /** The Health Connect write permission for this type (also declared in the manifest). */
    val permission: String get() = HealthPermission.getWritePermission(record)

    companion object {
        fun fromKey(key: String): HcType? = entries.firstOrNull { it.key == key }

        /** What Setup offers first: the core of a weigh-in and the food log. */
        val RECOMMENDED: Set<HcType> = setOf(WEIGHT, BODY_FAT, NUTRITION)
    }
}

/**
 * clientRecordIds: one per Orbit row, so writing again updates the record instead of adding a second one, and a
 * deletion on the phone can remove exactly its copy. Weigh-ins and food use the row's uid; ring data its own time key.
 */
object HcIds {
    fun weight(uid: String) = "orbit.weight.$uid"
    fun bodyFat(uid: String) = "orbit.bodyfat.$uid"
    fun leanMass(uid: String) = "orbit.lbm.$uid"
    fun bmr(uid: String) = "orbit.bmr.$uid"
    fun food(uid: String) = "orbit.food.$uid"
    fun water(uid: String) = "orbit.water.$uid"
    fun sleep(startMs: Long) = "orbit.sleep.$startMs"
    fun heartRateHour(hourStartMs: Long) = "orbit.hr.$hourStartMs"
    fun spo2(epochMs: Long) = "orbit.spo2.$epochMs"
    fun walk(uid: String) = "orbit.walk.$uid"
    fun walkDistance(uid: String) = "orbit.walkdist.$uid"
    fun walkSteps(uid: String) = "orbit.walksteps.$uid"
    fun walkEnergy(uid: String) = "orbit.walkkcal.$uid"

    /** Every record a deleted weigh-in may have written. */
    fun forWeighIn(uid: String): Map<HcType, String> =
        mapOf(HcType.WEIGHT to weight(uid), HcType.BODY_FAT to bodyFat(uid), HcType.LEAN_MASS to leanMass(uid), HcType.BMR to bmr(uid))

    /** Every record a deleted food-log row may have written (a meal or a glass of water). */
    fun forFood(uid: String): Map<HcType, String> = mapOf(HcType.NUTRITION to food(uid), HcType.HYDRATION to water(uid))
}
