package dev.avijit.orbithealth.ui.nav

import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.coroutines.flow.first

class WorkoutActionRouteTest {
    @Test fun todaysSessionOpensItsPreview() {
        val plan = TodayPlan(SessionPlan("full_body_a", "Full body A", 1, Where.HOME, emptyList()), restDay = false, reason = null)
        assertEquals(Routes.session("full_body_a"), workoutActionRoute(plan))
    }

    @Test fun restDayOrNoProgrammeHasNoSessionRoute() {
        assertNull(workoutActionRoute(TodayPlan(null, restDay = true, reason = "Rest")))
        assertNull(workoutActionRoute(null))
    }

    @Test fun theHealthOverviewRoutesTodaysWorkoutLikeToday() = kotlinx.coroutines.runBlocking {
        val platform = dev.avijit.orbithealth.ui.coachfirst.TestCoach.platform()
        val monday = dev.avijit.orbithealth.ui.coachfirst.TestCoach.monday
        val session = platform.training.today(monday).let { f -> kotlinx.coroutines.runBlocking { f.first() } }!!.session!!
        assertEquals(Routes.session(session.id), todaysWorkoutRoute(platform, monday))
    }
}
