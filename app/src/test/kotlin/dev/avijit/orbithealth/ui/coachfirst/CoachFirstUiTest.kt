package dev.avijit.orbithealth.ui.coachfirst

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.ReplaceExercise
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.ask.AskConnection
import dev.avijit.orbithealth.ui.ask.AskUiState
import dev.avijit.orbithealth.ui.coach.CareScreen
import dev.avijit.orbithealth.ui.coach.CoachChatContent
import dev.avijit.orbithealth.ui.coach.CoachChatViewModel
import dev.avijit.orbithealth.ui.coach.CoachSideState
import dev.avijit.orbithealth.ui.coach.MIC_DENIED_COPY
import dev.avijit.orbithealth.ui.coach.MemoryContent
import dev.avijit.orbithealth.ui.coach.MemoryViewModel
import dev.avijit.orbithealth.ui.coach.MicUi
import dev.avijit.orbithealth.ui.components.OrbitBottomBar
import dev.avijit.orbithealth.ui.library.ExerciseLibrary
import dev.avijit.orbithealth.ui.library.LibraryContent
import dev.avijit.orbithealth.ui.library.LibraryFilter
import dev.avijit.orbithealth.ui.nav.Routes
import dev.avijit.orbithealth.ui.onboarding.CoachPickScreen
import dev.avijit.orbithealth.ui.onboarding.DevicesScreen
import dev.avijit.orbithealth.ui.onboarding.MeetCoachIntro
import dev.avijit.orbithealth.ui.onboarding.TrainSetupScreen
import dev.avijit.orbithealth.ui.orb.OrbState
import dev.avijit.orbithealth.ui.plan.PlanContent
import dev.avijit.orbithealth.ui.plan.PlanUi
import dev.avijit.orbithealth.ui.sky.LocalSkyForceFallback
import dev.avijit.orbithealth.ui.today.CoachTodayContent
import dev.avijit.orbithealth.ui.today.CoachTodayState
import dev.avijit.orbithealth.ui.today.TodayFacts
import dev.avijit.orbithealth.ui.workout.WorkoutScreen
import dev.avijit.orbithealth.ui.workout.WorkoutViewModel
import dev.avijit.orbithealth.ui.you.YouContent
import dev.avijit.orbithealth.ui.you.YouFacts
import dev.avijit.orbithealth.ui.you.YouLinks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The coach-first screens on Robolectric, over the in-memory platform and the real starter pack (no media: the orb shows). */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class CoachFirstUiTest {
    @get:Rule val rule = createComposeRule()

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalSkyForceFallback provides true) { content() }
    }

    private val noLinks = YouLinks({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    private fun tab(label: String) = rule.onNode(hasText(label) and isSelectable())

    @Test fun theFourTabsNavigate() {
        val platform = TestCoach.platform()
        val today = runBlocking { platform.training.today(TestCoach.monday).first() }
        val program = runBlocking { platform.training.activeProgram.first() }
        show {
            val nav = rememberNavController()
            val back by nav.currentBackStackEntryAsState()
            Box(Modifier.fillMaxSize()) {
                NavHost(nav, Routes.TODAY) {
                    composable(Routes.TODAY) {
                        CoachTodayContent(
                            CoachTodayState(true, today, null, null, TestCoach.pack), TodayFacts(name = "Sam"), TestCoach.monday.atTime(7, 2),
                            {}, {}, {}, {}, {}, {}, {},
                        )
                    }
                    composable(Routes.PLAN) { PlanContent(PlanUi(true, program, today, TestCoach.monday, TestCoach.pack), {}, {}, {}, {}, {}) }
                    composable(Routes.COACH) {
                        CoachChatContent(AskUiState(AskConnection.PAIRED), CoachSideState(), MicUi(false), OrbState.IDLE, null, {}, {}, {}, {}, {}, {}, null, {})
                    }
                    composable(Routes.YOU) { YouContent(YouFacts(name = "Sam"), noLinks) }
                }
                OrbitBottomBar(
                    Routes.barTabOf(back?.destination?.route),
                    onSelect = { r -> nav.navigate(r) { popUpTo(Routes.TODAY) { saveState = true }; launchSingleTop = true; restoreState = true } },
                    hazeState = null, modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        tab("Today").assertIsSelected()
        rule.onNodeWithText("How do you feel?").assertIsDisplayed()
        rule.onNodeWithText("Start ${today!!.session!!.name}").assertIsDisplayed()
        tab("Plan").performClick()
        tab("Plan").assertIsSelected()
        rule.onNodeWithText("Workouts").assertIsDisplayed()
        rule.onNodeWithText("This week's sessions").performScrollTo().assertIsDisplayed()
        tab("Coach").performClick()
        rule.onNodeWithContentDescription("Message Orbit").assertIsDisplayed()
        tab("You").performClick()
        rule.onNodeWithText("What Orbit knows about you").assertIsDisplayed()
        rule.onNodeWithText("Health overview").performScrollTo().assertIsDisplayed()
        tab("Today").performClick()
        rule.onNodeWithText("How do you feel?").assertIsDisplayed()
        // The 0.8 screens moved under You keep the bar with You lit.
        assertEquals(Routes.YOU, Routes.barTabOf(Routes.SLEEP))
        assertEquals(Routes.YOU, Routes.barTabOf(Routes.HEALTH))
    }

    @Test fun onboardingV3WithNoRingAndNoServer() {
        val platform = TestCoach.platform()
        val kitBefore = runBlocking { platform.setupStore.setup.first().kit }
        show {
            val nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val setup by platform.setupStore.setup.collectAsState(null)
            NavHost(nav, Routes.TRAIN_SETUP) {
                composable(Routes.TRAIN_SETUP) {
                    setup?.let { s -> TrainSetupScreen(s, TestCoach.pack.exercises, { scope.launch { platform.setupStore.save(it) } }, onNext = { nav.navigate(Routes.COACH_PICK) }, onBack = null) }
                }
                composable(Routes.COACH_PICK) {
                    setup?.let { s ->
                        CoachPickScreen(s.athlete, null, { g -> scope.launch { platform.setupStore.save(s.copy(athlete = g)) } }, onNext = { nav.navigate(Routes.DEVICES) }, onBack = { nav.popBackStack() })
                    }
                }
                composable(Routes.DEVICES) {
                    DevicesScreen(
                        bridgeMode = false, ringConnected = false, ringLabel = null, scaleConnected = false, scaleLabel = null,
                        onConnectRing = {}, onConnectScale = {}, onNext = { nav.navigate("agent") }, onBack = { nav.popBackStack() },
                        storefront = TestCoach.pack.storefront,
                    )
                }
                composable("agent") { Text("Server step") }
            }
        }
        rule.onNodeWithText("Knees").performScrollTo().performClick()
        // 0.9: kit is ticked per place (the EquipmentPicker), not with the old gym/home chips; nothing ticked is bodyweight.
        rule.onNodeWithText("Continue").performClick()
        rule.onNodeWithText("Male").performClick()
        rule.onNodeWithText("Continue").performClick()
        rule.onNodeWithText("I don't have one yet").performScrollTo().performClick()
        rule.onNodeWithText("Orbit Ring").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Continue without devices").performClick()
        rule.onNodeWithText("Server step").assertIsDisplayed()
        val s = runBlocking { platform.setupStore.setup.first() }
        assertTrue(s.limits.knees)
        assertEquals(kitBefore, s.kit) // kit is edited per place now, not on this screen without places
        assertEquals(Gender.MALE, s.athlete)
        // No ring and no server: the programme still builds a full week from bodyweight moves.
        val program = runBlocking { platform.training.buildProgram() }
        assertTrue(program.sessions.isNotEmpty() && program.sessions.all { it.items.isNotEmpty() })
    }

    @Test fun meetYourCoachAsksOnlyKitLimitsAndAthlete() {
        val platform = TestCoach.platform()
        var done = false
        show {
            val scope = rememberCoroutineScope()
            val setup by platform.setupStore.setup.collectAsState(null)
            setup?.let { s -> MeetCoachIntro(s, TestCoach.pack.exercises, null, { scope.launch { platform.setupStore.save(it) } }, onDone = { done = true }) }
        }
        rule.onNodeWithText("Meet your coach").assertIsDisplayed()
        rule.onNodeWithText("Let's go").performClick()
        rule.onNodeWithText("Wrists").performScrollTo().performClick()
        rule.onNodeWithText("Continue").performClick()
        rule.onNodeWithText("Female").performClick()
        rule.onNodeWithText("Build my plan").performClick()
        assertTrue(done)
        assertTrue(runBlocking { platform.setupStore.setup.first() }.limits.wrists)
    }

    @Test fun theWorkoutLogsEverySetAndCompletes() {
        val platform = TestCoach.platform()
        val session = runBlocking { platform.training.today(TestCoach.monday).first()!!.session!! }
        val vm = WorkoutViewModel(TestCoach.deps(platform), session.id)
        var closed = false
        show { WorkoutScreen(vm, onClose = { closed = true }, onLogFood = {}) }
        rule.waitForIdle()
        val total = session.items.sumOf { it.sets }
        rule.onNodeWithText("Too hard").performClick()
        for (i in 1..total) {
            val last = i == total
            val s = vm.state.value
            rule.onNodeWithText(if (last) "Finish workout" else "Set ${s.set + 1} done").performClick()
            if (!last) rule.onNodeWithText("Skip rest").performClick()
        }
        rule.onNodeWithText("Solid").performScrollTo().performClick()
        rule.onNodeWithText("Back to today").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(closed)
        val uid = vm.state.value.sessionUid!!
        val sets = runBlocking { platform.training.setsFor(uid).first() }
        assertEquals(total, sets.size)
        assertEquals(10, sets.first { it.exerciseId == session.items[0].exerciseId && it.setIndex == 0 }.rpe)
        val row = runBlocking { platform.training.recentSessions.first() }.single()
        assertEquals("solid", row.feeling)
        assertNotNull(row.endedAt)
    }

    @Test fun libraryFiltersNarrowTheGrid() {
        val all = TestCoach.pack.exercises
        show { LibraryContent(all, Kit.NONE, Gender.FEMALE, onBack = {}, onOpen = {}, care = CareScreen(CareStatus.OFF)) }
        rule.onNodeWithText("${all.size} match").assertIsDisplayed()
        rule.onNodeWithText("Knee-friendly").performClick()
        val knees = ExerciseLibrary.filter(all, LibraryFilter(knee = true), Kit.NONE).size
        rule.onNodeWithText("$knees match").assertIsDisplayed()
        rule.onNodeWithText("Low impact").performClick()
        val both = ExerciseLibrary.filter(all, LibraryFilter(knee = true, lowImpact = true), Kit.NONE).size
        rule.onNodeWithText("$both match").assertIsDisplayed()
    }

    @Test fun aProposalIsAcceptedThenUndone() {
        val platform = TestCoach.platform()
        val program = runBlocking { platform.training.activeProgram.first()!! }
        val s = program.sessions.first()
        val from = s.items.first().exerciseId
        val to = TestCoach.pack.exercises.first { it.pattern == TestCoach.pack.exercise(from)!!.pattern && it.id != from }.id
        runBlocking { platform.propose(ReplaceExercise("x1", "Swap in ${TestCoach.pack.exercise(to)!!.name}", s.id, from, to)) }
        val vm = CoachChatViewModel(TestCoach.deps(platform))
        show {
            val side by vm.state.collectAsState()
            CoachChatContent(
                AskUiState(AskConnection.PAIRED), side, MicUi(false), OrbState.IDLE, null, {}, {},
                onAccept = { vm.accept(it) }, onDecline = { vm.decline(it) }, onUndo = { vm.undo(it) }, onMemory = {}, onVoicePicker = null, onSetUpServer = {},
            )
        }
        rule.onNodeWithText("Accept").performClick()
        rule.waitForIdle()
        assertEquals(to, runBlocking { platform.training.activeProgram.first()!! }.session(s.id)!!.items.first().exerciseId)
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals(from, runBlocking { platform.training.activeProgram.first()!! }.session(s.id)!!.items.first().exerciseId)
        assertEquals(ProposalStatus.UNDONE, runBlocking { platform.proposals.recent.first() }.single().status)
    }

    @Test fun memoryForgetsOneFactThenEverything() {
        val platform = TestCoach.platform()
        runBlocking {
            platform.memory.remember("Sore knee: no running for now")
            platform.memory.remember("Works late on Thursdays")
        }
        val vm = MemoryViewModel(TestCoach.deps(platform))
        show {
            val s by vm.state.collectAsState()
            MemoryContent(s, "Lose fat", onBack = {}, onForget = vm::forget, onForgetAll = vm::forgetAll, onLearning = vm::setLearning)
        }
        rule.onNodeWithContentDescription("Forget: Sore knee: no running for now").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("Works late on Thursdays"), runBlocking { platform.memory.facts.first() }.map { it.text })
        rule.onNodeWithText("Forget everything Orbit has learned").performScrollTo().performClick()
        rule.onNodeWithText("Forget everything").performClick()
        rule.waitForIdle()
        assertTrue(runBlocking { platform.memory.facts.first() }.isEmpty())
        // The learning switch writes the setup.
        rule.onNodeWithContentDescription("Learn new things from our chats").performClick()
        rule.waitForIdle()
        assertEquals(false, runBlocking { platform.setupStore.setup.first() }.learnFromChats)
    }

    @Test fun aDeniedMicFallsBackToTyping() {
        val sent = mutableListOf<String>()
        var micTaps = 0
        show {
            CoachChatContent(
                AskUiState(AskConnection.PAIRED), CoachSideState(), MicUi(available = true, denied = true), OrbState.IDLE, null,
                onSend = { sent += it }, onMic = { micTaps++ }, onAccept = {}, onDecline = {}, onUndo = {}, onMemory = {}, onVoicePicker = null, onSetUpServer = {},
            )
        }
        rule.onNodeWithText(MIC_DENIED_COPY).assertIsDisplayed()
        rule.onNodeWithContentDescription("Microphone off, type instead").assertIsDisplayed()
        rule.onNodeWithContentDescription("Message Orbit").performTextInput("Can I train tonight?")
        rule.onNodeWithContentDescription("Send").performClick()
        assertEquals(listOf("Can I train tonight?"), sent)
        assertEquals(0, micTaps)
    }
}
