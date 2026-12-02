package dev.avijit.orbithealth.bleprofiles

import java.time.LocalDateTime

/** One Weight Measurement (0x2A9D), in kilograms whatever unit the scale used ([lb] keeps an imperial reading as sent). */
data class WeightMeasurement(
    val kg: Double,
    val lb: Double?,
    val at: LocalDateTime?,
    val userId: Int?,
    val bmi: Double?,
    val heightM: Double?,
)

/** The Weight Scale service (0x181D): weight in 5 g (SI) or 0.01 lb (imperial) steps, with optional time, user and BMI. */
object WeightScaleProfile {
    const val SERVICE = "181d"
    const val MEASUREMENT = "2a9d"
    const val KG_PER_LB = 0.45359237
    private const val INCH_M = 0.0254

    /** Parses a measurement; null when truncated or "measurement unsuccessful" (0xFFFF). */
    fun parse(value: ByteArray): WeightMeasurement? {
        val r = Reader(value)
        val flags = r.u8() ?: return null
        val imperial = flags and 0x01 != 0
        val raw = r.u16() ?: return null
        if (raw == 0xFFFF) return null
        val at = if (flags and 0x02 != 0) (r.dateTime() ?: return null).at else null
        val user = if (flags and 0x04 != 0) (r.u8() ?: return null).takeIf { it != 0xFF } else null
        var bmi: Double? = null
        var height: Double? = null
        if (flags and 0x08 != 0) {
            bmi = (r.u16() ?: return null) * 0.1
            val h = r.u16() ?: return null
            height = if (imperial) h * 0.1 * INCH_M else h * 0.001
        }
        val lb = if (imperial) raw * 0.01 else null
        val kg = if (imperial) raw * 0.01 * KG_PER_LB else raw * 0.005
        if (kg <= 0.0) return null
        return WeightMeasurement(kg, lb, at, user, bmi, height)
    }
}
