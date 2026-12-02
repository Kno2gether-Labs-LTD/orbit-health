package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.ScaleUser
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The frames the app sends to a 55AA scale, and the only ones it may: time sync, user info, unit, and the ack of a
 * stored record. Everything else (firmware update 0x9E, Wi-Fi 0x9B–0x9D, lights, alarms, and the other 0x97
 * sub-commands) is refused by [WriteAllowlist], which every write goes through.
 */
object Commands55 {
    /** 0x97 sub-command 0x01: time as 6-byte big-endian unix seconds, then the UTC offset (sign, whole hours). */
    fun time(epochSeconds: Long, utcOffsetSeconds: Int): ByteArray {
        val p = ByteArray(9)
        p[0] = 0x01
        for (i in 0 until 6) p[1 + i] = (epochSeconds shr (8 * (5 - i))).toByte()
        p[7] = if (utcOffsetSeconds >= 0) 0 else 1
        p[8] = ((Math.abs(utcOffsetSeconds) / 3600) and 0xFF).toByte()
        return Frame55.build(Frame55.CMD_SETTING, p)
    }

    /**
     * 0x96 user info (14-byte payload, a 20-byte frame):
     * `[00 sex(2 bits) slot(4 bits)] [birth year u16] [month] [day] [height×10 u16] [base weight×100 u32]
     *  [athlete(2) bodyAge(2) region(2) method(2)] [slots-in-use mask] [0000 userKey(2) fatSet(2)]`.
     * Sex: 1 = male, 2 = female (unspecified is sent as 1, as the vendor app does for anything but female).
     * Athlete 1 = yes / 2 = no; body age 2; region and method 2 ("rest of world"). Mask: 0xFF for the guest slot 9,
     * the slot's own bit for 1..8, 0 for slot 0 (new user). userKey 1, fatSet 1.
     */
    fun user(u: ScaleUser): ByteArray {
        val sex = if (u.sex == Sex.FEMALE) 2 else 1
        val b0 = ((sex and 0b11) shl 4) or (u.slot and 0xF)
        val height10 = BigDecimal(u.heightCm.toString()).movePointRight(1).setScale(0, RoundingMode.DOWN).toInt()
        val base100 = BigDecimal(u.baseWeightKg.toString()).movePointRight(2).setScale(0, RoundingMode.DOWN).toLong()
        val athlete = if (u.athlete) 1 else 2
        val bodyAge = 2
        val region = 2
        val method = 2
        val mode = (athlete shl 6) or (bodyAge shl 4) or (region shl 2) or method
        val exist = when (u.slot) {
            ScaleUser.GUEST_SLOT -> 0xFF
            in 1..8 -> 1 shl (u.slot - 1)
            else -> 0
        }
        val key = (1 shl 2) or 1
        val y = u.birthDate.year
        val p = byteArrayOf(
            b0.toByte(),
            (y shr 8).toByte(), y.toByte(), u.birthDate.monthValue.toByte(), u.birthDate.dayOfMonth.toByte(),
            (height10 shr 8).toByte(), height10.toByte(),
            (base100 shr 24).toByte(), (base100 shr 16).toByte(), (base100 shr 8).toByte(), base100.toByte(),
            mode.toByte(), exist.toByte(), key.toByte(),
        )
        return Frame55.build(Frame55.CMD_USER_INFO, p)
    }

    /** 0x90 unit: kilograms (`01 00 01 00`: unit kg, then the plain weighing mode). */
    fun unitKg(): ByteArray = Frame55.build(Frame55.CMD_SET_UNIT, byteArrayOf(0x01, 0x00, 0x01, 0x00))

    /** 0x99 01: ack of one stored (offline) record, so the scale drops it. */
    fun offlineAck(): ByteArray = Frame55.build(Frame55.CMD_OFFLINE_ACK, byteArrayOf(0x01))
}

/**
 * The hard gate on every write to the scale. A frame passes only when it is well formed, at most 20 bytes, and one of:
 * 0x97 sub 0x01 (time, 9-byte payload), 0x96 (user info, 14), 0x90 (unit, 4) or 0x99 sub 0x01 (offline ack, 1).
 */
object WriteAllowlist {
    private class Rule(val payloadLen: Int, val firstByte: Int?)

    private val rules = mapOf(
        Frame55.CMD_SETTING to Rule(9, 0x01),
        Frame55.CMD_USER_INFO to Rule(14, null),
        Frame55.CMD_SET_UNIT to Rule(4, null),
        Frame55.CMD_OFFLINE_ACK to Rule(1, 0x01),
    )

    /** The commands that can ever be written. */
    val commands: Set<Int> get() = rules.keys

    fun isAllowed(frame: ByteArray): Boolean {
        if (frame.size > Fragments55.MAX_UNSPLIT || !Frame55.isValid(frame)) return false
        val rule = rules[Frame55.command(frame)] ?: return false
        val payload = Frame55.payload(frame)
        if (payload.size != rule.payloadLen) return false
        return rule.firstByte == null || payload[0].toInt() and 0xFF == rule.firstByte
    }

    /** Throws [RefusedWrite] unless [frame] [isAllowed]. */
    fun require(frame: ByteArray) {
        if (!isAllowed(frame)) throw RefusedWrite(frame)
    }
}

/** A write the driver refused to send (never reaches the scale). */
class RefusedWrite(frame: ByteArray) : IllegalArgumentException("Refused to write ${frame.toHex()} to the scale")
