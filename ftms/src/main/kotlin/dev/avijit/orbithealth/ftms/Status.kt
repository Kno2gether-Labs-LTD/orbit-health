package dev.avijit.orbithealth.ftms

/** What the belt is doing, from Training Status (FINDINGS §2.4; 0x10 and 0x11 are vendor values). */
enum class BeltPhase { IDLE, COUNTDOWN, RUNNING, PAUSING, PAUSED, POST_WORKOUT, OTHER }

/** Training Status 0x2AD3: flags, a status code and an optional string. */
data class TrainingStatus(val code: Int, val text: String? = null) {
    val phase: BeltPhase get() = when (code) {
        0x01 -> BeltPhase.IDLE
        0x0E -> BeltPhase.COUNTDOWN
        0x0F -> BeltPhase.POST_WORKOUT
        0x10 -> BeltPhase.PAUSING
        0x11 -> BeltPhase.PAUSED
        // Warming up, intervals, recovery, isometric, HR / watt control, fitness test, cool-down, manual mode.
        in 0x02..0x0D -> BeltPhase.RUNNING
        else -> BeltPhase.OTHER
    }

    companion object {
        fun parse(bytes: ByteArray): TrainingStatus? {
            if (bytes.size < 2) return null
            val flags = bytes[0].toInt() and 0xFF
            val text = if (flags and 0x01 != 0 && bytes.size > 2) bytes.copyOfRange(2, bytes.size).toString(Charsets.UTF_8) else null
            return TrainingStatus(bytes[1].toInt() and 0xFF, text)
        }
    }
}

/** Machine Status 0x2ADA (FINDINGS §2.5). */
sealed class MachineStatus {
    data object Reset : MachineStatus()
    data object Stopped : MachineStatus()
    data object Paused : MachineStatus()
    /** The safety key was pulled (op 03). */
    data object SafetyKey : MachineStatus()
    data object Started : MachineStatus()
    data class TargetSpeed(val kmh: Double) : MachineStatus()
    data class TargetIncline(val pct: Double) : MachineStatus()
    /** Another client took control (op 0xFF). */
    data object ControlLost : MachineStatus()
    data class Other(val op: Int, val payloadHex: String) : MachineStatus()

    val isSafetyStop: Boolean get() = this == SafetyKey

    companion object {
        fun parse(bytes: ByteArray): MachineStatus? {
            if (bytes.isEmpty()) return null
            val op = bytes[0].toInt() and 0xFF
            val r = LeReader(bytes, 1)
            fun other() = Other(op, bytes.copyOfRange(1, bytes.size).toHex())
            return when (op) {
                0x01 -> Reset
                0x02 -> when (r.u8()) { 0x01 -> Stopped; 0x02 -> Paused; else -> other() }
                0x03 -> SafetyKey
                0x04 -> Started
                0x05 -> r.u16()?.let { TargetSpeed(it / 100.0) } ?: other()
                0x06 -> r.s16()?.let { TargetIncline(it / 10.0) } ?: other()
                0xFF -> ControlLost
                else -> other()
            }
        }
    }
}

/** Control Point op codes we use (and recognise in responses). */
enum class FtmsOp(val code: Int) {
    REQUEST_CONTROL(0x00), RESET(0x01), SET_TARGET_SPEED(0x02), SET_TARGET_INCLINE(0x03),
    START_OR_RESUME(0x07), STOP_OR_PAUSE(0x08);

    companion object {
        fun of(code: Int): FtmsOp? = entries.firstOrNull { it.code == code }
    }
}

enum class ResultCode(val code: Int) {
    SUCCESS(0x01), NOT_SUPPORTED(0x02), INVALID_PARAMETER(0x03), FAILED(0x04), CONTROL_NOT_PERMITTED(0x05), UNKNOWN(-1);

    companion object {
        fun of(code: Int): ResultCode = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** A Control Point indication: `80 <op> <result>`. [requestOp] is null for an op we never send. */
data class ControlResponse(val requestCode: Int, val result: ResultCode) {
    val requestOp: FtmsOp? get() = FtmsOp.of(requestCode)
    val ok: Boolean get() = result == ResultCode.SUCCESS

    companion object {
        const val RESPONSE_CODE = 0x80

        fun parse(bytes: ByteArray): ControlResponse? {
            if (bytes.size < 3 || bytes[0].toInt() and 0xFF != RESPONSE_CODE) return null
            return ControlResponse(bytes[1].toInt() and 0xFF, ResultCode.of(bytes[2].toInt() and 0xFF))
        }
    }
}

/** The vendor error characteristic: an LE integer of 1 to 4 bytes. 0 clears; 7 = safety key; 15 = overheating. */
data class VendorError(val code: Int) {
    val isError: Boolean get() = code != 0
    val safetyKey: Boolean get() = code == SAFETY_KEY
    val overheating: Boolean get() = code == OVERHEATING

    companion object {
        const val SAFETY_KEY = 7
        const val OVERHEATING = 15

        fun parse(bytes: ByteArray): VendorError? {
            if (bytes.isEmpty()) return null
            var v = 0L
            for (i in bytes.indices.take(4).reversed()) v = (v shl 8) or (bytes[i].toLong() and 0xFF)
            return VendorError(v.toInt())
        }
    }
}
