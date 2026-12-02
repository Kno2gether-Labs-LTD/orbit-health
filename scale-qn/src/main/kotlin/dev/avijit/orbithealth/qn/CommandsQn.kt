package dev.avijit.orbithealth.qn

import dev.avijit.orbithealth.ring.Sex
import java.time.Instant
import java.time.LocalDate
import java.time.Period

/**
 * The frames the app sends to a QN scale, and the only ones it may: user and unit (0x13), time (0x20), the request for
 * stored records (0x22) and the ack of a final weight (0x1F). Everything else, above all 0x1A, 0x1C, 0x41 (writes the
 * model id) and any firmware update, is refused by [QnWriteAllowlist], which every write goes through.
 */
object CommandsQn {
    const val UNIT_KG = 1
    /** The fixed second byte of 0x13, as the vendor SDK sends it. */
    const val USER_MARKER = 0x10
    /** The 0x1F payload: acks a final weight. */
    const val FINAL_ACK = 0x10

    /**
     * 0x13: `[unit] [0x10] [height cm] [age] [sex]`, unit 1 = kg, sex 1 = male, 0 = female (unspecified is sent as
     * male, as the vendor app does for anything but female). Height and age are clamped to one byte's sane range.
     */
    fun userAndUnit(protocol: Int, sex: Sex, heightCm: Double, birthDate: LocalDate, today: LocalDate): ByteArray {
        val height = heightCm.toInt().coerceIn(90, 250)
        val age = Period.between(birthDate, today).years.coerceIn(10, 100)
        val male = if (sex == Sex.FEMALE) 0 else 1
        return FrameQn.build(FrameQn.CMD_USER_UNIT, protocol, byteArrayOf(UNIT_KG.toByte(), USER_MARKER.toByte(), height.toByte(), age.toByte(), male.toByte()))
    }

    /** 0x20: the time as u32 little-endian seconds since 2000-01-01 UTC. */
    fun time(protocol: Int, now: Instant): ByteArray {
        val s = (now.epochSecond - DecoderQn.EPOCH_2000).coerceAtLeast(0)
        return FrameQn.build(FrameQn.CMD_TIME, protocol, ByteArray(4) { (s shr (8 * it)).toByte() })
    }

    /** 0x22: asks the scale for the records it kept offline (sent after its 0x21 time ack). */
    fun requestStored(protocol: Int): ByteArray = FrameQn.build(FrameQn.CMD_REQUEST_STORED, protocol, ByteArray(0))

    /** 0x1F 10: acks the final weight so the scale stops repeating it. */
    fun finalAck(protocol: Int): ByteArray = FrameQn.build(FrameQn.CMD_FINAL_ACK, protocol, byteArrayOf(FINAL_ACK.toByte()))
}

/**
 * The hard gate on every write to a QN scale. A frame passes only when it is well formed, at most 20 bytes, and one of:
 * 0x13 (5-byte payload: unit 1/2/8/16 then 0x10), 0x20 (time, 4), 0x22 (no payload) or 0x1F (one byte, 0x10).
 * 0x1A, 0x1C, 0x41 and every firmware frame are refused, whatever their payload.
 */
object QnWriteAllowlist {
    private val units = setOf(1, 2, 8, 16)

    /** The commands that can ever be written. */
    val commands: Set<Int> = setOf(FrameQn.CMD_USER_UNIT, FrameQn.CMD_TIME, FrameQn.CMD_REQUEST_STORED, FrameQn.CMD_FINAL_ACK)

    fun isAllowed(frame: ByteArray): Boolean {
        if (frame.size > FrameQn.MAX_LEN || !FrameQn.isValid(frame)) return false
        val p = FrameQn.payload(frame)
        return when (FrameQn.command(frame)) {
            FrameQn.CMD_USER_UNIT -> p.size == 5 && p.u8(0) in units && p.u8(1) == CommandsQn.USER_MARKER && p.u8(4) in 0..1
            FrameQn.CMD_TIME -> p.size == 4
            FrameQn.CMD_REQUEST_STORED -> p.isEmpty()
            FrameQn.CMD_FINAL_ACK -> p.size == 1 && p.u8(0) == CommandsQn.FINAL_ACK
            else -> false
        }
    }

    /** Throws [RefusedQnWrite] unless [frame] [isAllowed]. */
    fun require(frame: ByteArray) {
        if (!isAllowed(frame)) throw RefusedQnWrite(frame)
    }
}

/** A write the driver refused to send (never reaches the scale). */
class RefusedQnWrite(frame: ByteArray) : IllegalArgumentException("Refused to write ${frame.toQnHex()} to the scale")
