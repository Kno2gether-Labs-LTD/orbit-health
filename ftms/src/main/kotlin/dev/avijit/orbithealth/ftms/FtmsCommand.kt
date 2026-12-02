package dev.avijit.orbithealth.ftms

import kotlin.math.roundToInt

/**
 * Control Point 0x2AD9 commands (FINDINGS §2.6), written with response. These are the only writes Orbit ever makes
 * to a fitness machine. Speeds and inclines are encoded as given: clamping to the machine's range and the user's top
 * speed is the caller's job ([SpeedRange.clamp]).
 */
object FtmsCommand {
    fun requestControl(): ByteArray = byteArrayOf(FtmsOp.REQUEST_CONTROL.code.toByte())

    fun reset(): ByteArray = byteArrayOf(FtmsOp.RESET.code.toByte())

    /** `02` + u16 in 0.01 km/h. */
    fun setTargetSpeed(kmh: Double): ByteArray {
        require(kmh.isFinite() && kmh >= 0.0 && kmh <= 655.35) { "speed out of range" }
        return byteArrayOf(FtmsOp.SET_TARGET_SPEED.code.toByte()) + le16((kmh * 100).roundToInt())
    }

    /** `03` + s16 in 0.1 %. */
    fun setTargetIncline(pct: Double): ByteArray {
        require(pct.isFinite() && pct in -3276.8..3276.7) { "incline out of range" }
        return byteArrayOf(FtmsOp.SET_TARGET_INCLINE.code.toByte()) + le16((pct * 10).roundToInt() and 0xFFFF)
    }

    /** `07`: start, or resume after a pause (the console runs its own countdown first). */
    fun startOrResume(): ByteArray = byteArrayOf(FtmsOp.START_OR_RESUME.code.toByte())

    /** `08 01`. */
    fun stop(): ByteArray = byteArrayOf(FtmsOp.STOP_OR_PAUSE.code.toByte(), 0x01)

    /** `08 02`. */
    fun pause(): ByteArray = byteArrayOf(FtmsOp.STOP_OR_PAUSE.code.toByte(), 0x02)
}
