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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.CycleView
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import java.time.YearMonth

class CycleLinks(
    val back: () -> Unit,
    val help: () -> Unit,
    val pregnancy: () -> Unit,
    val share: () -> Unit = {},
    val partner: () -> Unit = {},
)

/** The cycle screen. Screenshots are blocked while it shows. */
@Composable
fun CycleScreen(vm: CycleViewModel, go: CycleLinks) = SecureScreen { CycleContent(vm, go) }

/**
 * Everything on the cycle screen, without the screenshot block (only the debug gallery calls this directly). It leads
 * with one large sentence (when paused, tracking or a pregnancy is recorded), then the calendar, quick log and details.
 * Whenever a pregnancy is recorded, the UK line and the pregnancy bleeding cards and Get help now come straight under
 * that sentence, set up or not (R114, R116). Whenever estimates are paused after a pregnancy, the after-pregnancy advice
 * shows: with a pregnancy recorded again, only [AfterAdvice] under its heading, below the bleeding cards. The pregnancy
 * page link shows in every state.
 */
@Composable
fun CycleContent(vm: CycleViewModel, go: CycleLinks) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val setup by vm.setup.collectAsStateWithLifecycle()
    val birthday by vm.birthday.collectAsStateWithLifecycle()
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            PageHeader(CycleCopy.TITLE, go.back)
            GetHelpButton(go.help, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val s = ui.settings
                val v = ui.view
                val today = ui.today
                when {
                    ui.status == PageStatus.UNREADABLE -> Text(CycleCopy.UNREADABLE, style = CoachType.Body)
                    ui.status == PageStatus.LOADING || s == null || v == null || today == null -> Unit
                    else -> {
                        val draft = setup
                        // The headline leads whenever there's more than the setup form: paused, a pregnancy recorded
                        // (set up or not, R116), or tracking.
                        if (s.paused || (s.pregnancyRecorded && !s.enabled) || (draft == null && s.enabled)) Lead(cycleHeadline(s, v), go)
                        // R108, R114 (a): before anything else, so every way of logging (calendar or quick log) passes it.
                        if (s.pregnancyRecorded) PregnancyBleeding(go)
                        if (s.paused) PausedSection(vm, recorded = s.pregnancyRecorded)
                        val quietSetup = s.paused || s.pregnancyRecorded
                        when {
                            draft != null -> CycleSetup(s, ui.age, draft, birthday, vm, canCancel = s.enabled || quietSetup)
                            // During or after a pregnancy, setup waits behind a quiet button: nothing offers trying for a
                            // baby unasked (R114 g).
                            !s.enabled && quietSetup -> QuietButton(CycleCopy.SETUP_TITLE, vm::openSetup)
                            !s.enabled -> CycleSetup(s, ui.age, SetupDraft(), birthday, vm, canCancel = false)
                            else -> MainSections(ui, s, v, vm)
                        }
                    }
                }
                // In every state, so the pregnancy page can always be reached from here.
                QuietButton(CycleCopy.PREGNANCY_PAGE, go.pregnancy)
                // Task 8: sharing for her once her cycle can be read, and partner updates in every state, including
                // before setup and while loading, for someone who only receives them.
                if (ui.status == PageStatus.READY) QuietButton(PartnerCopy.SHARE_TITLE, go.share)
                QuietButton(PartnerCopy.TITLE, go.partner)
            }
        }
    }
    CycleDialogs(vm)
}

/**
 * The shared after-pregnancy advice (R97) while estimates are paused. With a pregnancy recorded again (R114 b), only
 * [AfterAdvice], as the pregnancy page shows it, under the heading Get help now uses for it: the after-pregnancy urgent
 * cards would sit, unlabelled, beside the pregnancy ones. Resume only when no pregnancy is recorded again.
 */
@Composable
private fun PausedSection(vm: CycleViewModel, recorded: Boolean) {
    if (recorded) {
        PageHeading(HelpCopy.AFTER)
        AfterAdvice()
        return
    }
    PageButton(CycleCopy.RESUME, vm::openResume, strong = true)
    AfterPregnancyHelp()
    SupportSection()
}

/**
 * R108: while a pregnancy is recorded, bleeding needs urgent advice: Guidance's own bleeding groups, then Get help now.
 * The cards have 999 and 111 buttons, so the UK line leads, as in [AfterPregnancyHelp] (R116).
 */
@Composable
private fun PregnancyBleeding(go: CycleLinks) {
    Text(Guidance.UK_ONLY, style = CoachType.BodyStrong)
    pregnancyBleeding.forEach { UrgentCard(it) }
    GetHelpButton(go.help)
}

@Composable
private fun Lead(h: Headline, go: CycleLinks) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(h.text, style = CoachType.H1.copy(fontSize = CoachType.H1.fontSize * 1.15f, lineHeight = CoachType.H1.lineHeight * 1.15f), modifier = Modifier.semantics { heading() })
        Text(h.body, style = CoachType.Body.copy(color = CoachColors.Soft))
        // R107: protection and a recorded pregnancy are changed on the pregnancy page.
        if (h.kind == HeadlineKind.CARE || h.kind == HeadlineKind.PREGNANCY) PageButton(CycleCopy.OPEN_PREGNANCY, go.pregnancy)
    }
}

@Composable
private fun MainSections(ui: CycleUi, s: CycleSettings, v: CycleView, vm: CycleViewModel) {
    val today = ui.today ?: return
    cycleDetailLines(s, v).forEach { Text(it, style = CoachType.BodyStrong) }
    pregnancyTestLine(s, v, ui.age)?.let { line -> CoachCard(color = CoachColors.Row) { Text(line, style = CoachType.Body) } }
    if (showCheckDates(s, v)) {
        CoachCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(CycleCopy.CHECK_DATES, style = CoachType.Body)
                Text(CycleCopy.DATES_RIGHT, style = CoachType.BodyStrong)
                QuietButton(CycleCopy.SEE_DAYS, { vm.showLoggedDays(true) })
                QuietButton(CycleCopy.SEE_SETUP, vm::openSetup)
            }
        }
    }
    ui.prompts.sortedBy { it.ordinal }.forEach { p ->
        CycleCopy.GP[p]?.let { text ->
            CoachCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text, style = CoachType.Body)
                    QuietButton(CycleCopy.GP_HIDE, { vm.dismiss(p) })
                }
            }
        }
    }

    var month by remember { mutableStateOf(YearMonth.from(today)) }
    CycleCalendar(month, today, ui.days, calendarMarks(s, v), legendMarks(s, ui.age), onMonth = { month = it }, onDay = vm::openLog)

    CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PageHeading(CycleCopy.QUICK)
            Bleeding.entries.forEach { f ->
                val on = ui.days[today]?.flow == f
                PageButton(CycleCopy.flowName(f), { vm.quickLog(f) }, strong = on, description = "${CycleCopy.QUICK}: ${CycleCopy.flowName(f)}${if (on) ", logged" else ""}")
            }
            QuietButton(CycleCopy.LOG_TODAY, { vm.openLog(today) })
            // R109: an equal full-size route to any day, for screens where the grid's days are under 48 dp wide.
            QuietButton(CycleCopy.LOG_ANOTHER, vm::openPick)
        }
    }

    if (!estimatesOff(s) && v.usualSymptoms.isNotEmpty()) {
        CoachCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PageHeading(CycleCopy.USUAL)
                Text(v.usualSymptoms.sorted().joinToString(", ") { CycleCopy.symptomName(it) }, style = CoachType.Body)
            }
        }
    }
    if (!estimatesOff(s) && v.lengths.isNotEmpty()) {
        CoachCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PageHeading(CycleCopy.LENGTHS)
                Text(v.lengths.joinToString(", ") + " days", style = CoachType.Body)
            }
        }
    }
    if (!estimatesOff(s) && s.goal == CycleGoal.TRYING && ui.age == AgeCheck.ADULT) {
        CoachCard {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PageHeading(CycleCopy.PREPARING)
                Guidance.preparing.forEach { GuidanceText(it) }
                Text("Checked ${Guidance.CHECKED}", style = CoachType.Small)
            }
        }
    }

    // Nothing would come while estimates are off, so the switch isn't shown then.
    if (!estimatesOff(s)) CoachCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .toggleable(value = s.periodReminder, role = Role.Switch, onValueChange = vm::setReminder),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(CycleCopy.REMINDER, style = CoachType.BodyStrong, modifier = Modifier.weight(1f).padding(end = 12.dp))
                OrbitToggle(s.periodReminder, null)
            }
            Text(CycleCopy.REMINDER_INFO, style = CoachType.Body.copy(color = CoachColors.Soft))
        }
    }

    if (s.pregnancyEndedOn != null && !s.paused && !s.pregnancyRecorded) QuietButton(CycleCopy.RESUME_CHANGE, vm::openResume)
    QuietButton(CycleCopy.EDIT_SETUP, vm::openSetup)
}

@Composable
private fun CycleDialogs(vm: CycleViewModel) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val resume by vm.resume.collectAsStateWithLifecycle()
    val listed by vm.loggedDays.collectAsStateWithLifecycle()
    val pick by vm.pick.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    log?.let { CycleLogSheet(it, vm) }
    resume?.let { r ->
        SecureDialog(CycleCopy.RESUME_TITLE, vm::closeResume) {
            Text(CycleCopy.RESUME_BODY, style = CoachType.Body)
            Text(CycleCopy.resumeRange(ui.settings?.pregnancyEndedOn), style = CoachType.Body)
            // R107: resuming doesn't bring estimates back while protection is on (or unknown).
            if (ui.settings?.care?.careMode != false) Text(CycleCopy.RESUME_PROTECTED, style = CoachType.BodyStrong)
            DateField(CycleCopy.RESUME_TITLE, r.date, vm::editResume)
            r.error?.let { Problem(it) }
            PageButton(CycleCopy.RESUME_SAVE, vm::saveResume, strong = true)
            PageButton(CycleCopy.CANCEL, vm::closeResume)
        }
    }
    if (listed) {
        SecureDialog(CycleCopy.LOGGED_TITLE, { vm.showLoggedDays(false) }) {
            val days = ui.days.values.sortedByDescending { it.date }
            if (days.isEmpty()) Text(CycleCopy.NOTHING_LOGGED, style = CoachType.Body)
            val today = ui.today
            days.forEach { d ->
                val label = if (today == null) CycleCopy.DAY.format(d.date) else dayLabel(d.date, d, today, CalendarMarks(null, null), withYear = true)
                PageButton(label, { vm.showLoggedDays(false); vm.openLog(d.date) })
            }
            PageButton("OK", { vm.showLoggedDays(false) }, strong = true)
        }
    }
    pick?.let { p ->
        SecureDialog(CycleCopy.LOG_ANOTHER, vm::closePick) {
            DateField(CycleCopy.LOG_ANOTHER_DATE, p.date, vm::editPick)
            p.error?.let { Problem(it) }
            PageButton(CycleCopy.OPEN_DAY, vm::openPicked, strong = true)
            PageButton(CycleCopy.LOGGED_TITLE, { vm.closePick(); vm.showLoggedDays(true) })
            QuietButton(CycleCopy.CANCEL, vm::closePick)
        }
    }
    notice?.let { n ->
        NoticeDialog(if (n == CycleNotice.REFUSED) CycleCopy.REFUSED else CycleCopy.NOT_SAVED, vm::dismissNotice)
    }
}

/** Today's cycle cards: the one-time suggestion, and the local coach's line. Neither changes a plan or a workout. */
@Composable
fun CycleTodayCards(state: CycleToday, onOpen: () -> Unit, onLater: () -> Unit) {
    if (!state.suggest && state.line == null) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.suggest) {
            CoachCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PageHeading(CycleCopy.SUGGEST_TITLE)
                    Text(CycleCopy.SUGGEST_BODY, style = CoachType.Body)
                    PageButton(CycleCopy.SUGGEST_OPEN, onOpen, strong = true)
                    QuietButton(CycleCopy.SUGGEST_LATER, onLater)
                }
            }
        }
        state.line?.let { CoachCard(color = CoachColors.Row) { Text(it, style = CoachType.Body) } }
    }
}
