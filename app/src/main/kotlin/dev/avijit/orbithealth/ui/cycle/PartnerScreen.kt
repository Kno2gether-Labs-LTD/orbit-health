package dev.avijit.orbithealth.ui.cycle

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.security.LocalLockPrivacy
import dev.avijit.orbithealth.ui.agent.rememberQrScanner
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

class PartnerLinks(val back: () -> Unit, val help: () -> Unit, val share: () -> Unit)

/**
 * His side: the updates she sends, and nothing else. It has its own route, so it works without cycle tracking. It
 * shows the ranges with their "as of" date, the never-contraception note and when to try, and never a countdown, a due
 * date or a pregnancy reminder. Stopped, expired and empty all say [PartnerCopy.NOTHING].
 *
 * [shared] is text shared to Orbit: it's read only once the app is unlocked and the page has loaded, then cleared.
 */
@Composable
fun PartnerScreen(vm: PartnerViewModel, go: PartnerLinks, shared: MutableStateFlow<String?> = MutableStateFlow(null)) = SecureScreen {
    val locked = LocalLockPrivacy.current.locked
    val s by vm.state.collectAsStateWithLifecycle()
    val waiting by shared.collectAsStateWithLifecycle()
    LaunchedEffect(locked, waiting, s.status, s.age) {
        if (locked || waiting == null || s.status != PageStatus.READY) return@LaunchedEffect
        val text = shared.getAndUpdate { null } ?: return@LaunchedEffect
        if (s.age == AgeCheck.ADULT) vm.receiveShared(text) // otherwise it's dropped unread
    }
    if (locked) return@SecureScreen
    val scan = rememberQrScanner(vm::scanned, vm::cameraDenied, PartnerCopy.SCAN_PROMPT)
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader(PartnerCopy.TITLE, go.back)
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
                        // Removing a link always works.
                        if (s.partner != null) QuietButton(PartnerCopy.REMOVE, vm::askRemove)
                    }
                    s.partner != null -> Received(s, vm, scan)
                    else -> CoachCard {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PageHeading(PartnerCopy.GET_TITLE)
                            Text(PartnerCopy.GET_BODY, style = CoachType.Body)
                            PageButton(PartnerCopy.SCAN_THEIR_CODE, scan, strong = true)
                        }
                    }
                }
                QuietButton(PartnerCopy.SHARE_OWN, go.share)
            }
        }
    }
    PartnerDialogs(vm)
}

@Composable
private fun Received(s: PartnerUi, vm: PartnerViewModel, scan: () -> Unit) {
    val partner = s.partner ?: return
    val shown = s.shown
    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PageHeading(PartnerCopy.from(partner.name))
            if (shown == null) Text(PartnerCopy.NOTHING, style = CoachType.Lead)
            else PartnerCopy.lines(shown).forEach { Text(it, style = CoachType.BodyStrong) }
        }
    }
    // Every update is an estimate, a week included.
    if (shown != null) Text(CycleCopy.NOT_CONTRACEPTION, style = CoachType.Body)
    if (shown?.fertileFrom != null) Guidance.preparing.filter { it.id == "preparing_trying" }.forEach { GuidanceText(it) }
    PageButton(PartnerCopy.SCAN, scan, strong = true)
    PasteField(vm)
    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceRow(PartnerCopy.REMINDER, partner.reminder, vm::setReminder)
            Text(PartnerCopy.REMINDER_INFO, style = CoachType.Body.copy(color = CoachColors.Soft))
        }
    }
    QuietButton(PartnerCopy.REMOVE, vm::askRemove)
}

/** For a pasted update, which is longer than an ordinary field allows. Only in memory, never in saved state. */
@Composable
private fun PasteField(vm: PartnerViewModel) {
    val text by vm.paste.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(16.dp)
    Text(PartnerCopy.PASTE_LABEL, style = CoachType.Body)
    BasicTextField(
        value = text,
        onValueChange = vm::editPaste,
        textStyle = OrbitTypography.Body,
        cursorBrush = SolidColor(OrbitPalette.SleepB),
        maxLines = 4,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        modifier = Modifier.semantics { contentDescription = PartnerCopy.PASTE_LABEL },
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().clip(shape).background(OrbitPalette.Ink.copy(alpha = 0.05f)).border(1.dp, OrbitPalette.HairlineWarm, shape)
                    .heightIn(min = 48.dp).padding(PaddingValues(horizontal = 14.dp, vertical = 13.dp)),
            ) { field() }
        },
    )
    PageButton(PartnerCopy.PASTE_ADD, vm::addPasted)
}
