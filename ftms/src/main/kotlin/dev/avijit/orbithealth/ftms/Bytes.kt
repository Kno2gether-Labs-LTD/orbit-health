package dev.avijit.orbithealth.ftms

/** Little-endian reads over a characteristic value; every read is bounds-checked (null past the end). */
class LeReader(private val b: ByteArray, start: Int = 0) {
    var pos = start
        private set

    val remaining: Int get() = b.size - pos

    /** True once a read ran past the end of the frame. */
    var overran = false
        private set

    private fun take(n: Int): Boolean = (remaining >= n).also { if (!it) { overran = true; pos = b.size } }

    fun u8(): Int? = if (!take(1)) null else (b[pos++].toInt() and 0xFF)

    fun u16(): Int? = if (!take(2)) null else ((b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8)).also { pos += 2 }

    fun s16(): Int? = u16()?.let { if (it >= 0x8000) it - 0x10000 else it }

    fun u24(): Int? = if (!take(3)) null else
        ((b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8) or ((b[pos + 2].toInt() and 0xFF) shl 16)).also { pos += 3 }

    fun rest(): ByteArray = b.copyOfRange(pos, b.size).also { pos = b.size }
}

/** "84 25 fa" or "8425FA" as bytes. */
fun String.hexBytes(): ByteArray {
    val s = filterNot { it.isWhitespace() }
    require(s.length % 2 == 0) { "odd hex length" }
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

internal fun le16(v: Int): ByteArray = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
