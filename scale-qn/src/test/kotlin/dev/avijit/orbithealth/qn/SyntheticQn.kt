package dev.avijit.orbithealth.qn

import java.time.Instant
import kotlin.math.roundToInt

/**
 * Scale-to-app QN frames built to the protocol notes with made-up values. There are no real QN captures: every frame
 * in these tests is constructed here.
 */
object SyntheticQn {
    const val PROTOCOL = 0x21

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

    /** 0x12 scale info: 9 filler bytes up to byte 10, whose bit 0 picks divisor 100 (set) or 10 (clear). */
    fun scaleInfo(divisor100: Boolean = true, protocol: Int = PROTOCOL): ByteArray =
        FrameQn.build(FrameQn.CMD_SCALE_INFO, protocol, byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, if (divisor100) 0x01 else 0x00))

    fun measurement(kg: Double, state: Int, imp1: Int = 0, imp2: Int = 0, divisor: Int = 100, protocol: Int = PROTOCOL): ByteArray =
        FrameQn.build(FrameQn.CMD_MEASUREMENT, protocol, u16((kg * divisor).roundToInt()) + byteArrayOf(state.toByte()) + u16(imp1) + u16(imp2) + byteArrayOf(0))

    fun timeAck(protocol: Int = PROTOCOL): ByteArray = FrameQn.build(FrameQn.CMD_TIME_ACK, protocol, byteArrayOf(1))

    fun stored(index: Int, total: Int, at: Instant, kg: Double, imp1: Int, imp2: Int = 0, divisor: Int = 100, protocol: Int = PROTOCOL): ByteArray {
        val s = at.epochSecond - DecoderQn.EPOCH_2000
        val time = ByteArray(4) { (s shr (8 * it)).toByte() }
        return FrameQn.build(
            FrameQn.CMD_STORED, protocol,
            byteArrayOf(index.toByte(), total.toByte()) + time + u16((kg * divisor).roundToInt()) + u16(imp1) + u16(imp2),
        )
    }
}

fun qnHex(hex: String): ByteArray {
    val clean = hex.filterNot { it.isWhitespace() }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
