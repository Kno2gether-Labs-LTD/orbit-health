package dev.avijit.orbithealth.bleprofiles

import java.time.LocalDateTime

/** Little-endian reads over a characteristic value; every read is bounds-checked (null past the end). */
internal class Reader(private val b: ByteArray) {
    var pos = 0
        private set

    val remaining: Int get() = b.size - pos

    fun u8(): Int? = if (remaining < 1) null else (b[pos++].toInt() and 0xFF)

    fun u16(): Int? = if (remaining < 2) null else ((b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8)).also { pos += 2 }

    fun sfloat(): Sfloat.Value? = u16()?.let { Sfloat.Value(Sfloat.decode(it)) }

    /** The SIG Date Time (7 bytes); a zero year, month or day means unknown (null inside a present field). */
    fun dateTime(): DateTimeField? {
        if (remaining < 7) return null
        val year = u16()!!; val month = u8()!!; val day = u8()!!; val h = u8()!!; val m = u8()!!; val s = u8()!!
        val at = if (year == 0 || month == 0 || day == 0) null else runCatching { LocalDateTime.of(year, month, day, h, m, s) }.getOrNull()
        return DateTimeField(at)
    }
}

internal class DateTimeField(val at: LocalDateTime?)

/** IEEE-11073 16-bit SFLOAT: a 4-bit signed exponent (high nibble) and a 12-bit signed mantissa. */
object Sfloat {
    class Value(val value: Double?)

    /** [raw] as a number, or null for NaN, NRes, ±INFINITY and the reserved value. */
    fun decode(raw: Int): Double? {
        val r = raw and 0xFFFF
        if (r == 0x07FF || r == 0x0800 || r == 0x07FE || r == 0x0802 || r == 0x0801) return null
        var mantissa = r and 0x0FFF
        if (mantissa >= 0x0800) mantissa -= 0x1000
        var exponent = (r shr 12) and 0x0F
        if (exponent >= 0x08) exponent -= 0x10
        return mantissa * Math.pow(10.0, exponent.toDouble())
    }
}
