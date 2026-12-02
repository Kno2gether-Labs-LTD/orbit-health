package dev.avijit.orbithealth.ui.cycle

import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.Confidence
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.GpPrompt
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.cycle.Period
import dev.avijit.orbithealth.cycle.Symptom
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import dev.avijit.orbithealth.ui.nav.Routes
import dev.avijit.orbithealth.ui.today.CoachTodayContent
import dev.avijit.orbithealth.ui.today.CoachTodayState
import dev.avijit.orbithealth.ui.today.TodayFacts
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The cycle screens and Today's cycle cards. Made-up data only. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class CycleUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val scenario = ActivityScenario.launch(ComponentActivity::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val fake = FakeCycle()
    private val today = FakeCycle.TODAY
    private var help = 0
    private var pregnancy = 0

    @After fun close() {
        scope.cancel()
        scenario.close()
    }

    private fun show(content: @Composable () -> Unit) {
        scenario.onActivity { it.setContent(content = content) }
        rule.waitForIdle()
    }

    private fun screen(): CycleViewModel {
        val vm = CycleViewModel(fake.deps(), scope)
        show { CycleScreen(vm, CycleLinks({}, { help++ }, { pregnancy++ })) }
        return vm
    }

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun assertShown(text: String) = assertTrue("missing: $text", count(text) > 0)
    private fun assertHidden(text: String) = assertEquals("shown: $text", 0, count(text))
    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).scrolled().performClick()
    /** Scrolls to it if it's in a scrolling part; buttons outside one (Get help now, Today's cards) are already shown. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.scrolled() = try { performScrollTo() } catch (e: AssertionError) { this }
    private fun described(text: String) = rule.onNode(hasContentDescription(text))
    private fun tapInDialog(text: String) =
        rule.onNode(hasText(text) and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(isDialog())).performScrollTo().performClick()

    private fun window(): Window { lateinit var w: Window; scenario.onActivity { w = it.window }; return w }
    private val Window.secure get() = attributes.flags and FLAG_SECURE != 0

    private fun allText(): String = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .joinToString("\n") { it.config.toString() }

    /** Nothing links to the coach, promises to delete everything, or tells her to clear the app's data. */
    private fun assertPrivateAndHonest() {
        val text = allText().lowercase().replace("can't delete everything", "")
        for (bad in listOf("coach", "delete everything", "delete all", "deletes all", "clear the app", "app data", "app's data", "clear data")) {
            assertFalse(bad, bad in text)
        }
    }

    // ---- setup ----

    @Test fun setupShowsWhatsKeptAndNoCoachOption() {
        fake.settings.value = FakeCycle.OFF
        screen()
        assertTrue(window().secure)
        assertShown(CycleCopy.PREVIEW_DATA)
        assertShown(CycleCopy.GOAL_TRYING)
        CycleChange.entries.forEach { assertShown(it.label) }
        assertPrivateAndHonest()
        tap(CycleChange.HORMONAL.label)
        tap(CycleCopy.SAVE_SETUP)
        rule.waitUntil(5_000) { fake.updates == 1 }
        assertFalse(fake.settings.value.fertileEstimates)
        assertFalse(fake.settings.value.coachConsent)
    }

    @Test fun underEighteenSeesNoTryingOptionAndWhy() {
        fake.settings.value = FakeCycle.OFF
        fake.age = AgeCheck.UNDER_18
        screen()
        assertHidden(CycleCopy.GOAL_TRYING)
        assertShown(CycleCopy.ADULT_ONLY)
        assertHidden(PregnancyCopy.BIRTHDAY_LABEL)
    }

    @Test fun withNoBirthdayItAsksForTheProfileBirthday() {
        fake.settings.value = FakeCycle.OFF
        fake.age = AgeCheck.UNKNOWN
        screen()
        assertHidden(CycleCopy.GOAL_TRYING)
        assertShown(PregnancyCopy.PROFILE_BIRTHDAY)
        assertShown(PregnancyCopy.BIRTHDAY_LABEL)
        assertShown("Period tracking works without one")
    }

    // ---- the main screen ----

    @Test fun theHeadlineComesFirstAndEstimatesSayMay() {
        fake.view.value = FakeCycle.ESTIMATE
        screen()
        assertTrue(window().secure)
        val heading = rule.onAllNodes(SemanticsMatcher("heading") { it.config.contains(SemanticsProperties.Heading) }).fetchSemanticsNodes()
            .map { it.config.toString() }
        assertTrue(heading.toString(), heading[1].contains("Your period may start 3–8 Dec"))
        assertPrivateAndHonest()
        tap(CycleCopy.PREGNANCY_PAGE)
        assertEquals(1, pregnancy)
        tap(HelpCopy.TITLE)
        assertEquals(1, help)
    }

    @Test fun calendarDaysHaveTalkBackLabelsAndFutureDaysCantBeTapped() {
        val logged = CycleDay(today.minusDays(1), Bleeding.MEDIUM, setOf(Symptom.CRAMPS))
        fake.days.value = listOf(logged, CycleDay(today, Bleeding.SPOTTING))
        fake.view.value = FakeCycle.ESTIMATE
        screen()
        described("Tuesday 1 December, medium bleeding, cramps").assertExists()
        described("Wednesday 2 December, today, spotting").assertExists()
        val future = described("Thursday 3 December, nothing logged, estimate: your period may start, can't be logged yet")
        future.assertExists()
        assertFalse(future.fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
        assertTrue(future.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled))
        // Every day of the month has a label.
        for (d in 1..31) assertEquals(1, rule.onAllNodes(hasContentDescription("$d December", substring = true)).fetchSemanticsNodes().count { node ->
            node.config[SemanticsProperties.ContentDescription].single().split(", ").first().endsWith(" $d December")
        })
        described("Tuesday 1 December, medium bleeding, cramps").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        rule.waitForIdle()
        assertTrue(count("Log 1 December 2026") > 0)
    }

    @Test fun theCalendarDrawsLoggedDaysNotEstimatedPeriods() {
        fake.days.value = listOf(CycleDay(today.minusDays(1), note = "Made up"))
        fake.view.value = FakeCycle.view(Confidence.LEARNING, null, periods = listOf(Period(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 1))))
        screen()
        described("Tuesday 1 December, note").assertExists()
        assertEquals(DayMark.OTHER, dayMark(CycleDay(today, note = "x")))
        assertEquals(null, dayMark(null))
        // No day is called a period: every label says only what was logged (no estimates show while learning).
        val labels = rule.onAllNodes(hasContentDescription(" December", substring = true)).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.ContentDescription].single() }
        assertEquals(31, labels.size)
        for (label in labels) assertFalse(label, "period" in label)
    }

    @Test fun dayTypesUsePatternsAsWellAsColour() {
        assertEquals(DayMark.entries.size, DayMark.entries.map { it.shape }.toSet().size)
        assertEquals(EstimateMark.entries.size, EstimateMark.entries.map { it.shape }.toSet().size)
        assertTrue((DayMark.entries.map { it.shape }.toSet() intersect EstimateMark.entries.map { it.shape }.toSet()).isEmpty())
        assertEquals(listOf(DayMark.SPOTTING, DayMark.LIGHT, DayMark.MEDIUM, DayMark.HEAVY), Bleeding.entries.map { dayMark(CycleDay(today, it)) })
        fake.settings.value = FakeCycle.TRYING // every estimate mark can show
        screen()
        (DayMark.entries.map { it.shape } + EstimateMark.entries.map { it.shape }).forEach(::assertShown)
    }

    @Test fun theGpPromptsShowAndHideFor30Days() {
        fake.prompts.value = setOf(GpPrompt.LONG_PERIOD, GpPrompt.BLEEDING_BETWEEN)
        screen()
        assertShown(CycleCopy.GP.getValue(GpPrompt.LONG_PERIOD))
        assertShown(CycleCopy.GP.getValue(GpPrompt.BLEEDING_BETWEEN))
        rule.onAllNodes(hasText(CycleCopy.GP_HIDE) and hasClickAction())[0].performScrollTo().performClick()
        rule.waitUntil(5_000) { fake.dismissed.isNotEmpty() }
        assertEquals(listOf(GpPrompt.LONG_PERIOD), fake.dismissed)
    }

    @Test fun checkDatesLinksToTheLoggedDaysAndTheSetupDate() {
        fake.days.value = listOf(CycleDay(today.minusDays(3), Bleeding.LIGHT))
        fake.view.value = FakeCycle.view(Confidence.LEARNING, null, check = true)
        screen()
        assertShown(CycleCopy.DATES_RIGHT)
        tap(CycleCopy.SEE_DAYS)
        rule.onNode(hasText(CycleCopy.LOGGED_TITLE) and androidx.compose.ui.test.hasAnyAncestor(isDialog())).assertExists()
        assertShown("Sunday 29 November 2026, light bleeding")
        tap("OK")
        tap(CycleCopy.SEE_SETUP)
        assertShown(CycleCopy.PREVIEW_DATA)
        assertShown(CycleCopy.SETUP_TITLE)
    }

    @Test fun trying36DaysSuggestsAPregnancyTest() {
        fake.settings.value = FakeCycle.TRYING
        fake.view.value = FakeCycle.view(Confidence.LEARNING, null, day = 36)
        screen()
        assertShown(CycleCopy.PREGNANCY_TEST)
        assertShown(Guidance.preparing.first().title)
    }

    @Test fun duringProtectionTheScreenShowsNoEstimates() {
        fake.settings.value = FakeCycle.CARE
        fake.view.value = FakeCycle.DATES
        fake.prompts.value = emptySet()
        screen()
        assertShown(CycleCopy.CARE)
        assertHidden("Your period may start")
        assertHidden("Likely fertile days")
        assertHidden(CycleCopy.LENGTHS)
        assertPrivateAndHonest()
    }

    @Test fun pausedShowsTheAfterPregnancyAdviceAndGetHelp() {
        fake.settings.value = FakeCycle.PAUSED
        fake.view.value = FakeCycle.LEARNING
        screen()
        assertTrue(window().secure)
        assertShown(CycleCopy.PAUSED)
        assertShown("Bleeding straight after a pregnancy may not be a period")
        assertShown(HelpCopy.TITLE)
        assertShown(Guidance.UK_ONLY)
        assertShown(Guidance.NHS_ADVICE)
        for (group in Guidance.afterUrgent) {
            assertShown(group.contact)
            group.signs.forEach(::assertShown)
            group.note?.let(::assertShown)
        }
        for (note in Guidance.afterNotes) {
            assertShown(note.title)
            assertShown(note.body)
        }
        assertHidden("Your period may start")
        assertPrivateAndHonest()
        tap(CycleCopy.RESUME)
        assertShown(CycleCopy.RESUME_BODY)
        assertShown(CycleCopy.resumeRange(FakeCycle.PAUSED.pregnancyEndedOn))
    }

    @Test fun pausedAdviceShowsEvenBeforeTrackingIsSetUp() {
        fake.settings.value = FakeCycle.PAUSED.copy(enabled = false)
        screen()
        assertShown(Guidance.afterUrgent.first().signs.first())
        assertShown(Guidance.afterNotes.first().body)
        // Setup waits behind a quiet button: nothing offers trying for a baby unasked.
        assertHidden(CycleCopy.PREVIEW_DATA)
        assertHidden(CycleCopy.GOAL_TRYING)
        tap(CycleCopy.SETUP_TITLE)
        assertShown(CycleCopy.PREVIEW_DATA)
        assertShown(CycleCopy.LOCKED_RESUME)
        tap(CycleCopy.CANCEL)
        assertHidden(CycleCopy.PREVIEW_DATA)
    }

    // ---- the pregnancy page link, in every state (Important 1) ----

    @Test fun thePregnancyPageLinkShowsBeforeSetup() {
        fake.settings.value = FakeCycle.OFF
        screen()
        tap(CycleCopy.PREGNANCY_PAGE)
        assertEquals(1, pregnancy)
    }

    @Test fun thePregnancyPageLinkShowsWhilePausedBeforeSetup() {
        fake.settings.value = FakeCycle.PAUSED.copy(enabled = false)
        screen()
        tap(CycleCopy.PREGNANCY_PAGE)
        assertEquals(1, pregnancy)
    }

    @Test fun thePregnancyPageLinkShowsWhenUnreadable() {
        val deps = fake.deps()
        val broken = CycleDeps(
            settings = { kotlinx.coroutines.flow.flow<dev.avijit.orbithealth.cycle.CycleSettings> { throw java.io.IOException("marked") } },
            view = deps.view, prompts = deps.prompts, days = deps.days, ageCheck = deps.ageCheck, today = deps.today, update = deps.update,
            saveDay = deps.saveDay, clearDay = deps.clearDay, dismissPrompt = deps.dismissPrompt, resume = deps.resume, saveBirthday = deps.saveBirthday,
        )
        val vm = CycleViewModel(broken, scope, pause = { kotlinx.coroutines.awaitCancellation() })
        show { CycleScreen(vm, CycleLinks({}, { help++ }, { pregnancy++ })) }
        assertShown(CycleCopy.UNREADABLE)
        tap(CycleCopy.PREGNANCY_PAGE)
        assertEquals(1, pregnancy)
        assertHidden("marked")
    }

    // ---- recorded again while paused (Important 2) ----

    // ---- what comes first when a pregnancy is recorded (R114 a, b) ----

    private val recordedAgain = FakeCycle.PAUSED.copy(pregnancyRecorded = true, pregnancy = FakeCycle.PREGNANT.pregnancy, pregnantSwitch = true)

    /** Unclipped positions: below the fold, clipped bounds all sit at the bottom edge. */
    private fun top(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().minOf { it.positionInRoot.y }
    private fun calendarTop() = rule.onAllNodes(hasContentDescription("Wednesday 2 December, today", substring = true))
        .fetchSemanticsNodes().single().positionInRoot.y
    /** The Get help now button in the scrolling part (the other one is fixed above it). */
    private fun lowerHelpTop(): Float {
        val helps = rule.onAllNodes(hasText(HelpCopy.TITLE) and hasClickAction()).fetchSemanticsNodes()
        assertEquals(2, helps.size)
        return helps.maxOf { it.positionInRoot.y }
    }
    private fun assertInOrder(vararg places: Pair<String, Float>) {
        places.toList().zipWithNext().forEach { (a, b) -> assertTrue("${a.first} (${a.second}) before ${b.first} (${b.second})", a.second < b.second) }
    }
    private fun bleedingOrder(): Array<Pair<String, Float>> = pregnancyBleeding.map { g -> g.signs.first() to top(g.signs.first()) }.toTypedArray()
    /** Signs only the after-pregnancy urgent groups have. */
    private val afterOnlySigns = Guidance.afterUrgent.flatMap { it.signs }.filter { s -> Guidance.urgent.none { s in it.signs } }

    @Test fun pregnantTheBleedingCardsComeStraightUnderTheHeadline() {
        fake.settings.value = FakeCycle.PREGNANT
        screen()
        assertInOrder(
            "headline" to top(CycleCopy.PREGNANCY), "UK only" to top(Guidance.UK_ONLY), *bleedingOrder(),
            "Get help now" to lowerHelpTop(), "calendar" to calendarTop(), "quick log" to top(CycleCopy.QUICK),
        )
        assertEquals(1, count(Guidance.UK_ONLY))
        assertHidden(HelpCopy.AFTER)
        assertHidden(Guidance.NHS_ADVICE)
        assertPrivateAndHonest()
    }

    @Test fun recordedAgainWhilePausedShowsTheBleedingCardsThenOnlyTheAfterAdviceUnderItsHeading() {
        fake.settings.value = recordedAgain
        screen()
        assertInOrder(
            "headline" to top(CycleCopy.PREGNANCY), "UK only" to top(Guidance.UK_ONLY), *bleedingOrder(),
            "Get help now" to lowerHelpTop(), "after heading" to top(HelpCopy.AFTER), "after advice" to top(Guidance.NHS_ADVICE),
            "after notes" to top(Guidance.afterNotes.first().body), "calendar" to calendarTop(), "quick log" to top(CycleCopy.QUICK),
        )
        rule.onNode(hasText(HelpCopy.AFTER) and SemanticsMatcher("heading") { it.config.contains(SemanticsProperties.Heading) }).assertExists()
        for (note in Guidance.afterNotes) assertShown(note.body)
        // Only AfterAdvice(), as the pregnancy page shows it (R97): none of the after-pregnancy urgent cards.
        assertTrue(afterOnlySigns.isNotEmpty())
        afterOnlySigns.forEach(::assertHidden)
        Guidance.afterUrgent.map { it.contact }.filter { c -> Guidance.urgent.none { it.contact == c } }.forEach(::assertHidden)
        assertHidden("Still feeling pregnant after about a week")
        // R116 (1): the UK line belongs to the 999 and 111 buttons on the bleeding cards, so it shows, once.
        assertEquals(1, count(Guidance.UK_ONLY))
        // Resume is only for paused with no pregnancy recorded.
        assertHidden(CycleCopy.RESUME)
        assertPrivateAndHonest()
    }

    @Test fun pausedWithNothingRecordedShowsTheAfterPregnancyHelpAndNoPregnancyCards() {
        fake.settings.value = FakeCycle.PAUSED
        screen()
        assertInOrder(
            "headline" to top(CycleCopy.PAUSED), "resume" to top(CycleCopy.RESUME), "UK only" to top(Guidance.UK_ONLY),
            "after urgent" to top(Guidance.afterUrgent.first().signs.first()), "after advice" to top(Guidance.NHS_ADVICE),
            "support" to top(HelpCopy.SUPPORT), "calendar" to calendarTop(), "quick log" to top(CycleCopy.QUICK),
        )
        afterOnlySigns.forEach(::assertShown)
        // Pregnancy-only signs (not inside any after-pregnancy sign's text).
        pregnancyBleeding.flatMap { it.signs }.filter { s -> Guidance.afterUrgent.none { g -> g.signs.any { s in it } } }.forEach(::assertHidden)
        assertHidden("Any bleeding (under 20 weeks")
        assertEquals(1, rule.onAllNodes(hasText(HelpCopy.TITLE) and hasClickAction()).fetchSemanticsNodes().size)
        assertHidden(HelpCopy.AFTER)
    }

    // ---- pregnant, tracking never set up (R114 g) ----

    @Test fun pregnantBeforeSetupShowsTheBleedingCardsAndKeepsSetupBehindAQuietButton() {
        fake.settings.value = FakeCycle.PREGNANT.copy(enabled = false)
        screen()
        pregnancyBleeding.forEach { g -> g.signs.forEach(::assertShown) }
        assertBeforeSetupLead()
        assertHidden(CycleCopy.PREVIEW_DATA)
        assertHidden(CycleCopy.GOAL_TRYING)
        tap(CycleCopy.SETUP_TITLE)
        assertShown(CycleCopy.PREVIEW_DATA)
        // With the form open, the headline, the UK line and the cards are all still there.
        assertBeforeSetupLead()
        tap(CycleCopy.CANCEL)
        assertHidden(CycleCopy.PREVIEW_DATA)
    }

    /** R116 (2): pregnant again while paused, tracking never set up: nothing says she can log days. */
    @Test fun recordedAgainWhilePausedBeforeSetupSaysHowToLogDays() {
        fake.settings.value = recordedAgain.copy(enabled = false)
        screen()
        assertBeforeSetupLead()
        assertInOrder("Get help now" to lowerHelpTop(), "after heading" to top(HelpCopy.AFTER), "setup" to top(CycleCopy.SETUP_TITLE))
        assertHidden(CycleCopy.RESUME)
        tap(CycleCopy.SETUP_TITLE)
        assertBeforeSetupLead()
    }

    /** A pregnancy is recorded and tracking isn't set up: the headline, then the UK line, then the cards (R116). */
    private fun assertBeforeSetupLead() {
        assertShown("Cycle estimates stay off while a pregnancy is recorded")
        assertShown("You can change this on the pregnancy page. To log days, set up cycle tracking below.")
        assertHidden(CycleCopy.PREGNANCY)
        assertHidden("You can still log days")
        assertHidden(CycleCopy.CARE)
        assertEquals(1, count(Guidance.UK_ONLY))
        assertInOrder(
            "headline" to top("Cycle estimates stay off while a pregnancy is recorded"), "UK only" to top(Guidance.UK_ONLY),
            *bleedingOrder(), "Get help now" to lowerHelpTop(),
        )
        assertEquals(1, rule.onAllNodes(hasText(CycleCopy.OPEN_PREGNANCY) and hasClickAction()).fetchSemanticsNodes().size)
    }

    /** R116 (2): with tracking not set up, nothing on screen says she can log days, in any state. */
    @Test fun beforeSetupNothingSaysYouCanLogDays() {
        val states = listOf(FakeCycle.OFF, FakeCycle.CARE, FakeCycle.PAUSED, FakeCycle.PREGNANT, recordedAgain)
        for (s in states) {
            fake.settings.value = s.copy(enabled = false)
            screen()
            assertHidden("still log")
            assertHidden("in the calendar")
        }
    }

    /** R116 (1): the UK line shows exactly once whenever a pregnancy is recorded, set up or not, paused or not. */
    @Test fun theUkLineShowsOnceInEveryPregnancyState() {
        val states = listOf(FakeCycle.PREGNANT, recordedAgain, FakeCycle.PREGNANT.copy(enabled = false), recordedAgain.copy(enabled = false))
        for (s in states) {
            fake.settings.value = s
            screen()
            assertEquals("$s", 1, count(Guidance.UK_ONLY))
            assertTrue("$s", top(Guidance.UK_ONLY) < bleedingOrder().first().second)
        }
    }

    // ---- the locked setup date names only buttons that are there (R114 f) ----

    @Test fun theLockedSetupDateNamesOnlyButtonsOnScreen() {
        val ended = today.minusDays(60)
        val states = listOf(
            FakeCycle.PAUSED to CycleCopy.LOCKED_RESUME,
            recordedAgain to CycleCopy.LOCKED_RECORDED,
            FakeCycle.PREGNANT.copy(ignoreBefore = ended, pregnancyEndedOn = ended) to CycleCopy.LOCKED_RECORDED,
            // Last, so the tap below is in this state.
            FakeCycle.ON.copy(ignoreBefore = ended, pregnancyEndedOn = ended) to CycleCopy.LOCKED_CHANGE,
        )
        for ((s, text) in states) {
            assertEquals(text, CycleCopy.lastStartLocked(s))
            fake.settings.value = s
            val vm = screen()
            vm.openSetup()
            rule.waitForIdle()
            assertShown(text)
            for (button in listOf(CycleCopy.RESUME, CycleCopy.RESUME_CHANGE)) {
                val buttons = rule.onAllNodes(hasText(button) and hasClickAction()).fetchSemanticsNodes().size
                assertEquals("$text / $button", "\"$button\"" in text, buttons > 0)
            }
        }
        // The change button inside setup opens the same dialog as the one below the calendar.
        tap(CycleCopy.RESUME_CHANGE)
        assertShown(CycleCopy.RESUME_BODY)
    }

    // ---- protection's wording (Important 3, R107) ----

    @Test fun duringProtectionTheHeadlineSaysHowToTurnEstimatesBackOn() {
        fake.settings.value = FakeCycle.CARE
        fake.view.value = FakeCycle.ESTIMATE
        screen()
        assertShown("Cycle estimates stay off until you choose Return to usual plans.")
        tap("Open the pregnancy page")
        assertEquals(1, pregnancy)
    }

    @Test fun theResumeDialogSaysEstimatesStayOffWhileProtectionIsOn() {
        fake.settings.value = FakeCycle.PAUSED // protection is on
        screen()
        tap(CycleCopy.RESUME)
        rule.onNode(hasText("Estimates will stay off until you choose Return to usual plans on the pregnancy page.") and
            androidx.compose.ui.test.hasAnyAncestor(isDialog())).assertExists()
    }

    @Test fun theResumeDialogSaysNothingAboutProtectionWhenItsOff() {
        fake.settings.value = FakeCycle.PAUSED.copy(care = dev.avijit.orbithealth.cycle.CareState(false, false))
        screen()
        tap(CycleCopy.RESUME)
        assertShown(CycleCopy.RESUME_BODY)
        assertHidden(CycleCopy.RESUME_PROTECTED)
    }

    // ---- bleeding while a pregnancy is recorded (Important 4, R108) ----

    @Test fun whilePregnantTheBleedingCardsAndGetHelpShowAboveTheQuickLog() {
        // The cards are Guidance's own groups, picked because a sign mentions bleeding: never copied text.
        val picked = Guidance.urgent.filter { g -> g.signs.any { "bleeding" in it.lowercase() } }
        assertTrue(picked.size >= 2)
        assertEquals(picked, pregnancyBleeding)
        pregnancyBleeding.forEach { g -> assertTrue(Guidance.urgent.any { it === g }) }
        fake.settings.value = FakeCycle.PREGNANT
        screen()
        for (g in pregnancyBleeding) {
            assertShown(g.contact)
            g.signs.forEach(::assertShown)
        }
        val quick = top(CycleCopy.QUICK)
        for (g in pregnancyBleeding) assertTrue("${g.contact}: ${top(g.signs.first())} vs $quick", top(g.signs.first()) < quick)
        // Get help now, again, under the bleeding cards and above the quick log.
        val helps = rule.onAllNodes(hasText(HelpCopy.TITLE) and hasClickAction()).fetchSemanticsNodes()
        assertEquals(2, helps.size)
        assertTrue(helps.maxOf { it.positionInRoot.y } < quick)
        assertPrivateAndHonest()
    }

    // ---- what shows in which state (Minors 1 and 2) ----

    @Test fun theKeyListsOnlyMarksThatCanShow() {
        val adult = AgeCheck.ADULT
        assertEquals(EstimateMark.entries, legendMarks(FakeCycle.TRYING, adult))
        assertEquals(listOf(EstimateMark.PERIOD), legendMarks(FakeCycle.ON, adult)) // fertile estimates off
        assertEquals(listOf(EstimateMark.PERIOD), legendMarks(FakeCycle.TRYING, AgeCheck.UNDER_18))
        assertEquals(listOf(EstimateMark.PERIOD), legendMarks(FakeCycle.TRYING, AgeCheck.UNKNOWN))
        for (s in listOf(FakeCycle.PAUSED, FakeCycle.CARE, FakeCycle.PREGNANT)) assertEquals(emptyList<EstimateMark>(), legendMarks(s, adult))
        fake.settings.value = FakeCycle.PAUSED
        screen()
        EstimateMark.entries.forEach { assertHidden(it.meaning) }
        DayMark.entries.forEach { assertShown(it.shape) }
    }

    @Test fun theReminderCardHidesWhileEstimatesAreOff() {
        for (s in listOf(FakeCycle.CARE, FakeCycle.PAUSED, FakeCycle.PREGNANT)) {
            fake.settings.value = s.copy(periodReminder = true)
            screen()
            assertHidden(CycleCopy.REMINDER)
        }
        fake.settings.value = FakeCycle.ON
        screen()
        assertShown(CycleCopy.REMINDER)
    }

    // ---- clearing a day asks first (Minor 10) ----

    @Test fun clearingADayAsksFirst() {
        fake.days.value = listOf(CycleDay(today, Bleeding.LIGHT, note = "Made up"))
        val vm = screen()
        vm.openLog(today)
        rule.waitForIdle()
        tapInDialog(CycleCopy.CLEAR_DAY)
        rule.waitForIdle()
        assertTrue(fake.cleared.isEmpty())
        rule.onNode(hasText(CycleCopy.CLEAR_CONFIRM) and androidx.compose.ui.test.hasAnyAncestor(isDialog())).assertExists()
        tapInDialog(CycleCopy.KEEP_DAY)
        rule.waitForIdle()
        assertTrue(fake.cleared.isEmpty())
        assertEquals("Made up", vm.log.value?.note)
        tapInDialog(CycleCopy.CLEAR_DAY)
        tapInDialog(CycleCopy.CLEAR_YES)
        rule.waitUntil(5_000) { fake.cleared.isNotEmpty() }
    }

    // ---- the notes field (R112) ----

    @Test fun theNotesFieldAsksTheKeyboardNotToLearn() {
        val vm = screen()
        vm.openLog(today)
        rule.waitForIdle()
        rule.onNode(hasContentDescription(CycleCopy.NOTE) and androidx.compose.ui.test.hasSetTextAction()).performScrollTo().performClick()
        rule.waitForIdle()
        val info = android.view.inputmethod.EditorInfo()
        val editor = editorView()
        editor.onCreateInputConnection(info)
        assertTrue("no personalised learning", info.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertEquals("no autocorrect", 0, info.inputType and android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
    }

    /** The view that takes the keyboard: the newest window's Compose view (the dialog's). */
    private fun editorView(): android.view.View {
        fun find(v: android.view.View): android.view.View? {
            if (v.onCheckIsTextEditor()) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        @Suppress("UNCHECKED_CAST")
        val roots = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<android.view.View>
        return roots.reversed().firstNotNullOf { find(it) }
    }


    @Test fun refusedSavesShowAFixedMessage() {
        fake.failure = IllegalArgumentException("marked")
        screen()
        rule.onNode(hasContentDescription("${CycleCopy.QUICK}: Light")).performScrollTo().performClick()
        rule.waitUntil(5_000) { count(CycleCopy.REFUSED) > 0 }
        assertHidden("marked")
    }

    @Test fun theLogSheetSavesAndClears() {
        fake.days.value = listOf(CycleDay(today, Bleeding.LIGHT))
        val vm = screen()
        vm.openLog(today)
        rule.waitForIdle()
        tapInDialog("Heavy")
        tapInDialog(CycleCopy.SAVE_DAY)
        rule.waitUntil(5_000) { fake.saved.isNotEmpty() }
        assertEquals(Bleeding.HEAVY, fake.saved.single().flow)
        vm.openLog(today)
        rule.waitForIdle()
        tapInDialog(CycleCopy.CLEAR_DAY)
        tapInDialog(CycleCopy.CLEAR_YES)
        rule.waitUntil(5_000) { fake.cleared.isNotEmpty() }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // measures real fonts
    @Test fun everyTargetIsBigEnoughAt200Percent() {
        fake.view.value = FakeCycle.DATES
        val vm = CycleViewModel(fake.deps(), scope)
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                CycleScreen(vm, CycleLinks({}, {}, {}))
            }
        }
        for (node in rule.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val height = with(node.layoutInfo.density) { node.size.height.toDp() }
            assertTrue("${node.config}", height >= 47.9.dp)
        }
    }

    // ---- target widths (Important 5, R109) ----

    private fun dayCells() = rule.onAllNodes(hasContentDescription(" December", substring = true)).fetchSemanticsNodes()
        .filter { it.config[SemanticsProperties.ContentDescription].single().split(", ").first().endsWith(" December") }

    private fun widthOf(node: androidx.compose.ui.semantics.SemanticsNode) = with(node.layoutInfo.density) { node.size.width.toDp() }

    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    @Test fun at360dpEveryDayIsAtLeast48dpWide() {
        fake.view.value = FakeCycle.ESTIMATE
        screen()
        val cells = dayCells()
        assertEquals(31, cells.size)
        for (cell in cells) assertTrue("${widthOf(cell)}", widthOf(cell) >= 47.9.dp)
        for (cell in cells) assertTrue(with(cell.layoutInfo.density) { cell.size.height.toDp() } >= 47.9.dp)
    }

    @Config(qualifiers = "w344dp-h780dp-xxhdpi")
    @Test fun below360dpThereIsAFullSizeWayToLogAnotherDay() {
        fake.days.value = listOf(CycleDay(LocalDate.of(2026, 11, 28), Bleeding.LIGHT))
        screen()
        // The grid may be narrower here, so an equal route sits beside it.
        assertTrue(dayCells().isNotEmpty())
        rule.onNode(hasText(CycleCopy.LOG_ANOTHER) and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        rule.waitForIdle()
        rule.onNode(hasText(CycleCopy.LOGGED_TITLE) and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(isDialog())).assertExists()
        rule.onNode(androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(isDialog()))
            .performTextInput("28.11.2026")
        tapInDialog(CycleCopy.OPEN_DAY)
        rule.waitForIdle()
        assertTrue(count("Log 28 November 2026") > 0)
        // Every target in the route is full size.
        for (node in rule.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            assertTrue("${node.config}", with(node.layoutInfo.density) { node.size.height.toDp() } >= 47.9.dp)
        }
    }

    @Test fun theTypedDayCantBeInTheFuture() {
        val vm = screen()
        vm.openPick()
        vm.editPick("03.12.2026")
        vm.openPicked()
        rule.waitForIdle()
        assertEquals(CycleCopy.NO_FUTURE, vm.pick.value?.error)
        assertEquals(null, vm.log.value)
        vm.editPick("31.02.2026")
        vm.openPicked()
        assertEquals(CycleCopy.NOT_A_DATE, vm.pick.value?.error)
    }

    /** The cell widths at 360, 344 and 320 dp, less the cell's padding, and a much narrower one. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // measures real fonts
    @Test fun dayNumbersStayOnOneLineAt200Percent() {
        for (width in listOf(44.dp, 41.dp, 38.dp, 20.dp)) {
            show {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(width)) { DayNumber(28, future = false) }
                }
            }
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNode(hasText("28")).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            assertEquals("$width", 1, results.single().lineCount)
        }
    }

    @Test fun bleedingMarksArentPink() {
        assertNotEquals(dev.avijit.orbithealth.ui.design.CoachColors.PinkSoft, BLEEDING_MARK)
        assertTrue(BLEEDING_MARK == dev.avijit.orbithealth.ui.design.CoachColors.Lilac || BLEEDING_MARK == dev.avijit.orbithealth.ui.design.CoachColors.Ink)
    }

    // ---- Today ----

    @Test fun theTodayLineNeverChangesTheWorkout() {
        val session = SessionPlan("s1", "Full body", 1, Where.GYM, listOf(PlannedExercise("goblet_squat", 2, "10", 60, 12.0)))
        fun today(cards: CycleToday) = show {
          CompositionLocalProvider(dev.avijit.orbithealth.ui.sky.LocalSkyForceFallback provides true) {
            CoachTodayContent(
                CoachTodayState(true, TodayPlan(session, false, null), pack = TestCoach.pack), TodayFacts(name = "Sam"),
                TestCoach.monday.atTime(9, 0), onMood = {}, onSession = {}, onStart = {}, onAction = {}, onWeek = {}, onCoach = {},
                onProfile = {}, top = { CycleTodayCards(cards, {}, {}) },
            )
          }
        }
        today(CycleToday())
        val without = allText().lines().filter { "Full body" in it || "Start" in it }
        today(CycleToday(line = CycleCopy.TODAY_LINE))
        assertShown(CycleCopy.TODAY_LINE)
        assertShown("Start Full body")
        assertEquals(without, allText().lines().filter { "Full body" in it || "Start" in it })
        // It's only text: the cards take no plan, and the line is the spec's.
        assertEquals(setOf("suggest", "line"), CycleToday::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.toSet())
    }

    @Test fun theSuggestionCanBeOpenedOrPutOff() {
        var opened = 0
        var later = 0
        show { CycleTodayCards(CycleToday(suggest = true), { opened++ }, { later++ }) }
        assertShown(CycleCopy.SUGGEST_TITLE)
        tap(CycleCopy.SUGGEST_OPEN)
        tap(CycleCopy.SUGGEST_LATER)
        assertEquals(1 to 1, opened to later)
        assertPrivateAndHonest()
    }

    @Test fun theCycleScreenIsPrivateAndTheYouRowOpensIt() {
        assertFalse("no notification opens it", Routes.isOpenable(Routes.CYCLE))
        assertFalse("{" in Routes.CYCLE)
        val routes = File("src/main/kotlin/dev/avijit/orbithealth/ui/nav/CoachRoutes.kt").readText()
        assertTrue("cycle = { push(Routes.CYCLE) }" in routes)
        val cycle = routes.substringAfter("composable(Routes.CYCLE) {").substringBefore("\n    }")
        assertTrue(cycle, "CycleScreen(" in cycle && "pregnancy = { push(Routes.PREGNANCY) }" in cycle)
    }

    // ---- the pregnancy page's wording (R101) ----

    @Test fun thePregnancyPageWording() {
        assertEquals("Protection is still on. It stays on until you choose Return to usual plans.", PregnancyCopy.PROTECTION_ON)
        assertEquals(
            "We're here whatever happened. The switch is off, and protection is still on. Your dates stay recorded until you " +
                "choose \"Pregnancy has ended\" on the pregnancy page.",
            PregnancyCopy.SWITCH_OFF_KEPT,
        )
        show { NoticeDialog(PregnancyCopy.NOT_SAVED, {}, protectionOn = true) }
        rule.onNode(hasText(PregnancyCopy.PROTECTION_ON) and androidx.compose.ui.test.hasAnyAncestor(isDialog())).assertExists()
        assertNotEquals(PregnancyCopy.SWITCH_OFF_KEPT, PregnancyCopy.SWITCH_OFF_DONE)
    }

}
