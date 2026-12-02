package dev.avijit.orbithealth.ui.coachfirst

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToString
import dev.avijit.orbithealth.coach.engine.AddRestDay
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.moments.CoachMoment
import dev.avijit.orbithealth.coach.moments.MomentFacts
import dev.avijit.orbithealth.coach.moments.MomentLimits
import dev.avijit.orbithealth.coach.moments.MomentReply
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.StoredProposal
import dev.avijit.orbithealth.coach.platform.TrainingPausedException
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.treadmill.MachineInfo
import dev.avijit.orbithealth.treadmill.Phase
import dev.avijit.orbithealth.treadmill.Suggestion
import dev.avijit.orbithealth.treadmill.TodayWalk
import dev.avijit.orbithealth.treadmill.TreadmillMode
import dev.avijit.orbithealth.treadmill.TreadmillPrefs
import dev.avijit.orbithealth.treadmill.TreadmillState
import dev.avijit.orbithealth.treadmill.TreadmillText
import dev.avijit.orbithealth.sync.MomentRequest
import dev.avijit.orbithealth.ui.coach.CareCopy
import dev.avijit.orbithealth.ui.coach.CareScreen
import dev.avijit.orbithealth.ui.coach.CoachChatViewModel
import dev.avijit.orbithealth.ui.coach.CoachSetupViewModel
import dev.avijit.orbithealth.ui.coach.visibleChanges
import dev.avijit.orbithealth.ui.coach.visibleMoments
import dev.avijit.orbithealth.ui.library.ExerciseDetailContent
import dev.avijit.orbithealth.ui.library.LibraryContent
import dev.avijit.orbithealth.ui.plan.PlanContent
import dev.avijit.orbithealth.ui.plan.PlanUi
import dev.avijit.orbithealth.ui.plan.SessionPreviewContent
import dev.avijit.orbithealth.ui.sky.LocalSkyForceFallback
import dev.avijit.orbithealth.ui.today.CoachBriefing
import dev.avijit.orbithealth.ui.today.CoachTodayContent
import dev.avijit.orbithealth.ui.today.CoachTodayState
import dev.avijit.orbithealth.ui.today.TodayFacts
import dev.avijit.orbithealth.ui.treadmill.TreadmillActions
import dev.avijit.orbithealth.ui.treadmill.TreadmillContent
import dev.avijit.orbithealth.ui.workout.WorkoutPhase
import dev.avijit.orbithealth.ui.workout.WorkoutScreen
import dev.avijit.orbithealth.ui.workout.WorkoutViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What each training screen shows during protection. Made-up data only. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class CareTrainingUiTest {
    @get:Rule val rule = createComposeRule()

    private val pack = TestCoach.pack
    private val session = SessionPlan("s1", "Full body", 1, Where.GYM, listOf(PlannedExercise("goblet_squat", 2, "10", 60, 12.0), PlannedExercise("db_row", 2, "10", 60, null)))
    private val program = Program("usual", "gym_strength", "Usual plan", TestCoach.monday, 8, listOf(session), 1)

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalSkyForceFallback provides true) { content() }
    }

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    /** Nothing on screen mentions pregnancy. */
    private fun assertNeutral() = assertFalse(rule.onRoot(useUnmergedTree = true).printToString(Int.MAX_VALUE).lowercase().let { "pregnan" in it || "tummy" in it })

    @Test fun theWordsAreRight() {
        assertEquals(
            "Stop if you feel uncomfortable, too hot or unwell. Don't lie flat on your back for more than a few minutes. " +
                "Avoid sports with a risk of falling or being hit.",
            CareCopy.ADVICE,
        )
        for (status in listOf(CareStatus.ON, CareStatus.PAUSED)) {
            assertEquals("Not available right now", CareCopy.badge("pull_up", CareScreen(status)))
            assertNull(CareCopy.badge("goblet_squat", CareScreen(status)))
        }
        assertNull(CareCopy.badge("pull_up", CareScreen(CareStatus.OFF)))
    }

    /** All the fixed text this task added, found by reflection so new text is checked too. */
    @Test fun noneOfTheTextMentionsPregnancy() {
        fun textOf(owner: Any) = owner.javaClass.declaredFields.filter { it.type == String::class.java }.map { it.isAccessible = true; it.get(owner) as String }
        val all = textOf(CareCopy) + textOf(TreadmillText) + TrainingPausedException().message!!
        assertTrue(CareCopy.ADVICE in all && TreadmillText.START_PAUSED in all && TreadmillText.RESUME_TOO_FAST in all)
        for (text in all) assertFalse(text, listOf("pregnan", "midwife", "doctor", "baby", "protect", "tummy", "bump").any { it in text.lowercase() })
    }

    private fun today(plan: TodayPlan) = show {
        CoachTodayContent(
            CoachTodayState(true, plan, pack = pack), TodayFacts(name = "Sam"), TestCoach.monday.atTime(9, 0),
            onMood = {}, onSession = {}, onStart = {}, onAction = {}, onWeek = {}, onCoach = {}, onProfile = {},
        )
    }

    @Test fun todayShowsTheAdviceWithASession() {
        today(TodayPlan(session, false, null, care = CareStatus.ON))
        rule.onNodeWithText(CareCopy.ADVICE).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Start Full body").assertIsDisplayed()
    }

    @Test fun todayIsNeutralWhilePaused() {
        today(TodayPlan(null, true, null, care = CareStatus.PAUSED))
        assertEquals(1, count(CareCopy.PAUSED_TITLE))
        assertEquals(0, count("Start "))
        assertEquals(0, count("easy walk"))
        assertNeutral()
    }

    @Test fun todayIsUnchangedWithProtectionOff() {
        today(TodayPlan(session, false, null))
        assertEquals(0, count(CareCopy.ADVICE))
        assertNeutral()
    }

    @Test fun theBriefingNeverOffersToBuildAPlan() {
        fun line(p: TodayPlan?) = CoachBriefing.line("Sam", 9, null, null, null, p, false, null)
        assertTrue(CareCopy.PAUSED_TITLE in line(TodayPlan(null, true, null, care = CareStatus.PAUSED)))
        assertTrue("Rest day" in line(TodayPlan(null, true, null, care = CareStatus.ON)))
        assertFalse("build" in line(TodayPlan(null, true, null, care = CareStatus.PAUSED)))
    }

    private fun plan(ui: PlanUi) = show {
        PlanContent(ui, onSession = {}, onLibrary = {}, onAccept = {}, onDecline = {}, onBuild = {})
    }

    @Test fun thePlanIsNeutralAndCantBeBuiltWhilePaused() {
        plan(PlanUi(loaded = true, program = null, date = TestCoach.monday, pack = pack, care = CareStatus.PAUSED))
        rule.onNodeWithText(CareCopy.PAUSED_TITLE).performScrollTo().assertIsDisplayed()
        assertEquals(0, count("Build my programme"))
        assertNeutral()
    }

    @Test fun thePlanShowsTheAdviceAndCantBeBuiltWhileConfirmed() {
        plan(PlanUi(loaded = true, program = program, date = TestCoach.monday, pack = pack, care = CareStatus.ON))
        rule.onNodeWithText(CareCopy.ADVICE).performScrollTo().assertIsDisplayed()
        assertEquals(0, count("Build my programme"))
    }

    @Test fun aConfirmedPlanWithNoProgrammeCantBeBuilt() {
        plan(PlanUi(loaded = true, program = null, date = TestCoach.monday, pack = pack, care = CareStatus.ON))
        assertEquals(0, count("Build my programme"))
        rule.onNodeWithText(CareCopy.NO_PLAN_CHANGES).performScrollTo().assertIsDisplayed()
    }

    private fun preview(care: CareStatus, p: Program?) = show {
        SessionPreviewContent(PlanUi(loaded = true, program = p, date = TestCoach.monday, pack = pack, care = care), "s1", {}, {}, {}, {})
    }

    @Test fun thePreviewShowsTheAdvice() {
        preview(CareStatus.ON, program)
        rule.onNodeWithText(CareCopy.ADVICE).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Start workout").assertIsDisplayed()
    }

    @Test fun thePreviewCantStartWhilePaused() {
        preview(CareStatus.PAUSED, program) // even if it was given a session
        assertEquals(1, count(CareCopy.PAUSED_TITLE))
        assertEquals(0, count("Start workout") + count("Goblet squat"))
        assertNeutral()
    }

    private fun player(gate: FakeCareGate, sessionId: String = "s1"): WorkoutViewModel {
        val platform = TestCoach.platform(gate = gate)
        val care = gate.state.value
        gate.state.value = FakeCareGate.OFF
        runBlocking { platform.training.saveProgram(program) }
        gate.state.value = care
        val vm = WorkoutViewModel(TestCoach.deps(platform), sessionId)
        show { WorkoutScreen(vm, onClose = {}, onLogFood = {}) }
        rule.waitUntil(10_000) { vm.state.value.phase != WorkoutPhase.LOADING || vm.state.value.care == CareStatus.PAUSED }
        rule.waitForIdle()
        return vm
    }

    @Test fun thePlayerShowsTheAdviceThenPausesWithoutShowingAnExercise() {
        val gate = FakeCareGate(FakeCareGate.ON)
        val vm = player(gate)
        rule.onNodeWithText(CareCopy.ADVICE).performScrollTo().assertIsDisplayed()
        rule.runOnIdle { vm.setDone() }
        rule.waitForIdle()
        assertEquals(WorkoutPhase.REST, vm.state.value.phase)
        gate.state.value = CareState.UNKNOWN
        rule.waitUntil(5_000) { vm.state.value.care == CareStatus.PAUSED }
        rule.waitForIdle()
        rule.onNodeWithText(CareCopy.PAUSED_TITLE).assertIsDisplayed()
        assertEquals(0, count("squat") + count("Goblet"))
        assertNeutral()
        // She can still end it and keep what she did.
        rule.onNodeWithText("End workout").performClick()
        rule.onNodeWithText("Save what you did").performClick()
        rule.waitUntil(5_000) { vm.state.value.phase == WorkoutPhase.COMPLETE }
    }

    @Test fun aWorkoutThatCantOpenYetIsNeutralAndCanBeClosed() {
        player(FakeCareGate(CareState.UNKNOWN))
        rule.onNodeWithText(CareCopy.PAUSED_TITLE).assertIsDisplayed()
        rule.onNodeWithText("Back").assertIsDisplayed()
        assertNeutral()
    }

    @Test fun theLibraryBadgesOtherExercises() {
        show { LibraryContent(pack.exercises.filter { it.id == "pull_up" || it.id == "goblet_squat" }, Kit.FULL_GYM, Gender.FEMALE, null, {}, care = CareScreen(CareStatus.ON)) }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(CareCopy.NOT_AVAILABLE))
        assertEquals("only the blocked one", 1, count(CareCopy.NOT_AVAILABLE))
        assertNeutral()
    }

    @Test fun theLibraryHasNoBadgeWhileProtectionLoads() {
        show { LibraryContent(pack.exercises.filter { it.id == "pull_up" }, Kit.FULL_GYM, Gender.FEMALE, null, {}, care = CareScreen.LOADING) }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(pack.exercise("pull_up")!!.name))
        assertEquals(0, count(CareCopy.NOT_AVAILABLE))
    }

    @Test fun anExerciseOnlyHasAddTurnedOffWhileProtectionLoads() {
        show { ExerciseDetailContent(pack.exercise("pull_up"), Gender.FEMALE, {}, onAdd = { adds++ }, care = CareScreen.LOADING) }
        rule.onNodeWithText("Add to a workout").performScrollTo().assertIsNotEnabled().performClick()
        assertEquals(0, adds)
        assertEquals(0, count(CareCopy.NOT_AVAILABLE) + count(CareCopy.NO_PLAN_CHANGES))
    }

    @Test fun protectionLoadsAsPausedWithNoMessageThenShowsTheResult() {
        assertEquals(CareScreen(CareStatus.PAUSED, read = false), CareScreen.LOADING)
        val gate = FakeCareGate(CareState.UNKNOWN, read = false)
        val vm = CoachSetupViewModel(TestCoach.deps(TestCoach.platform(gate = gate)))
        rule.waitForIdle()
        assertEquals(CareScreen.LOADING, vm.care.value)
        gate.firstRead.complete(Unit) // it failed
        rule.waitUntil(5_000) { vm.care.value == CareScreen(CareStatus.PAUSED) }
        gate.state.value = FakeCareGate.OFF
        rule.waitUntil(5_000) { vm.care.value == CareScreen(CareStatus.OFF) }
    }

    @Test fun theLibraryIsNeutralWhilePaused() {
        show { LibraryContent(pack.exercises.filter { it.id == "pull_up" }, Kit.FULL_GYM, Gender.FEMALE, null, {}, care = CareScreen(CareStatus.PAUSED)) }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(CareCopy.NOT_AVAILABLE))
        assertNeutral()
    }

    private var adds = 0
    private fun detail(id: String, care: CareStatus) = show { ExerciseDetailContent(pack.exercise(id), Gender.FEMALE, {}, onAdd = { adds++ }, care = CareScreen(care)) }

    @Test fun aBlockedExerciseCantBeAdded() {
        detail("pull_up", CareStatus.ON)
        rule.onNodeWithText(CareCopy.NOT_AVAILABLE).performScrollTo().assertIsDisplayed()
        assertNeutral()
        rule.onNodeWithText("Add to a workout").performScrollTo().assertIsNotEnabled().performClick()
        assertEquals(0, adds)
    }

    @Test fun anApprovedExerciseCantChangeThePlanEither() {
        detail("goblet_squat", CareStatus.ON)
        assertEquals(0, count(CareCopy.NOT_AVAILABLE))
        rule.onNodeWithText("Add to a workout").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText(CareCopy.NO_PLAN_CHANGES).performScrollTo().assertIsDisplayed()
    }

    @Test fun addingIsNeutralWhilePaused() {
        detail("pull_up", CareStatus.PAUSED)
        rule.onNodeWithText("Add to a workout").performScrollTo().assertIsNotEnabled()
        assertNeutral()
    }

    @Test fun addingWorksWithProtectionOff() {
        detail("pull_up", CareStatus.OFF)
        rule.onNodeWithText("Add to a workout").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, adds)
        assertNeutral()
    }

    // ---- treadmill ----

    private val calls = mutableListOf<String>()
    private val go = TreadmillActions(
        startDesk = { calls += "desk $it" }, startGuided = { calls += "guided" }, stop = { calls += "stop" }, slower = { calls += "slower" },
        faster = { calls += "faster" }, pause = { calls += "pause" }, accept = { calls += "accept" }, stay = { calls += "stay" },
    )
    private fun walk(name: String, vararg kmh: Double) = CardioProgramme(name.lowercase(), name, CardioProgramme.TREADMILL, kmh.map { CardioSegment(600, it, "Part") }, kmh.size * 10)
    private val ready = TreadmillState(phase = Phase.READY, machine = MachineInfo(SpeedRange(1.0, 8.0, 0.5)), linkUp = true)

    private fun treadmill(s: TreadmillState, care: CareStatus, desk: Double = 2.0, read: Boolean = true) = show {
        TreadmillContent(
            s, TreadmillPrefs(deskSpeedKmh = desk), listOf(walk("Gentle", 3.0, 5.0), walk("Fast", 3.0, 5.5)), null, go, {},
            today = TodayWalk(walk("Planned", 3.0, 5.5), "For today", planned = true), care = CareScreen(care, read),
        )
    }

    @Test fun onlySlowEnoughWalksCanStart() {
        treadmill(ready, CareStatus.ON)
        rule.onNodeWithText(CareCopy.ADVICE).performScrollTo().assertIsDisplayed()
        assertEquals("a faster planned walk isn't shown", 0, count("Planned for today"))
        rule.onNodeWithText("Start belt · 2.0 km/h").performScrollTo().assertIsEnabled()
        rule.onNodeWithText("Gentle").performScrollTo().assertIsDisplayed()
        assertEquals(0, count("Fast"))
    }

    @Test fun aDeskSpeedAboveFiveCantStart() {
        treadmill(ready, CareStatus.ON, desk = 5.5)
        rule.onNodeWithText("Start belt · 5.5 km/h").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText(TreadmillText.WALK_TOO_FAST).performScrollTo().assertIsDisplayed()
    }

    @Test fun noWalkCanStartWhilePaused() {
        treadmill(ready, CareStatus.PAUSED)
        rule.onNodeWithText(TreadmillText.WALK_NOT_NOW).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Start belt · 2.0 km/h").performScrollTo().assertIsNotEnabled()
        assertEquals(0, count("Planned") + count("Gentle") + count("Fast"))
        assertNeutral()
    }

    @Test fun nothingAlarmingShowsWhileProtectionIsLoading() {
        treadmill(ready, CareStatus.PAUSED, read = false)
        assertEquals(0, count(TreadmillText.WALK_NOT_NOW) + count("right now"))
        rule.onNodeWithText("Start belt · 2.0 km/h").performScrollTo().assertIsNotEnabled()
        assertNeutral()
    }

    @Test fun stopPauseAndSlowerStayWhilePausedButAFasterPartIsntOffered() {
        treadmill(
            ready.copy(
                phase = Phase.RUNNING, mode = TreadmillMode.Guided(walk("Fast", 3.0, 5.5)), beltKmh = 6.0, beltKnown = true, targetKmh = 6.0,
                suggestion = Suggestion(1, 5.5, "Part"),
            ),
            CareStatus.PAUSED,
        )
        assertEquals(0, count("Next: 5.5") + count("Accept"))
        rule.onNodeWithContentDescription("Slower").performScrollTo().performClick()
        rule.onNodeWithText("Pause").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Stop the belt").performClick()
        assertEquals(listOf("slower", "pause", "stop"), calls)
        assertEquals("no new speed button", 0, count("Slow to"))
        assertNeutral()
    }

    @Test fun aPausedMachineShowsStopWithTheMessageThatNeedsIt() {
        treadmill(ready.copy(machinePaused = true, message = TreadmillText.START_PAUSED), CareStatus.ON)
        rule.onNodeWithText(TreadmillText.START_PAUSED).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Stop the belt").assertIsDisplayed().performClick()
        assertEquals(listOf("stop"), calls)
    }

    // ---- chat ----

    @Test fun theChatHidesMomentsThatDontApplyAndAppliedChanges() {
        fun moment(id: String, kind: String, facts: Map<String, String> = emptyMap(), answered: Boolean = false) = CoachMoment(
            id, kind, createdAt = 0, text = "x", replies = emptyList(), key = id, day = "2026-11-23", facts = facts,
            answeredReply = if (answered) MomentReply("a", "A") else null,
        )
        val all = listOf(
            moment("plan", MomentRequest.MORNING_PLAN), moment("missed", MomentRequest.MISSED_SESSION, answered = true),
            moment("proof", MomentRequest.MEAL_CHECK, mapOf(MomentFacts.PROOF to "true")), moment("meal", MomentRequest.MEAL_CHECK),
        )
        fun ids(limits: MomentLimits) = visibleMoments(all, limits).map { it.id }
        assertEquals(listOf("plan", "missed", "proof", "meal"), ids(MomentLimits.NONE))
        assertEquals(listOf("missed", "meal"), ids(MomentLimits.UNREADABLE))
        assertEquals(listOf("plan", "missed", "meal"), ids(MomentLimits(commanderBlocked = true, care = false)))

        fun change(id: Int, status: ProposalStatus) = StoredProposal("c$id", AddRestDay("c$id", "Rest", TestCoach.monday), false, status, TestCoach.clock.instant(), "engine")
        val recent = listOf(change(0, ProposalStatus.DECLINED)) + (1..6).map { change(it, ProposalStatus.APPLIED) }
        assertEquals((1..5).map { "c$it" }, visibleChanges(recent, care = false).map { it.id })
        assertEquals(emptyList<StoredProposal>(), visibleChanges(recent, care = true))
    }

    @Test fun appliedChangesComeBackInTheChatAfterProtection() {
        val gate = FakeCareGate()
        val platform = TestCoach.platform(gate = gate)
        runBlocking {
            platform.training.saveProgram(program)
            platform.propose(AddRestDay("rest-1", "Swap the pull-up", TestCoach.monday.plusDays(1)))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val vm = CoachChatViewModel(TestCoach.deps(platform), scope)
        fun awaitChips(n: Int) = runBlocking { withTimeout(5_000) { vm.state.first { it.recent.size == n } } }
        awaitChips(1)
        for (care in listOf(CareState.UNKNOWN, FakeCareGate.ON)) {
            gate.state.value = care
            awaitChips(0)
            gate.state.value = FakeCareGate.OFF
            awaitChips(1)
        }
        scope.cancel()
    }

    @Test fun withProtectionOffEveryWalkAndPartIsOffered() {
        treadmill(ready, CareStatus.OFF, desk = 5.5)
        rule.onNodeWithText("Start belt · 5.5 km/h").performScrollTo().assertIsEnabled()
        rule.onNodeWithText("Fast").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Planned for today", ignoreCase = true).performScrollTo().assertIsDisplayed()
        assertNeutral()
    }
}
