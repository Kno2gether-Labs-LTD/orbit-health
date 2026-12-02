package dev.avijit.orbithealth.ui.cycle

import android.app.Application
import android.content.Intent
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.commanderBlockedReason
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.platform.ModeEnforcerTest
import dev.avijit.orbithealth.coach.platform.WellbeingTest
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.cycle.UrgentGroup
import dev.avijit.orbithealth.security.LocalLockPrivacy
import dev.avijit.orbithealth.security.LockPrivacy
import dev.avijit.orbithealth.ui.coach.AnswerActions
import dev.avijit.orbithealth.ui.coach.AnswerDialogs
import dev.avijit.orbithealth.ui.coach.CareCopy
import dev.avijit.orbithealth.ui.coach.CarePausedCard
import dev.avijit.orbithealth.ui.coach.EligibilityQuestions
import dev.avijit.orbithealth.ui.coach.LocalCareLink
import dev.avijit.orbithealth.ui.coach.ModeCards
import dev.avijit.orbithealth.ui.coach.ModeContent
import dev.avijit.orbithealth.ui.coach.ModeCopy
import dev.avijit.orbithealth.ui.coach.ModeViewModel
import dev.avijit.orbithealth.ui.coach.careLink
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import dev.avijit.orbithealth.ui.nav.Routes
import dev.avijit.orbithealth.ui.onboarding.ModeChoiceScreen
import dev.avijit.orbithealth.ui.you.YouContent
import dev.avijit.orbithealth.ui.you.YouFacts
import dev.avijit.orbithealth.ui.you.YouLinks
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The pregnancy and Get help now screens, the "I'm pregnant" switch and the screenshot block. Made-up data only. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class PregnancyUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scenario = ActivityScenario.launch(ComponentActivity::class.java)

    @After fun close() = scenario.close()

    private fun show(content: @Composable () -> Unit) {
        scenario.onActivity { it.setContent(content = content) }
        rule.waitForIdle()
    }

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun assertShown(text: String) = assertTrue("missing: $text", count(text) > 0)
    private fun assertHidden(text: String) = assertEquals("shown: $text", 0, count(text))
    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun tapInDialog(text: String) = rule.onNode(hasText(text) and hasClickAction() and hasDialogParent()).performScrollTo().performClick()
    private fun hasDialogParent() = androidx.compose.ui.test.hasAnyAncestor(isDialog())

    private fun window(): Window { lateinit var w: Window; scenario.onActivity { w = it.window }; return w }
    private val Window.secure get() = attributes.flags and FLAG_SECURE != 0

    private fun allText(): String = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .joinToString("\n") { it.config.toString() }

    // ---- Get help now ----

    private fun help(list: HelpList) = show { GetHelpScreen(MutableStateFlow(list), {}) }

    private fun assertGroup(group: UrgentGroup) {
        assertShown(group.contact)
        for (sign in group.signs) assertShown(sign)
        group.note?.let { assertShown(it) }
    }

    @Test fun pregnancyHelpShowsEveryGroup() {
        help(HelpList.PREGNANCY)
        Guidance.urgent.forEach(::assertGroup)
        assertShown(Guidance.UK_ONLY)
        assertHidden(Guidance.NHS_ADVICE)
        assertHidden("Large clots")
        assertHidden(HelpCopy.SUPPORT)
    }

    @Test fun helpAfterwardsShowsEveryGroupAndAllTheAdvice() {
        help(HelpList.AFTER)
        Guidance.afterUrgent.forEach(::assertGroup)
        for (note in Guidance.afterNotes) { assertShown(note.title); assertShown(note.body) }
        assertTrue(rule.onAllNodesWithText(Guidance.NHS_ADVICE).fetchSemanticsNodes().isNotEmpty()) // as well as in the notes
        assertShown(Guidance.UK_ONLY)
        assertHidden("baby")
        assertHidden("NHS page")
        // Never open by default, and the only place charities are named.
        for (item in Guidance.support) assertHidden(item.body)
        assertHidden("Miscarriage")
        assertEquals(1, count(Guidance.UK_ONLY))
        tap(HelpCopy.SUPPORT)
        for (item in Guidance.support) assertShown(item.body)
        assertEquals("again, beside these numbers", 2, count(Guidance.UK_ONLY))
        page(FakePregnancy(FakePregnancy.ENDED)) // this page has no other numbers
        assertHidden(Guidance.UK_ONLY)
        tap(HelpCopy.SUPPORT)
        assertShown(Guidance.UK_ONLY)
    }

    @Test fun anUnknownStateShowsEveryGroupFromBothLists() {
        for (list in listOf(HelpList.BOTH, HelpList.BOTH_AFTER_FIRST)) {
            help(list)
            (Guidance.urgent + Guidance.afterUrgent).forEach { group ->
                for (sign in group.signs) assertShown(sign)
                group.note?.let { assertShown(it) }
            }
            for (note in Guidance.afterNotes) { assertShown(note.title); assertShown(note.body) }
            assertShown(Guidance.UK_ONLY)
            assertTrue(rule.onAllNodesWithText(Guidance.NHS_ADVICE).fetchSemanticsNodes().isNotEmpty())
            val shown = helpSections(list).flatMap { it.groups }
            // Every sign and note from both lists is in the groups, and the only group left out is the repeated one.
            val allSigns = (Guidance.urgent + Guidance.afterUrgent).flatMap { it.signs }.toSet()
            assertEquals(allSigns, shown.flatMap { it.signs }.toSet())
            assertEquals((Guidance.urgent + Guidance.afterUrgent).mapNotNull { it.note }.toSet(), shown.mapNotNull { it.note }.toSet())
            fun UrgentGroup.plain() = copy(url = null)
            val missing = (Guidance.urgent + Guidance.afterUrgent).map { it.plain() }.toSet() - shown.map { it.plain() }.toSet()
            assertEquals(1, missing.size)
            // The signs that apply to anyone show once, under the contact that also says not to drive.
            val anyone = missing.single().signs
            assertEquals(Guidance.afterUrgent.count { it.signs == anyone }, 1)
            assertEquals(1, shown.count { it.signs == anyone })
            assertEquals("Call 999. Don't drive yourself", shown.single { it.signs == anyone }.contact)
            for (sign in anyone) assertEquals(sign, 1, count(sign))
            // Nothing else is merged: every other group is shown exactly as in its list.
            for (group in shown.filter { it.signs != anyone }) assertTrue(group.contact, group in Guidance.urgent + Guidance.afterUrgent)
            // Every 999-only group comes before anything less urgent that isn't in both lists.
            val only999 = shown.mapIndexedNotNull { i, g -> i.takeIf { g.dial == listOf("999") } }
            val lessUrgent = shown.indexOfFirst { it.contact.startsWith("Call your maternity") || it.contact.startsWith("Call your midwife") }
            assertTrue(only999.size >= 3 && only999.all { it < lessUrgent })
        }
        // Once estimates are back on after a pregnancy, the after-pregnancy section comes first.
        assertEquals(listOf(null, HelpCopy.IF_PREGNANT, HelpCopy.AFTER), helpSections(HelpList.BOTH).map { it.title })
        assertEquals(listOf(null, HelpCopy.AFTER, HelpCopy.IF_PREGNANT), helpSections(HelpList.BOTH_AFTER_FIRST).map { it.title })
        assertEquals(Guidance.afterUrgent.first(), helpSections(HelpList.BOTH_AFTER_FIRST).first().groups.first())
        assertEquals(Guidance.urgent.first(), helpSections(HelpList.BOTH).first().groups.first())
        // The single lists don't change.
        assertEquals(Guidance.urgent, helpSections(HelpList.PREGNANCY).single().groups)
        assertEquals(Guidance.afterUrgent, helpSections(HelpList.AFTER).single().groups)
    }

    /** The route passes AppGraph.helpList, which starts as BOTH and is never waited for. */
    @Test fun helpOpensAtOnceWhileNothingHasBeenReadThenFollowsTheState() {
        val list = MutableStateFlow(HelpList.BOTH)
        show { GetHelpScreen(list, {}) }
        assertShown(Guidance.urgent.first().signs.first())
        assertShown(Guidance.afterUrgent.first().signs.first())
        list.value = HelpList.AFTER
        rule.waitForIdle()
        assertHidden("The baby is coming")
        val graph = File("src/main/kotlin/dev/avijit/orbithealth/AppGraph.kt").readText()
        val source = graph.substringAfter("val helpList:").substringBefore("\n    }")
        assertTrue(source, "SharingStarted.Eagerly, dev.avijit.orbithealth.ui.cycle.HelpList.BOTH)" in source)
        val route = File("src/main/kotlin/dev/avijit/orbithealth/ui/nav/CoachRoutes.kt").readText()
            .substringAfter("composable(Routes.GET_HELP) {").substringBefore("\n    }")
        assertTrue(route, "GetHelpScreen(graph.helpList, " in route)
        for (wait in listOf("graph.cycle", "careGate", "current()", "runBlocking", "if (", "?.let")) assertFalse(wait, wait in route)
    }

    @Test fun everyCallButtonOpensTheDiallerWithItsOwnNumber() {
        for (list in HelpList.entries) {
            help(list)
            val buttons = rule.onAllNodes(SemanticsMatcher("call button") { n ->
                n.config.contains(SemanticsActions.OnClick) && n.config.toString().contains("opens your dialler")
            })
            val expected = helpSections(list).flatMap { it.groups }.flatMap { it.dial }
            assertEquals(expected.size, buttons.fetchSemanticsNodes().size)
            expected.forEachIndexed { i, number ->
                buttons[i].performScrollTo().assertHeightIsAtLeast(48.dp)
                buttons[i].performClick()
                val intent = shadowOf(app).nextStartedActivity
                assertEquals(Intent.ACTION_DIAL, intent.action)
                assertEquals("tel:$number", intent.dataString)
                assertTrue(intent.extras == null || intent.extras!!.isEmpty)
            }
        }
    }

    @Test fun callButtonsSayWhoTheyCall() {
        val groups = Guidance.urgent + Guidance.afterUrgent
        assertEquals(groups.flatMap { it.dial }.toSet(), DIALS.keys)
        for (group in groups) for (number in group.dial) {
            val dial = DIALS.getValue(number)
            assertEquals(number, dial.shown.filter(Char::isDigit))
            assertTrue(group.contact, dial.shown in group.contact)
            assertTrue(dial.who.isNotBlank())
        }
    }

    @Test fun onlyTheGuidanceNumbersAndPagesCanBeOpened() {
        for (bad in listOf("55", "999,55", "", "03030036464", "0808 2000 247", "08088010100")) assertFalse(bad, dialNumber(app, bad))
        val page = Guidance.urgent.first().url!!
        for (bad in listOf("$page?x=1", "https://example.com/", "tel:999", "")) assertFalse(bad, openGuidancePage(app, bad))
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(openGuidancePage(app, page))
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW to page, intent.action to intent.dataString)
    }

    @Test fun withNoDiallerTheNumberStaysAndNothingCrashes() {
        shadowOf(app).checkActivities(true)
        help(HelpList.AFTER)
        rule.onAllNodes(hasContentDescription("opens your dialler", substring = true))[0].performScrollTo().performClick()
        rule.waitForIdle()
        assertShown(HelpCopy.NOT_OPENED)
        assertShown("999")
        help(HelpList.PREGNANCY)
        rule.onAllNodes(hasContentDescription("Open the NHS page", substring = true))[0].performScrollTo().performClick()
        rule.waitForIdle()
        assertShown(HelpCopy.PAGE_NOT_OPENED)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // measures real fonts
    @Test fun nothingIsCutOffOrTooSmallAt200Percent() {
        fun big(content: @Composable () -> Unit) = show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) { content() }
        }
        fun check() {
            for (node in rule.onAllNodes(SemanticsMatcher("text") { it.config.contains(SemanticsActions.GetTextLayoutResult) }, useUnmergedTree = true).fetchSemanticsNodes()) {
                val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
                // Not hasVisualOverflow: here it compares the text with the width available, not with its lines.
                val r = results.first()
                val fits = !r.multiParagraph.didExceedMaxLines && r.multiParagraph.height <= r.size.height + 1 &&
                    (0 until r.lineCount).all { !r.isLineEllipsized(it) && r.getLineRight(it) - r.getLineLeft(it) <= r.size.width + 1 }
                assertTrue("cut off: ${r.layoutInput.text} ${r.size} ${r.multiParagraph.height}", fits)
            }
            for (node in rule.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
                val height = with(node.layoutInfo.density) { node.size.height.toDp() }
                assertTrue("${node.config}", height >= 47.9.dp)
            }
        }
        big { GetHelpScreen(MutableStateFlow(HelpList.BOTH), {}) }
        tap(HelpCopy.SUPPORT)
        check()
        for (settings in listOf(FakePregnancy.NONE, FakePregnancy.dates(due), FakePregnancy.ENDED)) {
            val vm = vm(FakePregnancy(settings))
            big { PregnancyScreen(vm, links) }
            check()
        }
        val vm = vm(FakePregnancy(FakePregnancy.dates(due)))
        big { PregnancyScreen(vm, links) }
        tap(PregnancyCopy.END)
        check()
    }

    // ---- the pregnancy page ----

    private val due = LocalDate.of(2027, 5, 1)
    private var helpOpened = 0
    private val links = PregnancyLinks(back = {}, help = { helpOpened++ }, modeSettings = {})
    private val direct = CoroutineScope(Dispatchers.Unconfined)
    private fun vm(fake: FakePregnancy) = PregnancyViewModel(fake.deps(), direct)

    private fun page(fake: FakePregnancy) = vm(fake).also { vm -> show { PregnancyScreen(vm, links) } }

    @Test fun helpIsOneTapAwayInEveryState() {
        val states = listOf(FakePregnancy.NONE, FakePregnancy.SWITCH_ONLY, FakePregnancy.dates(due), FakePregnancy.ENDED, FakePregnancy.REMOVED)
        for ((i, s) in states.withIndex()) {
            page(FakePregnancy(s))
            rule.onNodeWithText(HelpCopy.TITLE).performClick()
            assertEquals(i + 1, helpOpened)
        }
        val loading = PregnancyViewModel(FakePregnancy().deps { kotlinx.coroutines.awaitCancellation() }, direct)
        show { PregnancyScreen(loading, links) }
        rule.onNodeWithText(HelpCopy.TITLE).performClick()
        assertEquals(states.size + 1, helpOpened)
        assertFalse("nothing about a pregnancy while loading", "pregnan" in allText().lowercase())
        assertShown(PREVIEW_LIMITS) // protection may be on, and loading has no time limit
    }

    @Test fun theLimitsStayWhileProtectionIsOn() {
        assertEquals(
            "This preview doesn't change your meals, calorie or weight goals, reminders or AI coach. Don't follow their advice " +
                "on food, weight or exercise for now. Ask your midwife or doctor instead.",
            PREVIEW_LIMITS,
        )
        for (s in listOf(FakePregnancy.SWITCH_ONLY, FakePregnancy.dates(due), FakePregnancy.ENDED, FakePregnancy.REMOVED)) {
            page(FakePregnancy(s))
            assertShown(PREVIEW_LIMITS)
        }
        show { PregnancyScreen(PregnancyViewModel(FakePregnancy().deps { throw IOException("x") }, direct, pause = { kotlinx.coroutines.awaitCancellation() }), links) }
        assertShown(PREVIEW_LIMITS)
        assertShown(PregnancyCopy.UNREADABLE)
        page(FakePregnancy())
        assertHidden(PREVIEW_LIMITS)
    }

    /** R97: recorded again while estimates are still paused from an earlier pregnancy. */
    @Test fun aPregnancyWhileEstimatesArePausedAlsoShowsTheAdviceForAfterOne() {
        for (s in listOf(FakePregnancy.SWITCH_ONLY, FakePregnancy.dates(due))) {
            page(FakePregnancy(s.copy(paused = true, ignoreBefore = LocalDate.of(2026, 10, 1))))
            for (note in Guidance.afterNotes) { assertShown(note.title); assertShown(note.body) }
            assertShown(Guidance.NHS_ADVICE)
            assertShown(HelpCopy.TITLE)
            assertShown(PregnancyCopy.END)
        }
        page(FakePregnancy(FakePregnancy.dates(due)))
        assertHidden(Guidance.NHS_ADVICE)
    }

    @Test fun theLimitsStayAfterSheEndsAPregnancy() {
        val fake = FakePregnancy(FakePregnancy.dates(due))
        page(fake)
        assertShown("18 weeks and 3 days")
        tap(PregnancyCopy.END)
        assertEquals(emptyList<String>(), fake.calls)
        tapInDialog(PregnancyCopy.END_CONFIRM)
        rule.waitForIdle()
        assertEquals(listOf("end"), fake.calls)
        assertShown(PREVIEW_LIMITS)
        assertShown(PregnancyCopy.HERE)
        assertHidden("18 weeks")
        assertHidden("weeks and") // "days or weeks" is in the bleeding advice
        for (hint in listOf("baby", "Miscarriage", "due date")) assertHidden(hint)
        for (note in Guidance.afterNotes) assertShown(note.body)
        assertShown(Guidance.NHS_ADVICE)
        assertHidden(PregnancyCopy.TITLE)
    }

    @Test fun endingNeverAsksWhyAndCancellingChangesNothing() {
        val fake = FakePregnancy(FakePregnancy.dates(due))
        val vm = page(fake)
        tap(PregnancyCopy.END)
        assertFalse(Regex("why|reason|what happened", RegexOption.IGNORE_CASE).containsMatchIn(PregnancyCopy.END_BODY))
        tapInDialog(PregnancyCopy.GO_BACK)
        tap(PregnancyCopy.END)
        rule.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        rule.waitForIdle()
        assertNull(vm.ask.value)
        assertEquals(emptyList<String>(), fake.calls)
        assertShown("18 weeks and 3 days")
    }

    @Test fun endingAndAMistakeAreSeparateAndCallTheRightFunction() {
        val fake = FakePregnancy(FakePregnancy.dates(due))
        page(fake)
        tap(PregnancyCopy.MISTAKE)
        assertShown("Only use this if you weren't pregnant.")
        assertHidden(PregnancyCopy.END_CONFIRM)
        tapInDialog(PregnancyCopy.MISTAKE_CONFIRM)
        rule.waitForIdle()
        assertEquals(listOf("mistake"), fake.calls)
        assertHidden(PregnancyCopy.HERE)

        page(FakePregnancy(FakePregnancy.SWITCH_ONLY))
        fun top(text: String) = rule.onNode(hasText(text) and hasClickAction()).fetchSemanticsNode().positionInRoot.y
        // Return to usual plans is between them, so a near miss can't hit the other one.
        assertTrue(top(PregnancyCopy.END) < top(PregnancyCopy.RETURN) && top(PregnancyCopy.RETURN) < top(PregnancyCopy.MISTAKE))
    }

    @Test fun theWeekIsGoneAfterTheActivityAndProcessAreRecreated() {
        val fake = FakePregnancy(FakePregnancy.dates(due))
        val content: @Composable () -> Unit = {
            PregnancyScreen(viewModel(factory = viewModelFactory { initializer { PregnancyViewModel(fake.deps(), direct) } }), links)
        }
        show(content)
        assertShown("18 weeks and 3 days")
        tap(PregnancyCopy.END)
        tapInDialog(PregnancyCopy.END_CONFIRM)
        rule.waitForIdle()
        assertHidden("18 weeks")
        scenario.recreate()
        show(content)
        assertHidden("18 weeks")
        assertShown(PregnancyCopy.HERE)
        page(fake) // a new view model, as after process death
        assertHidden("18 weeks")
        assertShown(PregnancyCopy.HERE)
    }

    @Test fun recreatingWhileAConfirmationIsOpenSavesNothing() {
        val fake = FakePregnancy(FakePregnancy.dates(due))
        val content: @Composable () -> Unit = {
            PregnancyScreen(viewModel(factory = viewModelFactory { initializer { PregnancyViewModel(fake.deps(), direct) } }), links)
        }
        show(content)
        tap(PregnancyCopy.END)
        scenario.recreate()
        show(content)
        page(fake)
        assertHidden(PregnancyCopy.END_CONFIRM)
        assertEquals(emptyList<String>(), fake.calls)
    }

    @Test fun theWeekSaysWhenItsAnEstimateAndStopsAtTheDueDate() {
        page(FakePregnancy(FakePregnancy.dates(due, scan = false)))
        assertShown("18 weeks and 3 days")
        assertShown(PregnancyCopy.ESTIMATE)
        page(FakePregnancy(FakePregnancy.dates(due)))
        assertHidden(PregnancyCopy.ESTIMATE)
        for (late in listOf(1L, 21L, 22L, 200L)) {
            val fake = FakePregnancy(FakePregnancy.dates(due))
            fake.date.value = due.plusDays(late)
            page(fake)
            assertShown(PregnancyCopy.PAST_DUE)
            assertEquals(0, rule.onAllNodes(hasText("weeks and", substring = true)).fetchSemanticsNodes().size)
            assertHidden("1 May")
        }
    }

    @Test fun aSwitchOnlyPregnancyShowsWithoutAWeek() {
        page(FakePregnancy(FakePregnancy.SWITCH_ONLY))
        assertShown(PregnancyCopy.NO_DATES)
        assertShown(PregnancyCopy.END)
        assertShown(PregnancyCopy.MISTAKE)
        assertEquals(0, rule.onAllNodes(hasText("weeks and", substring = true)).fetchSemanticsNodes().size)
        for (item in Guidance.pregnancy) assertShown(item.body)
        assertShown(Guidance.CHECKED)
    }

    @Test fun scanAndPeriodDatesShowTheLimitsBeforeAnythingIsSaved() {
        for ((scan, typed) in listOf(true to "01.05.2027", false to "01.09.2026")) {
            val fake = FakePregnancy()
            page(fake)
            if (!scan) tap("First day of my last period")
            rule.onNode(hasContentDescription("Date", substring = true)).performScrollTo().performTextReplacement(typed)
            tap("Check this date")
            rule.waitForIdle()
            rule.onNode(hasText(PREVIEW_LIMITS) and hasDialogParent()).assertExists()
            if (scan) assertHidden(PregnancyCopy.ESTIMATE) else assertShown(PregnancyCopy.ESTIMATE)
            assertEquals(emptyList<String>(), fake.calls)
            tapInDialog(PregnancyCopy.DATES_CONFIRM)
            rule.waitForIdle()
            assertEquals(listOf("start"), fake.calls)
        }
    }

    /** Minor 9: it's her profile birthday, and nothing invites a date that only passes the check. */
    @Test fun theBirthdayIsHerProfileBirthday() {
        page(FakePregnancy(FakePregnancy.SWITCH_ONLY).also { it.age = AgeCheck.UNKNOWN })
        assertShown(PregnancyCopy.BIRTHDAY_LABEL)
        assertTrue("profile birthday" in PregnancyCopy.NEEDS_BIRTHDAY && "across the app" in PregnancyCopy.NEEDS_BIRTHDAY)
        assertFalse(Regex("shows you're|that shows|over 18|18 or over", RegexOption.IGNORE_CASE).containsMatchIn(PregnancyCopy.NEEDS_BIRTHDAY))
        val fake = FakePregnancy(FakePregnancy.SWITCH_ONLY).also { it.age = AgeCheck.UNKNOWN; it.failure = IOException("x") }
        val vm = page(fake)
        rule.runOnIdle { vm.editBirthday("06.05.1994"); vm.saveBirthday() }
        rule.waitForIdle()
        rule.onNode(hasText(PregnancyCopy.NOT_SAVED) and hasDialogParent()).assertExists()
        assertHidden(PregnancyCopy.PROTECTION_ON)
    }

    @Test fun underAgeAndNoBirthdayCantAddDates() {
        for ((age, text) in listOf(AgeCheck.UNDER_18 to PregnancyCopy.UNDER_18, AgeCheck.UNKNOWN to PregnancyCopy.NEEDS_BIRTHDAY)) {
            for (s in listOf(FakePregnancy.NONE, FakePregnancy.SWITCH_ONLY)) {
                page(FakePregnancy(s).also { it.age = age })
                assertShown(text)
                assertHidden("Check this date")
            }
        }
    }

    @Test fun returningHasItsAdviceAndIsRefusedWhileRecorded() {
        val fake = FakePregnancy(FakePregnancy.ENDED)
        page(fake)
        tap(PregnancyCopy.RETURN)
        assertTrue("Check with your midwife, GP or physio first" in PregnancyCopy.RETURN_BODY)
        rule.onNode(hasText(PregnancyCopy.RETURN_BODY) and hasDialogParent()).assertExists()
        assertEquals(emptyList<String>(), fake.calls)
        tapInDialog(PregnancyCopy.RETURN_CONFIRM)
        assertEquals(listOf("return"), fake.calls)

        val recorded = FakePregnancy(FakePregnancy.SWITCH_ONLY)
        page(recorded)
        tap(PregnancyCopy.RETURN)
        rule.waitForIdle()
        assertShown(PregnancyCopy.RETURN_BLOCKED)
        assertHidden(PregnancyCopy.RETURN_CONFIRM)
        // It names the two options on this page, and never sends her back to the button she just pressed.
        for (option in listOf(PregnancyCopy.END, PregnancyCopy.MISTAKE)) assertTrue(option, "\"$option\"" in PregnancyCopy.RETURN_BLOCKED)
        assertHidden(PregnancyCopy.PROTECTION_ON)
        assertFalse(PregnancyCopy.RETURN in PregnancyCopy.RETURN_BLOCKED)
        assertEquals(emptyList<String>(), recorded.calls)
    }

    /** R90: beside the confirmation, without saying or suggesting the workouts are safe. */
    @Test fun theExerciseConfirmationSaysWhatItCovers() {
        val text = PregnancyCopy.EXERCISE_SCOPE
        for (part in listOf("only covers the workouts Orbit shows", "not advice from the AI coach", "your midwife's or doctor's advice comes first")) {
            assertTrue(part, part in text)
        }
        assertFalse(Regex("safe|fine for you|suitable", RegexOption.IGNORE_CASE).containsMatchIn(text))
        for (s in listOf(FakePregnancy.dates(due), FakePregnancy.ENDED)) {
            val vm = page(FakePregnancy(s))
            assertShown(text)
            rule.runOnIdle { vm.setExercise(true) }
            rule.waitForIdle()
            rule.onNode(hasText(text) and hasDialogParent()).assertExists()
            rule.runOnIdle { vm.cancel() }
        }
    }

    @Test fun exerciseIsConfirmedInItsOwnStepAndWithdrawnInOneTap() {
        val fake = FakePregnancy(FakePregnancy.ENDED)
        page(fake)
        tap(PregnancyCopy.EXERCISE)
        assertEquals(emptyList<String>(), fake.calls)
        tapInDialog(PregnancyCopy.EXERCISE_CONFIRM)
        rule.waitForIdle()
        assertShown(PREVIEW_LIMITS)
        tap(PregnancyCopy.EXERCISE)
        assertEquals(listOf("exercise true", "exercise false"), fake.calls)
        page(FakePregnancy()) // not needed with protection off
        assertHidden(PregnancyCopy.EXERCISE)
    }

    @Test fun failuresAndResetsAreExplained() {
        val fake = FakePregnancy(FakePregnancy.dates(due))
        val vm = page(fake)
        for ((error, text) in listOf(IOException("x") to PregnancyCopy.NOT_SAVED, IllegalArgumentException("x") to PregnancyCopy.REFUSED)) {
            fake.failure = error
            tap(PregnancyCopy.END)
            tapInDialog(PregnancyCopy.END_CONFIRM)
            rule.waitForIdle()
            assertShown(text)
            rule.onNode(hasText(PregnancyCopy.PROTECTION_ON) and hasDialogParent()).assertExists()
            rule.runOnIdle { vm.dismissNotice() }
            rule.waitForIdle()
            assertShown("18 weeks and 3 days")
        }
        fake.failure = null
        rule.runOnIdle { vm.edit { it.copy(date = "01.08.2027") }; vm.reviewDates() }
        tapInDialog(PregnancyCopy.DATES_CONFIRM)
        rule.waitForIdle()
        assertShown(PregnancyCopy.RESET)
    }

    /** Refused changes aren't only about dates, so the first line has to fit all of them. */
    @Test fun theRefusalFitsEveryChange() {
        assertTrue(PregnancyCopy.REFUSED.startsWith("That can't be saved right now. Nothing has changed."))
    }

    @Test fun headingsAreMarked() {
        page(FakePregnancy(FakePregnancy.dates(due)))
        assertTrue(rule.onAllNodes(isHeading()).fetchSemanticsNodes().size >= 5)
        help(HelpList.AFTER)
        assertTrue(rule.onAllNodes(isHeading()).fetchSemanticsNodes().size > Guidance.afterUrgent.size)
    }

    /** Coach text is only in the limits. Nothing suggests that meals, goals, reminders or the coach have changed. */
    @Test fun noTextSuggestsTheRestOfTheAppChanged() {
        val text = PregnancyCopy.javaClass.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(null) as String }
        assertTrue(PregnancyCopy.HERE in text)
        // R90's line says the confirmation doesn't cover the AI coach, which is the opposite.
        for (line in text - PregnancyCopy.EXERCISE_SCOPE) assertFalse(line, Regex("meal|calorie|reminder|weight|AI coach|ask the coach|Orbit coach", RegexOption.IGNORE_CASE).containsMatchIn(line))
    }

    // ---- the "I'm pregnant" switch ----

    private val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.PARTNER, LocalDate.of(2026, 11, 22)))
    private var removed = 0
    private var pages = 0
    private var failRemove: Throwable? = null

    private fun modeVm(store: dev.avijit.orbithealth.coach.platform.ModeStore = modes) = ModeViewModel(
        store, TestCoach.platform().checkIns, WellbeingTest.FakeInsights(), Clock.fixed(Instant.parse("2026-12-01T09:00:00Z"), ZoneOffset.UTC),
        FakeCareGate(), direct, removeMistaken = { failRemove?.let { throw it }; removed++ }, pregnancyRecorded = recordedNow,
    )

    /** Whether a pregnancy is recorded, as the settings screen reads it. */
    private val recordedNow = MutableStateFlow(false)

    private fun actions(vm: ModeViewModel) = AnswerActions(vm::askPregnant, vm::saveEatingDisorder) { pages++ }

    private val screens: List<@Composable (ModeViewModel) -> Unit> = listOf(
        { vm -> ModeContent(vm.state.value, false, {}, actions(vm), {}, {}, {}); AnswerDialogs(vm) { pages++ } },
        { vm -> ModeChoiceScreen(vm.state.value, CoachMode.GUIDE, 180, false, {}, actions(vm), {}, {}, {}, {}); AnswerDialogs(vm) { pages++ } },
    )

    private fun tapSwitch() = rule.onNode(hasText("I'm pregnant") and hasClickAction()).performScrollTo().performClick()
    private val pregnant get() = modes.elig.value.pregnant

    @Test fun turningTheSwitchOnShowsTheLimitsAndSavesNothingUntilConfirmed() {
        for (screen in screens) for (age in listOf(30, 15, null)) {
            modes.elig.value = Eligibility(age, 23.0, pregnant = false, eatingDisorderHistory = true)
            val vm = modeVm()
            show { screen(vm) }
            tapSwitch()
            rule.waitForIdle()
            rule.onNode(hasText(PREVIEW_LIMITS) and hasDialogParent()).assertExists()
            assertFalse(pregnant)
            rule.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
            rule.waitForIdle()
            assertNull(vm.answers.value.ask)
            assertFalse(pregnant)
            tapSwitch()
            tapInDialog("Cancel")
            assertFalse(pregnant)
            tapSwitch()
            show { screen(modeVm()) } // the process is recreated with the confirmation open
            rule.waitForIdle()
            assertHidden(PregnancyCopy.SWITCH_ON_CONFIRM)
            assertFalse(pregnant)
            tapSwitch()
            tapInDialog(PregnancyCopy.SWITCH_ON_CONFIRM)
            assertTrue(pregnant)
            assertTrue("the other answer is kept", modes.elig.value.eatingDisorderHistory)
        }
    }

    @Test fun turningTheSwitchOffAsksFirstAndAMistakeIsSeparate() {
        for (screen in screens) {
            modes.elig.value = Eligibility(30, 23.0, pregnant = true, eatingDisorderHistory = false, careMode = true)
            removed = 0
            val vm = modeVm()
            show { screen(vm) }
            tapSwitch()
            assertTrue(pregnant)
            assertShown(PregnancyCopy.SWITCH_OFF_BODY)
            tapInDialog("Keep it on")
            assertTrue(pregnant)
            tapSwitch()
            tapInDialog(PregnancyCopy.MISTAKE)
            rule.waitForIdle()
            assertShown("Only use this if you weren't pregnant.")
            tapInDialog(PregnancyCopy.GO_BACK)
            assertEquals(0, removed)
            tapSwitch()
            tapInDialog(PregnancyCopy.MISTAKE)
            tapInDialog(PregnancyCopy.MISTAKE_CONFIRM)
            assertEquals(1, removed)
            assertTrue("removing uses its own function", pregnant)
            rule.runOnIdle { vm.dismissAnswerNotice() }
            tapSwitch()
            tapInDialog(PregnancyCopy.SWITCH_OFF_CONFIRM)
            rule.waitForIdle()
            assertFalse(pregnant)
            assertEquals(1, removed)
            assertShown(PregnancyCopy.SWITCH_OFF_DONE)
            pages = 0
            tapInDialog(PregnancyCopy.RETURN)
            assertEquals(1, pages)
        }
    }

    /** Dates recorded, switch off, follow the button, press Return. */
    @Test fun turningTheSwitchOffWithDatesSendsHerToPregnancyHasEnded() {
        for (screen in screens) {
            modes.elig.value = Eligibility(30, 23.0, pregnant = true, eatingDisorderHistory = false, careMode = true)
            modes.datesRecorded = true
            recordedNow.value = false // the screen's read is out of date: the notice comes from the save
            val vm = modeVm()
            show { screen(vm) }
            tapSwitch()
            tapInDialog(PregnancyCopy.SWITCH_OFF_CONFIRM)
            rule.waitForIdle()
            assertFalse(pregnant)
            rule.onNode(hasText(PregnancyCopy.SWITCH_OFF_KEPT) and hasDialogParent()).assertExists()
            assertShown(PregnancyCopy.HERE)
            assertHidden(PregnancyCopy.PROTECTION_ON)
            assertHidden(PregnancyCopy.SWITCH_OFF_DONE)
            assertEquals(0, rule.onAllNodes(hasText(PregnancyCopy.RETURN) and hasClickAction() and hasDialogParent()).fetchSemanticsNodes().size)
            pages = 0
            tapInDialog(PregnancyCopy.OPEN_PAGE)
            assertEquals(1, pages)
        }
        // The page it opens: Return is refused, and the refusal names the two options there.
        val dates = FakePregnancy(FakePregnancy.dates(due).copy(pregnantSwitch = false))
        page(dates)
        assertShown(PregnancyCopy.END)
        tap(PregnancyCopy.RETURN)
        rule.waitForIdle()
        rule.onNode(hasText(PregnancyCopy.RETURN_BLOCKED) and hasDialogParent()).assertExists()
        assertHidden(PregnancyCopy.PROTECTION_ON)
        assertEquals(emptyList<String>(), dates.calls)
    }

    @Test fun whenTheSaveCantTellTheNoticeIsRightEitherWay() {
        modes.elig.value = Eligibility(30, 23.0, pregnant = true, eatingDisorderHistory = false, careMode = true)
        modes.datesRecorded = null
        val vm = modeVm()
        show { screens.first()(vm) }
        tapSwitch()
        tapInDialog(PregnancyCopy.SWITCH_OFF_CONFIRM)
        rule.waitForIdle()
        rule.onNode(hasText(PregnancyCopy.SWITCH_OFF_UNKNOWN) and hasDialogParent()).assertExists()
        assertEquals(0, rule.onAllNodes(hasText(PregnancyCopy.RETURN) and hasClickAction() and hasDialogParent()).fetchSemanticsNodes().size)
        assertHidden(PregnancyCopy.PROTECTION_ON)
        pages = 0
        tapInDialog(PregnancyCopy.OPEN_PAGE)
        assertEquals(1, pages)
    }

    @Test fun settingsKeepPregnancyHasEndedWhileOneIsRecorded() {
        modes.elig.value = Eligibility(30, 23.0, pregnant = false, eatingDisorderHistory = false, careMode = true)
        recordedNow.value = true
        val vm = modeVm()
        for (screen in screens) {
            pages = 0
            show { screen(vm) }
            assertTrue("a recorded pregnancy shows here", window().secure)
            tap(PregnancyCopy.END)
            assertEquals(1, pages)
            assertHidden(PregnancyCopy.SWITCH_INFO)
        }
        recordedNow.value = false
        show { screens.first()(vm) }
        assertHidden(PregnancyCopy.END)
        assertFalse(window().secure)
    }

    @Test fun theSwitchExplainsAndLinksToEndingAndReturning() {
        fun questions(pregnant: Boolean, care: Boolean, recorded: Boolean? = pregnant) {
            pages = 0
            show {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    EligibilityQuestions(Eligibility(30, 23.0, pregnant, false, care), AnswerActions({}, {}) { pages++ }, pregnancyRecorded = recorded)
                }
            }
        }
        questions(pregnant = true, care = true)
        assertShown(PregnancyCopy.SWITCH_INFO)
        tap(PregnancyCopy.END)
        tap(PregnancyCopy.RETURN)
        assertEquals(2, pages)
        questions(pregnant = false, care = true)
        assertHidden(PregnancyCopy.END)
        tap(PregnancyCopy.RETURN)
        assertEquals(1, pages)
        questions(pregnant = false, care = false)
        for (text in listOf(PregnancyCopy.END, PregnancyCopy.RETURN, PregnancyCopy.SWITCH_INFO)) assertHidden(text)
        questions(pregnant = false, care = true, recorded = true) // dates with the switch off
        tap(PregnancyCopy.END)
        tap(PregnancyCopy.RETURN)
        assertEquals(2, pages)
        assertHidden(PregnancyCopy.SWITCH_INFO)
        questions(pregnant = false, care = true, recorded = null)
        assertHidden(PregnancyCopy.END)
    }

    @Test fun theOtherAnswerNeverChangesThisOneEvenFromAnOutOfDateScreen() {
        modes.elig.value = Eligibility(30, 23.0, pregnant = false, eatingDisorderHistory = false)
        val vm = modeVm()
        show { EligibilityQuestions(Eligibility(30, 23.0, pregnant = true, eatingDisorderHistory = false), actions(vm)) }
        rule.onNode(hasText("I've had an eating disorder") and hasClickAction()).performClick()
        assertEquals(Eligibility(30, 23.0, pregnant = false, eatingDisorderHistory = true), modes.elig.value)
    }

    @Test fun answersThatDontSaveSaySo() {
        val broken = object : dev.avijit.orbithealth.coach.platform.ModeStore by modes {
            override suspend fun saveEligibility(pregnant: Boolean, eatingDisorderHistory: Boolean): Unit = throw IOException("x")
            override suspend fun savePregnant(pregnant: Boolean): Boolean = throw IOException("x")
            override suspend fun saveEatingDisorder(yes: Boolean): Unit = throw IllegalArgumentException("x")
        }
        modes.elig.value = Eligibility(30, 23.0, pregnant = true, eatingDisorderHistory = false, careMode = true)
        failRemove = IOException("x")
        val vm = modeVm(broken)
        show { screens.first()(vm) }
        fun fails(act: () -> Unit) {
            act()
            rule.waitForIdle()
            rule.onNode(hasText(PregnancyCopy.NOT_SAVED) and hasDialogParent()).assertExists()
            assertHidden(PregnancyCopy.SWITCH_OFF_DONE)
            assertTrue(pregnant)
            rule.runOnIdle { vm.dismissAnswerNotice() }
            rule.waitForIdle()
        }
        fails { tapSwitch(); tapInDialog(PregnancyCopy.SWITCH_OFF_CONFIRM) }
        fails { tapSwitch(); tapInDialog(PregnancyCopy.MISTAKE); tapInDialog(PregnancyCopy.MISTAKE_CONFIRM) }
        fails { rule.runOnIdle { vm.askPregnant(true); vm.confirmAnswer(dev.avijit.orbithealth.ui.coach.AnswerAsk.TURN_ON) } }
        // Protection is only mentioned for a pregnancy or protection change.
        rule.runOnIdle { vm.askPregnant(false); vm.confirmAnswer(dev.avijit.orbithealth.ui.coach.AnswerAsk.TURN_OFF) }
        rule.waitForIdle()
        rule.onNode(hasText(PregnancyCopy.PROTECTION_ON) and hasDialogParent()).assertExists()
        rule.runOnIdle { vm.dismissAnswerNotice() }
        fails { rule.runOnIdle { vm.saveEatingDisorder(true) } }
        rule.runOnIdle { vm.saveEatingDisorder(true) }
        rule.waitForIdle()
        rule.onNode(hasText(PregnancyCopy.NOT_SAVED) and hasDialogParent()).assertExists()
        assertHidden(PregnancyCopy.PROTECTION_ON)
    }

    /** R90/R124: no text in the app or :cycle claims something is "safe for you". */
    @Test fun noUserFacingTextClaimsItsSafeForYou() {
        val roots = listOf(File("src/main"), File("../cycle/src/main"))
        val files = roots.flatMap { r -> r.walk().filter { it.isFile && it.extension in setOf("kt", "xml") }.toList() }
        assertTrue(files.size > 100)
        assertTrue("the :cycle module is read too", files.any { it.path.contains("cycle/src/main") && it.name == "Guidance.kt" })
        val claims = Regex("safe for you", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), files.filter { claims.containsMatchIn(it.readText()) }.map { it.path })
    }

    /** Protection can only start through a confirmation that shows the limits, so no other code may call these. */
    @Test fun nothingElseInTheAppCanStartProtection() {
        val sources = File("src/main/kotlin").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 100)
        fun callers(call: String) = sources.filter { call in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("PregnancyViewModel.kt"), callers(".startPregnancy("))
        assertEquals(setOf("ModeUi.kt"), callers("modes.saveEligibility("))
        assertEquals(setOf("ModeUi.kt"), callers("modes.savePregnant("))
        assertEquals(setOf("ModeUi.kt", "RoomModeStores.kt", "ModeStores.kt"), callers("saveEligibility("))
        assertEquals(setOf("CycleDao.kt", "CycleRepository.kt", "RoomModeStores.kt"), callers("savePregnancyStart("))
        assertEquals(emptySet<String>(), callers("Intent.ACTION_CALL") + callers("android.intent.action.CALL"))
    }

    @Test fun theNoteAndTheRefusalAreRight() {
        show { EligibilityQuestions(Eligibility(30, 23.0, false, false), AnswerActions({}, {}, {})) }
        // R90/R124: the line above the switch says what the answers do, and promises nothing about safety.
        assertEquals("Your answers change what the coach asks of you. Kept on this phone.", ModeCopy.ANSWERS_NOTE)
        assertEquals(1, count(ModeCopy.ANSWERS_NOTE))
        assertHidden("safe")
        assertHidden("server")
        val blocked = listOf(Eligibility(17, null, false, false), Eligibility(30, 18.0, false, false), Eligibility(30, 23.0, true, false), Eligibility(30, 23.0, false, true))
        for (e in blocked) {
            val reason = commanderBlockedReason(e)!!
            assertEquals("$reason Partner is the strictest mode for you.", ModeCopy.notEligible(reason))
        }
        assertEquals("Commander isn't available right now. Partner is the strictest mode for you.", ModeCopy.notEligible("Commander isn't available right now"))
        show { ModeCards(null, commanderBlockedReason(blocked[0]), {}) }
        assertEquals(1, count("Commander is for adults (18 and over). Partner"))
    }

    // ---- links and rows ----

    @Test fun theTrainingCardLinksOnlyWhenProtectionIsKnownToBeOn() {
        var opened = 0
        val open = { opened++; Unit }
        for (state in listOf(null, FakeCareGate.OFF, FakeCareGate.ON)) assertNull("$state", careLink(state, open))
        assertNull("the gate's state looks the same while unknown", careLink(FakeCareGate(CareState.UNKNOWN).known.value, open))
        show { CarePausedCard() }
        assertHidden(CareCopy.OPTIONS)
        show { CompositionLocalProvider(LocalCareLink provides careLink(CareState(true, false), open)) { CarePausedCard() } }
        assertFalse("pregnan" in allText().lowercase())
        rule.onNode(hasText(CareCopy.OPTIONS) and hasClickAction()).performClick()
        assertEquals(1, opened)
    }

    @Test fun theYouRowIsTheSameForEveryone() {
        show { YouContent(YouFacts(name = "Sam"), YouLinks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { pages++ })) }
        tap(PregnancyCopy.PAGE)
        assertEquals(1, pages)
        // No details at all, so nothing about her dates or state can show here.
        rule.onNode(hasText(PregnancyCopy.PAGE) and hasClickAction()).assert(androidx.compose.ui.test.hasTextExactly(PregnancyCopy.PAGE))
        assertFalse(YouFacts::class.java.declaredFields.any { it.name.contains("cycle") || it.name.contains("pregnan") })
        assertFalse("neither can open from a notification", Routes.isOpenable(Routes.PREGNANCY) || Routes.isOpenable(Routes.GET_HELP))
        assertFalse("{" in Routes.PREGNANCY + Routes.GET_HELP)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assert(m: SemanticsMatcher) =
        assertTrue(m.matches(fetchSemanticsNode()))

    // ---- screenshots ----

    @Test fun overlappingSecureScreensKeepTheBlockUntilTheLastOneCloses() {
        val first = mutableStateOf(true)
        val second = mutableStateOf(false)
        show {
            if (first.value) SecureScreen { Text("one") }
            if (second.value) SecureScreen { Text("two") }
        }
        assertShown("one")
        assertTrue(window().secure)
        second.value = true; rule.waitForIdle()
        first.value = false; rule.waitForIdle()
        assertTrue(window().secure)
        second.value = false; rule.waitForIdle()
        assertFalse(window().secure)
    }

    @Test fun appLocksBlockStaysOnAndCanChangeWhileAScreenIsOpen() {
        val shown = mutableStateOf(false)
        show { if (shown.value) SecureScreen { Text("one") } }
        fun set(v: Boolean) { shown.value = v; rule.waitForIdle() }
        fun lock(on: Boolean) = scenario.onActivity { SecureFlag.setAppLock(it.window, on) }
        lock(true)
        set(true); set(false)
        assertTrue("it was already on", window().secure)
        set(true)
        lock(false)
        assertTrue("the screen still needs it", window().secure)
        set(false)
        assertFalse(window().secure)
        set(true); lock(true); set(false)
        assertTrue("turned on while a screen was open", window().secure)
        lock(false)
        assertFalse(window().secure)
        scenario.onActivity { it.window.addFlags(FLAG_SECURE) } // set by other code
        set(true); set(false)
        assertTrue(window().secure)
        val main = File("src/main/kotlin/dev/avijit/orbithealth/MainActivity.kt").readText()
        assertTrue("SecureFlag.setAppLock(window, lockEnabled)" in main)
        assertFalse("FLAG_SECURE)" in main)
    }

    @Test fun everyPageAndDialogBlocksScreenshots() {
        help(HelpList.AFTER)
        assertTrue(window().secure)
        show { }
        assertFalse(window().secure)
        for (s in listOf(FakePregnancy.NONE, FakePregnancy.dates(due), FakePregnancy.ENDED)) {
            page(FakePregnancy(s))
            assertTrue(window().secure)
        }
        val vm = page(FakePregnancy(FakePregnancy.dates(due)))
        for (open in listOf<() -> Unit>({ vm.askEnd() }, { vm.askMistake() }, { vm.askReturn() }, { vm.setExercise(true) })) {
            rule.runOnIdle { open() }
            rule.waitForIdle()
            assertTrue(ShadowDialog.getLatestDialog().isShowing && ShadowDialog.getLatestDialog().window!!.secure)
            rule.runOnIdle { vm.cancel(); vm.dismissNotice() }
            rule.waitForIdle()
        }
        // The mode screens only need it while an answer is being changed, or "I'm pregnant" is on.
        modes.elig.value = Eligibility(30, 23.0, pregnant = false, eatingDisorderHistory = false)
        val modeVm = modeVm()
        show { screens.first()(modeVm) }
        assertFalse(window().secure)
        tapSwitch()
        rule.waitForIdle()
        assertTrue(window().secure && ShadowDialog.getLatestDialog().window!!.secure)
        tapInDialog("Cancel")
        rule.waitForIdle()
        assertFalse(window().secure)
        modes.elig.value = modes.elig.value.copy(pregnant = true, careMode = true)
        val pregnantVm = modeVm()
        for (screen in screens) {
            show { screen(pregnantVm) }
            assertTrue(window().secure)
        }
    }

    /** Dialogs are separate windows above the lock screen, so they hide while it's locked. */
    @Test fun dialogsHideWhileTheAppIsLocked() {
        val locked = mutableStateOf(false)
        val vm = vm(FakePregnancy(FakePregnancy.dates(due)))
        show { CompositionLocalProvider(LocalLockPrivacy provides LockPrivacy(locked = locked.value)) { PregnancyScreen(vm, links) } }
        tap(PregnancyCopy.END)
        assertShown(PregnancyCopy.END_CONFIRM)
        locked.value = true; rule.waitForIdle()
        assertHidden(PregnancyCopy.END_CONFIRM)
        assertTrue(window().secure)
        locked.value = false; rule.waitForIdle()
        assertShown(PregnancyCopy.END_CONFIRM)
    }
}
