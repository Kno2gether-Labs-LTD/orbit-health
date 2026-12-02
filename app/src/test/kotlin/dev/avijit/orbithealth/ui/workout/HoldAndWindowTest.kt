package dev.avijit.orbithealth.ui.workout

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.ShapedSession
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.engine.MissKind
import dev.avijit.orbithealth.coach.platform.InsightEvent
import dev.avijit.orbithealth.coach.platform.ModeEnforcer
import dev.avijit.orbithealth.coach.platform.ModeEnforcerTest
import dev.avijit.orbithealth.coach.platform.WellbeingTest
import dev.avijit.orbithealth.coach.platform.isOffWindow
import dev.avijit.orbithealth.coach.platform.offWindowToday
import dev.avijit.orbithealth.coach.engine.MAIN_MEALS
import dev.avijit.orbithealth.coach.engine.MealEvidence
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The hold timer and the off-window flag (virtual time). Synthetic ("Sam"). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HoldAndWindowTest {
    private val platform = TestCoach.platform()
    private val insights = WellbeingTest.FakeInsights()
    private val holder = PrecheckHolder()

    private suspend fun put(items: List<PlannedExercise>, place: Place): String {
        val session = platform.training.today(TestCoach.monday).first()!!.session!!
        holder.put(PrecheckResult(session.id, place, ShapedSession(session.copy(items = items), emptyMap(), emptyList(), 20), 45, place.kit + Kit.ALWAYS))
        return session.id
    }

    private val home = Place("home", "Home", PlaceKind.HOME, emptySet(), usualHour = 18)

    @Test fun readyOnAHoldCountsDownAndLogsTheSetByItself() = runTest {
        val id = put(listOf(PlannedExercise("plank", 2, "30s", 45, null), PlannedExercise("side_plank", 1, "20s", 30, null)), home)
        var now = 0L
        val vm = WorkoutViewModel(CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, insights = insights, precheck = holder), id, backgroundScope, elapsed = { now })
        vm.state.first { it.phase != WorkoutPhase.LOADING }
        runCurrent()
        assertEquals(WorkoutPhase.SET, vm.state.value.phase)
        assertEquals(30, vm.state.value.holdSec)
        assertNull(vm.state.value.holdLeftSec) // nothing runs on entry
        vm.startHold()
        assertEquals(30, vm.state.value.holdLeftSec)
        now += 10_000; advanceTimeBy(300); runCurrent()
        assertEquals(20, vm.state.value.holdLeftSec)
        assertTrue(vm.state.value.logged.isEmpty())
        now += 20_001; advanceTimeBy(300); runCurrent()
        // Done by itself, logged like any set (the hold's duration), then the rest.
        val row = vm.state.value.logged.single()
        assertEquals(30, row.durationSec)
        assertEquals(30, row.reps)
        assertEquals(WorkoutPhase.REST, vm.state.value.phase)
        assertNull(vm.state.value.holdLeftSec)
    }

    @Test fun aTapDuringTheHoldEndsItOnceEarly() = runTest {
        val id = put(listOf(PlannedExercise("plank", 2, "30s", 45, null), PlannedExercise("side_plank", 1, "20s", 30, null)), home)
        var now = 0L
        val vm = WorkoutViewModel(CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, precheck = holder), id, backgroundScope, elapsed = { now })
        vm.state.first { it.phase != WorkoutPhase.LOADING }
        runCurrent()
        vm.startHold()
        vm.setDone()
        now += 60_000; advanceTimeBy(1_000); runCurrent()
        assertEquals(1, vm.state.value.logged.size)
    }

    @Test fun theWindowIsTheModesMinutesEitherSideOfTheUsualHour() {
        assertFalse(isOffWindow(CoachMode.GUIDE, 18, LocalTime.of(6, 0)))
        assertFalse(isOffWindow(CoachMode.COMMANDER, null, LocalTime.of(6, 0)))
        assertFalse(isOffWindow(CoachMode.COMMANDER, 18, LocalTime.of(17, 15)))
        assertTrue(isOffWindow(CoachMode.COMMANDER, 18, LocalTime.of(17, 14)))
        assertFalse(isOffWindow(CoachMode.PARTNER, 18, LocalTime.of(20, 0)))
        assertTrue(isOffWindow(CoachMode.PARTNER, 18, LocalTime.of(20, 1)))
        assertFalse(isOffWindow(CoachMode.COMMANDER, 0, LocalTime.of(23, 30))) // wraps at midnight
    }

    @Test fun anOffWindowStartIsFlaggedAndCommanderGetsTheNote() = runTest {
        // TestCoach's clock is Monday 09:00; the usual hour here is 18:00.
        val id = put(listOf(PlannedExercise("plank", 1, "30s", 45, null)), home)
        val deps = CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, insights = insights, precheck = holder, mode = { CoachMode.COMMANDER })
        val vm = WorkoutViewModel(deps, id, backgroundScope, elapsed = { 0L })
        // Loading reads the platform off this thread; everything timed after it runs on virtual time.
        vm.state.first { it.phase != WorkoutPhase.LOADING }
        runCurrent()
        val (kind, attrs) = insights.logged.first { it.first == InsightEventDto.SESSION_STARTED }
        assertEquals(InsightEventDto.SESSION_STARTED, kind)
        assertEquals(true, attrs["offWindow"])
        val event = InsightEvent("e1", Instant.parse("2026-11-23T09:00:00Z"), kind, "COMMANDER", mapOf("offWindow" to "true"))
        assertTrue(offWindowToday(listOf(event), CoachMode.COMMANDER, TestCoach.monday, ZoneOffset.UTC))
        assertFalse(offWindowToday(listOf(event), CoachMode.PARTNER, TestCoach.monday, ZoneOffset.UTC))
        assertFalse(offWindowToday(listOf(event), CoachMode.COMMANDER, TestCoach.monday.plusDays(1), ZoneOffset.UTC))
    }

    @Test fun anOnWindowStartIsNotFlagged() = runTest {
        val id = put(listOf(PlannedExercise("plank", 1, "30s", 45, null)), home.copy(usualHour = 9))
        val deps = CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, insights = insights, precheck = holder, mode = { CoachMode.COMMANDER })
        val vm = WorkoutViewModel(deps, id, backgroundScope, elapsed = { 0L })
        // Loading reads the platform off this thread; everything timed after it runs on virtual time.
        vm.state.first { it.phase != WorkoutPhase.LOADING }
        runCurrent()
        assertEquals(false, insights.logged.first { it.first == InsightEventDto.SESSION_STARTED }.second["offWindow"])
    }

    @Test fun anOffWindowSessionDoneIsNeverAMiss() = runTest {
        val session = platform.training.today(TestCoach.monday).first()!!.session!!
        val uid = platform.training.startSession(session, session.where) // Monday 09:00, far from an 18:00 usual hour
        platform.training.logSet(uid, dev.avijit.orbithealth.coach.platform.WorkoutSetRow("set00001", uid, session.items[0].exerciseId, 0, 10, null, null, null))
        platform.training.finishSession(uid, null)
        val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.COMMANDER, TestCoach.monday.minusDays(7)))
        val enforcer = ModeEnforcer(
            modes, platform.training, platform.checkIns, insights, meals = { MAIN_MEALS.associateWith { MealEvidence.PHOTO_FOOD } },
            screenMinutes = { null }, clock = Clock.fixed(Instant.parse("2026-11-24T00:15:00Z"), ZoneOffset.UTC),
        )
        enforcer.run(TestCoach.monday.plusDays(1))
        assertTrue(modes.stored.value!!.misses.none { it.kind == MissKind.SESSION_SKIPPED })
    }

    @Test fun theLastSetEndsTheWorkoutAtOnceNotWhenTheFinishScreenCloses() = runTest {
        val id = put(listOf(PlannedExercise("plank", 1, "30s", 45, null)), home)
        var now = 0L
        val vm = WorkoutViewModel(CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, precheck = holder), id, backgroundScope, elapsed = { now })
        vm.state.first { it.phase != WorkoutPhase.LOADING }
        runCurrent()
        vm.startHold()
        now += 31_000; advanceTimeBy(300); runCurrent()
        assertEquals(WorkoutPhase.COMPLETE, vm.state.value.phase)
        platform.training.recentSessions.first { l -> l.any { it.endedAt != null } }
        assertTrue(platform.training.recentSessions.first().single().endedAt != null)
    }
}
