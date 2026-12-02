package dev.avijit.orbithealth.ftms

import kotlin.math.floor
import kotlin.math.roundToLong

/** Fitness Machine Features, first u32 (FINDINGS §2.2). */
enum class MachineFeature(val bit: Int) {
    AVERAGE_SPEED(0), CADENCE(1), TOTAL_DISTANCE(2), INCLINATION(3), ELEVATION_GAIN(4), PACE(5), STEP_COUNT(6),
    RESISTANCE_LEVEL(7), STRIDE_COUNT(8), EXPENDED_ENERGY(9), HEART_RATE(10), METABOLIC_EQUIVALENT(11),
    ELAPSED_TIME(12), REMAINING_TIME(13), POWER(14), FORCE_ON_BELT(15), USER_DATA_RETENTION(16),
}

/** Target Setting Features, second u32. */
enum class TargetSetting(val bit: Int) {
    SPEED(0), INCLINE(1), RESISTANCE(2), POWER(3), HEART_RATE(4), EXPENDED_ENERGY(5), STEPS(6), STRIDES(7),
    DISTANCE(8), TRAINING_TIME(9),
}

/** Fitness Machine Feature 0x2ACC. */
data class FtmsFeatures(val machine: Set<MachineFeature>, val targets: Set<TargetSetting>) {
    val canSetSpeed: Boolean get() = TargetSetting.SPEED in targets

    companion object {
        fun parse(bytes: ByteArray): FtmsFeatures? {
            if (bytes.size < 8) return null
            fun u32(at: Int) = (0 until 4).fold(0L) { acc, i -> acc or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }
            val m = u32(0); val t = u32(4)
            return FtmsFeatures(
                MachineFeature.entries.filter { (m shr it.bit) and 1L == 1L }.toSet(),
                TargetSetting.entries.filter { (t shr it.bit) and 1L == 1L }.toSet(),
            )
        }
    }
}

/** Supported Speed Range 0x2AD4, in km/h. */
data class SpeedRange(val minKmh: Double, val maxKmh: Double, val stepKmh: Double) {
    /**
     * [kmh] within the machine's range and under [cap] (the user's top speed; never below the machine's minimum),
     * on the machine's step from [minKmh]. A step that would round above the limit rounds down instead.
     */
    fun clamp(kmh: Double, cap: Double? = null): Double {
        val upper = (cap?.takeIf { it.isFinite() } ?: maxKmh).coerceAtMost(maxKmh).coerceAtLeast(minKmh)
        val v = if (kmh.isNaN()) minKmh else kmh.coerceIn(minKmh, upper)
        if (stepKmh <= 0.0) return round2(v)
        val steps = (v - minKmh) / stepKmh
        var snapped = minKmh + Math.round(steps) * stepKmh
        if (snapped > upper + EPS) snapped = minKmh + floor(steps + EPS) * stepKmh
        return round2(snapped.coerceIn(minKmh, upper))
    }

    /**
     * A range a real treadmill could report: 0 ≤ min ≤ [MAX_PLAUSIBLE_MIN_KMH], min < max ≤ [MAX_PLAUSIBLE_KMH], a
     * step no larger than the span. A machine reporting anything else (a faulty or spoofed device, or one whose
     * slowest speed would already be a run) is treated as a walking pad instead.
     */
    val isPlausible: Boolean get() =
        minKmh.isFinite() && maxKmh.isFinite() && stepKmh.isFinite() && minKmh >= 0.0 && minKmh <= MAX_PLAUSIBLE_MIN_KMH &&
            maxKmh > minKmh && maxKmh <= MAX_PLAUSIBLE_KMH && stepKmh >= 0.0 && stepKmh <= maxKmh - minKmh

    companion object {
        /** No consumer treadmill goes faster; a reported maximum above this is rejected. */
        const val MAX_PLAUSIBLE_KMH = 25.0
        /** A treadmill's slowest speed is a walk: a reported minimum above this is rejected. */
        const val MAX_PLAUSIBLE_MIN_KMH = 3.0
        private const val EPS = 1e-6
        private fun round2(v: Double) = (v * 100).roundToLong() / 100.0

        fun parse(bytes: ByteArray): SpeedRange? {
            val r = LeReader(bytes)
            val min = r.u16() ?: return null
            val max = r.u16() ?: return null
            val step = r.u16() ?: return null
            return SpeedRange(min / 100.0, max / 100.0, step / 100.0)
        }
    }
}

/** Supported Inclination Range 0x2AD5, in percent. */
data class InclineRange(val minPct: Double, val maxPct: Double, val stepPct: Double) {
    /** Incline can be set (the UI shows it only then; the walking pad's 0..0 range hides it). */
    val adjustable: Boolean get() = maxPct > minPct

    companion object {
        fun parse(bytes: ByteArray): InclineRange? {
            val r = LeReader(bytes)
            val min = r.s16() ?: return null
            val max = r.s16() ?: return null
            val step = r.u16() ?: return null
            return InclineRange(min / 10.0, max / 10.0, step / 10.0)
        }
    }
}

/** Supported Heart Rate Range 0x2AD7, in bpm. */
data class HeartRateRange(val min: Int, val max: Int, val step: Int) {
    companion object {
        fun parse(bytes: ByteArray): HeartRateRange? {
            val r = LeReader(bytes)
            return HeartRateRange(r.u8() ?: return null, r.u8() ?: return null, r.u8() ?: return null)
        }
    }
}

/** The advert's FTMS service data: flags u8, then the Fitness Machine Type u16. */
object FtmsAdvertisement {
    fun machineKinds(serviceData: ByteArray?): Set<MachineKind>? {
        if (serviceData == null || serviceData.size < 3) return null
        val type = (serviceData[1].toInt() and 0xFF) or ((serviceData[2].toInt() and 0xFF) shl 8)
        return MachineKind.entries.filter { (type shr it.advertBit) and 1 == 1 }.toSet()
    }

    /**
     * Whether an 0x1826 advert may be a treadmill: no (or short) service data counts as one, as in the vendor app
     * (the walking pad sends none); a type that names other machines only does not.
     */
    fun mayBeTreadmill(serviceData: ByteArray?): Boolean {
        val kinds = machineKinds(serviceData) ?: return true
        return kinds.isEmpty() || MachineKind.TREADMILL in kinds
    }
}
