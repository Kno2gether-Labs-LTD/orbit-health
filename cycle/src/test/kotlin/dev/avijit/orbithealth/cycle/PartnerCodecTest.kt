package dev.avijit.orbithealth.cycle

import java.security.SecureRandom
import java.time.LocalDate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PartnerCodecTest {
    private val today = d("2026-11-30")
    private val key = PartnerCodec.newKey()
    private val fertile = DayRange(d("2026-12-03"), d("2026-12-12"))
    private val period = DayRange(d("2026-12-20"), d("2026-12-26"))
    private val full = PartnerCodec.build(5, today, fertile, period, 12)
    private val stop = PartnerCodec.build(6, today, null, null, null)
    private val noAad = ByteArray(0)
    private val notDates = listOf("", "today", "2026-02-30", "2026-1-1", "+999999999-12-31", "-999999999-01-01", "2026-11-30T00:00")

    /** One update for each kind of shared field. */
    private val shared = listOf(
        PartnerCodec.build(7, today, fertile, null, null),
        PartnerCodec.build(7, today, null, period, null),
        PartnerCodec.build(7, today, null, null, 12),
        PartnerCodec.build(7, today, fertile, period, 12),
    )

    /** STOPs whose dates break each rule. */
    private val badStops = listOf(
        stop.copy(asOf = "2020-01-01", expires = "2020-02-05"), // long expired
        stop.copy(asOf = today.plusDays(2).toString(), expires = today.plusDays(37).toString()), // just too far ahead
        stop.copy(asOf = "9999-11-01", expires = "9999-12-01"),
        stop.copy(expires = today.minusDays(1).toString()), // reversed
        stop.copy(expires = today.plusDays(36).toString()), // over the limit
        stop.copy(asOf = "0000-01-01", expires = "9999-12-31"),
    ) + notDates.flatMap { listOf(stop.copy(asOf = it), stop.copy(expires = it), stop.copy(asOf = it, expires = it)) }

    private fun decode(text: String, k: PartnerKey = key, lastSeq: Long = 0, on: LocalDate = today) =
        PartnerCodec.decode(text, k, lastSeq, on)

    private fun assertRejected(why: Reject, text: String, k: PartnerKey = key, lastSeq: Long = 0, on: LocalDate = today) =
        assertEquals(Decoded.No(why), decode(text, k, lastSeq, on))

    private fun assertRejected(why: Reject, update: PartnerUpdate) = assertRejected(why, PartnerCodec.encode(update, key))

    private fun payload(token: String): ByteArray = Base64.getUrlDecoder().decode(token.removePrefix("ORBIT1."))

    private fun token(payload: ByteArray) = "ORBIT1." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)

    private fun aad() = "ORBIT1".toByteArray(Charsets.US_ASCII) + key.link

    private fun cipher(mode: Int, nonce: ByteArray, aad: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key.key, "AES"), GCMParameterSpec(128, nonce))
        updateAAD(aad)
    }

    /** The spec's padding: spaces up to 256 bytes. */
    private fun pad(json: String, size: Int = 256, with: Byte = ' '.code.toByte()): ByteArray {
        val bytes = json.toByteArray()
        return bytes + ByteArray(maxOf(0, size - bytes.size)) { with }
    }

    /** Written separately from the codec, so the tests check the format in the spec. */
    private fun seal(content: ByteArray, aad: ByteArray = aad()): String {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return token(key.link + nonce + cipher(Cipher.ENCRYPT_MODE, nonce, aad).doFinal(content))
    }

    private fun seal(json: String) = seal(pad(json))

    private fun open(token: String): String {
        val content = openBytes(token)
        assertEquals(256, content.size)
        return String(content).trimEnd(' ')
    }

    private fun openBytes(token: String): ByteArray {
        val bytes = payload(token)
        assertArrayEquals(key.link, bytes.copyOf(16))
        return cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(16, 28), aad()).doFinal(bytes.copyOfRange(28, bytes.size))
    }

    @Test fun `round trip`() {
        for (update in listOf(full, stop, PartnerCodec.build(1, today, fertile, null, null), PartnerCodec.build(1, today, null, period, 0))) {
            assertEquals(Decoded.Ok(update), decode(PartnerCodec.encode(update, key)))
        }
    }

    @Test fun `format matches the spec`() {
        assertEquals(
            """{"v":1,"seq":5,"asOf":"2026-11-30","expires":"2026-12-07","fertileFrom":"2026-12-03",""" +
                """"fertileTo":"2026-12-12","periodFrom":"2026-12-20","periodTo":"2026-12-26","week":12}""",
            open(PartnerCodec.encode(full, key)),
        )
        assertEquals("""{"v":1,"seq":6,"asOf":"2026-11-30","expires":"2027-01-04"}""", open(PartnerCodec.encode(stop, key)))
    }

    @Test fun `no logs or due date fields exist`() {
        val allowed = setOf("v", "seq", "asOf", "expires", "fertileFrom", "fertileTo", "periodFrom", "periodTo", "week")
        for (update in listOf(full, stop)) {
            val keys = Json.parseToJsonElement(open(PartnerCodec.encode(update, key))).jsonObject.keys
            assertTrue("$keys", allowed.containsAll(keys))
        }
    }

    @Test fun `two encodings of the same update use different nonces`() {
        val tokens = List(50) { PartnerCodec.encode(full, key) }
        assertEquals(50, tokens.toSet().size)
        assertEquals(50, tokens.map { payload(it).copyOfRange(16, 28).toList() }.toSet().size)
    }

    @Test fun `every changed character is rejected`() {
        val updates = listOf(full, stop)
        for (update in updates) {
            val token = PartnerCodec.encode(update, key)
            for (i in token.indices) {
                for (c in "ABCDwxyz0189-_=+/. \n\u0000é") {
                    if (c == token[i]) continue
                    val changed = token.replaceRange(i, i + 1, c.toString())
                    assertTrue("character $i to ${c.code}", decode(changed) is Decoded.No)
                }
            }
            // Every possible last character.
            for (c in ('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_') {
                if (c != token.last()) assertTrue("last character to $c", decode(token.dropLast(1) + c) is Decoded.No)
            }
        }
    }

    @Test fun `every changed byte and every shorter token is rejected`() {
        val token = PartnerCodec.encode(full, key)
        val bytes = payload(token)
        for (i in bytes.indices) {
            val changed = bytes.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertRejected(if (i < 16) Reject.WRONG_LINK else Reject.TAMPERED, token(changed))
        }
        for (n in "ORBIT1.".length until token.length) assertRejected(Reject.TAMPERED, token.take(n))
    }

    @Test fun `a wrong link or key is rejected`() {
        val token = PartnerCodec.encode(full, key)
        assertRejected(Reject.WRONG_LINK, token, PartnerCodec.newKey())
        assertRejected(Reject.WRONG_LINK, token, PartnerKey(PartnerCodec.newKey().link, key.key))
        assertRejected(Reject.TAMPERED, token, PartnerKey(key.link, PartnerCodec.newKey().key))
        // The link is checked before decryption: the encrypted part is broken too.
        val broken = payload(token).also { it[0] = (it[0].toInt() xor 1).toByte(); it[40] = (it[40].toInt() xor 1).toByte() }
        assertRejected(Reject.WRONG_LINK, token(broken))
    }

    @Test fun `the prefix and link are authenticated`() {
        val json = """{"v":1,"seq":5,"asOf":"2026-11-30","expires":"2027-01-04"}"""
        assertTrue(decode(seal(json)) is Decoded.Ok)
        for (aad in listOf(noAad, "ORBIT1".toByteArray(), key.link, "ORBIT2".toByteArray() + key.link)) {
            assertRejected(Reject.TAMPERED, seal(pad(json), aad))
        }
    }

    @Test fun `content must be strict JSON`() {
        val rest = """"seq":5,"asOf":"2026-11-30","expires":"2027-01-04""""
        val bad = listOf(
            "", "null", "[]", "{}", "hello", "\u0000", "[".repeat(256), """{"v":""" + "[".repeat(250),
            "{$rest}", // no version
            """{"v":1,$rest,"dueDate":"2027-06-01"}""", // unknown field
            """{"v":1,$rest,"week":null}""",
            """{"v":1,"v":1,$rest}""",
            """{"v":"1",$rest}""",
            """{"v":1.5,$rest}""",
            """{"v":1,"seq":"5","asOf":"2026-11-30","expires":"2027-01-04"}""",
            """{"v":1,"seq":5,"asOf":"2026-11-30"}""",
            """{"v":1,$rest} extra""",
        )
        for (json in bad) assertRejected(Reject.TAMPERED, seal(json))
        assertRejected(Reject.TAMPERED, seal(byteArrayOf(0x7b, 0xff.toByte(), 0x7d) + ByteArray(253) { 0x20 }))
    }

    @Test fun `unknown versions are rejected`() {
        assertRejected(Reject.VERSION, full.copy(v = 2))
        assertRejected(Reject.VERSION, full.copy(v = 0))
        assertRejected(Reject.VERSION, seal("""{"v":2,"something":{"new":[1]}}"""))
    }

    @Test fun `old and repeated numbers are rejected`() {
        val token = PartnerCodec.encode(full, key)
        assertTrue(decode(token, lastSeq = 4) is Decoded.Ok)
        assertRejected(Reject.REPLAY, token, lastSeq = 5)
        assertRejected(Reject.REPLAY, token, lastSeq = 6)
        assertRejected(Reject.REPLAY, full.copy(seq = 0))
        assertRejected(Reject.REPLAY, PartnerCodec.encode(full.copy(seq = 0), key), lastSeq = -1)
        assertRejected(Reject.REPLAY, PartnerCodec.encode(full.copy(seq = -5), key), lastSeq = -9)
    }

    @Test fun `range limits`() {
        fun fertile(from: LocalDate?, to: LocalDate?) = stop.copy(fertileFrom = from?.toString(), fertileTo = to?.toString())
        fun period(from: LocalDate?, to: LocalDate?) = stop.copy(periodFrom = from?.toString(), periodTo = to?.toString())
        for (range in listOf(::fertile, ::period)) {
            val valid = listOf(
                today to today,
                today to today.plusDays(59), // 60 days, counting both ends
                today.plusDays(90) to today.plusDays(90),
            )
            for ((from, to) in valid) {
                assertTrue("$from to $to", decode(PartnerCodec.encode(range(from, to), key)) is Decoded.Ok)
            }
            val bad = listOf(
                today to today.plusDays(60), // 61 days
                today.plusDays(91) to today.plusDays(91),
                today.plusDays(1) to today,
                today to null,
                null to today,
            )
            for ((from, to) in bad) assertRejected(Reject.BAD_DATES, range(from, to))
        }
    }

    @Test fun `date and week limits`() {
        for (update in shared) {
            fun from(asOf: LocalDate) =
                update.copy(asOf = asOf.toString(), expires = asOf.plusDays(if (update.week != null) 7 else 35).toString())
            assertTrue(decode(PartnerCodec.encode(from(today.plusDays(1)), key)) is Decoded.Ok)
            assertRejected(Reject.BAD_DATES, from(today.plusDays(2)))

            val limit = if (update.week != null) 7L else 35L
            assertRejected(Reject.BAD_DATES, update.copy(expires = today.plusDays(limit + 1).toString()))
            assertRejected(Reject.BAD_DATES, update.copy(expires = today.minusDays(1).toString()))
            for (text in notDates) {
                assertRejected(Reject.BAD_DATES, update.copy(asOf = text))
                assertRejected(Reject.BAD_DATES, update.copy(expires = text))
            }
        }
        assertRejected(Reject.BAD_DATES, full.copy(expires = today.plusDays(8).toString())) // has a week

        for (week in listOf(0, 42)) assertTrue(decode(PartnerCodec.encode(full.copy(week = week), key)) is Decoded.Ok)
        for (week in listOf(-1, 43)) {
            assertRejected(Reject.BAD_DATES, full.copy(week = week))
            assertRejected(Reject.BAD_DATES, PartnerCodec.build(1, today, null, null, week))
        }
        for (text in notDates) {
            assertRejected(Reject.BAD_DATES, stop.copy(fertileFrom = text, fertileTo = text))
            assertRejected(Reject.BAD_DATES, stop.copy(periodFrom = text, periodTo = text))
        }
    }

    @Test fun `an expired update is accepted but never visible`() {
        for (update in shared) {
            val lastDay = LocalDate.parse(update.expires)
            val token = PartnerCodec.encode(update, key)
            assertEquals(Decoded.Ok(update), decode(token, lastSeq = 6, on = lastDay))
            assertEquals(update, PartnerCodec.visible(update, lastDay))
            for (on in listOf(lastDay.plusDays(1), lastDay.plusYears(5))) {
                assertEquals(Decoded.Ok(update), decode(token, lastSeq = 6, on = on))
                assertNull(PartnerCodec.visible(update, on))
            }
            // The other rules still apply after it expires.
            assertRejected(Reject.REPLAY, token, lastSeq = 7, on = lastDay.plusDays(1))
            val tooLong = update.copy(expires = lastDay.plusDays(1).toString())
            assertRejected(Reject.BAD_DATES, PartnerCodec.encode(tooLong, key), on = lastDay.plusDays(9))
        }
    }

    @Test fun `a late stop is accepted`() {
        val lastDay = LocalDate.parse(stop.expires)
        for (on in listOf(lastDay, lastDay.plusDays(1), lastDay.plusYears(5))) {
            assertEquals(Decoded.Ok(stop), decode(PartnerCodec.encode(stop, key), lastSeq = 5, on = on))
            assertNull(PartnerCodec.visible(stop, on))
        }
    }

    @Test fun `a stop is accepted whatever its dates`() {
        for (bad in badStops) {
            assertEquals(Decoded.Ok(bad), decode(PartnerCodec.encode(bad, key), lastSeq = 5))
            assertNull(PartnerCodec.visible(bad, today))
        }
    }

    @Test fun `a stop with bad dates still needs a new number, the right key and unchanged text`() {
        for (bad in badStops + stop) {
            val token = PartnerCodec.encode(bad, key)
            assertRejected(Reject.REPLAY, token, lastSeq = 6)
            assertRejected(Reject.REPLAY, token, lastSeq = 7)
            assertRejected(Reject.REPLAY, bad.copy(seq = 0))
            assertRejected(Reject.VERSION, bad.copy(v = 2))
            assertRejected(Reject.WRONG_LINK, token, PartnerCodec.newKey())
            assertRejected(Reject.TAMPERED, token, PartnerKey(key.link, PartnerCodec.newKey().key))
            val bytes = payload(token)
            for (i in bytes.indices) {
                val changed = bytes.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
                assertRejected(if (i < 16) Reject.WRONG_LINK else Reject.TAMPERED, token(changed))
            }
        }
        for (json in listOf(
            """{"v":1,"seq":6,"asOf":"","expires":"","reason":"x"}""",
            """{"v":1,"seq":6,"asOf":""}""",
            """{"v":1,"seq":6,"expires":""}""",
            """{"v":1,"asOf":"","expires":""}""",
            """{"seq":6,"asOf":"","expires":""}""",
            """{"v":1,"seq":6,"asOf":null,"expires":""}""",
            """{"v":1,"seq":6,"asOf":"","expires":"","week":null}""",
        )) assertRejected(Reject.TAMPERED, seal(json))
    }

    @Test fun `any single shared field means it is not a stop`() {
        val day = today.toString()
        for (stopDates in listOf(stop) + badStops) {
            for (half in listOf(
                stopDates.copy(fertileFrom = day), stopDates.copy(fertileTo = day),
                stopDates.copy(periodFrom = day), stopDates.copy(periodTo = day), stopDates.copy(week = 43),
            )) assertRejected(Reject.BAD_DATES, half)
        }
    }

    @Test fun `visible never throws for an accepted update`() {
        val days = listOf(LocalDate.MIN, today.minusDays(2), today, today.plusDays(8), today.plusDays(36), LocalDate.MAX)
        for (update in shared + badStops + stop) {
            for (on in days) {
                val decoded = decode(PartnerCodec.encode(update, key), on = on)
                if (decoded !is Decoded.Ok) continue
                for (later in days) {
                    val shown = PartnerCodec.visible(decoded.update, later)
                    if (later < today.minusDays(1) || later > today.plusDays(35)) assertNull(shown)
                }
            }
        }
        for (update in badStops + stop) {
            for (on in days) {
                assertEquals(Decoded.Ok(update), decode(PartnerCodec.encode(update, key), on = on))
                assertNull(PartnerCodec.visible(update, on))
            }
        }
    }

    @Test fun `expired is not a reason to reject`() {
        assertEquals(
            listOf("NOT_ORBIT", "TOO_LONG", "WRONG_LINK", "TAMPERED", "VERSION", "REPLAY", "BAD_DATES"),
            Reject.entries.map { it.name },
        )
    }

    @Test fun `stop and nothing shared are the same`() {
        assertEquals(PartnerUpdate(seq = 6, asOf = "2026-11-30", expires = "2027-01-04"), stop)
        assertEquals(Decoded.Ok(stop), decode(PartnerCodec.encode(stop, key)))
        val json = """{"v":1,"seq":6,"asOf":"2026-11-30","expires":"2027-01-04"}"""
        assertEquals(json, open(PartnerCodec.encode(stop, key)))
    }

    @Test fun `every update has the same length`() {
        val widest = DayRange(today.plusDays(31), today.plusDays(90))
        val lengths = mutableSetOf<Int>()
        for (seq in listOf(1L, 1_000_000L, Long.MAX_VALUE)) {
            for (f in listOf(null, widest)) for (p in listOf(null, widest)) for (week in listOf(null, 42)) {
                val update = PartnerCodec.build(seq, today, f, p, week)
                val token = PartnerCodec.encode(update, key)
                assertEquals(256, openBytes(token).size)
                assertEquals(Decoded.Ok(update), decode(token))
                lengths += token.length
            }
        }
        lengths += PartnerCodec.encode(PartnerCodec.build(1, today, fertile, null, 0), key).length
        assertEquals(setOf(407), lengths) // 7 + base64 of 16 + 12 + 256 + 16 bytes
    }

    @Test fun `only 256 bytes padded with spaces at the end is accepted`() {
        val json = """{"v":1,"seq":6,"asOf":"2026-11-30","expires":"2027-01-04"}"""
        assertEquals(Decoded.Ok(stop), decode(seal(pad(json))))
        for (size in listOf(json.length, 255, 257, 512)) assertRejected(Reject.TAMPERED, seal(pad(json, size)))
        for (with in listOf(0, 9, 10, 13, 0x7d, 0x80)) assertRejected(Reject.TAMPERED, seal(pad(json, with = with.toByte())))
        val spaces = " ".repeat(256 - json.length)
        val bad = listOf(
            spaces + json, " " + json + spaces.drop(1), json + "\n" + spaces.drop(1), json + spaces.dropLast(1) + "\t",
            json + spaces.dropLast(2) + "\u00a0", json.replace(":6,", ": 6,") + spaces.drop(1), " ".repeat(256),
            json + spaces.dropLast(1) + "}",
        )
        for (content in bad) {
            assertEquals(256, content.toByteArray().size)
            assertRejected(Reject.TAMPERED, seal(content.toByteArray()))
        }
    }

    @Test fun `encode throws if the update can't fit`() {
        val room = 256 - open(PartnerCodec.encode(stop, key)).length
        val fits = stop.copy(asOf = stop.asOf + "x".repeat(room))
        assertEquals(Decoded.Ok(fits), decode(PartnerCodec.encode(fits, key))) // a STOP, so any date text
        for (tooLong in listOf(fits.copy(asOf = fits.asOf + "x"), stop.copy(expires = "é".repeat(130)))) {
            assertThrows(IllegalArgumentException::class.java) { PartnerCodec.encode(tooLong, key) }
        }
    }

    @Test fun `toString shows no dates or week`() {
        val text = "$full ${Decoded.Ok(full)} ${Decoded.Ok(stop)}"
        for (part in listOf("2026", "2027", "-12", "week", "12", "expires", "fertile", "period")) assertFalse(text, text.contains(part))
    }

    /** Built without inviteText(), so it can have any name. */
    private fun rawInvite(name: ByteArray): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return "orbit-partner:1?link=${enc.encodeToString(key.link)}&key=${enc.encodeToString(key.key)}&name=${enc.encodeToString(name)}"
    }

    private fun rawInvite(name: String) = rawInvite(name.toByteArray())

    private fun codePoint(c: Int) = String(Character.toChars(c))

    private fun describe(name: String) = name.codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }

    private fun assertBadName(name: String) {
        assertNull(describe(name), PartnerCodec.parseInvite(rawInvite(name)))
        assertThrows(describe(name), IllegalArgumentException::class.java) {
            PartnerCodec.inviteText(PartnerInvite(key, name))
        }
    }

    private fun assertGoodName(name: String) {
        val invite = PartnerInvite(key, name)
        assertEquals(describe(name), rawInvite(name), PartnerCodec.inviteText(invite))
        assertEquals(describe(name), invite, PartnerCodec.parseInvite(rawInvite(name)))
    }

    @Test fun `invite names with hidden or control characters are rejected`() {
        val bad = (0..0x1f).toList() + // includes NUL and newline
            (0x7f..0x9f) + (0x202a..0x202e) + (0x2066..0x2069) + (0x206a..0x206f) + (0xfff9..0xfffb) +
            listOf(0x200e, 0x200f, 0x061c, 0xfeff, 0x2028, 0x2029, 0x00ad, 0x200b, 0x2060, 0x180e) +
            listOf(0xe0001, 0xe0041, 0xe007f) + // tag characters, which need a surrogate pair
            listOf(0xe000, 0xf8ff, 0xf0000, 0x10fffd) + // private use
            listOf(0x2065, 0xfff0, 0xe0000, 0xe0080, 0xe01f0, 0xe0fff) // unassigned, but reserved as invisible
        for (c in bad) {
            for (name in listOf("Sam${codePoint(c)}", "${codePoint(c)}Sam", "S${codePoint(c)}am", codePoint(c))) assertBadName(name)
        }
    }

    @Test fun `invite names with noncharacters are rejected but newer characters are allowed`() {
        val nonCharacters = (0xfdd0..0xfdef) + (0..16).flatMap { listOf(it * 0x10000 + 0xfffe, it * 0x10000 + 0xffff) }
        for (c in nonCharacters) assertBadName("Sam${codePoint(c)}")
        // Unassigned in this Java version, like a newer emoji on an older phone.
        val unassigned = 0x1fafd
        assertEquals(Character.UNASSIGNED.toInt(), Character.getType(unassigned))
        assertGoodName("Sam${codePoint(unassigned)}")
    }

    @Test fun `invite names with unpaired surrogates are rejected`() {
        for (name in listOf("Sam\uD83D", "\uDE42Sam", "S\uD83Dam", "\uDE42\uD83D")) {
            assertThrows(IllegalArgumentException::class.java) { PartnerCodec.inviteText(PartnerInvite(key, name)) }
        }
        // Java's UTF-8 encoder replaces them, so write the bytes for U+D83D directly.
        val bytes = byteArrayOf(0x53, 0xed.toByte(), 0xa0.toByte(), 0xbd.toByte())
        assertNull(PartnerCodec.parseInvite(rawInvite(bytes)))
    }

    @Test fun `invite names with nothing visible are rejected`() {
        val names = listOf(
            "", " ", "   ", "\u00A0", "\u2003\u3000", "\u200D", "\u200C", " \u200D\u200C ", "\uFE0F", "\uFE0E \uFE0F",
            "\uDB40\uDD00", // U+E0100, a variation selector
            "\u180B", "\u034F", "\u0301", // a variation selector, a joiner and an accent, with nothing to apply to
            "\u3164", "\u115F\u1160", "\uFFA0", "\u2800", // look blank, but aren't spaces
        )
        for (name in names) assertBadName(name)
    }

    @Test fun `real names work`() {
        val names = listOf(
            "Zo\u00EB", "Zoe\u0308", "Jos\u00E9 Mar\u00EDa", "O'Neill-Smith", // accented, whole and combining
            "\u0633\u0627\u0631\u0629", // Arabic
            "\u05E0\u05D5\u05E2\u05D4", // Hebrew
            "\u0915\u094D\u0937\u093F\u0924\u093F\u091C", // Hindi
            "\u0936\u094D\u200D\u0930\u0940", "\u0936\u094D\u200C\u0930\u0940", // Hindi with ZWJ, then ZWNJ
            "\u0639\u0644\u06CC\u200C\u0631\u0636\u0627", // Persian with ZWNJ
            "\u09A8\u09C0\u09B2\u09BE", // Bengali
            "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67", // family emoji
            "\u2764\uFE0F", "1\uFE0F\u20E3", // heart and keycap
            "Sam \u2764\uFE0F", "\uD83D\uDE42".repeat(40),
        )
        for (name in names) assertGoodName(name)
    }

    @Test fun `inviteText and parseInvite use the same length limit`() {
        for (c in listOf("a", "\uD83D\uDE42")) {
            assertGoodName(c.repeat(40))
            assertBadName(c.repeat(41))
        }
    }

    @Test fun `an invite's link and key must be exact Base64`() {
        // The last character of each has spare bits, which a lenient decoder ignores.
        val text = PartnerCodec.inviteText(PartnerInvite(key, "Sam"))
        for (end in listOf("&key=", "&name=")) {
            val at = text.indexOf(end) - 1
            val accepted = (('A'..'Z') + ('a'..'z') + ('0'..'9') + '-' + '_')
                .mapNotNull { PartnerCodec.parseInvite(text.replaceRange(at, at + 1, it.toString())) }
            assertEquals(accepted.size, accepted.map { it.link }.map { it.link.toList() + it.key.toList() }.toSet().size)
        }
    }

    @Test fun `visible hides empty, expired, early and malformed updates`() {
        assertNull(PartnerCodec.visible(null, today))
        assertNull(PartnerCodec.visible(stop, today))
        val plain = PartnerCodec.build(1, today, fertile, null, null)
        assertEquals(plain, PartnerCodec.visible(plain, today))
        assertEquals(plain, PartnerCodec.visible(plain, today.plusDays(35)))
        assertNull(PartnerCodec.visible(plain, today.plusDays(36)))
        assertEquals(plain, PartnerCodec.visible(plain, today.minusDays(1)))
        assertNull(PartnerCodec.visible(plain, today.minusDays(2)))
        // Something wrong with what was stored.
        for (bad in listOf(plain.copy(expires = "9999-12-31"), plain.copy(asOf = ""), plain.copy(v = 2), plain.copy(fertileTo = null))) {
            assertNull(PartnerCodec.visible(bad, today))
        }
    }

    @Test fun `week hidden on day 8 and when the clock is turned back`() {
        val update = PartnerCodec.build(1, today, null, null, 12)
        assertEquals(12, PartnerCodec.visible(update, today)?.week)
        assertEquals(12, PartnerCodec.visible(update, today.plusDays(7))?.week)
        assertNull(PartnerCodec.visible(update, today.plusDays(8)))
        assertNull(PartnerCodec.visible(update, today.minusDays(2)))
        // Shared dates can't keep the week showing for longer.
        assertNull(PartnerCodec.visible(full, today.plusDays(8)))
        assertNull(PartnerCodec.visible(full.copy(expires = today.plusDays(35).toString()), today.plusDays(1)))
    }

    @Test fun `finds one token in other text`() {
        val token = PartnerCodec.encode(full, key)
        for (text in listOf("Open this in Orbit:\n\n$token\n\nThanks!", "($token)", "\u0000$token\u0000", "$token.", "\r\n$token\r\n")) {
            assertEquals(Decoded.Ok(full), decode(text))
        }
        for (text in listOf("$token $token", "$token$token", "$token\nORBIT1.", "ORBIT1.ORBIT1.")) assertRejected(Reject.NOT_ORBIT, text)
        for (text in listOf("", " ", "https://example.com", "ORBIT2.abcd", token.lowercase(), "\u0000")) assertRejected(Reject.NOT_ORBIT, text)
    }

    @Test fun `length limits`() {
        val token = PartnerCodec.encode(full, key)
        assertEquals(Decoded.Ok(full), decode(token + " ".repeat(4_096 - token.length)))
        assertRejected(Reject.TOO_LONG, token + " ".repeat(4_097 - token.length))
        assertRejected(Reject.TOO_LONG, "ORBIT1." + "A".repeat(2_042)) // 2,049
        assertNotEquals(Decoded.No(Reject.TOO_LONG), decode("ORBIT1." + "A".repeat(2_041)))
        assertRejected(Reject.TOO_LONG, "ORBIT1.".repeat(100_000))
        val longest = PartnerCodec.build(Long.MAX_VALUE, today, fertile, period, 42)
        assertTrue(PartnerCodec.encode(longest, key).length <= 2_048)
    }

    @Test fun `never throws`() {
        val random = java.util.Random(1)
        val alphabet = "ABCxyz019-_=+/.\u0000\n é\ud83d".toList()
        val fixed = listOf("ORBIT1.", "ORBIT1.=", "ORBIT1.A", "ORBIT1.====", "ORBIT1.\u0000", "ORBIT1.\ud83d", "\ud800ORBIT1.AA")
        val made = List(3_000) { "ORBIT1." + String(CharArray(random.nextInt(120)) { alphabet[random.nextInt(alphabet.size)] }) }
        for (text in fixed + made) {
            assertTrue(decode(text) is Decoded.No)
            assertNull(PartnerCodec.parseInvite(text))
            assertNull(PartnerCodec.parseInvite("orbit-partner:1?$text"))
        }
        for (on in listOf(LocalDate.MIN, LocalDate.MAX)) {
            val expected = if (on == LocalDate.MIN) Decoded.No(Reject.BAD_DATES) else Decoded.Ok(full) // too early, expired
            assertEquals(expected, decode(PartnerCodec.encode(full, key), on = on))
            assertNull(PartnerCodec.visible(full, on))
        }
    }

    @Test fun `invite round trip`() {
        for (name in listOf("Sam", "Zoë & Ana = 100% + ?", "নীলা", "🙂".repeat(40), "é".repeat(40))) {
            val invite = PartnerInvite(key, name)
            val text = PartnerCodec.inviteText(invite)
            assertTrue(text, text.matches(Regex("orbit-partner:1\\?link=[\\w-]{22}&key=[\\w-]{43}&name=[\\w-]*")))
            assertEquals(invite, PartnerCodec.parseInvite(text))
        }
    }

    @Test fun `bad invites are rejected`() {
        val enc = Base64.getUrlEncoder().withoutPadding()
        fun text(link: Int = 16, key: Int = 32) =
            "orbit-partner:1?link=${enc.encodeToString(ByteArray(link))}&key=${enc.encodeToString(ByteArray(key))}&name=U2Ft"
        val good = text()
        assertNotNull(PartnerCodec.parseInvite(good))
        val bad = listOf(
            rawInvite("a".repeat(41)),
            rawInvite("🙂".repeat(41)),
            text(link = 15), text(link = 17), text(key = 31), text(key = 33), text(link = 0), text(key = 0),
            "$good&name=U2Ft", "$good&link=${enc.encodeToString(ByteArray(16))}", "$good&key=${enc.encodeToString(ByteArray(32))}",
            good.replace(":1?", ":2?"), good.replace("orbit-partner", "https"),
            good.substringBefore("&name"), good.replace("&key=", "&other="), "$good&extra=1", "$good&", "$good=",
            good.replace("U2Ft", "U2Ft!"), good.replace("U2Ft", "_w"), // _w is not valid UTF-8
            good.replace("link=A", "link=AA"), good + "A".repeat(100_000), " $good",
            text().replace("&key=", "B&key="),
        )
        for (invite in bad) assertNull(invite.take(150), PartnerCodec.parseInvite(invite))
    }

    @Test fun `new keys are random`() {
        val keys = List(20) { PartnerCodec.newKey() }
        assertEquals(20, keys.map { it.link.toList() }.toSet().size)
        assertEquals(20, keys.map { it.key.toList() }.toSet().size)
        assertTrue(keys.all { it.link.size == 16 && it.key.size == 32 })
    }

    @Test fun `key arrays are copied and compared by content`() {
        val link = ByteArray(16) { 1 }
        val secret = ByteArray(32) { 2 }
        val made = PartnerKey(link, secret)
        link[0] = 9
        secret[0] = 9
        made.link[1] = 9
        made.key[1] = 9
        assertArrayEquals(ByteArray(16) { 1 }, made.link)
        assertArrayEquals(ByteArray(32) { 2 }, made.key)

        val same = PartnerKey(ByteArray(16) { 1 }, ByteArray(32) { 2 })
        assertEquals(same, made)
        assertEquals(same.hashCode(), made.hashCode())
        assertFalse(made == PartnerKey(made.link, ByteArray(32)))
        assertFalse(made == PartnerKey(ByteArray(16), made.key))
    }

    @Test fun `toString contains no key`() {
        val known = PartnerKey(ByteArray(16) { 0x41 }, ByteArray(32) { 0x42 })
        val enc = Base64.getUrlEncoder().withoutPadding()
        for (text in listOf(known.toString(), PartnerInvite(known, "Sam").toString())) {
            for (bytes in listOf(known.link, known.key)) {
                val hex = bytes.joinToString("") { "%02x".format(it) }
                for (shown in listOf(enc.encodeToString(bytes), hex, bytes.contentToString(), String(bytes))) {
                    assertFalse(text, text.contains(shown, ignoreCase = true))
                }
            }
        }
    }
}
