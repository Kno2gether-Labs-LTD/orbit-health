package dev.avijit.orbithealth.ui.cycle

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.cycle.GuidanceItem
import dev.avijit.orbithealth.cycle.UrgentGroup
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

/**
 * Which urgent groups show. [BOTH] hides none, for when the app can't tell which applies. [BOTH_AFTER_FIRST] is the same
 * groups, with the after-pregnancy ones first.
 */
enum class HelpList { PREGNANCY, AFTER, BOTH, BOTH_AFTER_FIRST }

/**
 * Null [s] or [today] means it hasn't been read, or can't be. Whenever the state is doubtful, both lists show: a
 * pregnancy past its due date (she may have given birth without saying so), dates kept with the switch turned off, a
 * switch that can't be read, a pregnancy recorded while estimates are still paused from an earlier one, estimates back
 * on after a pregnancy, and a record removed as a mistake while protection is on.
 */
fun helpListFor(s: CycleSettings?, today: LocalDate?): HelpList {
    if (s == null || today == null || s.pregnantSwitch == null) return HelpList.BOTH
    val due = s.pregnancy?.due
    return when {
        s.pregnancyRecorded -> when {
            due != null && today > due -> HelpList.BOTH
            due != null && s.pregnantSwitch == false -> HelpList.BOTH
            s.paused -> HelpList.BOTH
            else -> HelpList.PREGNANCY
        }
        s.paused -> HelpList.AFTER
        s.ignoreBefore != null -> HelpList.BOTH_AFTER_FIRST
        s.care.careMode -> HelpList.BOTH
        else -> HelpList.PREGNANCY
    }
}

private const val FIRST_WAIT_MS = 5_000L
private const val MAX_WAIT_MS = 60_000L

/**
 * The list for the current state, worked out again whenever [today] gives a new date. Any failure, including in [today],
 * gives [HelpList.BOTH] until a read works. [pause] is the wait before trying again: 5 seconds, doubling each time up to 60,
 * and back to 5 once a read works.
 */
fun helpLists(
    pause: suspend (Long) -> Unit = { delay(it) },
    today: suspend () -> Flow<LocalDate>,
    settings: suspend () -> Flow<CycleSettings>,
): Flow<HelpList> = flow {
    var wait = FIRST_WAIT_MS
    val lists = flow { emitAll(combine(settings(), today()) { s, day -> helpListFor(s, day) }) }
        .onEach { wait = FIRST_WAIT_MS }
        .retryWhen { _, _ -> // including the database library failing to load
            emit(HelpList.BOTH)
            pause(wait)
            wait = minOf(wait * 2, MAX_WAIT_MS)
            true
        }
    emitAll(lists)
}

internal data class HelpSection(val title: String?, val groups: List<UrgentGroup>)

/**
 * For both lists, the 999 groups and the ones in both lists come first, then the rest of each list. The signs that apply
 * to anyone (ANYONE_999 in Guidance) show once, under the after-pregnancy contact, which also says not to drive.
 */
internal fun helpSections(
    list: HelpList,
    urgent: List<UrgentGroup> = Guidance.urgent,
    afterUrgent: List<UrgentGroup> = Guidance.afterUrgent,
): List<HelpSection> = when (list) {
    HelpList.PREGNANCY -> listOf(HelpSection(null, urgent))
    HelpList.AFTER -> listOf(HelpSection(null, afterUrgent))
    HelpList.BOTH, HelpList.BOTH_AFTER_FIRST -> {
        fun UrgentGroup.inBoth() = listOf(urgent, afterUrgent).all { l -> l.any { it.copy(url = null) == copy(url = null) } }
        fun UrgentGroup.first() = inBoth() || dial == listOf("999")
        // The same 999 signs in both lists under different contacts: the ANYONE_999 groups.
        fun UrgentGroup.shared999() = dial == listOf("999") && !inBoth() && (urgent + afterUrgent).count { it.signs == signs } == 2
        // Merged only if there's exactly one in each list. Otherwise (a later edit) nothing is merged, so every group
        // shows as in its own list: a sign may show twice, but none is dropped and nothing crashes.
        val anyoneAfter = afterUrgent.firstOrNull { it.shared999() }
        val anyoneUrgent = urgent.firstOrNull { it.shared999() }
        val merge = anyoneAfter != null && anyoneUrgent != null &&
            afterUrgent.count { it.shared999() } == 1 && urgent.count { it.shared999() } == 1
        fun UrgentGroup.anyone() = merge && shared999()
        val (call999, shared) = urgent.filter { it.first() && !it.anyone() }.partition { !it.inBoth() }
        val after999 = afterUrgent.filter { it.first() && !it.inBoth() && !it.anyone() }
        val pregnancy = HelpSection(HelpCopy.IF_PREGNANT, urgent.filterNot { it.first() })
        val after = HelpSection(HelpCopy.AFTER, afterUrgent.filterNot { it.first() })
        // The pregnancy list's link for these signs (the stroke page) stays with them.
        val anyoneShown = if (merge) listOf(anyoneAfter!!.copy(url = anyoneUrgent!!.url)) else emptyList()
        if (list == HelpList.BOTH) {
            listOf(HelpSection(null, call999 + after999 + anyoneShown + shared), pregnancy, after)
        } else {
            listOf(HelpSection(null, after999 + call999 + anyoneShown + shared), after, pregnancy)
        }
    }
}

internal class Dial(val who: String, val shown: String)

/** Labels for the call buttons. The numbers they dial come only from [UrgentGroup.dial]. */
internal val DIALS: Map<String, Dial> = mapOf(
    "999" to Dial("Emergency services", "999"),
    "111" to Dial("NHS 111", "111"),
    "116123" to Dial("Samaritans", "116 123"),
    "08082000247" to Dial("England helpline", "0808 2000 247"),
    "08000271234" to Dial("Scotland helpline", "0800 027 1234"),
    "08088010800" to Dial("Wales helpline", "0808 80 10 800"),
    "08088021414" to Dial("Northern Ireland helpline", "0808 802 1414"),
    "08088010327" to Dial("Men's Advice Line", "0808 801 0327"),
    "08085002222" to Dial("Rape and sexual abuse support, England and Wales", "0808 500 2222"),
)

private val DIALABLE: Set<String> = (Guidance.urgent + Guidance.afterUrgent).flatMap { it.dial }.toSet()

private val PAGES: Set<String> =
    (Guidance.urgent.mapNotNull { it.url } + (Guidance.preparing + Guidance.pregnancy).mapNotNull { it.url }).toSet()

/** Opens the dialler with [number] filled in, and never places the call. False if it isn't one of ours or can't open. */
fun dialNumber(context: Context, number: String): Boolean =
    number in DIALABLE && open(context, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))

/** Opens one of the fixed NHS pages exactly as written. False if it isn't one of ours or can't open. */
fun openGuidancePage(context: Context, url: String): Boolean = url in PAGES && open(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))

private fun open(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: ActivityNotFoundException) {
    false
} catch (e: SecurityException) {
    false
}

object HelpCopy {
    const val TITLE = "Get help now"
    const val HOW = "Any one of these signs is enough. The call buttons open your phone's dialler. Nothing is called until you " +
        "press call there."
    const val NOT_OPENED = "Your phone couldn't open its dialler. Dial the number yourself."
    const val PAGE_NOT_OPENED = "Your phone couldn't open this page. The advice here works offline."
    const val SUPPORT = "If you'd like someone to talk to"
    const val IF_PREGNANT = "During pregnancy, or if you might be pregnant"
    const val AFTER = "After a pregnancy"
}

/** A full-width button whose text wraps, so large text is never cut off. */
@Composable
internal fun PageButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    strong: Boolean = false,
    description: String? = null,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape)
            .background(if (strong) CoachColors.Ink else CoachColors.Card)
            .border(1.dp, if (strong) CoachColors.Ink else CoachColors.BorderStrong, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, textAlign = TextAlign.Center, style = CoachType.BodyStrong.copy(color = if (strong) CoachColors.Ground else CoachColors.Lilac))
    }
}

/** A quieter action that's still easy to tap. */
@Composable
internal fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, description: String? = null, state: String? = null) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)
            .semantics {
                if (description != null) contentDescription = description
                if (state != null) stateDescription = state
            }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = CoachType.Body.copy(color = CoachColors.Lilac, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)) }
}

@Composable
internal fun PageHeading(text: String, modifier: Modifier = Modifier) =
    Text(text, style = CoachType.H2, modifier = modifier.semantics { heading() })

@Composable
internal fun PageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        BackButton(onBack, Modifier.size(48.dp))
        Text(title, style = CoachType.Title, modifier = Modifier.weight(1f).padding(start = 12.dp).semantics { heading() })
    }
}

/** Always visible on private pages, outside the part that scrolls. */
@Composable
fun GetHelpButton(onClick: () -> Unit, modifier: Modifier = Modifier) = PageButton(HelpCopy.TITLE, onClick, modifier, strong = true)

@Composable
internal fun GuidanceText(item: GuidanceItem) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.title, style = CoachType.BodyStrong, modifier = Modifier.semantics { heading() })
        Text(item.body, style = CoachType.Body)
        item.url?.takeIf { it in PAGES }?.let { NhsPage(it, item.title) }
    }
}

@Composable
private fun NhsPage(url: String, about: String) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    QuietButton("NHS page", { failed = !openGuidancePage(context, url) }, description = "Open the NHS page in your browser: $about")
    if (failed) Problem(HelpCopy.PAGE_NOT_OPENED)
}

@Composable
internal fun Problem(text: String) =
    Text(text, style = CoachType.BodyStrong, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })

/**
 * After a pregnancy, this always goes with the urgent groups or the bleeding advice: [Guidance.NHS_ADVICE] and all the
 * notes.
 */
@Composable
internal fun AfterAdvice() = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(Guidance.NHS_ADVICE, style = CoachType.Body)
        Guidance.afterNotes.forEach { GuidanceText(it) }
    }
}

/** Closed each time it's shown, because it's the only text that names charities. */
@Composable
internal fun SupportSection() {
    var expanded by remember { mutableStateOf(false) }
    CoachCard {
        QuietButton(HelpCopy.SUPPORT, { expanded = !expanded }, state = if (expanded) "Expanded" else "Collapsed")
        if (expanded) {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(Guidance.UK_ONLY, style = CoachType.Body)
                Guidance.support.forEach { GuidanceText(it) }
            }
        }
    }
}

/**
 * Fixed urgent advice that works offline. It shows straight away with whatever [list] holds, which is every group until
 * the state has been read. Nothing here can be shortened, and only the support section is closed.
 */
@Composable
fun GetHelpScreen(list: StateFlow<HelpList>, onBack: () -> Unit) = SecureScreen {
    val shown by list.collectAsStateWithLifecycle()
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            PageHeader(HelpCopy.TITLE, onBack)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(Guidance.UK_ONLY, style = CoachType.BodyStrong)
                Text(HelpCopy.HOW, style = CoachType.Body.copy(color = CoachColors.Soft))
                helpSections(shown).forEach { section ->
                    section.title?.let { PageHeading(it, Modifier.padding(top = 10.dp)) }
                    section.groups.forEach { UrgentCard(it) }
                }
                if (shown != HelpList.PREGNANCY) {
                    AfterAdvice()
                    SupportSection()
                }
            }
        }
    }
}

/**
 * The after-pregnancy advice for pages that show it while estimates are paused: the numbers note, every after-pregnancy
 * urgent group, then [AfterAdvice]. Shared, so these pages can't differ from Get help now.
 */
@Composable
internal fun AfterPregnancyHelp() = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Text(Guidance.UK_ONLY, style = CoachType.BodyStrong)
    Guidance.afterUrgent.forEach { UrgentCard(it) }
    AfterAdvice()
}

@Composable
internal fun UrgentCard(group: UrgentGroup) = CoachCard {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PageHeading(group.contact)
        group.signs.forEach { sign ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("•", style = CoachType.Body.copy(color = CoachColors.Violet), modifier = Modifier.clearAndSetSemantics { })
                Text(sign, style = CoachType.Body, modifier = Modifier.weight(1f))
            }
        }
        group.note?.let { Text(it, style = CoachType.Body.copy(color = CoachColors.Soft)) }
        group.dial.forEach { number ->
            val label = DIALS[number]
            val text = when {
                label == null || number == "999" -> "Call $number"
                number == "111" -> "Call ${label.who}"
                else -> "Call ${label.who}: ${label.shown}"
            }
            val who = if (number == "999") "$text, emergency services" else text
            PageButton(text, { failed = !dialNumber(context, number) }, strong = number == "999", description = "$who, opens your dialler")
        }
        if (failed) Problem(HelpCopy.NOT_OPENED)
        group.url?.let { NhsPage(it, group.contact) }
    }
}
