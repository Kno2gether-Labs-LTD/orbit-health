package dev.avijit.orbithealth.renpho55

/**
 * The "55 AA" frame: `55 AA | cmd | length (u16 big-endian) | payload | checksum`, where the checksum is the low 8 bits
 * of the sum of every byte before it. Scale-to-app frames longer than 20 bytes arrive split into AD / AE / AF
 * fragments (see [Fragments55]); [Reassembler55] puts them back together.
 */
object Frame55 {
    const val HEAD0 = 0x55
    const val HEAD1 = 0xAA
    /** Header (2) + command (1) + length (2). */
    const val HEADER_LEN = 5

    // scale → app
    const val CMD_UNIT_REPLY = 0x10
    const val CMD_STATUS = 0x11
    const val CMD_LIVE = 0x14
    const val CMD_USER_REPLY = 0x16
    const val CMD_SETTING_REPLY = 0x17
    const val CMD_FINAL = 0x18
    const val CMD_OFFLINE = 0x19

    // app → scale (the only ones the driver may send; see WriteAllowlist)
    const val CMD_SET_UNIT = 0x90
    const val CMD_USER_INFO = 0x96
    const val CMD_SETTING = 0x97
    const val CMD_OFFLINE_ACK = 0x99

    /** Low 8 bits of the sum of the first [length] bytes. */
    fun checksum(bytes: ByteArray, length: Int = bytes.size): Int {
        var sum = 0
        for (i in 0 until length) sum += bytes[i].toInt() and 0xFF
        return sum and 0xFF
    }

    /** A complete frame for [cmd] with [payload]. Not allowlisted: the driver sends only through [WriteAllowlist]. */
    fun build(cmd: Int, payload: ByteArray): ByteArray {
        require(cmd in 0..0xFF) { "cmd out of range" }
        require(payload.size <= 0xFFFF) { "payload too long" }
        val out = ByteArray(HEADER_LEN + payload.size + 1)
        out[0] = HEAD0.toByte(); out[1] = HEAD1.toByte(); out[2] = cmd.toByte()
        out[3] = (payload.size shr 8).toByte(); out[4] = payload.size.toByte()
        payload.copyInto(out, HEADER_LEN)
        out[out.size - 1] = checksum(out, out.size - 1).toByte()
        return out
    }

    /** Whether [frame] is one well-formed frame: header, a length that matches its size, and a correct checksum. */
    fun isValid(frame: ByteArray): Boolean {
        if (frame.size < HEADER_LEN + 1) return false
        if (frame.u8(0) != HEAD0 || frame.u8(1) != HEAD1) return false
        if (frame.size != HEADER_LEN + frame.u16(3) + 1) return false
        return checksum(frame, frame.size - 1) == frame.u8(frame.size - 1)
    }

    fun command(frame: ByteArray): Int = frame.u8(2)

    /** The payload of a valid frame. */
    fun payload(frame: ByteArray): ByteArray = frame.copyOfRange(HEADER_LEN, frame.size - 1)
}

/**
 * The scale's split of frames longer than 20 bytes: each fragment is `[marker, group id, fragments left after this
 * one]` plus up to 17 bytes of the frame; AD marks the first, AE a middle and AF the last.
 */
object Fragments55 {
    const val FIRST = 0xAD
    const val MIDDLE = 0xAE
    const val LAST = 0xAF
    const val CHUNK = 17
    const val MAX_UNSPLIT = 20

    fun isMarker(b: Int) = b == FIRST || b == MIDDLE || b == LAST

    /** [frame] as the scale would send it (unchanged when it fits in 20 bytes). Used by tests and the simulator. */
    fun split(groupId: Int, frame: ByteArray): List<ByteArray> {
        if (frame.size <= MAX_UNSPLIT) return listOf(frame)
        val n = (frame.size + CHUNK - 1) / CHUNK
        return (0 until n).map { idx ->
            val marker = when (idx) { 0 -> FIRST; n - 1 -> LAST; else -> MIDDLE }
            val chunk = frame.copyOfRange(idx * CHUNK, minOf(frame.size, (idx + 1) * CHUNK))
            byteArrayOf(marker.toByte(), groupId.toByte(), (n - 1 - idx).toByte()) + chunk
        }
    }
}

internal fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
internal fun ByteArray.u16(i: Int): Int = (u8(i) shl 8) or u8(i + 1)
internal fun ByteArray.u32(i: Int): Long =
    (u8(i).toLong() shl 24) or (u8(i + 1).toLong() shl 16) or (u8(i + 2).toLong() shl 8) or u8(i + 3).toLong()

/** Lower-case hex, for logs and tests. */
fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** Parses lower- or upper-case hex (tests, fixtures). */
fun hexBytes(hex: String): ByteArray {
    val clean = hex.filterNot { it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
