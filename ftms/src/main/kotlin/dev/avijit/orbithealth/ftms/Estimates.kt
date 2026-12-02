package dev.avijit.orbithealth.ftms

enum class BodySex { MALE, FEMALE }

/** What the estimates need about the user; any part may be unknown. */
data class BodyStats(val weightKg: Double?, val heightCm: Double?, val sex: BodySex?)

/**
 * ACSM metabolic equations for treadmill walking and running (gross: they include the resting 3.5 ml/kg/min).
 * Below [RUNNING_KMH] walking is assumed: VO2 = 0.1 v + 1.8 v g + 3.5; above, running: VO2 = 0.2 v + 0.9 v g + 3.5,
 * with v in m/min and g the grade as a fraction (downhill counted as level). About 5 kcal per litre of oxygen.
 * An estimate, labelled as such wherever it is shown.
 */
object Acsm {
    const val RUNNING_KMH = 8.0
    private const val REST = 3.5
    private const val KCAL_PER_L = 5.0

    fun kcalPerMinute(speedKmh: Double, gradePct: Double, weightKg: Double): Double = kcal(speedKmh, gradePct, weightKg, REST)

    /** Without the resting part: what Health Connect calls active calories. */
    fun activeKcalPerMinute(speedKmh: Double, gradePct: Double, weightKg: Double): Double = kcal(speedKmh, gradePct, weightKg, 0.0)

    /** The resting part alone (3.5 ml/kg/min). */
    fun restingKcalPerMinute(weightKg: Double): Double = if (weightKg > 0 && weightKg.isFinite()) REST * weightKg / 1000.0 * KCAL_PER_L else 0.0

    private fun kcal(speedKmh: Double, gradePct: Double, weightKg: Double, rest: Double): Double {
        if (speedKmh <= 0.0 || weightKg <= 0.0 || !speedKmh.isFinite() || !weightKg.isFinite()) return 0.0
        val v = speedKmh * 1000.0 / 60.0
        val g = (if (gradePct.isFinite()) gradePct else 0.0).coerceAtLeast(0.0) / 100.0
        val vo2 = if (speedKmh < RUNNING_KMH) 0.1 * v + 1.8 * v * g + rest else 0.2 * v + 0.9 * v * g + rest
        return vo2 * weightKg / 1000.0 * KCAL_PER_L
    }
}

/**
 * Step length from height: 0.415 (men), 0.413 (women) or 0.414 of height when brisk walking; shorter at slow desk
 * speeds (a factor rising from 0.6 to 1 between about 0.5 and 5 km/h); 0.65 of height when running. An estimate.
 */
object Stride {
    const val DEFAULT_HEIGHT_CM = 170.0

    fun stepLengthM(heightCm: Double?, sex: BodySex?, speedKmh: Double): Double {
        val h = (heightCm?.takeIf { it in 100.0..250.0 } ?: DEFAULT_HEIGHT_CM) / 100.0
        if (speedKmh >= Acsm.RUNNING_KMH) return 0.65 * h
        val ratio = when (sex) { BodySex.MALE -> 0.415; BodySex.FEMALE -> 0.413; null -> 0.414 }
        val slow = (0.55 + 0.09 * speedKmh).coerceIn(0.6, 1.0)
        return ratio * h * slow
    }
}
