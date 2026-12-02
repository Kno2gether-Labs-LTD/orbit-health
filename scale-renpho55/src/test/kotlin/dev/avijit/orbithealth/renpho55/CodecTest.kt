package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.ScaleUser
import java.time.LocalDate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frame building, checksums, the app→scale commands (byte-for-byte against the verified handshake layout, with
 * synthetic people) and the decoders. The one real frame is a final result from a weigh-in on a guest slot: weight,
 * impedance, BMI and body fat only, nothing that identifies anyone.
 */
class CodecTest {
    /** A real 0x18 final from an ES-CS20M: 70.30 kg, 537 Ω, BMI 23.8, body fat 16.9 %, slot 9. */
    private val realFinal = hexBytes("55aa18000d01010900001b76021900ee00a972")

    @Test fun checksumIsLowByteOfSum() {
        assertEquals(0x72, Frame55.checksum(realFinal, realFinal.size - 1))
        assertEquals(0x9A, Frame55.checksum(hexBytes("55aa99000101")))
        assertEquals(0, Frame55.checksum(ByteArray(0)))
    }

    @Test fun buildMatchesKnownFrames() {
        assertArrayEquals(hexBytes("55aa990001019a"), Frame55.build(0x99, byteArrayOf(1)))
        assertArrayEquals(realFinal, Frame55.build(0x18, hexBytes("01010900001b76021900ee00a9")))
    }

    @Test fun validity() {
        assertTrue(Frame55.isValid(realFinal))
        val bad = realFinal.copyOf().also { it[it.size - 1] = 0x00 }
        assertFalse(Frame55.isValid(bad))
        assertFalse(Frame55.isValid(realFinal.copyOf(realFinal.size - 1)))   // length mismatch
        assertFalse(Frame55.isValid(hexBytes("55ab990001019a")))              // bad header
        assertFalse(Frame55.isValid(hexBytes("55aa99")))
    }

    @Test fun decodesTheRealFinal() {
        val m = Decoder55.decode(realFinal) as Message55.Final
        assertEquals(70.30, m.kg, 1e-9)
        assertEquals(537, m.impedanceOhm)
        assertEquals(23.8, m.bmi!!, 1e-9)
        assertEquals(16.9, m.fatPct!!, 1e-9)
        assertEquals(9, m.slot)
    }

    @Test fun decodesLive() {
        val m = Decoder55.decode(SyntheticFrames.live(64.25)) as Message55.Live
        assertEquals(64.25, m.kg, 1e-9)
        assertFalse(m.stable)
        assertNull(m.impedanceOhm)
        val s = Decoder55.decode(SyntheticFrames.live(64.3, status = 1, impedanceOhm = 480)) as Message55.Live
        assertTrue(s.stable)
        assertEquals(480, s.impedanceOhm)
        assertTrue((Decoder55.decode(SyntheticFrames.live(190.0, status = 3)) as Message55.Live).overweight)
        assertTrue((Decoder55.decode(SyntheticFrames.live(60.0, status = 17)) as Message55.Live).stable) // pregnancy mode
    }

    @Test fun decodesOfflineWithAge() {
        val m = Decoder55.decode(SyntheticFrames.offline(61.8, 590, secondsAgo = 3_600, slot = 0)) as Message55.Offline
        assertEquals(61.8, m.kg, 1e-9)
        assertEquals(590, m.impedanceOhm)
        assertEquals(3_600L, m.secondsAgo)
        assertNull(m.bmi)
        assertNull(m.fatPct)
        assertEquals(0, m.slot)
    }

    @Test fun decodesStatusAndReplies() {
        val st = Decoder55.decode(SyntheticFrames.status(77, offlineRecords = 2)) as Message55.Status
        assertEquals(77, st.batteryPct)
        assertEquals(2, st.offlineRecords)
        assertEquals(Message55.Reply(0x16, 9), Decoder55.decode(SyntheticFrames.reply(0x16, 9)))
        assertEquals(Message55.Reply(0x10, 0), Decoder55.decode(SyntheticFrames.reply(0x10, 0)))
        assertEquals(Message55.Other(0x42), Decoder55.decode(Frame55.build(0x42, byteArrayOf(1, 2))))
    }

    @Test fun finalWithoutImpedanceOrVendorNumbers() {
        val m = Decoder55.decode(SyntheticFrames.final(58.0, impedanceOhm = 0)) as Message55.Final
        assertNull(m.impedanceOhm)
        assertNull(m.bmi)
        assertNull(m.fatPct)
    }

    @Test fun malformedFramesDecodeToNull() {
        assertNull(Decoder55.decode(realFinal.copyOf().also { it[8] = 0x7F }))  // checksum no longer matches
        assertNull(Decoder55.decode(Frame55.build(0x18, byteArrayOf(1, 2, 3)))) // too short for a final
    }

    // ---- app → scale ----

    @Test fun timeFrame() {
        assertArrayEquals(hexBytes("55aa9700090100006b49d200000127"), Commands55.time(1_800_000_000, 3_600))
        assertArrayEquals(hexBytes("55aa9700090100006b49d20001052c"), Commands55.time(1_800_000_000, -5 * 3_600))
        // Half-hour zones send whole hours, as the vendor app does.
        val india = Commands55.time(1_800_000_000, 5 * 3_600 + 1_800)
        assertEquals(0, india[12].toInt())
        assertEquals(5, india[13].toInt())
    }

    @Test fun userFrameGuestFemale() {
        val sam = ScaleUser(Sex.FEMALE, LocalDate.of(1985, 6, 15), 165.0, 60.0)
        assertArrayEquals(hexBytes("55aa96000e2907c1060f067200001770aaff0556"), Commands55.user(sam))
        assertEquals(20, Commands55.user(sam).size)
    }

    @Test fun userFrameGuestMaleTruncatesLikeTheVendorApp() {
        val alex = ScaleUser(Sex.MALE, LocalDate.of(1992, 11, 3), 180.5, 82.35)
        assertArrayEquals(hexBytes("55aa96000e1907c80b03070d0000202baaff05a6"), Commands55.user(alex))
    }

    @Test fun userFrameSlotMasks() {
        val bday = LocalDate.of(2000, 1, 1)
        fun mask(slot: Int) = Commands55.user(ScaleUser(Sex.MALE, bday, 170.0, 70.0, slot = slot))[17].toInt() and 0xFF
        assertEquals(0xFF, mask(9))
        assertEquals(0x04, mask(3))
        assertEquals(0x80, mask(8))
        assertEquals(0x00, mask(0))
        val athlete = Commands55.user(ScaleUser(Sex.MALE, bday, 170.0, 70.0, athlete = true))
        assertEquals(0x6A, athlete[16].toInt() and 0xFF)
        // Unspecified sex goes out as 1 (the vendor app's "not female").
        assertEquals(0x19, Commands55.user(ScaleUser(Sex.UNSPECIFIED, bday, 170.0, 70.0))[5].toInt() and 0xFF)
    }

    @Test fun unitAndAck() {
        assertArrayEquals(hexBytes("55aa9000040100010095"), Commands55.unitKg())
        assertArrayEquals(hexBytes("55aa990001019a"), Commands55.offlineAck())
    }

    @Test fun hexRoundTrip() {
        assertEquals("55aa18000d01010900001b76021900ee00a972", realFinal.toHex())
    }
}
