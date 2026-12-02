package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.ScaleUser
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scale must only ever receive time, user info, unit and offline acks: never OTA, Wi-Fi or anything else. */
class WriteAllowlistTest {
    private val user = ScaleUser(Sex.FEMALE, LocalDate.of(1985, 6, 15), 165.0, 60.0)

    @Test fun onlyFourCommandsExist() {
        assertEquals(setOf(0x97, 0x96, 0x90, 0x99), WriteAllowlist.commands)
    }

    @Test fun everyBuiltCommandPasses() {
        listOf(Commands55.time(1_800_000_000, 0), Commands55.user(user), Commands55.unitKg(), Commands55.offlineAck())
            .forEach { assertTrue(it.toHex(), WriteAllowlist.isAllowed(it)) }
        for (slot in 0..9) assertTrue(WriteAllowlist.isAllowed(Commands55.user(user.copy(slot = slot))))
    }

    @Test fun firmwareWifiAndEverythingElseAreRefused() {
        // 0x9E OTA, 0x9B–0x9D Wi-Fi, 0x98 final ack (not used for this scale), and every other command byte.
        for (cmd in 0..0xFF) {
            if (cmd in WriteAllowlist.commands) continue
            for (payload in listOf(byteArrayOf(1), ByteArray(4) { 1 }, ByteArray(9) { 1 }, ByteArray(14) { 1 })) {
                assertFalse("0x%02x".format(cmd), WriteAllowlist.isAllowed(Frame55.build(cmd, payload)))
            }
        }
    }

    @Test fun otherSettingSubCommandsAreRefused() {
        // 0x97 is shared with lights, voice, alarms and goals: only sub-command 01 (time) may go out.
        for (sub in 0..0xFF) {
            if (sub == 1) continue
            val p = ByteArray(9).also { it[0] = sub.toByte() }
            assertFalse(WriteAllowlist.isAllowed(Frame55.build(0x97, p)))
        }
        assertFalse(WriteAllowlist.isAllowed(Frame55.build(0x99, byteArrayOf(2))))
    }

    @Test fun wrongLengthsBadChecksumsAndLongFramesAreRefused() {
        assertFalse(WriteAllowlist.isAllowed(Frame55.build(0x90, byteArrayOf(1, 0, 1))))
        assertFalse(WriteAllowlist.isAllowed(Frame55.build(0x96, ByteArray(15))))
        assertFalse(WriteAllowlist.isAllowed(Commands55.unitKg().also { it[it.size - 1] = 0 }))
        assertFalse(WriteAllowlist.isAllowed(Commands55.offlineAck() + Commands55.offlineAck()))
        assertFalse(WriteAllowlist.isAllowed(ByteArray(0)))
        assertFalse(WriteAllowlist.isAllowed(hexBytes("ad000155aa9600")))
    }

    @Test fun requireThrows() {
        WriteAllowlist.require(Commands55.unitKg())
        assertThrows(RefusedWrite::class.java) { WriteAllowlist.require(Frame55.build(0x9E, byteArrayOf(1))) }
    }

    @Test fun familyOnlyExposesTheCommandCharacteristics() {
        val p = Renpho55Family.gattProfile
        assertEquals(listOf(Renpho55Family.WRITE), p.writes)
        assertEquals(listOf(Renpho55Family.NOTIFY), p.notifies)
        (p.writes + p.notifies).forEach { assertFalse("never the FFF0 update service", it.service.startsWith("0000fff0")) }
    }
}
