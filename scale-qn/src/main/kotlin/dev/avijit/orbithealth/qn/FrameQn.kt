package dev.avijit.orbithealth.qn

/**
 * The QN connected-scale frame: `[cmd] [total length] [protocol byte] [payload…] [checksum]`, where the total length
 * counts every byte including the checksum, the protocol byte is the one the scale announced in its 0x12 scale-info
 * frame (echoed back in every app frame), and the checksum is the low 8 bits of the sum of every byte before it.
 */
object FrameQn {
    /** cmd + length + protocol byte. */
    const val HEADER_LEN = 3
    /** Every QN frame fits in one 20-byte notification or write. */
    const val MAX_LEN = 20

    // scale → app
    const val CMD_MEASUREMENT = 0x10
    const val CMD_SCALE_INFO = 0x12
    const val CMD_TIME_ACK = 0x21
    const val CMD_STORED = 0x23

    // app → scale (the only ones the driver may send; see QnWriteAllowlist)
    const val CMD_USER_UNIT = 0x13
    const val CMD_FINAL_ACK = 0x1F
    const val CMD_TIME = 0x20
    const val CMD_REQUEST_STORED = 0x22

    // Never sent (listed so the tests can name them): 0x1A, 0x1C, 0x41 writes the model id.
    val NEVER: Set<Int> = setOf(0x1A, 0x1C, 0x41)

    /** Low 8 bits of the sum of the first [length] bytes. */
    fun checksum(bytes: ByteArray, length: Int = bytes.size): Int {
        var sum = 0
        for (i in 0 until length) sum += bytes[i].toInt() and 0xFF
        return sum and 0xFF
    }

    /** A complete frame. Not allowlisted: the driver sends only through [QnWriteAllowlist]. */
    fun build(cmd: Int, protocol: Int, payload: ByteArray): ByteArray {
        require(cmd in 0..0xFF && protocol in 0..0xFF) { "byte out of range" }
        val len = HEADER_LEN + payload.size + 1
        require(len <= 0xFF) { "payload too long" }
        val out = ByteArray(len)
        out[0] = cmd.toByte(); out[1] = len.toByte(); out[2] = protocol.toByte()
        payload.copyInto(out, HEADER_LEN)
        out[len - 1] = checksum(out, len - 1).toByte()
        return out
    }

    /** Whether [frame] is one well-formed frame: a length byte that matches its size and a correct checksum. */
    fun isValid(frame: ByteArray): Boolean {
        if (frame.size < HEADER_LEN + 1) return false
        if (frame.u8(1) != frame.size) return false
        return checksum(frame, frame.size - 1) == frame.u8(frame.size - 1)
    }

    fun command(frame: ByteArray): Int = frame.u8(0)
    fun protocol(frame: ByteArray): Int = frame.u8(2)

    /** The payload of a valid frame (after the protocol byte, before the checksum). */
    fun payload(frame: ByteArray): ByteArray = frame.copyOfRange(HEADER_LEN, frame.size - 1)
}

internal fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
internal fun ByteArray.u16be(i: Int): Int = (u8(i) shl 8) or u8(i + 1)
internal fun ByteArray.u32le(i: Int): Long =
    u8(i).toLong() or (u8(i + 1).toLong() shl 8) or (u8(i + 2).toLong() shl 16) or (u8(i + 3).toLong() shl 24)

/** Lower-case hex, for logs and tests. */
fun ByteArray.toQnHex(): String = joinToString("") { "%02x".format(it) }
