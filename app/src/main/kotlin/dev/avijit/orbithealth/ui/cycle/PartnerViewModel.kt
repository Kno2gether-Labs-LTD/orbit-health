package dev.avijit.orbithealth.ui.cycle

import android.content.Intent
import androidx.core.text.BidiFormatter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.Decoded
import dev.avijit.orbithealth.cycle.OwnerLink
import dev.avijit.orbithealth.cycle.PartnerCodec
import dev.avijit.orbithealth.cycle.PartnerLink
import dev.avijit.orbithealth.cycle.PartnerRepository
import dev.avijit.orbithealth.cycle.PartnerUpdate
import dev.avijit.orbithealth.cycle.Reject
import dev.avijit.orbithealth.cycle.ShareChoices
import dev.avijit.orbithealth.cycle.gestation
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fixed text for partner sharing. It never says who is pregnant or guesses anyone's gender or relationship. */
object PartnerCopy {
    /** Added to the expiry and STOP texts: Orbit can only clear what's in their Orbit. */
    const val CANT_REMOVE = "It can't remove anything they've already seen or copied."
    const val TITLE = "Partner updates"
    const val SHARE_TITLE = "Share with your partner"
    /** Stopped, expired and empty all look like this. */
    const val NOTHING = "Nothing shared right now"
    const val UNREADABLE = "This page can't be read right now. Nothing has changed."
    const val UNDER_18 = "You need to be 18 or over to use partner updates."
    const val NEEDS_BIRTHDAY = "Partner updates are for people 18 and over, so Orbit needs your birthday first. " +
        PregnancyCopy.PROFILE_BIRTHDAY

    // ---- his side ----
    const val GET_TITLE = "Get updates from a partner"
    const val GET_BODY = "Your partner chooses what to share, and shows you a code on their phone. Scan it while you're " +
        "together. You can't change or ask for anything they share."
    const val SCAN_THEIR_CODE = "Scan your partner's code"
    const val SCAN_PROMPT = "Scan the code on your partner's phone"
    const val SCAN = "Scan an update"
    const val PASTE_LABEL = "Or paste an update they sent you"
    const val PASTE_ADD = "Add this update"
    const val REMINDER = "Remind me when likely fertile days start"
    const val REMINDER_INFO = "At 9am on the first day. It only says \"You have an Orbit reminder\"."
    const val REMOVE = "Remove this link"
    const val REMOVE_BODY = "You'll stop getting updates, and what you have now is deleted from this phone."
    const val REPLACE_TITLE = "Replace your current link?"
    const val REPLACE_CONFIRM = "Replace the link"
    const val SHARE_OWN = "Share your own dates"

    // ---- her side ----
    const val SHARE_INTRO = "Choose what to share. Your partner only gets an update when you send one. It disappears from " +
        "their phone after 35 days, or after 7 days if it includes your week. $CANT_REMOVE"
    const val NEVER = "Your logs, symptoms, tests, temperatures, notes, history and due date are never shared."
    const val CHOICE_FERTILE = "Likely fertile days"
    const val CHOICE_PERIOD = "When your next period may start"
    const val CHOICE_WEEK = "Your pregnancy week"
    const val CARE_NOTE = "Cycle dates aren't shared while protection is on."
    const val NAME_LABEL = "Your name, as your partner will see it"
    const val NAME_ERROR = "Use up to 40 characters, including at least one letter, number or emoji."
    const val WARNING = "Anyone who scans this code can read the updates you send, and could send fake ones. Only show it to " +
        "your partner, in person."
    const val SHOW_CODE = "Show the code"
    const val CODE_TITLE = "Your pairing code"
    const val CODE_HOW = "Ask your partner to open Orbit, go to You, then Cycle & pregnancy, then Partner updates, and scan this code."
    const val CODE_DONE = "My partner has scanned it"
    const val CODE_HIDDEN = "The code is hidden because you left this screen."
    const val SHOW_AGAIN = "Show the code again"
    const val CODE_WAITING = "A code is waiting for your partner to scan it."
    const val SUGGEST_TITLE = "Update your partner"
    const val SUGGEST_BODY = "What you share has changed since your last update."
    const val SEND = "Send an update"
    const val NOT_SENT = "Your partner hasn't had an update from you yet."
    const val RESET = "Make a new code"
    const val RESET_BODY = "Your partner will need to scan the new code. Once you confirm it, the old code can't read anything new."
    const val STOP = "Stop sharing"
    const val STOP_BODY = "This deletes the link from this phone straight away."
    const val WORRIED = "Worried how your partner might react?"
    const val OUT_TITLE = "Send this update"
    const val OUT_BODY = "Send it with any app, or let your partner scan it. It's encrypted, so only their Orbit can read it."
    const val SHARE_TEXT = "Share"
    const val SHOW_QR = "Show as a QR code"
    const val DONE = "Done"
    const val STOPPED_TITLE = "Sharing has stopped"
    const val STOPPED_SEND = "You can send one last update. It clears what your partner has. $CANT_REMOVE"
    /** Only when no expiry is known: nothing she sent can still show anywhere. */
    const val STOPPED_NOTHING = "Sharing has stopped. You hadn't sent any updates, so there's nothing to clear."
    const val STOPPED_SHORT = "Sharing has stopped."
    const val GO_BACK = "Go back"
    const val CANCEL = "Cancel"
    const val UPDATE_QR = "Update code"
    const val PAIRING_QR = "Pairing code"

    // ---- results ----
    const val RECEIVED = "Update added."
    const val PAIRED = "Linked. Updates your partner sends will show here."
    const val NOT_ORBIT = "This isn't an Orbit update. Nothing has changed."
    const val NOT_INVITE = "That code can't be used. Nothing has changed."
    const val REPLAY = "You already have this update or a newer one. Nothing has changed."
    const val WRONG_LINK = "This update is for a different link. Nothing has changed."
    const val NO_LINK = "Scan your partner's code first. Nothing has changed."
    const val BAD_DATES = "Check the date on both phones, then try again. Nothing has changed."
    const val VERSION = "This update needs a newer version of Orbit. Nothing has changed."
    const val NOT_SAVED = "That didn't save. Please try again."
    const val CAMERA = "Orbit needs the camera to scan a code."

    const val RESET_STOP_FIRST = "Send a stop to the old link first"
    const val CLOSE_UNSENT = "Close without sending? This update can't be made again."
    const val NOTHING_TO_SHARE = "Nothing to share"
    /** Under [NOTHING_TO_SHARE], when something she sent may still show on their phone. */
    const val SENDING_CLEARS = "Sending it clears what your partner has."
    /** Under [RESET_STOP_FIRST]: that button deletes her link at once, not when the new code is confirmed. */
    const val RESET_STOPS_NOW = "This stops the old link straight away."
    /** After a week she sent was cleared (ending, a mistake, a new pregnancy or the switch). Never shows the week. */
    fun mayStillSee(date: LocalDate) = "Your partner may still see your last update until ${LONG.format(date)}. Send an update to clear it."
    /** In the reset dialog, and after stopping a link that never sent anything, while an older code's dates may show. */
    fun keptUntil(date: LocalDate) = "Anyone who scanned the old code keeps the dates they already have until ${LONG.format(date)}."
    fun stoppedKept(date: LocalDate) = "$STOPPED_SHORT ${keptUntil(date)}"

    fun from(name: String) = "From ${bidi(name)}"
    fun sharingAs(name: String) = "You share as ${bidi(name)}"
    fun replaceBody(name: String) = "You'll stop getting updates from ${bidi(name)}, and what you have from them is deleted."
    /** The spec's exact text. */
    fun stoppedUntil(date: LocalDate) = "Dates your partner already has disappear when they get this, or by ${LONG.format(date)}."

    /** Names come from the other phone, so they can't change how the text around them reads. */
    fun bidi(name: String): String = BidiFormatter.getInstance(Locale.UK).unicodeWrap(name)

    private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
    private val LONG = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

    private fun range(from: String?, to: String?): String? {
        val a = from?.let(::dateOrNull) ?: return null
        val b = to?.let(::dateOrNull) ?: return null
        return "${SHORT.format(a)} to ${SHORT.format(b)}"
    }

    private fun dateOrNull(text: String) = runCatching { LocalDate.parse(text) }.getOrNull()

    /**
     * What an update she's about to send holds, in the words his phone uses: [lines], or [NOTHING_TO_SHARE], followed by
     * [SENDING_CLEARS] when [clears] (something she sent may still show on their phone).
     */
    fun holds(u: PartnerUpdate?, clears: Boolean = false): List<String> = when {
        u != null && !dev.avijit.orbithealth.cycle.StoredUpdate.isStop(u) -> lines(u)
        clears -> listOf(NOTHING_TO_SHARE, SENDING_CLEARS)
        else -> listOf(NOTHING_TO_SHARE)
    }

    /** What an update shows. Only ever called with an update [PartnerRepository.visible] returned, never a STOP. */
    fun lines(u: PartnerUpdate): List<String> = buildList {
        dateOrNull(u.asOf)?.let { add("As of ${SHORT.format(it)}") }
        range(u.fertileFrom, u.fertileTo)?.let { add("Likely fertile days: $it") }
        range(u.periodFrom, u.periodTo)?.let { add("Next period may start: $it") }
        u.week?.let { add("Pregnancy week: $it") }
    }
}

/** What the partner screens read and change. The repositories open the database, so never on the main thread. */
class PartnerDeps(
    val partners: suspend () -> PartnerRepository,
    val settings: suspend () -> Flow<CycleSettings>,
    /** Today's date, again whenever it changes (midnight or a time-zone change). */
    val today: Flow<LocalDate>,
    val saveBirthday: suspend (LocalDate) -> Unit,
) {
    companion object {
        fun of(
            today: Flow<LocalDate>, saveBirthday: suspend (LocalDate) -> Unit,
            partners: suspend () -> PartnerRepository, cycle: suspend () -> CycleRepository,
        ) = PartnerDeps(partners, { cycle().settings }, today, saveBirthday)
    }
}

/** [shown] is what his phone shows today; [lastSent] what her partner may have from her today. Never logged. */
data class PartnerUi(
    val status: PageStatus = PageStatus.LOADING,
    val today: LocalDate? = null,
    val age: AgeCheck = AgeCheck.UNKNOWN,
    val owner: OwnerLink? = null,
    val invitePending: Boolean = false,
    val suggested: Boolean = false,
    val lastSent: PartnerUpdate? = null,
    val canWeek: Boolean = false,
    /** Cycle dates can't be shared now: protection is on, unknown or a pregnancy is recorded. */
    val care: Boolean = true,
    val partner: PartnerLink? = null,
    val shown: PartnerUpdate? = null,
    /** A week she sent was cleared, and her partner may still see her last update until this date (not yet passed). */
    val clearedUntil: LocalDate? = null,
)

/**
 * Text to send. Not a data class, so it can't reach a log. [stop]: her last update after stopping. [until]: when what she
 * sent disappears anyway, never a date already past. [holds]: what an update holds, as his phone would show it. [made]:
 * the update, so tapping Share or Show as a QR code can mark it sent (null for a STOP).
 */
class Outgoing(
    val text: String, val stop: Boolean, val until: LocalDate?, val holds: List<String> = emptyList(),
    internal val made: dev.avijit.orbithealth.cycle.MadeUpdate? = null,
) {
    override fun toString() = "Outgoing(hidden)"
}

sealed interface PartnerAsk {
    data object Stop : PartnerAsk
    data object Reset : PartnerAsk
    data object Remove : PartnerAsk
    data object Worried : PartnerAsk
    /** [name]: the link he has now, read with the decision, so the question never shows a blank name. */
    class Replace(val invite: String, val name: String) : PartnerAsk { override fun toString() = "Replace(hidden)" }
}

enum class PartnerMessage(val text: String) {
    RECEIVED(PartnerCopy.RECEIVED), PAIRED(PartnerCopy.PAIRED), NOT_ORBIT(PartnerCopy.NOT_ORBIT),
    NOT_INVITE(PartnerCopy.NOT_INVITE), REPLAY(PartnerCopy.REPLAY), WRONG_LINK(PartnerCopy.WRONG_LINK),
    NO_LINK(PartnerCopy.NO_LINK), BAD_DATES(PartnerCopy.BAD_DATES), VERSION(PartnerCopy.VERSION),
    NOT_SAVED(PartnerCopy.NOT_SAVED), CAMERA(PartnerCopy.CAMERA), STOPPED(PartnerCopy.STOPPED_NOTHING),
    /** Shown with [PartnerCopy.stoppedKept] and [PartnerViewModel.keptUntil]'s date. */
    STOPPED_KEPT(PartnerCopy.STOPPED_SHORT),
    /** After stopping a link that never sent anything, once a date carried from an older code has passed. */
    STOPPED_DONE(PartnerCopy.STOPPED_SHORT),
    UNDER_18(PartnerCopy.UNDER_18), NEEDS_BIRTHDAY(PartnerCopy.NEEDS_BIRTHDAY),
}

data class NameDraft(val text: String = "", val error: String? = null)

private const val INVITE_START = "orbit-partner:"
private const val RETRY_MS = 5_000L

/**
 * Both partner screens: hers (share) and his (receive). Keys, invite text and update text stay in memory only: never in
 * saved state, the clipboard or a log.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PartnerViewModel(
    private val deps: PartnerDeps,
    scope: CoroutineScope? = null,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val birthdaySaved = MutableStateFlow(0)

    private val read: Flow<PartnerUi> = combine(deps.today, birthdaySaved) { today, _ -> today }
        .flatMapLatest { today ->
            flow {
                val r = deps.partners()
                val her = combine(r.owner, r.invitePending, r.updateSuggested, deps.settings()) { o, p, sug, s -> Her(o, p, sug, s) }
                emitAll(
                    combine(her, r.partner, r.visible(today)) { h, partner, shown ->
                        val age = r.ageCheck()
                        val adult = age == AgeCheck.ADULT
                        PartnerUi(
                            status = PageStatus.READY, today = today, age = age, owner = h.owner, invitePending = h.pending,
                            suggested = h.suggested,
                            lastSent = h.owner?.lastSent?.let { PartnerCodec.visible(it, today) },
                            canWeek = adult && h.settings.pregnancy?.let { gestation(it.due, today) }?.pastDue == false,
                            care = h.settings.care.careMode || h.settings.pregnancyRecorded,
                            partner = partner, shown = shown,
                            clearedUntil = h.owner?.mayStillShowUntil?.takeIf { today <= it },
                        )
                    },
                )
            }
        }
        .retryWhen { _, _ ->
            emit(PartnerUi(PageStatus.UNREADABLE))
            pause(RETRY_MS)
            true
        }

    private class Her(val owner: OwnerLink?, val pending: Boolean, val suggested: Boolean, val settings: CycleSettings)

    /** Starts again at LOADING each time it's shown. */
    val state: StateFlow<PartnerUi> = read.stateIn(this.scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), PartnerUi())

    private val _invite = MutableStateFlow<String?>(null)
    /** The pairing code on screen: only in memory. */
    val invite: StateFlow<String?> = _invite
    private val _name = MutableStateFlow(NameDraft())
    val name: StateFlow<NameDraft> = _name
    private val _choices = MutableStateFlow(ShareChoices())
    /** What she picks before pairing. */
    val choices: StateFlow<ShareChoices> = _choices
    private val _outgoing = MutableStateFlow<Outgoing?>(null)
    val outgoing: StateFlow<Outgoing?> = _outgoing
    private val _ask = MutableStateFlow<PartnerAsk?>(null)
    val ask: StateFlow<PartnerAsk?> = _ask
    private val _message = MutableStateFlow<PartnerMessage?>(null)
    val message: StateFlow<PartnerMessage?> = _message
    private val _paste = MutableStateFlow("")
    val paste: StateFlow<String> = _paste
    private val _birthday = MutableStateFlow(BirthdayDraft())
    val birthday: StateFlow<BirthdayDraft> = _birthday
    private val _keptUntil = MutableStateFlow<LocalDate?>(null)
    /** The date for [PartnerMessage.STOPPED_KEPT]. */
    val keptUntil: StateFlow<LocalDate?> = _keptUntil
    private val _qrHidden = MutableStateFlow(false)
    /** A QR code (pairing or update) hidden because she left the app. Here, so it survives a fold or a rotation. */
    val qrHidden: StateFlow<Boolean> = _qrHidden
    private val _closeAsked = MutableStateFlow(false)
    /** Done on a STOP asked once whether to close without sending. */
    val closeAsked: StateFlow<Boolean> = _closeAsked

    fun hideQr() { _qrHidden.value = true }

    fun showQr() { _qrHidden.value = false }

    fun dismissMessage() { _message.value = null }

    fun cancelAsk() { _ask.value = null }

    fun editName(text: String) { _name.value = NameDraft(text) }

    fun pick(c: ShareChoices) { _choices.value = c }

    // ---- her side ----

    /** Shows an error under the name field, never a crash, when the name can't be used. */
    fun showCode() = act {
        val name = _name.value.text.trim()
        val r = deps.partners()
        when (r.ageCheck()) {
            AgeCheck.ADULT -> Unit
            AgeCheck.UNDER_18 -> { _message.value = PartnerMessage.UNDER_18; return@act }
            else -> { _message.value = PartnerMessage.NEEDS_BIRTHDAY; return@act }
        }
        val text = try {
            r.createInvite(name, _choices.value)
        } catch (e: IllegalArgumentException) {
            _name.update { it.copy(error = PartnerCopy.NAME_ERROR) }
            return@act
        }
        showInvite(text)
    }

    fun showCodeAgain() = act { showInvite(deps.partners().inviteText()) }

    private fun showInvite(text: String?) {
        _qrHidden.value = false
        _invite.value = text
    }

    fun confirmInvite() = act {
        deps.partners().confirmInvite()
        _invite.value = null
        _name.value = NameDraft()
    }

    fun cancelInvite() = act {
        _invite.value = null
        deps.partners().cancelInvite()
    }

    fun setChoices(c: ShareChoices) = act { deps.partners().setChoices(c) }

    /** Makes the next update and shows it with what it holds. */
    fun send() = act {
        val made = deps.partners().makeUpdate(deps.today.first())
        show(Outgoing(made.text, stop = false, until = null, holds = PartnerCopy.holds(made.update, made.clears), made = made))
    }

    /**
     * She tapped Share or Show as a QR code: only then does an update count as sent, so closing it unsent leaves what
     * she's told (the "may still see" line, the prompt and the end offer) as it was. A STOP has nothing to mark.
     */
    fun shared(out: Outgoing) {
        val made = out.made ?: return
        act { deps.partners().markSent(made) }
    }

    private fun show(out: Outgoing) {
        _qrHidden.value = false
        _closeAsked.value = false
        _outgoing.value = out
    }

    fun closeOutgoing() {
        _outgoing.value = null
        _closeAsked.value = false
    }

    /**
     * Done. A STOP can't be made again, so the first Done on one only asks [PartnerCopy.CLOSE_UNSENT]; the second closes.
     * Back and taps outside never close a STOP.
     */
    fun doneOutgoing() {
        val out = _outgoing.value ?: return
        if (out.stop && !_closeAsked.value) _closeAsked.value = true else closeOutgoing()
    }

    fun askStop() { _ask.value = PartnerAsk.Stop }

    fun askReset() { _ask.value = PartnerAsk.Reset }

    fun askRemove() { _ask.value = PartnerAsk.Remove }

    fun worried() { _ask.value = PartnerAsk.Worried }

    /** Never asks why. The link and key are gone before the last update shows, whether she sends it or not. */
    fun confirmStop() {
        if (!_ask.compareAndSet(PartnerAsk.Stop, null)) return
        act {
            val r = deps.partners()
            val today = deps.today.first()
            // The latest expiry, carried across resets; never a date already past.
            val expires = r.owner.first()?.lastSentExpires
            val until = expires?.takeIf { it >= today }
            _invite.value = null
            val text = r.stopSharing(today)
            when {
                text != null -> show(Outgoing(text, stop = true, until = until))
                until != null -> {
                    // No STOP can be made (this link never sent anything), but an older code's dates may still show.
                    _keptUntil.value = until
                    _message.value = PartnerMessage.STOPPED_KEPT
                }
                // An older code's date has passed: "You hadn't sent any updates" wouldn't be true of it.
                expires != null -> _message.value = PartnerMessage.STOPPED_DONE
                else -> _message.value = PartnerMessage.STOPPED
            }
        }
    }

    /** A new code. The old link stays until she confirms it, and what it sent is carried so she can be told. */
    fun confirmReset() {
        if (!_ask.compareAndSet(PartnerAsk.Reset, null)) return
        act {
            val r = deps.partners()
            val owner = r.owner.first() ?: return@act
            showInvite(r.createInvite(owner.name, owner.choices))
        }
    }

    /**
     * "Send a stop to the old link first": the existing STOP (made before the old key is deleted), then the new code
     * behind it. The STOP shows first, and can't be closed by accident.
     */
    fun confirmResetWithStop() {
        if (!_ask.compareAndSet(PartnerAsk.Reset, null)) return
        act {
            val r = deps.partners()
            val today = deps.today.first()
            val until = r.owner.first()?.lastSentExpires?.takeIf { it >= today }
            val (stop, invite) = r.resetWithStop(today)
            showInvite(invite)
            if (stop != null) show(Outgoing(stop, stop = true, until = until))
        }
    }

    // ---- his side ----

    /**
     * A scanned code: her pairing code, or an update. Whether a link would be replaced is read from the database: the
     * scanner is its own activity, so this screen's state has reset to empty by the time the result arrives.
     */
    fun scanned(text: String?) {
        if (text == null) return
        if (text.startsWith(INVITE_START)) {
            act {
                // The name comes with the decision, so the question never shows a blank name while the page reloads.
                val current = deps.partners().partner.first()
                if (current != null) _ask.value = PartnerAsk.Replace(text, current.name) else acceptNow(text)
            }
        } else {
            receive(text)
        }
    }

    fun confirmReplace(shown: PartnerAsk.Replace) {
        if (!_ask.compareAndSet(shown, null)) return
        accept(shown.invite)
    }

    private fun accept(text: String) = act { acceptNow(text) }

    private suspend fun acceptNow(text: String) {
        _message.value = if (deps.partners().acceptInvite(text)) PartnerMessage.PAIRED else PartnerMessage.NOT_INVITE
    }

    fun editPaste(text: String) { _paste.value = text.take(SharedText.MAX_CHARS + 1) }

    fun addPasted() {
        val text = _paste.value
        _paste.value = ""
        if (text.isNotBlank()) receive(text)
    }

    /**
     * Text shared to Orbit, once the app is unlocked. Only an update: a pairing code must be scanned in person, so a
     * shared one changes nothing.
     */
    fun receiveShared(text: String) {
        if (text.trimStart().startsWith(INVITE_START)) _message.value = PartnerMessage.NOT_ORBIT else receive(text)
    }

    private fun receive(text: String) = act {
        if (text.length > SharedText.MAX_CHARS) {
            _message.value = PartnerMessage.NOT_ORBIT
            return@act
        }
        val r = deps.partners()
        if (r.partner.first() == null) {
            _message.value = PartnerMessage.NO_LINK
            return@act
        }
        _message.value = when (val d = r.receive(text, deps.today.first())) {
            is Decoded.Ok -> PartnerMessage.RECEIVED
            is Decoded.No -> when (d.why) {
                Reject.NOT_ORBIT, Reject.TAMPERED, Reject.TOO_LONG -> PartnerMessage.NOT_ORBIT
                Reject.WRONG_LINK -> PartnerMessage.WRONG_LINK
                Reject.VERSION -> PartnerMessage.VERSION
                Reject.REPLAY -> PartnerMessage.REPLAY
                Reject.BAD_DATES -> PartnerMessage.BAD_DATES
            }
        }
    }

    fun setReminder(on: Boolean) = act { deps.partners().setReminder(on) }

    fun cameraDenied() { _message.value = PartnerMessage.CAMERA }

    fun confirmRemove() {
        if (!_ask.compareAndSet(PartnerAsk.Remove, null)) return
        act { deps.partners().removePartnerLink() }
    }

    // ---- age ----

    fun editBirthday(text: String) { _birthday.value = BirthdayDraft(text) }

    fun saveBirthday() = act {
        val date = birthdayFrom(_birthday.value.date, deps.today.first())
        if (date == null) {
            _birthday.update { it.copy(error = PregnancyCopy.NOT_A_BIRTHDAY) }
        } else {
            deps.saveBirthday(date)
            _birthday.value = BirthdayDraft()
            birthdaySaved.update { it + 1 }
        }
    }

    /** Runs [change], finishing even if the page closes. A refusal or failure shows one fixed message; nothing is logged. */
    private fun act(change: suspend () -> Unit) {
        scope.launch {
            withContext(NonCancellable) {
                when (trySaving(change)) {
                    is SaveResult.Saved -> Unit
                    SaveResult.Refused, SaveResult.Failed -> _message.value = PartnerMessage.NOT_SAVED
                }
            }
        }
    }
}

/**
 * Text shared to Orbit through Android's share sheet. It's taken out of the Intent at once (including the copy Android
 * puts in its clip data), so it can't be read again, and kept only if it's a fresh share of a reasonable size. Never
 * logged.
 */
object SharedText {
    /** Longer than any update, with room for words around it. */
    const val MAX_CHARS = 4_096

    /**
     * Runs [handOff]: [activity] finishes first, then Orbit's own task is started from the application context, so the
     * Intent can't be delivered back to the copy that's leaving. True if it handed off (the caller then returns). A SEND
     * that's its task's root isn't handed off: it stays as it is.
     */
    fun handOffAndFinish(activity: android.app.Activity, intent: Intent?, taskRoot: Boolean): Boolean {
        val app = activity.applicationContext
        val next = handOff(app, intent, taskRoot) ?: return false
        activity.finish()
        app.startActivity(next)
        return true
    }

    /**
     * When a share opened Orbit inside the sending app's task (not as its own task's root), the Intent that opens the
     * partner screen in Orbit's own task instead; [handOffAndFinish] uses it. The text was already taken into memory by
     * [take], so it never goes into this Intent. Null otherwise.
     */
    fun handOff(context: android.content.Context, intent: Intent?, taskRoot: Boolean): Intent? {
        if (taskRoot || intent?.action != Intent.ACTION_SEND) return null
        return Intent(context, dev.avijit.orbithealth.MainActivity::class.java)
            .putExtra(dev.avijit.orbithealth.coach.ReminderScheduler.EXTRA_OPEN, dev.avijit.orbithealth.ui.nav.Routes.PARTNER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    /** [restored]: the activity is being recreated, so this Intent was already handled. */
    fun take(intent: Intent?, restored: Boolean): String? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        val plain = intent.type?.startsWith("text/plain") == true
        val text = if (plain) runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull() else null
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.clipData = null
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (restored || fromHistory || text == null || text.length > MAX_CHARS) return null
        return text.toString()
    }
}
