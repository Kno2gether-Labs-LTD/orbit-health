package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.ui.coach.CoachDates
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.plan.ProgramViewModel
import dev.avijit.orbithealth.ui.today.CoachTodayViewModel
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Today and Plan follow the date instead of keeping the day they were opened. */
@RunWith(RobolectricTestRunner::class)
class DateRolloverTest {
    @Test fun todayAndPlanMoveOnAtMidnight() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val platform = TestCoach.platform()
            val day = MutableStateFlow(TestCoach.monday)
            val deps = CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, today = day)
            val today = CoachTodayViewModel(deps, scope)
            val plan = ProgramViewModel(deps, scope)
            withTimeout(10_000) { today.state.first { it.loaded && it.date == TestCoach.monday } }
            day.value = TestCoach.monday.plusDays(1)
            withTimeout(10_000) {
                today.state.first { it.date == TestCoach.monday.plusDays(1) }
                plan.state.first { it.loaded && it.date == TestCoach.monday.plusDays(1) }
            }
            val expected = platform.training.today(TestCoach.monday.plusDays(1)).first()
            assertEquals(expected, today.state.first { it.date == TestCoach.monday.plusDays(1) }.plan)
        } finally {
            scope.cancel()
        }
    }

    @Test fun theTickingDateFollowsTheZone() = runBlocking {
        var zone: ZoneId = ZoneId.of("Europe/London")
        val clock = Clock.fixed(Instant.parse("2026-11-23T23:30:00Z"), ZoneId.of("UTC"))
        val out = mutableListOf<java.time.LocalDate>()
        val job = launch { CoachDates.ticking({ zone }, clock, everyMs = 10).take(2).toList(out) }
        delay(30)
        zone = ZoneId.of("Asia/Tokyo") // already Tuesday there
        withTimeout(5_000) { job.join() }
        val dates = out
        assertEquals(listOf(TestCoach.monday, TestCoach.monday.plusDays(1)), dates)
    }
}
