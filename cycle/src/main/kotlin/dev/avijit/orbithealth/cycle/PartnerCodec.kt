package dev.avijit.orbithealth.cycle

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit.DAYS
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Everything a partner's phone can ever receive. Dates are ISO text. With no shared fields it's a STOP, which looks the
 * same as having nothing to share. Never add logs, the due date or why sharing stopped.
 */
@Serializable
data class PartnerUpdate(
    val v: Int = 1,
    val seq: Long,
    val asOf: String,
    val expires: String,
    val fertileFrom: String? = null,
    val fertileTo: String? = null,
    val periodFrom: String? = null,
    val periodTo: String? = null,
    val week: Int? = null,
) {
    /** Hides the dates and week, so they can't end up in a log. [Decoded.Ok] uses this too. */
    override fun toString(): String = "PartnerUpdate(hidden)"
}

/**
 * A link id (16 bytes) and its secret key (32 bytes); any other size throws. Arrays are copied on the way in and out,
 * so callers can't change them.
 */
class PartnerKey(link: ByteArray, key: ByteArray) {
    private val linkBytes = link.copyOf()
    private val keyBytes = key.copyOf()

    init {
        require(linkBytes.size == LINK_BYTES && keyBytes.size == KEY_BYTES) { "Wrong link or key size" }
    }

    val link: ByteArray get() = linkBytes.copyOf()
    val key: ByteArray get() = keyBytes.copyOf()

    override fun equals(other: Any?): Boolean = other is PartnerKey &&
        MessageDigest.isEqual(linkBytes, other.linkBytes) && MessageDigest.isEqual(keyBytes, other.keyBytes)

    // Only the link, so the hash says nothing about the key.
    override fun hashCode(): Int = linkBytes.contentHashCode()

    override fun toString(): String = "PartnerKey(hidden)"

    internal companion object {
        const val LINK_BYTES = 16
        const val KEY_BYTES = 32
    }
}

data class PartnerInvite(val link: PartnerKey, val name: String)

enum class Reject { NOT_ORBIT, TOO_LONG, WRONG_LINK, TAMPERED, VERSION, REPLAY, BAD_DATES }

sealed interface Decoded {
    data class Ok(val update: PartnerUpdate) : Decoded
    data class No(val why: Reject) : Decoded
}

/**
 * Invites and encrypted updates (spec section 2). An update is `ORBIT1.` then base64url(link id, 12-byte nonce,
 * AES-256-GCM ciphertext). The JSON is padded to a fixed size first, so every update is the same length, whatever it
 * shares. Reading text never throws, whatever it contains.
 */
object PartnerCodec {
    private const val VERSION = 1
    private const val MAX_TEXT = 4_096
    private const val MAX_TOKEN = 2_048
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16

    /** Any valid update from [build] fits. */
    private const val CONTENT_BYTES = 256
    private const val PREFIX = "ORBIT1."
    private val AAD_PREFIX = "ORBIT1".toByteArray(Charsets.US_ASCII)

    private const val INVITE_PREFIX = "orbit-partner:1?"
    private const val MAX_INVITE = 512
    private const val MAX_NAME = 40

    /** Emoji and some scripts need these. */
    private const val ZWNJ = 0x200C
    private const val ZWJ = 0x200D

    /** Hangul fillers and the blank Braille pattern: not spaces to Unicode, but they look empty. */
    private val BLANK_LETTERS = setOf(0x115F, 0x1160, 0x2800, 0x3164, 0xFFA0)

    private const val EXPIRY_DAYS = 35L
    private const val WEEK_EXPIRY_DAYS = 7L
    private const val MAX_RANGE_DAYS = 60
    private const val MAX_DAYS_AHEAD = 90
    private val WEEKS = 0..42

    private val json = Json { encodeDefaults = true; explicitNulls = false }

    /** Reads only the version, because a newer one may have fields we don't know. */
    private val versionJson = Json { ignoreUnknownKeys = true }

    @Serializable
    private class VersionOnly(val v: Int)

    fun newKey(random: SecureRandom = SecureRandom()): PartnerKey =
        PartnerKey(randomBytes(PartnerKey.LINK_BYTES, random), randomBytes(PartnerKey.KEY_BYTES, random))

    /**
     * Contains the key, so only show it as the pairing QR code. Throws [IllegalArgumentException] for a name
     * [parseInvite] would reject.
     */
    fun inviteText(i: PartnerInvite): String {
        require(isValidName(i.name)) { "Name can't be used in an invite" }
        return "${INVITE_PREFIX}link=${toBase64(i.link.link)}&key=${toBase64(i.link.key)}&name=${toBase64(i.name.encodeToByteArray())}"
    }

    /**
     * Null unless it has exactly one valid link, key and name. Names need something visible, and can have up to 40
     * Unicode code points, so most emoji count as one. Hidden, control and direction characters aren't allowed, because
     * they could change how the screen showing the name reads.
     */
    fun parseInvite(text: String): PartnerInvite? {
        if (text.length > MAX_INVITE || !text.startsWith(INVITE_PREFIX)) return null
        val parts = text.removePrefix(INVITE_PREFIX).split('&').map { it.substringBefore('=') to it.substringAfter('=', "!") }
        val values = parts.toMap()
        if (parts.size != 3 || values.keys != setOf("link", "key", "name")) return null
        val link = fromBase64(values.getValue("link"))?.takeIf { it.size == PartnerKey.LINK_BYTES } ?: return null
        val key = fromBase64(values.getValue("key"))?.takeIf { it.size == PartnerKey.KEY_BYTES } ?: return null
        val name = fromBase64(values.getValue("name"))?.let(::utf8) ?: return null
        if (!isValidName(name)) return null
        return PartnerInvite(PartnerKey(link, key), name)
    }

    /** The only check for names, so one phone can't make an invite the other rejects. */
    private fun isValidName(name: String): Boolean {
        val codePoints = name.codePoints().toArray()
        return codePoints.size <= MAX_NAME && codePoints.all(::isAllowedInName) && codePoints.any(::isVisible)
    }

    /**
     * Phones can have different Unicode versions, so an unassigned code point may be a newer emoji and is allowed.
     * Noncharacters, and unassigned code points that Unicode reserves as invisible, aren't.
     */
    private fun isAllowedInName(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE, // unpaired
        Character.PRIVATE_USE -> false
        Character.FORMAT -> c == ZWJ || c == ZWNJ
        Character.UNASSIGNED ->
            c !in 0xFDD0..0xFDEF && (c and 0xFFFE) != 0xFFFE && // noncharacters
                c != 0x2065 && c !in 0xFFF0..0xFFF8 && c !in 0xE0000..0xE0FFF // reserved as invisible
        else -> true
    }

    /** Spaces, joiners and marks (including variation selectors) show nothing by themselves. Nor do [BLANK_LETTERS]. */
    private fun isVisible(c: Int): Boolean = when (Character.getType(c).toByte()) {
        Character.SPACE_SEPARATOR, Character.FORMAT, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK -> false
        else -> c !in BLANK_LETTERS
    }

    /** Sets the expiry. All null makes a STOP. Nothing is checked or shortened, so pass valid ranges and a week of 0–42. */
    fun build(seq: Long, today: LocalDate, fertile: DayRange?, period: DayRange?, week: Int?): PartnerUpdate = PartnerUpdate(
        v = VERSION,
        seq = seq,
        asOf = today.toString(),
        expires = today.plusDays(maxExpiry(week)).toString(),
        fertileFrom = fertile?.from?.toString(),
        fertileTo = fertile?.to?.toString(),
        periodFrom = period?.from?.toString(),
        periodTo = period?.to?.toString(),
        week = week,
    )

    /** Throws [IllegalArgumentException] if the JSON is over 256 bytes. Nothing else is checked. */
    fun encode(u: PartnerUpdate, k: PartnerKey, random: SecureRandom = SecureRandom()): String {
        val content = json.encodeToString(u).encodeToByteArray()
        require(content.size <= CONTENT_BYTES) { "Update is too long" }
        val padded = content + ByteArray(CONTENT_BYTES - content.size) { ' '.code.toByte() }
        val nonce = randomBytes(NONCE_BYTES, random)
        val encrypted = cipher(Cipher.ENCRYPT_MODE, k, nonce).doFinal(padded)
        return PREFIX + toBase64(k.link + nonce + encrypted)
    }

    /**
     * [lastSeq] is the last number accepted on this link, or 0. Ok means replace the stored update and save its number,
     * not that there's something to show: [visible] decides that. So that older dates can't stay on the partner's
     * phone, an expired update is Ok, and so is a STOP whatever its dates, even if they can't be read.
     */
    fun decode(text: String, k: PartnerKey, lastSeq: Long, today: LocalDate): Decoded {
        if (text.length > MAX_TEXT) return Decoded.No(Reject.TOO_LONG)
        val start = text.indexOf(PREFIX)
        if (start < 0 || start != text.lastIndexOf(PREFIX)) return Decoded.No(Reject.NOT_ORBIT)
        val encoded = text.substring(start + PREFIX.length).takeWhile(::isBase64Url)
        if (PREFIX.length + encoded.length > MAX_TOKEN) return Decoded.No(Reject.TOO_LONG)

        val bytes = fromBase64(encoded)
        if (bytes == null || bytes.size < PartnerKey.LINK_BYTES + NONCE_BYTES + TAG_BYTES) return Decoded.No(Reject.TAMPERED)
        if (!MessageDigest.isEqual(bytes.copyOf(PartnerKey.LINK_BYTES), k.link)) return Decoded.No(Reject.WRONG_LINK)
        val padded = decrypt(bytes, k)?.takeIf { it.size == CONTENT_BYTES } ?: return Decoded.No(Reject.TAMPERED)
        val content = utf8(padded)?.trimEnd(' ') ?: return Decoded.No(Reject.TAMPERED)

        val version = orNull { versionJson.decodeFromString<VersionOnly>(content).v } ?: return Decoded.No(Reject.TAMPERED)
        if (version != VERSION) return Decoded.No(Reject.VERSION)
        // Apart from the padding, it must be exactly what encode() writes. The parser alone allows repeated fields,
        // nulls and numbers in quotes.
        val update = orNull { json.decodeFromString<PartnerUpdate>(content) }?.takeIf { json.encodeToString(it) == content }
            ?: return Decoded.No(Reject.TAMPERED)

        if (update.seq <= maxOf(lastSeq, 0)) return Decoded.No(Reject.REPLAY)
        if (isStop(update)) return Decoded.Ok(update)
        val dates = checkedDates(update)
        return if (dates == null || dates.isTooEarly(today)) Decoded.No(Reject.BAD_DATES) else Decoded.Ok(update)
    }

    /**
     * What the partner's phone can show today: never a STOP or an expired update. The limits are checked again here, so
     * a bad stored update shows nothing. This can't tell if the clock was turned back to a day before the expiry, so
     * callers must also delete expired updates.
     */
    fun visible(u: PartnerUpdate?, today: LocalDate): PartnerUpdate? {
        if (u == null || u.v != VERSION || isStop(u)) return null
        val dates = checkedDates(u) ?: return null
        return u.takeUnless { dates.isTooEarly(today) || today > dates.expires }
    }

    /** No shared fields at all. Half a range isn't a STOP, so it still has to pass the date rules. */
    private fun isStop(u: PartnerUpdate) = u.fertileFrom == null && u.fertileTo == null &&
        u.periodFrom == null && u.periodTo == null && u.week == null

    private class Dates(val asOf: LocalDate, val expires: LocalDate) {
        /** Allows 1 day for time zones. */
        fun isTooEarly(today: LocalDate) = DAYS.between(today, asOf) > 1
    }

    private fun maxExpiry(week: Int?) = if (week != null) WEEK_EXPIRY_DAYS else EXPIRY_DAYS

    /** Null if a date, range, week or expiry breaks the limits, whatever today's date is. */
    private fun checkedDates(u: PartnerUpdate): Dates? {
        val asOf = parseDate(u.asOf) ?: return null
        val expires = parseDate(u.expires) ?: return null
        val ok = DAYS.between(asOf, expires) in 0..maxExpiry(u.week) &&
            (u.week == null || u.week in WEEKS) &&
            isValidRange(u.fertileFrom, u.fertileTo, asOf) &&
            isValidRange(u.periodFrom, u.periodTo, asOf)
        return if (ok) Dates(asOf, expires) else null
    }

    private fun isValidRange(from: String?, to: String?, asOf: LocalDate): Boolean {
        if (from == null && to == null) return true
        val first = from?.let(::parseDate) ?: return false
        val last = to?.let(::parseDate) ?: return false
        return DAYS.between(first, last) + 1 in 1..MAX_RANGE_DAYS && DAYS.between(asOf, last) <= MAX_DAYS_AHEAD
    }

    /** Only yyyy-MM-dd: the Java parser also accepts years with more digits. */
    private fun parseDate(text: String): LocalDate? = try {
        if (text.length == "yyyy-MM-dd".length) LocalDate.parse(text) else null
    } catch (e: DateTimeParseException) {
        null
    }

    private fun cipher(mode: Int, k: PartnerKey, nonce: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(k.key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        updateAAD(AAD_PREFIX + k.link)
    }

    private fun decrypt(bytes: ByteArray, k: PartnerKey): ByteArray? = try {
        val nonceEnd = PartnerKey.LINK_BYTES + NONCE_BYTES
        val nonce = bytes.copyOfRange(PartnerKey.LINK_BYTES, nonceEnd)
        cipher(Cipher.DECRYPT_MODE, k, nonce).doFinal(bytes, nonceEnd, bytes.size - nonceEnd)
    } catch (e: GeneralSecurityException) {
        null
    }

    private fun randomBytes(size: Int, random: SecureRandom) = ByteArray(size).also(random::nextBytes)

    private fun isBase64Url(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'

    private fun toBase64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** Java's decoder ignores padding and spare bits in the last character, so only accept text we'd write ourselves. */
    private fun fromBase64(text: String): ByteArray? =
        orNull { Base64.getUrlDecoder().decode(text) }?.takeIf { toBase64(it) == text }

    private fun utf8(bytes: ByteArray): String? = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (e: java.nio.charset.CharacterCodingException) {
        null
    }

    /** Base64 and JSON errors are both IllegalArgumentExceptions. */
    private inline fun <T> orNull(read: () -> T): T? = try {
        read()
    } catch (e: IllegalArgumentException) {
        null
    }
}
