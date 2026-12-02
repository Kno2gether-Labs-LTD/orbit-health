package dev.avijit.orbithealth.qn

import java.time.Instant

/** A decoded scale-to-app QN frame. Byte offsets count from the frame's first byte (the command). */
sealed interface MessageQn {
    /** 0x12: the protocol byte at 2 (echoed in every app frame); byte 10 bit 0 picks the weight divisor (100, else 10). */
    data class ScaleInfo(val protocol: Int, val divisor: Int) : MessageQn

    /**
     * 0x10: weight 3–4 (u16 big-endian) ÷ divisor; state at 5 (0 live, 1 or 2 final); impedances at 6–7 and 8–9
     * (0 or 60000+ mean none); heart rate at 10 when the frame is long enough.
     */
    data class Measurement(val kg: Double, val state: Int, val impedance1: Int?, val impedance2: Int?, val heartRate: Int?) : MessageQn {
        val final: Boolean get() = state == 1 || state == 2
        /** The impedance to use: the first one, else the second. */
        val impedanceOhm: Int? get() = impedance1 ?: impedance2
    }

    /** 0x21: the scale took the time; the app then asks for stored records (0x22). */
    data object TimeAck : MessageQn

    /**
     * 0x23: one stored record, [index] of [total] (1-based; the last has index == total). Time at 5–8 (u32
     * little-endian seconds since 2000-01-01 UTC), weight 9–10, impedances 11–12 and 13–14.
     */
    data class Stored(val index: Int, val total: Int, val at: Instant, val kg: Double, val impedance1: Int?, val impedance2: Int?) : MessageQn {
        val last: Boolean get() = index >= total
        val impedanceOhm: Int? get() = impedance1 ?: impedance2
    }

    /** A valid frame this decoder doesn't read. */
    data class Other(val cmd: Int) : MessageQn
}

object DecoderQn {
    /** 2000-01-01T00:00:00Z: the scale's clock counts seconds from here. */
    const val EPOCH_2000 = 946_684_800L

    /** Impedance values at or above this mean "not measured". */
    const val NO_IMPEDANCE = 60_000

    /** The weight divisor before the scale says otherwise (byte 10 bit 0 of 0x12). */
    const val DEFAULT_DIVISOR = 100

    /**
     * Decodes one whole frame with the session's weight [divisor]; null when it is malformed (bad length or checksum)
     * or too short for its kind.
     */
    fun decode(frame: ByteArray, divisor: Int = DEFAULT_DIVISOR): MessageQn? {
        if (!FrameQn.isValid(frame)) return null
        val n = frame.size
        return when (val cmd = FrameQn.command(frame)) {
            FrameQn.CMD_SCALE_INFO -> if (n < 12) null else
                MessageQn.ScaleInfo(FrameQn.protocol(frame), if (frame.u8(10) and 1 == 1) 100 else 10)
            FrameQn.CMD_MEASUREMENT -> if (n < 11) null else MessageQn.Measurement(
                kg = frame.u16be(3).toDouble() / divisor,
                state = frame.u8(5),
                impedance1 = ohms(frame.u16be(6)),
                impedance2 = ohms(frame.u16be(8)),
                heartRate = if (n >= 12) frame.u8(10).takeIf { it in 30..220 } else null,
            )
            FrameQn.CMD_TIME_ACK -> MessageQn.TimeAck
            FrameQn.CMD_STORED -> if (n < 16) null else MessageQn.Stored(
                index = frame.u8(3),
                total = frame.u8(4),
                at = Instant.ofEpochSecond(EPOCH_2000 + frame.u32le(5)),
                kg = frame.u16be(9).toDouble() / divisor,
                impedance1 = ohms(frame.u16be(11)),
                impedance2 = ohms(frame.u16be(13)),
            )
            else -> MessageQn.Other(cmd)
        }
    }

    private fun ohms(raw: Int): Int? = raw.takeIf { it in 1 until NO_IMPEDANCE }
}
