package dev.avijit.orbithealth.cycle

import androidx.room.withTransaction
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.PartnerLinkEntity
import dev.avijit.orbithealth.data.PartnerRoles
import dev.avijit.orbithealth.data.copy
import dev.avijit.orbithealth.data.stopSharingWeek
import dev.avijit.orbithealth.ui.cycle.qrReadsBack
import java.security.SecureRandom
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit.DAYS
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What she chooses to share. Only the week needs a recorded pregnancy, and it's asked again for each new one. */
data class ShareChoices(val fertile: Boolean = true, val period: Boolean = false, val week: Boolean = false)

/**
 * Her confirmed link (spec section 2), without the key. [name] is the name she gave, as her partner sees it. [lastSent]
 * is what she last sent, without the week once sharing it is turned off. [lastSentExpires] is the latest expiry of any
 * update she sent, including with a code she replaced: by then, nothing she sent shows on her partner's phone.
 * [mayStillShowUntil] is set once a week she sent has been cleared from [lastSent] and nothing has been sent since: her
 * partner may still see it until then (its own expiry). It's never about today: check it against today before use.
 */
class OwnerLink(
    val name: String,
    val choices: ShareChoices,
    val seq: Long,
    val lastSent: PartnerUpdate?,
    val lastSentExpires: LocalDate?,
    val mayStillShowUntil: LocalDate? = null,
) {
    override fun toString(): String = "OwnerLink(hidden)"
    override fun equals(other: Any?) = other is OwnerLink && name == other.name && choices == other.choices &&
        seq == other.seq && lastSent == other.lastSent && lastSentExpires == other.lastSentExpires &&
        mayStillShowUntil == other.mayStillShowUntil
    override fun hashCode() = seq.hashCode()
}

/** His end of a link, without the key or the update: [PartnerRepository.visible] decides what shows. */
class PartnerLink(val name: String, val seq: Long, val reminder: Boolean) {
    override fun toString(): String = "PartnerLink(hidden)"
    override fun equals(other: Any?) = other is PartnerLink && name == other.name && seq == other.seq && reminder == other.reminder
    override fun hashCode() = seq.hashCode()
}

/**
 * The stored form of an update: its JSON, in the encrypted database. Reading never throws. A STOP is never stored: it
 * leaves nothing, so its dates are never read anywhere.
 */
internal object StoredUpdate {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    fun write(u: PartnerUpdate): String = json.encodeToString(PartnerUpdate.serializer(), u)

    fun read(text: String?): PartnerUpdate? = text?.let {
        try {
            json.decodeFromString(PartnerUpdate.serializer(), it)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** The same update without the week. Null if it can't be read, so it's deleted. */
    fun withoutWeek(text: String): String? {
        val u = read(text) ?: return null
        return if (u.week == null) text else write(u.copy(week = null))
    }

    /** No shared fields: a STOP, or nothing to share. Its dates are never read. */
    fun isStop(u: PartnerUpdate) = u.fertileFrom == null && u.fertileTo == null && u.periodFrom == null &&
        u.periodTo == null && u.week == null

    /** Its content can go: a STOP, unreadable, or past its expiry. Never call it for a STOP's dates: they aren't read. */
    fun expired(u: PartnerUpdate?, today: LocalDate): Boolean {
        if (u == null || isStop(u)) return true
        val expires = strictDate(u.expires) ?: return true
        return today > expires
    }

    /** The first day it no longer shows, or null for a STOP or anything unreadable. */
    fun goneOn(u: PartnerUpdate?): LocalDate? = u?.takeUnless(::isStop)?.let { strictDate(it.expires) }?.plusDays(1)

    fun strictDate(text: String?): LocalDate? = try {
        if (text != null && text.length == "yyyy-MM-dd".length) LocalDate.parse(text) else null
    } catch (e: DateTimeParseException) {
        null
    }
}

/** What an update would carry: never logged. */
internal class ShareContent(val fertile: DayRange?, val period: DayRange?, val week: Int?) {
    fun same(u: PartnerUpdate?): Boolean = u != null && u.fertileFrom == fertile?.from?.toString() &&
        u.fertileTo == fertile?.to?.toString() && u.periodFrom == period?.from?.toString() &&
        u.periodTo == period?.to?.toString() && u.week == week

    val empty get() = fertile == null && period == null && week == null

    override fun toString(): String = "ShareContent(hidden)"
}

/**
 * An update she has made but not yet sent: [text] to send and [update], what it holds. [clears]: it holds nothing, and
 * something she sent on this link may still show on her partner's phone, so sending it clears that. Never logged.
 */
class MadeUpdate internal constructor(val text: String, val update: PartnerUpdate, val clears: Boolean, internal val linkId: ByteArray) {
    override fun toString(): String = "MadeUpdate(hidden)"
}

/**
 * The fields she has chosen, worked out from her cycle and pregnancy. Never in care mode (or while a pregnancy is
 * recorded, or if protection is unknown) for period and fertile dates. The week only for a recorded due date before it's
 * passed. Ranges that cover over 60 days, end over 90 days after [today] or have already ended are left out, so the
 * partner's phone can't reject the update for them. The fertile range is only ever the one from her dates.
 */
internal fun shareContent(c: ShareChoices, s: CycleSettings, v: CycleView?, today: LocalDate, adult: Boolean): ShareContent {
    val datesAllowed = adult && s.enabled && !s.care.careMode && !s.pregnancyRecorded
    fun usable(r: DayRange?) = r?.takeIf {
        it.from <= it.to && DAYS.between(it.from, it.to) + 1 <= MAX_RANGE_DAYS &&
            DAYS.between(today, it.to) <= MAX_DAYS_AHEAD && it.to >= today
    }
    return ShareContent(
        // Never a range from a positive test: its 3 days would tell him she took one (owner's decision, 2 Dec).
        fertile = if (datesAllowed && c.fertile) usable(v?.datesFertile ?: v?.fertile?.takeIf { v.fertileBasis == FertileBasis.DATES }) else null,
        period = if (datesAllowed && c.period) usable(v?.nextPeriod) else null,
        week = if (adult && c.week) weekToShare(s.pregnancy?.due, today) else null,
    )
}

/**
 * The last check inside [PartnerRepository.makeUpdate]'s transaction, from values read there: it can only remove fields.
 * No cycle dates while protection is on or a pregnancy is recorded, and the week only while chosen, from the recorded
 * due date, before it's passed.
 */
internal fun finalContent(content: ShareContent, careOn: Boolean, recorded: Boolean, shareWeek: Boolean, due: LocalDate?, today: LocalDate): ShareContent {
    val care = careOn || recorded
    return ShareContent(content.fertile.takeIf { !care }, content.period.takeIf { !care }, if (shareWeek) weekToShare(due, today) else null)
}

/** The week of a recorded due date, or null once it's passed (no count-up) or if it can't be worked out. */
internal fun weekToShare(due: LocalDate?, today: LocalDate): Int? =
    due?.let { gestation(it, today) }?.takeUnless { it.pastDue }?.week

/** Whether she can choose to share the week now: an adult with a recorded due date that hasn't passed. */
internal fun canShareWeek(s: CycleSettings, today: LocalDate, adult: Boolean) = adult && weekToShare(s.pregnancy?.due, today) != null

private const val MAX_RANGE_DAYS = 60
private const val MAX_DAYS_AHEAD = 90

/**
 * Partner sharing (spec section 2): her link (OWNER), an invite she hasn't confirmed (INVITE), and his link (PARTNER).
 * No server: updates go by share text or QR code. Every change is one transaction. Refused actions throw
 * [IllegalArgumentException] with fixed text. Nothing here is ever logged, including [Decoded] and [PartnerUpdate].
 *
 * Both roles need an adult birthday to pair, send or receive. Stopping and removing a link always work.
 */
class PartnerRepository(
    private val db: OrbitDatabase,
    private val cycle: CycleRepository,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val random: SecureRandom = SecureRandom(),
    /** Whether an invite's QR code reads back with a phone's scanner: [qrReadsBack]; tests can replace it. */
    private val readsBack: (String) -> Boolean = ::qrReadsBack,
) {
    private val dao = db.cycleDao()

    private fun today(): LocalDate = LocalDate.now(clock.withZone(zone()))

    private suspend fun adult() = cycle.ageCheck() == AgeCheck.ADULT

    private suspend fun requireAdult() = require(adult()) { NOT_ADULT }

    val owner: Flow<OwnerLink?> = dao.link(PartnerRoles.OWNER).map { it?.toOwner() }.distinctUntilChanged()

    /** Whether an invite is waiting for her to confirm it. */
    val invitePending: Flow<Boolean> = dao.link(PartnerRoles.INVITE).map { it != null }.distinctUntilChanged()

    val partner: Flow<PartnerLink?> = dao.link(PartnerRoles.PARTNER)
        .map { it?.let { l -> PartnerLink(l.name, l.seq, l.reminder) } }.distinctUntilChanged()

    /**
     * True when a confirmed link's partner may have something different from what she'd send now: nothing sent yet,
     * what she shares has changed, what she sent has expired and there's something to send, or a week she sent was
     * cleared and may still show on their phone. Never true for an invite.
     */
    val updateSuggested: Flow<Boolean> = combine(dao.link(PartnerRoles.OWNER), cycle.settings, cycle.view()) { link, s, v ->
        if (link == null || !link.confirmed) return@combine false
        val today = today()
        if (link.mayStillShowUntil()?.let { today <= it } == true) return@combine true
        val now = shareContent(link.choices(), s, v, today, adult())
        val sent = StoredUpdate.read(link.lastUpdate)
        val expired = link.lastSentExpires?.let { today.toEpochDay() > it } ?: true
        if (sent == null || expired) !now.empty else !now.same(sent)
    }.distinctUntilChanged()

    // ---- her side ----

    /**
     * Saves a new invite in place of any waiting one, and returns its text: show it only as the pairing QR code. A new
     * link and key each time. Her current link stays until [confirmInvite]. Throws if [name] can't be used.
     */
    suspend fun createInvite(name: String, choices: ShareChoices): String {
        requireAdult()
        val settings = cycle.settings.first()
        return db.withTransaction { saveInvite(name, choices, settings, carriedExpires = null) }
    }

    /**
     * Saves an invite in the caller's transaction. [carriedExpires]: the latest expiry of a link already deleted, so
     * confirming can still say what the old code's holder keeps.
     */
    private suspend fun saveInvite(name: String, choices: ShareChoices, settings: CycleSettings, carriedExpires: Long?): String {
        val (key, text) = newInvite(name)
        val allowed = choices.copy(week = choices.week && canShareWeek(settings, today(), true))
        dao.saveLink(
            PartnerLinkEntity(
                role = PartnerRoles.INVITE, linkId = key.link, secretKey = key.key, name = name, confirmed = false,
                shareFertile = allowed.fertile, sharePeriod = allowed.period, shareWeek = allowed.week, seq = 0,
                lastUpdate = null, lastSentAsOf = null, lastSentExpires = carriedExpires, reminder = false,
            ),
        )
        return text
    }

    /**
     * A new key and its invite text, made again with a new key while its QR code doesn't read back (at most
     * [INVITE_TRIES] times; then the last is kept, and she can still make a new code). Throws for a name the other phone
     * would reject.
     */
    private fun newInvite(name: String): Pair<PartnerKey, String> {
        lateinit var made: Pair<PartnerKey, String>
        repeat(INVITE_TRIES) {
            val key = PartnerCodec.newKey(random)
            made = key to PartnerCodec.inviteText(PartnerInvite(key, name))
            if (readsBack(made.second)) return made
        }
        return made
    }

    /** The waiting invite's text again, for its QR code; null if none is waiting. */
    suspend fun inviteText(): String? {
        if (!adult()) return null
        val invite = dao.linkNow(PartnerRoles.INVITE) ?: return null
        return runCatching { PartnerCodec.inviteText(PartnerInvite(PartnerKey(invite.linkId, invite.secretKey), invite.name)) }.getOrNull()
    }

    /**
     * "My partner has scanned it": the invite replaces her link, so an old key can't read anything new. Her current
     * choices are kept (she may have changed them while the code waited), and so is the latest expiry of anything the
     * old code could read, so she can be told until when its holder keeps it.
     */
    suspend fun confirmInvite() {
        requireAdult()
        db.withTransaction {
            val invite = dao.linkNow(PartnerRoles.INVITE) ?: throw IllegalArgumentException(NOTHING_WAITING)
            val old = dao.linkNow(PartnerRoles.OWNER)
            dao.deleteLink(PartnerRoles.INVITE)
            dao.deleteLink(PartnerRoles.OWNER)
            dao.saveLink(
                invite.copy(
                    role = PartnerRoles.OWNER, confirmed = true, seq = 0, lastUpdate = null, lastSentAsOf = null,
                    lastSentExpires = listOfNotNull(invite.lastSentExpires, old?.lastSentExpires).maxOrNull(),
                    shareFertile = old?.shareFertile ?: invite.shareFertile, sharePeriod = old?.sharePeriod ?: invite.sharePeriod,
                    shareWeek = old?.shareWeek ?: invite.shareWeek,
                ),
            )
        }
    }

    suspend fun cancelInvite() = dao.deleteLink(PartnerRoles.INVITE)

    /** The week can only be turned on for a recorded due date that hasn't passed. Turning it off clears it from what she sent. */
    suspend fun setChoices(c: ShareChoices) {
        val canWeek = c.week && canShareWeek(cycle.settings.first(), today(), adult())
        db.withTransaction {
            val link = dao.linkNow(PartnerRoles.OWNER) ?: dao.linkNow(PartnerRoles.INVITE) ?: return@withTransaction
            dao.saveLink(link.copy(shareFertile = c.fertile, sharePeriod = c.period, shareWeek = canWeek))
            if (!canWeek) dao.stopSharingWeek()
        }
    }

    /**
     * The next update for her confirmed link. Only its number is saved before the text is returned, so a share she
     * cancels can't reuse it. What it carries is checked again in the transaction: her choices, protection and the due
     * date. It doesn't count as sent until [markSent]: what she last sent, its dates and the "may still see" marker stay
     * as they are.
     */
    suspend fun nextUpdate(today: LocalDate): String = makeUpdate(today).text

    /** [nextUpdate], with the update it holds, so she can see what's in it before it leaves. Never logged. */
    internal suspend fun makeUpdate(today: LocalDate): MadeUpdate {
        requireAdult()
        val s = cycle.settings.first()
        val v = cycle.view().first()
        return db.withTransaction {
            val link = dao.linkNow(PartnerRoles.OWNER)?.takeIf { it.confirmed } ?: throw IllegalArgumentException(NO_LINK)
            val row = dao.rowNow()
            // Read again here, so a change since the reads above can only remove fields.
            val content = finalContent(
                shareContent(link.choices(), s, v, today, adult = true), careOn = row.care.on, recorded = row.recorded,
                shareWeek = link.shareWeek, due = row.current.dueDay?.let(LocalDate::ofEpochDay), today = today,
            )
            val update = PartnerCodec.build(seq = link.seq + 1, today = today, fertile = content.fertile, period = content.period, week = content.week)
            val text = PartnerCodec.encode(update, PartnerKey(link.linkId, link.secretKey), random)
            val mayShow = link.mayStillShowUntil()?.let { today <= it } == true ||
                !StoredUpdate.expired(StoredUpdate.read(link.lastUpdate), today)
            dao.saveLink(link.copy(seq = update.seq))
            MadeUpdate(text, update, clears = content.empty && mayShow, linkId = link.linkId)
        }
    }

    /**
     * She tapped Share or Show as a QR code: only now does [made] count as sent. Saves it as what she last sent, with its
     * "as of" date (which clears the "may still see" marker) and the latest expiry. Changes nothing unless it's the latest
     * update made for her current link. A STOP never comes here: its link is already gone.
     */
    suspend fun markSent(made: MadeUpdate) = db.withTransaction {
        val link = dao.linkNow(PartnerRoles.OWNER)
            ?.takeIf { it.confirmed && it.seq == made.update.seq && it.linkId.contentEquals(made.linkId) }
            ?: return@withTransaction
        val expires = LocalDate.parse(made.update.expires).toEpochDay()
        dao.saveLink(
            link.copy(
                lastUpdate = StoredUpdate.write(made.update), lastSentAsOf = LocalDate.parse(made.update.asOf).toEpochDay(),
                lastSentExpires = maxOf(link.lastSentExpires ?: expires, expires),
            ),
        )
    }

    /**
     * Deletes her link, key and any waiting invite straight away, whatever happens next. Returns one STOP update for
     * her to send if she wants to, or null if no update was ever sent. Nothing is saved after it's returned.
     */
    suspend fun stopSharing(today: LocalDate): String? = db.withTransaction {
        dao.deleteLink(PartnerRoles.INVITE)
        val link = dao.linkNow(PartnerRoles.OWNER) ?: return@withTransaction null
        dao.deleteLink(PartnerRoles.OWNER)
        if (link.seq <= 0) return@withTransaction null
        val stop = PartnerCodec.build(seq = link.seq + 1, today = today, fertile = null, period = null, week = null)
        runCatching { PartnerCodec.encode(stop, PartnerKey(link.linkId, link.secretKey), random) }.getOrNull()
    }

    /**
     * "Send a stop to the old link first", then a new code: [stopSharing]'s STOP for her link (made before its key is
     * deleted; null if it never sent anything), and a new invite with her name and choices that carries the old link's
     * latest expiry. One transaction.
     */
    suspend fun resetWithStop(today: LocalDate): Pair<String?, String> {
        requireAdult()
        val settings = cycle.settings.first()
        return db.withTransaction {
            val old = dao.linkNow(PartnerRoles.OWNER)?.takeIf { it.confirmed } ?: throw IllegalArgumentException(NO_LINK)
            val stop = stopSharing(today)
            stop to saveInvite(old.name, old.choices(), settings, carriedExpires = old.lastSentExpires)
        }
    }

    /**
     * Whether a week she sent may still show on her partner's phone: used to offer one update after a pregnancy ends.
     * Also true once the week has been cleared from what she sent, until it expires or she sends again.
     */
    suspend fun weekMayShow(today: LocalDate): Boolean {
        val link = dao.linkNow(PartnerRoles.OWNER)?.takeIf { it.confirmed } ?: return false
        if (link.mayStillShowUntil()?.let { today <= it } == true) return true
        val sent = StoredUpdate.read(link.lastUpdate) ?: return false
        return sent.week != null && !StoredUpdate.expired(sent, today)
    }

    // ---- his side ----

    /** Scanned from her QR code. False if it isn't a valid invite. Replaces any link he has: ask him first. */
    suspend fun acceptInvite(text: String): Boolean {
        requireAdult()
        val invite = PartnerCodec.parseInvite(text) ?: return false
        dao.saveLink(
            PartnerLinkEntity(
                role = PartnerRoles.PARTNER, linkId = invite.link.link, secretKey = invite.link.key, name = invite.name,
                confirmed = true, shareFertile = false, sharePeriod = false, shareWeek = false, seq = 0, lastUpdate = null,
                lastSentAsOf = null, lastSentExpires = null, reminder = false,
            ),
        )
        return true
    }

    /**
     * Reads an update she sent. Anything but [Decoded.Ok] changes nothing. Ok replaces the stored update and its number,
     * even if it has expired, and a STOP leaves nothing: use only [visible] to decide what shows.
     */
    suspend fun receive(text: String, today: LocalDate): Decoded {
        requireAdult()
        return db.withTransaction {
            val link = dao.linkNow(PartnerRoles.PARTNER) ?: return@withTransaction Decoded.No(Reject.WRONG_LINK)
            val key = runCatching { PartnerKey(link.linkId, link.secretKey) }.getOrNull()
                ?: return@withTransaction Decoded.No(Reject.WRONG_LINK)
            val decoded = PartnerCodec.decode(text, key, link.seq, today)
            if (decoded is Decoded.Ok) {
                val u = decoded.update
                val kept = if (StoredUpdate.isStop(u) || StoredUpdate.expired(u, today)) null else StoredUpdate.write(u)
                dao.saveLink(link.copy(seq = u.seq, lastUpdate = kept))
            }
            decoded
        }
    }

    suspend fun removePartnerLink() = dao.deleteLink(PartnerRoles.PARTNER)

    /** His optional reminder for the start of the fertile range. */
    suspend fun setReminder(on: Boolean) = db.withTransaction {
        dao.linkNow(PartnerRoles.PARTNER)?.let { dao.saveLink(it.copy(reminder = on)) }
    }

    /**
     * What his phone shows today: nothing stopped, expired, empty, too early for its "as of" date or unreadable. Reading
     * it deletes expired content, keeping its number, so turning the clock back can't bring it back.
     */
    fun visible(today: LocalDate): Flow<PartnerUpdate?> = dao.link(PartnerRoles.PARTNER)
        .onEach { link -> if (link?.lastUpdate != null && StoredUpdate.expired(StoredUpdate.read(link.lastUpdate), today)) purgeExpired(today) }
        .map { link -> PartnerCodec.visible(StoredUpdate.read(link?.lastUpdate), today) }
        .distinctUntilChanged()

    /** The stored update, even if it doesn't show today. Only for scheduling its deletion. */
    internal suspend fun stored(): PartnerUpdate? = StoredUpdate.read(dao.linkNow(PartnerRoles.PARTNER)?.lastUpdate)

    /** Deletes an expired update's content, keeping its number. Run when read, when the app opens and by the reminder. */
    suspend fun purgeExpired(today: LocalDate) = db.withTransaction {
        val link = dao.linkNow(PartnerRoles.PARTNER) ?: return@withTransaction
        if (link.lastUpdate != null && StoredUpdate.expired(StoredUpdate.read(link.lastUpdate), today)) dao.saveLink(link.copy(lastUpdate = null))
    }

    /**
     * True once per fertile range: [send] runs only if no reminder was sent for a start within [SAME_REMINDER_DAYS] of
     * this one (as for her own reminder, so an update that moves the start a little doesn't remind twice), and the start
     * is recorded only if it worked. His row's lastSentAsOf holds the start it was sent for (it isn't used for anything
     * else there).
     */
    suspend fun claimReminder(start: LocalDate, send: suspend () -> Boolean): Boolean = db.withTransaction {
        val link = dao.linkNow(PartnerRoles.PARTNER) ?: return@withTransaction false
        val sent = link.lastSentAsOf
        if (!link.reminder || sent != null && Math.abs(sent - start.toEpochDay()) <= SAME_REMINDER_DAYS) return@withTransaction false
        if (!send()) return@withTransaction false
        dao.saveLink(link.copy(lastSentAsOf = start.toEpochDay()))
        true
    }

    suspend fun ageCheck(): AgeCheck = cycle.ageCheck()

    private fun PartnerLinkEntity.choices() = ShareChoices(shareFertile, sharePeriod, shareWeek)

    private fun PartnerLinkEntity.toOwner() =
        OwnerLink(name, choices(), seq, StoredUpdate.read(lastUpdate), lastSentExpires?.let(LocalDate::ofEpochDay), mayStillShowUntil())

    /**
     * The marker [stopSharingWeek] leaves: her lastSentAsOf is cleared when it removes a week from what she sent, and
     * [markSent] sets it again. Until then, the cleared update's own expiry (or, if that can't be read, the latest one).
     * An update that was made but never sent leaves lastUpdate empty, so it's never read as a marker.
     */
    private fun PartnerLinkEntity.mayStillShowUntil(): LocalDate? {
        if (role != PartnerRoles.OWNER || seq <= 0 || lastSentAsOf != null || lastUpdate == null) return null
        return StoredUpdate.strictDate(StoredUpdate.read(lastUpdate)?.expires) ?: lastSentExpires?.let(LocalDate::ofEpochDay)
    }

    private companion object {
        const val NOT_ADULT = "Needs an adult birthday"
        const val NO_LINK = "Not available right now"
        const val NOTHING_WAITING = "Nothing to confirm"
        const val INVITE_TRIES = 5
        /** The same window as CycleRepository.claimReminder's. */
        const val SAME_REMINDER_DAYS = 10
    }
}
