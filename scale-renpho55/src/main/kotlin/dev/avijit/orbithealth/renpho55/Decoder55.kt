package dev.avijit.orbithealth.renpho55

/** A decoded scale-to-app frame. Byte offsets below count from the frame's first byte (the 0x55). */
sealed interface Message55 {
    /** 0x14: status at 5 (0 unstable, 1 stable, 3 overweight; +16 in pregnancy mode), weight 6–9 ÷ 100, impedance 10–11. */
    data class Live(val status: Int, val kg: Double, val impedanceOhm: Int?) : Message55 {
        val stable: Boolean get() = status and 0x0F == 1
        val overweight: Boolean get() = status and 0x0F == 3
    }

    /** 0x18: data model at 6, slot 7, weight 8–11 ÷ 100, impedance 12–13, BMI×10 14–15, body fat×10 16–17. */
    data class Final(
        val dataModel: Int,
        val slot: Int,
        val kg: Double,
        val impedanceOhm: Int?,
        val bmi: Double?,
        val fatPct: Double?,
    ) : Message55

    /** 0x19: the 0x18 fields one byte later (slot 8, weight 9–12, …), and seconds since it was taken at 21–24. */
    data class Offline(
        val slot: Int,
        val kg: Double,
        val impedanceOhm: Int?,
        val bmi: Double?,
        val fatPct: Double?,
        val secondsAgo: Long?,
    ) : Message55

    /** 0x11: stored-record count at 8 and battery % at 10. */
    data class Status(val offlineRecords: Int?, val batteryPct: Int?) : Message55

    /** 0x10 unit, 0x16 user info, 0x17 setting: the scale's one-byte answer at 5. */
    data class Reply(val cmd: Int, val result: Int) : Message55

    /** A valid frame this decoder doesn't read. */
    data class Other(val cmd: Int) : Message55
}

object Decoder55 {
    /** Decodes one whole frame; null when it is malformed (bad header, length or checksum) or too short for its kind. */
    fun decode(frame: ByteArray): Message55? {
        if (!Frame55.isValid(frame)) return null
        val n = frame.size
        return when (val cmd = Frame55.command(frame)) {
            Frame55.CMD_LIVE -> if (n < 13) null else
                Message55.Live(frame.u8(5), frame.u32(6) / 100.0, ohms(frame.u16(10)))
            Frame55.CMD_FINAL -> if (n < 19) null else Message55.Final(
                dataModel = frame.u8(6), slot = frame.u8(7), kg = frame.u32(8) / 100.0, impedanceOhm = ohms(frame.u16(12)),
                bmi = tenths(frame.u16(14)), fatPct = tenths(frame.u16(16)),
            )
            Frame55.CMD_OFFLINE -> if (n < 20) null else Message55.Offline(
                slot = frame.u8(8), kg = frame.u32(9) / 100.0, impedanceOhm = ohms(frame.u16(13)),
                bmi = tenths(frame.u16(15)), fatPct = tenths(frame.u16(17)),
                secondsAgo = if (n >= 26) frame.u32(21) else null,
            )
            Frame55.CMD_STATUS -> Message55.Status(
                offlineRecords = if (n > 9) frame.u8(8) else null,
                batteryPct = if (n > 11) frame.u8(10).takeIf { it in 0..100 } else null,
            )
            Frame55.CMD_UNIT_REPLY, Frame55.CMD_USER_REPLY, Frame55.CMD_SETTING_REPLY ->
                if (n < 7) null else Message55.Reply(cmd, frame.u8(5))
            else -> Message55.Other(cmd)
        }
    }

    /** 0 means "no impedance measured"; 0xFFxx-range values are the scale's error markers. */
    private fun ohms(raw: Int): Int? = raw.takeIf { it in 1 until 60_000 }

    /** A ×10 value, or null when the scale sent 0 (it didn't compute one). */
    private fun tenths(raw: Int): Double? = raw.takeIf { it > 0 }?.let { it / 10.0 }
}
