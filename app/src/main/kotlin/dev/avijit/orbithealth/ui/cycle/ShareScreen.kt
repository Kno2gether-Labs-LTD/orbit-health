package dev.avijit.orbithealth.ui.cycle

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.cycle.ShareChoices
import dev.avijit.orbithealth.security.LocalLockPrivacy
import dev.avijit.orbithealth.ui.coach.CoachField
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import kotlinx.coroutines.flow.MutableStateFlow

class ShareLinks(val back: () -> Unit, val help: () -> Unit)

/**
 * Her side of partner sharing: choose, pair in person, send updates, stop. Screenshots are blocked, nothing shows while
 * the app is locked, and the pairing code hides when she leaves.
 *
 * [sendNow]: the pregnancy page's "Send your partner an update". Once unlocked and loaded, it makes the update and opens
 * it straight away (only for an adult with a link), then it's cleared. It's also cleared when this screen leaves, so it
 * can never open an update on a later visit.
 */
@Composable
fun ShareScreen(vm: PartnerViewModel, go: ShareLinks, sendNow: MutableStateFlow<Boolean> = remember { MutableStateFlow(false) }) = SecureScreen {
    DisposableEffect(sendNow) { onDispose { sendNow.value = false } }
    if (LocalLockPrivacy.current.locked) return@SecureScreen
    // Collected only once unlocked, so nothing of hers is read behind the lock screen.
    val s by vm.state.collectAsStateWithLifecycle()
    val wanted by sendNow.collectAsStateWithLifecycle()
    LaunchedEffect(wanted, s.status, s.age, s.owner != null) {
        if (!wanted || s.status != PageStatus.READY) return@LaunchedEffect
        if (sendNow.compareAndSet(true, false) && s.age == AgeCheck.ADULT && s.owner != null) vm.send()
    }
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader(PartnerCopy.SHARE_TITLE, go.back)
            GetHelpButton(go.help, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    s.status == PageStatus.UNREADABLE -> Text(PartnerCopy.UNREADABLE, style = CoachType.Body)
                    s.status == PageStatus.LOADING -> Unit
                    s.age != AgeCheck.ADULT -> {
                        AgeNeeded(s.age, vm)
                        // Stopping always works, at any age.
                        if (s.owner != null) PageButton(PartnerCopy.STOP, vm::askStop)
                    }
                    else -> ShareContent(s, vm)
                }
            }
        }
    }
    PartnerDialogs(vm)
}

@Composable
private fun ShareContent(s: PartnerUi, vm: PartnerViewModel) {
    val invite by vm.invite.collectAsStateWithLifecycle()
    val code = invite
    val owner = s.owner
    when {
        code != null -> InviteCard(code, vm)
        s.invitePending -> CoachCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(PartnerCopy.CODE_WAITING, style = CoachType.Body)
                PageButton(PartnerCopy.SHOW_AGAIN, vm::showCodeAgain, strong = true)
                PageButton(PartnerCopy.CANCEL, vm::cancelInvite)
            }
        }
        owner == null -> NewLink(s, vm)
    }
    if (owner == null) return
    if (s.suggested) {
        CoachCard(color = CoachColors.Row) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PageHeading(PartnerCopy.SUGGEST_TITLE)
                // Nothing can have changed before the first update she shared: the card below says none was sent.
                if (owner.lastSent != null) Text(PartnerCopy.SUGGEST_BODY, style = CoachType.Body)
            }
        }
    }
    Text(PartnerCopy.sharingAs(owner.name), style = CoachType.BodyStrong)
    PageButton(PartnerCopy.SEND, vm::send, strong = true)
    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val sent = s.lastSent
            val cleared = s.clearedUntil
            when {
                // A week she sent was cleared here, but may still show on their phone: never the week, never "nothing".
                cleared != null -> Text(PartnerCopy.mayStillSee(cleared), style = CoachType.Body)
                sent == null -> Text(if (owner.lastSent == null) PartnerCopy.NOT_SENT else PartnerCopy.NOTHING, style = CoachType.Body)
                else -> PartnerCopy.lines(sent).forEach { Text(it, style = CoachType.Body) }
            }
        }
    }
    Choices(owner.choices, s, vm::setChoices)
    QuietButton(PartnerCopy.RESET, vm::askReset)
    PageButton(PartnerCopy.STOP, vm::askStop)
    QuietButton(PartnerCopy.WORRIED, vm::worried)
}

@Composable
private fun NewLink(s: PartnerUi, vm: PartnerViewModel) {
    val choices by vm.choices.collectAsStateWithLifecycle()
    val name by vm.name.collectAsStateWithLifecycle()
    Text(PartnerCopy.SHARE_INTRO, style = CoachType.Body)
    Choices(choices, s, vm::pick)
    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(PartnerCopy.NAME_LABEL, style = CoachType.Body)
            CoachField(name.text, vm::editName, "", PartnerCopy.NAME_LABEL, imeAction = ImeAction.Done)
            name.error?.let { Problem(it) }
            Text(PartnerCopy.WARNING, style = CoachType.BodyStrong)
            PageButton(PartnerCopy.SHOW_CODE, vm::showCode, strong = true)
        }
    }
}

/** The pairing code. Done means "My partner has scanned it". */
@Composable
private fun InviteCard(code: String, vm: PartnerViewModel) = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeading(PartnerCopy.CODE_TITLE)
        val hidden by vm.qrHidden.collectAsStateWithLifecycle()
        HidingQr(code, PartnerCopy.PAIRING_QR, hidden, vm::hideQr, vm::showQr)
        Text(PartnerCopy.CODE_HOW, style = CoachType.Body)
        Text(PartnerCopy.WARNING, style = CoachType.BodyStrong)
        PageButton(PartnerCopy.CODE_DONE, vm::confirmInvite, strong = true)
        PageButton(PartnerCopy.CANCEL, vm::cancelInvite)
    }
}

/** Each choice controls only its own fields. The week shows only when it can be shared. */
@Composable
private fun Choices(c: ShareChoices, s: PartnerUi, onChange: (ShareChoices) -> Unit) = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (s.care) Text(PartnerCopy.CARE_NOTE, style = CoachType.Body.copy(color = CoachColors.Soft))
        else {
            ChoiceRow(PartnerCopy.CHOICE_FERTILE, c.fertile) { onChange(c.copy(fertile = it)) }
            ChoiceRow(PartnerCopy.CHOICE_PERIOD, c.period) { onChange(c.copy(period = it)) }
        }
        if (s.canWeek) ChoiceRow(PartnerCopy.CHOICE_WEEK, c.week) { onChange(c.copy(week = it)) }
        Text(PartnerCopy.NEVER, style = CoachType.Body.copy(color = CoachColors.Soft))
    }
}

@Composable
internal fun ChoiceRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = CoachType.BodyStrong, modifier = Modifier.weight(1f).padding(end = 12.dp))
        OrbitToggle(on, null)
    }
}

/** Age gate for both roles, with Task 6's birthday entry. */
@Composable
internal fun AgeNeeded(age: AgeCheck, vm: PartnerViewModel) {
    if (age == AgeCheck.UNDER_18) {
        Text(PartnerCopy.UNDER_18, style = CoachType.Body)
        return
    }
    val birthday by vm.birthday.collectAsStateWithLifecycle()
    Text(PartnerCopy.NEEDS_BIRTHDAY, style = CoachType.Body)
    BirthdayEntry(birthday, vm::editBirthday, vm::saveBirthday)
}

/** The dialogs both partner screens use. Each is a [SecureDialog], so it hides while the app is locked. */
@Composable
internal fun PartnerDialogs(vm: PartnerViewModel) {
    val ask by vm.ask.collectAsStateWithLifecycle()
    val outgoing by vm.outgoing.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val s by vm.state.collectAsStateWithLifecycle()
    val hidden by vm.qrHidden.collectAsStateWithLifecycle()
    val closeAsked by vm.closeAsked.collectAsStateWithLifecycle()
    val kept by vm.keptUntil.collectAsStateWithLifecycle()
    val context = LocalContext.current
    when (val a = ask) {
        null -> Unit
        PartnerAsk.Stop -> SecureDialog(PartnerCopy.STOP, vm::cancelAsk) {
            // Never asks why.
            Text(PartnerCopy.STOP_BODY, style = CoachType.Body)
            PageButton(PartnerCopy.STOP, vm::confirmStop, strong = true)
            PageButton(PartnerCopy.GO_BACK, vm::cancelAsk)
            QuietButton(PartnerCopy.WORRIED, vm::worried)
        }
        PartnerAsk.Reset -> SecureDialog(PartnerCopy.RESET, vm::cancelAsk) {
            val owner = s.owner
            val today = s.today
            Text(PartnerCopy.RESET_BODY, style = CoachType.Body)
            owner?.lastSentExpires?.takeIf { today != null && it >= today }?.let {
                Text(PartnerCopy.keptUntil(it), style = CoachType.BodyStrong)
            }
            // The old link has sent something: offer its STOP first, before it's replaced.
            val canStop = owner != null && owner.seq > 0L
            if (canStop) {
                PageButton(PartnerCopy.RESET_STOP_FIRST, vm::confirmResetWithStop, strong = true)
                Text(PartnerCopy.RESET_STOPS_NOW, style = CoachType.Body)
            }
            PageButton(PartnerCopy.RESET, vm::confirmReset, strong = !canStop)
            PageButton(PartnerCopy.GO_BACK, vm::cancelAsk)
        }
        PartnerAsk.Remove -> SecureDialog(PartnerCopy.REMOVE, vm::cancelAsk) {
            Text(PartnerCopy.REMOVE_BODY, style = CoachType.Body)
            PageButton(PartnerCopy.REMOVE, vm::confirmRemove, strong = true)
            PageButton(PartnerCopy.GO_BACK, vm::cancelAsk)
        }
        is PartnerAsk.Replace -> SecureDialog(PartnerCopy.REPLACE_TITLE, vm::cancelAsk) {
            Text(PartnerCopy.replaceBody(a.name), style = CoachType.Body)
            PageButton(PartnerCopy.REPLACE_CONFIRM, { vm.confirmReplace(a) }, strong = true)
            PageButton(PartnerCopy.GO_BACK, vm::cancelAsk)
        }
        // Guidance's existing groups for someone hurting or frightening you: no new advice here.
        PartnerAsk.Worried -> SecureDialog(PartnerCopy.WORRIED, vm::cancelAsk) {
            Text(Guidance.UK_ONLY, style = CoachType.BodyStrong)
            worriedGroups.forEach { UrgentCard(it) }
            PageButton("OK", vm::cancelAsk, strong = true)
        }
    }
    outgoing?.let { out ->
        var qr by remember(out) { mutableStateOf(false) }
        // A STOP can't be made again, so back and taps outside never close it: only Done, after asking once.
        SecureDialog(if (out.stop) PartnerCopy.STOPPED_TITLE else PartnerCopy.OUT_TITLE, vm::closeOutgoing, dismissible = !out.stop) {
            if (out.stop) {
                Text(PartnerCopy.STOPPED_SEND, style = CoachType.Body)
                out.until?.let { Text(PartnerCopy.stoppedUntil(it), style = CoachType.BodyStrong) }
            } else {
                Text(PartnerCopy.OUT_BODY, style = CoachType.Body)
                // What it holds, as their phone will show it.
                out.holds.forEach { Text(it, style = CoachType.BodyStrong) }
            }
            // Only these two count as sending it: closing it unsent leaves what she's told as it was.
            PageButton(PartnerCopy.SHARE_TEXT, { vm.shared(out); shareText(context, out.text) }, strong = true)
            if (qr) {
                HidingQr(out.text, PartnerCopy.UPDATE_QR, hidden, vm::hideQr, vm::showQr)
            } else {
                PageButton(PartnerCopy.SHOW_QR, { vm.shared(out); qr = true })
            }
            if (closeAsked) {
                Text(PartnerCopy.CLOSE_UNSENT, style = CoachType.BodyStrong, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            PageButton(PartnerCopy.DONE, vm::doneOutgoing)
            if (out.stop) QuietButton(PartnerCopy.WORRIED, vm::worried)
        }
    }
    message?.let { m ->
        val date = kept
        NoticeDialog(if (m == PartnerMessage.STOPPED_KEPT && date != null) PartnerCopy.stoppedKept(date) else m.text, vm::dismissMessage)
    }
}

/** The "Someone hurting or frightening you" groups, as Get help now shows them. */
internal val worriedGroups = Guidance.urgent.filter { g -> g.signs.any { it.startsWith("Someone hurting or frightening you") } }

/** Android's share sheet, with the encrypted update only. Never the clipboard. */
private fun shareText(context: Context, text: String) {
    runCatching { context.startActivity(shareChooser(context, text)) }
}

/** The share sheet for an update, without Orbit itself in it. */
internal fun shareChooser(context: Context, text: String): Intent {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    return Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
}
