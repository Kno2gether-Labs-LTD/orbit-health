package dev.avijit.orbithealth.ui.cycle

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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.ui.coach.CoachField
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Fixed text. The neutral lines also show after a pregnancy ends, so they never mention a baby or what happened. */
object PregnancyCopy {
    const val PAGE = "Cycle & pregnancy"
    const val TITLE = "Pregnancy"
    const val NEUTRAL_TITLE = "Your support"
    const val HERE = "We're here whatever happened"
    const val PAST_DUE = "Past your due date: your maternity team will guide you"
    const val ESTIMATE = "This is an estimate from your last period, until a scan gives you a date."
    const val FROM_SCAN = "From your scan date."
    const val CHECK_DATE = "Check your due date, and your phone's date."
    const val NO_DATES = "No dates added. You can add them below if you want to."
    const val UNREADABLE = "This page can't be read right now, so protection is treated as on. Nothing has changed."

    const val END = "Pregnancy has ended"
    const val END_BODY = "This clears your dates and week from Orbit straight away, and pauses cycle estimates. Protection stays on."
    const val END_CONFIRM = "Yes, it has ended"
    const val GO_BACK = "Go back"

    const val MISTAKE = "Recorded by mistake? Remove it"
    const val MISTAKE_TITLE = "Remove this record?"
    const val MISTAKE_BODY = "Only use this if you weren't pregnant. It doesn't pause cycle estimates. Protection stays on, and " +
        "you'll need to confirm exercise again."
    const val MISTAKE_CONFIRM = "I wasn't pregnant: remove it"

    const val RETURN = "Return to usual plans"
    const val RETURN_BODY = "Check with your midwife, GP or physio first. This turns protection off, so your usual training comes " +
        "back, and it clears your exercise confirmation."
    const val RETURN_INFO = "Protection stays on until you choose this. Check with your midwife, GP or physio first."
    const val RETURN_CONFIRM = "I've checked: return to usual plans"
    const val RETURN_BLOCKED = "This isn't available while a pregnancy is recorded. You don't need to change anything now. If " +
        "things change, first choose \"Pregnancy has ended\" or \"Recorded by mistake? Remove it\" on this page, then come " +
        "back to this."

    const val EXERCISE = "My midwife or doctor says exercise is OK for me"
    const val EXERCISE_INFO = "This has to come from your midwife or doctor. Orbit can't tell you if exercise is OK for you. " +
        "Training is paused until you confirm it, and pauses again if you turn it off."
    const val EXERCISE_BODY = "Only confirm this if your midwife or doctor has told you so."
    /** R90. Never says or suggests that the workouts are safe. */
    const val EXERCISE_SCOPE = "This only covers the workouts Orbit shows, not advice from the AI coach. It doesn't mean " +
        "they're right for you: your midwife's or doctor's advice comes first."
    const val EXERCISE_CONFIRM = "Yes, they've told me"

    const val NOT_SAVED = "That didn't save. Please try again."
    const val REFUSED = "That can't be saved right now. Nothing has changed. If you're adding dates, check them and your birthday."
    const val PROTECTION_ON = "Protection is still on. It stays on until you choose Return to usual plans."
    const val RESET = "Your new due date counts as a new pregnancy here. Exercise needs to be confirmed again, and sharing your week " +
        "has been turned off."

    const val NOT_A_DATE = "Enter a real date as day, month and year, like 31.01.2027."
    const val DUE_RANGE = "Check the date. A due date can be up to 21 days ago or up to 280 days from now."
    const val PERIOD_FUTURE = "Your last period can't start in the future. Check the date."
    const val PERIOD_RANGE = "Check the date and cycle length. They don't give a due date Orbit can use."
    const val LENGTH_RANGE = "Enter a cycle length from 21 to 35 days."
    const val NOT_A_BIRTHDAY = "Enter your real birthday as day, month and year, like 31.01.1994."

    const val DATES_TITLE = "Check your date"
    const val DATES_CONFIRM = "Save this date"
    const val DATES_BODY = "Saving this turns protection on, or keeps it on. Training pauses until you've confirmed that your " +
        "midwife or doctor says exercise is OK for you. Protection stays on until you choose Return to usual plans."
    const val MORE = "If something changes"
    const val UNDER_18 = "You need to be 18 or over to add dates. The \"I'm pregnant\" switch in coach mode settings works at any age."
    /** Every screen that asks for a birthday says this, so she knows where it goes. */
    const val PROFILE_BIRTHDAY = "This is your profile birthday: Orbit uses it across the app, not only here."
    const val NEEDS_BIRTHDAY = "Dates can be added from age 18, so Orbit needs your birthday first. $PROFILE_BIRTHDAY The " +
        "\"I'm pregnant\" switch in coach mode settings works without one."
    const val BIRTHDAY_LABEL = "Your profile birthday"

    const val SWITCH_ON_TITLE = "Turn on \"I'm pregnant\"?"
    const val SWITCH_ON_BODY = "This turns protection on. Training pauses until you've confirmed that your midwife or doctor says " +
        "exercise is OK for you. Protection stays on until you choose Return to usual plans, even if you turn this switch off."
    const val SWITCH_ON_CONFIRM = "Turn it on"
    const val SWITCH_OFF_TITLE = "Turn off \"I'm pregnant\"?"
    const val SWITCH_OFF_BODY = "If you haven't added dates, this also clears what's recorded and pauses cycle estimates. If you " +
        "have, they stay until you choose \"Pregnancy has ended\" on the pregnancy page. Protection stays on until you choose " +
        "Return to usual plans."
    const val SWITCH_OFF_CONFIRM = "Turn it off"
    /** After the switch is turned off and nothing is recorded any more. */
    const val SWITCH_OFF_DONE = "We're here whatever happened. The switch is off, and protection is still on. To turn " +
        "protection off, go to Return to usual plans."
    /** After the switch is turned off, while dates keep a pregnancy recorded. */
    const val SWITCH_OFF_KEPT = "We're here whatever happened. The switch is off, and protection is still on. Your dates stay " +
        "recorded until you choose \"Pregnancy has ended\" on the pregnancy page."
    /** When the save couldn't tell whether dates are still recorded: right either way. */
    const val SWITCH_OFF_UNKNOWN = "We're here whatever happened. The switch is off, and protection is still on. If you added " +
        "dates, they stay recorded until you choose \"Pregnancy has ended\" on the pregnancy page."
    const val OPEN_PAGE = "Open the pregnancy page"
    const val REMOVED = "The record has been removed."
    const val SWITCH_INFO = "Turning this off doesn't turn off protection."
    /** Task 8's one offer after an end. It never says what ended. */
    const val OFFER = "Your partner may still see the week you shared until it expires. You can send them an update now if you want to."
    const val OFFER_SEND = "Send your partner an update"
    const val OFFER_LATER = "Not now"
}

class PregnancyLinks(val back: () -> Unit, val help: () -> Unit, val modeSettings: () -> Unit, val share: () -> Unit = {})

private val DUE_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

private fun plural(n: Int, unit: String) = if (n == 1) "1 $unit" else "$n ${unit}s"

/** The pregnancy page. With nothing recorded but protection on, it never names a pregnancy unless she opens [PregnancyCopy.MORE]. */
@Composable
fun PregnancyScreen(vm: PregnancyViewModel, go: PregnancyLinks) = SecureScreen {
    val s by vm.state.collectAsStateWithLifecycle()
    val ready = s.status == PageStatus.READY
    val neutral = !ready || (!s.recorded && (s.careMode || s.paused))
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader(if (neutral) PregnancyCopy.NEUTRAL_TITLE else PregnancyCopy.TITLE, go.back)
            GetHelpButton(go.help, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val offer by vm.offerUpdate.collectAsStateWithLifecycle()
                if (offer) UpdateOffer(vm, go)
                when {
                    s.status == PageStatus.LOADING -> PreviewLimits() // protection may be on
                    s.status == PageStatus.UNREADABLE -> {
                        Text(PregnancyCopy.UNREADABLE, style = CoachType.Body)
                        PreviewLimits()
                    }
                    s.recorded -> RecordedPage(s, vm, go)
                    neutral -> AfterPage(s, vm, go)
                    else -> DatesCard(s, vm, go, "Add your dates")
                }
            }
        }
    }
    PregnancyDialogs(vm, s)
}

/** Task 8: after an end, if her partner may still see a week she shared. Quiet, one tap to ignore, and back until sent. */
@Composable
private fun UpdateOffer(vm: PregnancyViewModel, go: PregnancyLinks) = CoachCard(color = CoachColors.Row) {
    // Back from the sharing screen: the offer goes only if the update was actually sent.
    LaunchedEffect(Unit) { vm.recheckOffer() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(PregnancyCopy.OFFER, style = CoachType.Body)
        QuietButton(PregnancyCopy.OFFER_SEND, go.share)
        QuietButton(PregnancyCopy.OFFER_LATER, vm::dismissOffer)
    }
}

@Composable
internal fun PreviewLimits() = Text(PREVIEW_LIMITS, style = CoachType.Body)

@Composable
private fun PreviewCard() = CoachCard(color = CoachColors.Row) { PreviewLimits() }

@Composable
private fun RecordedPage(s: PregnancyUi, vm: PregnancyViewModel, go: PregnancyLinks) {
    if (!s.clearing) WeekText(s.week)
    if (s.careMode) {
        PreviewCard()
        ExerciseCard(s, vm)
    }
    // Recorded again while estimates are still paused from an earlier pregnancy: the advice for after one still applies.
    if (s.paused) AfterAdvice()
    DatesCard(s, vm, go, if (s.week == null) "Add your dates" else "Change your dates")
    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PageHeading("Good to know")
            Guidance.pregnancy.forEach { GuidanceText(it) }
            Text("Checked ${Guidance.CHECKED}", style = CoachType.Small)
        }
    }
    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PageHeading("If it has ended")
            Text(PregnancyCopy.HERE + ".", style = CoachType.Body)
            PageButton(PregnancyCopy.END, vm::askEnd)
        }
    }
    ReturnCard(vm)
    // Last and on its own, well away from ending a pregnancy.
    QuietButton(PregnancyCopy.MISTAKE, vm::askMistake, Modifier.padding(top = 24.dp))
}

@Composable
private fun WeekText(week: WeekLine?) {
    when (week) {
        null -> Text(PregnancyCopy.NO_DATES, style = CoachType.Lead)
        WeekLine.PastDue -> Text(PregnancyCopy.PAST_DUE, style = CoachType.Title)
        WeekLine.CheckDate -> Text(PregnancyCopy.CHECK_DATE, style = CoachType.Lead)
        is WeekLine.Week -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${plural(week.week, "week")} and ${plural(week.day, "day")}", style = CoachType.H1)
            Text("Due date: ${DUE_DATE.format(week.due)}", style = CoachType.Body)
            Text(if (week.estimate) PregnancyCopy.ESTIMATE else PregnancyCopy.FROM_SCAN, style = CoachType.Body.copy(color = CoachColors.Soft))
        }
    }
}

/** Nothing is recorded, but protection is on or estimates are paused. */
@Composable
private fun AfterPage(s: PregnancyUi, vm: PregnancyViewModel, go: PregnancyLinks) {
    if (s.paused) Text(PregnancyCopy.HERE, style = CoachType.H1, modifier = Modifier.semantics { heading() })
    if (s.careMode) PreviewCard()
    if (s.paused) {
        AfterAdvice()
        SupportSection()
    }
    if (s.careMode) {
        ExerciseCard(s, vm)
        ReturnCard(vm)
    }
    var more by remember { mutableStateOf(false) }
    QuietButton(PregnancyCopy.MORE, { more = !more }, state = if (more) "Expanded" else "Collapsed")
    if (more) DatesCard(s, vm, go, "Add pregnancy dates")
}

@Composable
private fun ExerciseCard(s: PregnancyUi, vm: PregnancyViewModel) = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PageHeading("Exercise")
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .toggleable(value = s.exerciseCleared, role = Role.Switch, onValueChange = vm::setExercise),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(PregnancyCopy.EXERCISE, style = CoachType.BodyStrong, modifier = Modifier.weight(1f).padding(end = 12.dp))
            OrbitToggle(s.exerciseCleared, null)
        }
        Text(PregnancyCopy.EXERCISE_INFO, style = CoachType.Body.copy(color = CoachColors.Soft))
        Text(PregnancyCopy.EXERCISE_SCOPE, style = CoachType.Body.copy(color = CoachColors.Soft))
    }
}

@Composable
private fun ReturnCard(vm: PregnancyViewModel) = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeading("Your usual plans")
        Text(PregnancyCopy.RETURN_INFO, style = CoachType.Body)
        PageButton(PregnancyCopy.RETURN, vm::askReturn)
    }
}

/** Only for adults. Otherwise it explains why, asks for a missing birthday, and says the switch still works. */
@Composable
private fun DatesCard(s: PregnancyUi, vm: PregnancyViewModel, go: PregnancyLinks, title: String) = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeading(title)
        when (s.age) {
            AgeCheck.ADULT -> DatesForm(vm)
            AgeCheck.UNDER_18 -> Text(PregnancyCopy.UNDER_18, style = CoachType.Body)
            AgeCheck.UNKNOWN -> {
                val birthday by vm.birthday.collectAsStateWithLifecycle()
                Text(PregnancyCopy.NEEDS_BIRTHDAY, style = CoachType.Body)
                BirthdayEntry(birthday, vm::editBirthday, vm::saveBirthday)
            }
        }
        if (s.age != AgeCheck.ADULT) QuietButton("Coach mode settings", go.modeSettings)
    }
}

@Composable
private fun DatesForm(vm: PregnancyViewModel) {
    val draft by vm.draft.collectAsStateWithLifecycle()
    Text("Use the due date from your scan if you have one.", style = CoachType.Body)
    Column(Modifier.selectableGroup()) {
        Choice("Due date from a scan", draft.scan) { vm.edit { it.copy(scan = true) } }
        Choice("First day of my last period", !draft.scan) { vm.edit { it.copy(scan = false) } }
    }
    DateField("Date", draft.date) { text -> vm.edit { it.copy(date = text) } }
    if (!draft.scan) {
        Text("Usual cycle length, 21 to 35 days", style = CoachType.Body)
        CoachField(draft.length, { text -> vm.edit { it.copy(length = text) } }, "28", "Usual cycle length in days", numeric = true, imeAction = ImeAction.Done)
        Text(PregnancyCopy.ESTIMATE, style = CoachType.Body.copy(color = CoachColors.Soft))
    }
    draft.error?.let { Problem(it) }
    PageButton("Check this date", vm::reviewDates)
}

/** The profile birthday, the same on every screen that asks for it. */
@Composable
internal fun BirthdayEntry(draft: BirthdayDraft, onEdit: (String) -> Unit, onSave: () -> Unit) {
    DateField(PregnancyCopy.BIRTHDAY_LABEL, draft.date, onEdit)
    draft.error?.let { Problem(it) }
    PageButton("Save birthday", onSave)
}

@Composable
internal fun DateField(label: String, value: String, onValue: (String) -> Unit) {
    Text("$label: day, month and year", style = CoachType.Body)
    CoachField(value, onValue, "DD.MM.YYYY", "$label: day, month and year", numeric = true, imeAction = ImeAction.Done)
}

@Composable
internal fun Choice(text: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(CoachColors.Violet, CoachColors.Soft))
        Text(text, style = CoachType.Body, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun PregnancyDialogs(vm: PregnancyViewModel, s: PregnancyUi) {
    val ask by vm.ask.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val shown = ask
    val confirm = { if (shown != null) vm.confirm(shown) } // only the question on screen
    when (shown) {
        null -> Unit
        is PregnancyAsk.Dates -> SecureDialog(PregnancyCopy.DATES_TITLE, vm::cancel) {
            Text("Due date: ${DUE_DATE.format(shown.info.due)}", style = CoachType.BodyStrong)
            if (!shown.info.fromScan) Text(PregnancyCopy.ESTIMATE, style = CoachType.Body)
            Text(PregnancyCopy.DATES_BODY, style = CoachType.Body)
            PreviewLimits()
            PageButton(PregnancyCopy.DATES_CONFIRM, confirm, strong = true)
            PageButton("Cancel", vm::cancel)
        }
        PregnancyAsk.End -> SecureDialog(PregnancyCopy.END, vm::cancel) {
            Text(PregnancyCopy.END_BODY, style = CoachType.Body)
            PageButton(PregnancyCopy.END_CONFIRM, confirm, strong = true)
            PageButton(PregnancyCopy.GO_BACK, vm::cancel)
        }
        PregnancyAsk.Mistake -> MistakeDialog(confirm, vm::cancel)
        PregnancyAsk.ReturnToUsual -> SecureDialog(PregnancyCopy.RETURN, vm::cancel) {
            Text(PregnancyCopy.RETURN_BODY, style = CoachType.Body)
            PageButton("Not now", vm::cancel, strong = true)
            PageButton(PregnancyCopy.RETURN_CONFIRM, confirm)
        }
        PregnancyAsk.ClearExercise -> SecureDialog(PregnancyCopy.EXERCISE, vm::cancel) {
            Text(PregnancyCopy.EXERCISE_BODY, style = CoachType.Body)
            Text(PregnancyCopy.EXERCISE_INFO, style = CoachType.Body)
            Text(PregnancyCopy.EXERCISE_SCOPE, style = CoachType.Body)
            PageButton("Not now", vm::cancel, strong = true)
            PageButton(PregnancyCopy.EXERCISE_CONFIRM, confirm)
        }
    }
    notice?.let { n ->
        val text = when (n) {
            PregnancyNotice.NOT_SAVED -> PregnancyCopy.NOT_SAVED
            PregnancyNotice.REFUSED -> PregnancyCopy.REFUSED
            PregnancyNotice.RETURN_BLOCKED -> PregnancyCopy.RETURN_BLOCKED
            PregnancyNotice.RESET -> PregnancyCopy.RESET
            PregnancyNotice.BIRTHDAY_NOT_SAVED -> PregnancyCopy.NOT_SAVED
        }
        // Only for a pregnancy or protection change. Never with RETURN_BLOCKED, which would send her back to the same button.
        NoticeDialog(text, vm::dismissNotice, protectionOn = s.careMode && n in PROTECTION_NOTICES)
    }
}

private val PROTECTION_NOTICES = setOf(PregnancyNotice.NOT_SAVED, PregnancyNotice.REFUSED)

/** The same wording wherever she removes a record made by mistake. Going back is the main button. */
@Composable
internal fun MistakeDialog(onConfirm: () -> Unit, onCancel: () -> Unit) = SecureDialog(PregnancyCopy.MISTAKE_TITLE, onCancel) {
    Text(PregnancyCopy.MISTAKE_BODY, style = CoachType.Body)
    PageButton(PregnancyCopy.GO_BACK, onCancel, strong = true)
    QuietButton(PregnancyCopy.MISTAKE_CONFIRM, onConfirm, Modifier.padding(top = 12.dp))
}

@Composable
internal fun NoticeDialog(text: String, onClose: () -> Unit, protectionOn: Boolean = false, more: @Composable () -> Unit = {}) =
    SecureDialog("Please note", onClose) {
        Text(text, style = CoachType.Body)
        if (protectionOn) Text(PregnancyCopy.PROTECTION_ON, style = CoachType.Body)
        more()
        PageButton("OK", onClose, strong = true)
    }
