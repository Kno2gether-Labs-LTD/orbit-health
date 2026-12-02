package dev.avijit.orbithealth.ui.coachfirst

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import dev.avijit.orbithealth.ui.workout.WorkoutPhase
import dev.avijit.orbithealth.ui.workout.WorkoutScreen
import dev.avijit.orbithealth.ui.workout.WorkoutViewModel
import dev.avijit.orbithealth.ui.workout.headerHeightFor
import dev.avijit.orbithealth.ui.workout.restAnnouncement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Workout safety: one log per tap, a rest deadline, resume after process death, confirm before ending. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class WorkoutSafetyTest {
    @get:Rule val rule = createComposeRule()

    private fun withScope(block: suspend (CoroutineScope) -> Unit): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(scope) } finally { scope.cancel() }
    }

    /**
     * Virtual time only (a test scheduler drives the rest loop's delays and [now] is the monotonic clock), so a busy
     * machine running the whole build can't time this out.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aDoubleTapLogsOneSetAndRestCountsByDeadline() = kotlinx.coroutines.test.runTest {
        val platform = TestCoach.platform()
        val session = platform.training.today(TestCoach.monday).first()!!.session!!
        var now = 0L
        val vm = WorkoutViewModel(TestCoach.deps(platform), session.id, backgroundScope, elapsed = { now })
        vm.state.first { it.phase != WorkoutPhase.LOADING }
        runCurrent()
        assertEquals(WorkoutPhase.SET, vm.state.value.phase)
        vm.setDone(); vm.setDone()
        assertEquals(1, vm.state.value.logged.size)
        assertEquals(WorkoutPhase.REST, vm.state.value.phase)
        // The app was in the background for longer than the rest: it ends at once.
        now += session.items[0].restSec * 1000L + 1
        vm.resync()
        runCurrent()
        assertEquals(WorkoutPhase.SET, vm.state.value.phase)
        assertEquals(1, vm.state.value.set)
    }

    @Test fun afterProcessDeathTheWorkoutResumesAtTheNextSet() = withScope { scope ->
        val platform = TestCoach.platform()
        val session = platform.training.today(TestCoach.monday).first()!!.session!!
        val saved = SavedStateHandle()
        val first = WorkoutViewModel(TestCoach.deps(platform), session.id, scope, saved = saved)
        withTimeout(10_000) { first.state.first { it.phase == WorkoutPhase.SET } }
        first.setDone()
        first.skipRest()
        first.setDone()
        val uid = first.state.value.sessionUid!!
        withTimeout(5_000) { while (platform.training.setsFor(uid).first().size < 2) kotlinx.coroutines.delay(10) }
        // A new view model over the same saved state (the process was killed).
        val again = WorkoutViewModel(TestCoach.deps(platform), session.id, scope, saved = saved)
        val s = withTimeout(10_000) { again.state.first { it.phase != WorkoutPhase.LOADING } }
        assertEquals(uid, s.sessionUid)
        assertEquals(2, s.logged.size)
        assertEquals(WorkoutViewModel.positionAfter(session, 2), s.exercise to s.set)
        assertEquals(1, platform.training.recentSessions.first().size) // no second workout started
        // Finishing clears it: the next open is a new workout.
        again.complete()
        again.finish()
        withTimeout(5_000) { again.state.first { it.finished } }
        assertNull(saved.get<String>("workout_uid"))
    }

    @Test fun theCloseButtonAsksBeforeEndingAndDiscardCloses() {
        val platform = TestCoach.platform()
        val session = runBlocking { platform.training.today(TestCoach.monday).first()!!.session!! }
        val vm = WorkoutViewModel(TestCoach.deps(platform), session.id)
        var closed = false
        rule.setContent { WorkoutScreen(vm, onClose = { closed = true }, onLogFood = {}) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("End workout").performClick()
        rule.onNodeWithText("End workout?").assertExists()
        rule.onNodeWithText("Keep going").performClick()
        assertEquals(WorkoutPhase.SET, vm.state.value.phase)
        rule.onNodeWithContentDescription("End workout").performClick()
        rule.onNodeWithText("Save what you did").performClick()
        rule.waitForIdle()
        assertEquals(WorkoutPhase.COMPLETE, vm.state.value.phase)
        assertTrue(!closed)
    }

    @Test fun setsLogWhatWasEnteredAndBodyweightLogsNoLoad() = withScope { scope ->
        // A dumbbell exercise in a one-item session, so the steppers show reps and load.
        val dumbbell = TestCoach.pack.exercises.first { "dumbbell" in it.equipment }
        val body = TestCoach.pack.exercises.first { it.equipment.all { e -> e == "none" || e == "mat" } && !it.id.contains("hold") }
        val platform = TestCoach.platform()
        val base = platform.training.activeProgram.first()!!
        val session = dev.avijit.orbithealth.coach.engine.SessionPlan("s1", "Test", TestCoach.monday.dayOfWeek.value, dev.avijit.orbithealth.coach.engine.Where.HOME, listOf(
            dev.avijit.orbithealth.coach.engine.PlannedExercise(dumbbell.id, 2, "8-12", 60, 12.0),
            dev.avijit.orbithealth.coach.engine.PlannedExercise(body.id, 1, "10", 60, null),
        ))
        platform.training.saveProgram(base.copy(sessions = listOf(session)))
        val vm = WorkoutViewModel(TestCoach.deps(platform), "s1", scope)
        val s0 = withTimeout(10_000) { vm.state.first { it.phase == WorkoutPhase.SET } }
        assertTrue(s0.externalLoad)
        assertEquals(12, s0.repsInput) // the top of the plan's range
        assertNotNull(s0.loadInput)
        vm.stepReps(-3); vm.stepLoad(1)
        val entered = vm.state.value
        vm.setDone()
        assertEquals(9, vm.state.value.logged.last().reps)
        assertEquals(entered.loadInput, vm.state.value.logged.last().loadKg)
        vm.skipRest()
        // The next set starts from what was just done.
        assertEquals(9, vm.state.value.repsInput)
        assertEquals(entered.loadInput, vm.state.value.loadInput)
        vm.setDone(); vm.skipRest()
        val b = vm.state.value
        assertEquals(body.id, b.item!!.exerciseId)
        assertTrue(!b.externalLoad)
        assertNull(b.loadInput)
        vm.setDone()
        assertNull(vm.state.value.logged.last().loadKg)
        assertEquals(10, vm.state.value.logged.last().reps)
    }

    @Test fun theHeaderShrinksInShortWindowsAndTheCountdownSpeaksRarely() {
        assertEquals(380.dp, headerHeightFor(844.dp))
        assertEquals(420.dp * 0.46f, headerHeightFor(420.dp)) // landscape / split screen
        assertNotNull(restAnnouncement(30))
        assertNotNull(restAnnouncement(10))
        assertNull(restAnnouncement(29))
    }
}

class StillCacheTest {
    @Test fun stillsAreDecodedNearTheirShownSize() {
        assertEquals(1, dev.avijit.orbithealth.ui.workout.StillCache.sampleSize(1080, 1920, 1080))
        assertEquals(4, dev.avijit.orbithealth.ui.workout.StillCache.sampleSize(1080, 1920, 320))
        assertEquals(1, dev.avijit.orbithealth.ui.workout.StillCache.sampleSize(200, 300, 320))
    }
}
