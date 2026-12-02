package dev.avijit.orbithealth.bleprofiles

/**
 * One Heart Rate Measurement (0x2A37). [contact]: null when the strap can't tell, else whether it touches skin.
 * [energyKj]: cumulative energy expended when sent. [rrMs]: beat-to-beat intervals in milliseconds (1/1024 s on the wire).
 */
data class HeartRateMeasurement(val bpm: Int, val contact: Boolean?, val energyKj: Int?, val rrMs: List<Double>)

/** The Heart Rate service (0x180D), as any chest strap or arm band speaks it. */
object HeartRateProfile {
    const val SERVICE = "180d"
    const val MEASUREMENT = "2a37"

    /** Parses a measurement; null when it is truncated or carries no heart rate (0 bpm). */
    fun parse(value: ByteArray): HeartRateMeasurement? {
        val r = Reader(value)
        val flags = r.u8() ?: return null
        val bpm = (if (flags and 0x01 != 0) r.u16() else r.u8()) ?: return null
        val contact = if (flags and 0x04 != 0) flags and 0x02 != 0 else null
        val energy = if (flags and 0x08 != 0) (r.u16() ?: return null) else null
        val rr = ArrayList<Double>()
        if (flags and 0x10 != 0) while (r.remaining >= 2) rr += r.u16()!! * 1000.0 / 1024.0
        if (bpm !in 1..300) return null
        return HeartRateMeasurement(bpm, contact, energy, rr)
    }
}
