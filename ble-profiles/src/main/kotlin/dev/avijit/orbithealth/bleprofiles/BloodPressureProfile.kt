package dev.avijit.orbithealth.bleprofiles

import java.time.LocalDateTime

/** One Blood Pressure Measurement (0x2A35), in mmHg whatever unit the cuff used. A cuff reading, not a diagnosis. */
data class BloodPressureMeasurement(
    val systolicMmHg: Double,
    val diastolicMmHg: Double,
    val meanArterialMmHg: Double?,
    val at: LocalDateTime?,
    val pulseBpm: Double?,
    val userId: Int?,
    /** The cuff's measurement-status bits (body movement, cuff fit, irregular pulse, ...), when sent. */
    val status: Int?,
)

/** The Blood Pressure service (0x1810): SFLOAT systolic, diastolic and mean pressure in mmHg or kPa, then options. */
object BloodPressureProfile {
    const val SERVICE = "1810"
    const val MEASUREMENT = "2a35"
    const val MMHG_PER_KPA = 7.500615613

    /** Parses a measurement; null when truncated or systolic / diastolic are not numbers. */
    fun parse(value: ByteArray): BloodPressureMeasurement? {
        val r = Reader(value)
        val flags = r.u8() ?: return null
        val scale = if (flags and 0x01 != 0) MMHG_PER_KPA else 1.0
        val sys = (r.sfloat() ?: return null).value ?: return null
        val dia = (r.sfloat() ?: return null).value ?: return null
        val map = (r.sfloat() ?: return null).value
        val at = if (flags and 0x02 != 0) (r.dateTime() ?: return null).at else null
        val pulse = if (flags and 0x04 != 0) (r.sfloat() ?: return null).value else null
        val user = if (flags and 0x08 != 0) (r.u8() ?: return null).takeIf { it != 0xFF } else null
        val status = if (flags and 0x10 != 0) (r.u16() ?: return null) else null
        if (sys <= 0 || dia <= 0) return null
        return BloodPressureMeasurement(sys * scale, dia * scale, map?.times(scale), at, pulse, user, status)
    }
}
