package dev.avijit.orbithealth.qn

import dev.avijit.orbithealth.ring.Sex
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frames built by hand to the protocol notes (no real QN captures exist). */
class CodecQnTest {
    @Test fun frameLayoutAndChecksum() {
        // 0x22 with protocol byte 0x21: [22][04][21][sum low 8 bits = 0x47].
        assertArrayEquals(qnHex("22042147"), CommandsQn.requestStored(0x21))
        assertTrue(FrameQn.isValid(qnHex("22042147")))
        assertFalse(FrameQn.isValid(qnHex("22042148")), "bad checksum")
        assertFalse(FrameQn.isValid(qnHex("22052147")), "length byte must match the size")
        assertFalse(FrameQn.isValid(qnHex("2204")))
        // Checksum keeps the low 8 bits only.
        val f = FrameQn.build(0x10, 0xFF, byteArrayOf(0xFF.toByte(), 0xFF.toByte()))
        assertEquals((0x10 + 6 + 0xFF + 0xFF + 0xFF) and 0xFF, f.last().toInt() and 0xFF)
    }

    private fun assertFalse(value: Boolean, why: String) = org.junit.Assert.assertFalse(why, value)

    @Test fun userAndUnitFrame() {
        val f = CommandsQn.userAndUnit(0x21, Sex.FEMALE, 165.4, LocalDate.of(1990, 3, 1), LocalDate.of(2027, 1, 15))
        // [13][09][21] unit 01, marker 10, height 165 (a5), age 36 (24), female 00, checksum.
        assertEquals("130921011" + "0a52400", f.toQnHex().substring(0, 16))
        assertEquals(9, f.size)
        assertTrue(FrameQn.isValid(f))
        val male = CommandsQn.userAndUnit(0x21, Sex.UNSPECIFIED, 180.0, LocalDate.of(1980, 1, 1), LocalDate.of(2027, 1, 15))
        assertEquals(1, male[7].toInt())
    }

    @Test fun timeIsLittleEndianSecondsSince2000() {
        val at = Instant.parse("2027-01-15T08:00:00Z")
        val f = CommandsQn.time(0x21, at)
        val s = at.epochSecond - 946_684_800L
        assertEquals(s, (FrameQn.payload(f).foldIndexed(0L) { i, acc, b -> acc or ((b.toLong() and 0xFF) shl (8 * i)) }))
        assertEquals(0x20, FrameQn.command(f))
        assertEquals(8, f.size)
    }

    @Test fun scaleInfoPicksTheDivisor() {
        assertEquals(MessageQn.ScaleInfo(0x21, 100), DecoderQn.decode(SyntheticQn.scaleInfo(true)))
        assertEquals(MessageQn.ScaleInfo(0x21, 10), DecoderQn.decode(SyntheticQn.scaleInfo(false)))
    }

    @Test fun measurementDecodesWeightStateImpedance() {
        val live = DecoderQn.decode(SyntheticQn.measurement(70.25, 0)) as MessageQn.Measurement
        assertEquals(70.25, live.kg, 1e-9)
        assertFalse(live.final)
        assertNull(live.impedanceOhm)
        val fin = DecoderQn.decode(SyntheticQn.measurement(70.3, 2, imp1 = 512, imp2 = 530)) as MessageQn.Measurement
        assertTrue(fin.final)
        assertEquals(512, fin.impedanceOhm)
        // 60000+ means none; the second impedance stands in.
        val second = DecoderQn.decode(SyntheticQn.measurement(70.3, 1, imp1 = 60_000, imp2 = 530)) as MessageQn.Measurement
        assertEquals(530, second.impedanceOhm)
        val none = DecoderQn.decode(SyntheticQn.measurement(70.3, 1, imp1 = 65_535, imp2 = 65_535)) as MessageQn.Measurement
        assertNull(none.impedanceOhm)
        // Divisor 10: 703 ÷ 10.
        val tenth = DecoderQn.decode(SyntheticQn.measurement(70.3, 0, divisor = 10), divisor = 10) as MessageQn.Measurement
        assertEquals(70.3, tenth.kg, 1e-9)
    }

    @Test fun storedRecordDecodes() {
        val at = Instant.parse("2027-01-14T07:12:00Z")
        val m = DecoderQn.decode(SyntheticQn.stored(2, 3, at, 71.4, 540)) as MessageQn.Stored
        assertEquals(at, m.at)
        assertEquals(71.4, m.kg, 1e-9)
        assertEquals(540, m.impedanceOhm)
        assertFalse(m.last)
        assertTrue((DecoderQn.decode(SyntheticQn.stored(3, 3, at, 71.4, 540)) as MessageQn.Stored).last)
    }

    @Test fun shortOrBrokenFramesAreNull() {
        assertNull(DecoderQn.decode(FrameQn.build(0x10, 0x21, byteArrayOf(1, 2))))
        assertNull(DecoderQn.decode(FrameQn.build(0x23, 0x21, byteArrayOf(1, 1, 0, 0))))
        val ok = SyntheticQn.measurement(70.0, 0)
        ok[3] = 0
        assertNull(DecoderQn.decode(ok))
        assertEquals(MessageQn.Other(0x14), DecoderQn.decode(FrameQn.build(0x14, 0x21, byteArrayOf(0))))
    }

    @Test fun allowlistAcceptsExactlyTheFourCommands() {
        assertEquals(setOf(0x13, 0x20, 0x22, 0x1F), QnWriteAllowlist.commands)
        val today = LocalDate.of(2027, 1, 15)
        listOf(
            CommandsQn.userAndUnit(0x21, Sex.MALE, 180.0, LocalDate.of(1980, 1, 1), today),
            CommandsQn.time(0x21, Instant.parse("2027-01-15T08:00:00Z")),
            CommandsQn.requestStored(0x21),
            CommandsQn.finalAck(0x21),
        ).forEach { assertTrue(it.toQnHex(), QnWriteAllowlist.isAllowed(it)) }
    }

    @Test fun modelWritesOtaAndEverythingElseAreRefused() {
        for (cmd in FrameQn.NEVER) {
            for (len in 0..12) assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(cmd, 0x21, ByteArray(len) { 0x10 })), "0x%02x".format(cmd))
        }
        for (cmd in 0..0xFF) {
            if (cmd in QnWriteAllowlist.commands) continue
            for (len in listOf(0, 1, 4, 5)) assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(cmd, 0x21, ByteArray(len) { 1 })), "0x%02x".format(cmd))
        }
        assertThrows(RefusedQnWrite::class.java) { QnWriteAllowlist.require(FrameQn.build(0x41, 0x21, byteArrayOf(1, 2))) }
    }

    @Test fun allowlistChecksPayloadShapes() {
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x1F, 0x21, byteArrayOf(0x11))), "ack other than 0x10")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x1F, 0x21, byteArrayOf(0x10, 0x01, 0x02))), "long ack")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x22, 0x21, byteArrayOf(1))), "0x22 takes no payload")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x20, 0x21, ByteArray(5))), "time is 4 bytes")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x13, 0x21, byteArrayOf(3, 0x10, 170.toByte(), 30, 1))), "unknown unit")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x13, 0x21, byteArrayOf(1, 0x11, 170.toByte(), 30, 1))), "marker")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x13, 0x21, byteArrayOf(1, 0x10, 170.toByte(), 30, 2))), "sex byte")
        val bad = CommandsQn.finalAck(0x21).also { it[it.size - 1] = 0 }
        assertFalse(QnWriteAllowlist.isAllowed(bad), "checksum")
        assertFalse(QnWriteAllowlist.isAllowed(CommandsQn.finalAck(0x21) + CommandsQn.finalAck(0x21)), "two frames")
        assertFalse(QnWriteAllowlist.isAllowed(ByteArray(0)), "empty")
        assertFalse(QnWriteAllowlist.isAllowed(FrameQn.build(0x20, 0x21, ByteArray(20))), "longer than 20 bytes")
    }
}
