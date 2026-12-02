package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.coach.engine.CoachMode
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModeAlarmPlanTest {
    private val zone = ZoneId.of("Europe/London")
    private val now = ZonedDateTime.of(2026, 11, 23, 10, 0, 0, 0, zone)

    @Test fun theDailyCheckIsAlwaysArmedAtQuarterPastMidnight() {
        val f = ModeAlarmPlan.nextFires(CoachMode.GUIDE, false, emptyMap(), 18, now)
        assertEquals(ZonedDateTime.of(2026, 11, 24, 0, 15, 0, 0, zone), f[ModeAlarm.DAILY_CHECK])
        val early = ModeAlarmPlan.nextFires(CoachMode.GUIDE, false, emptyMap(), 18, now.withHour(0).withMinute(5))
        assertEquals(ZonedDateTime.of(2026, 11, 23, 0, 15, 0, 0, zone), early[ModeAlarm.DAILY_CHECK])
    }

    @Test fun mealAndTrainingNudgesAreFoldedIntoCoachMomentsSoTheyAreCancelledInEveryMode() {
        for (mode in CoachMode.entries) {
            val f = ModeAlarmPlan.nextFires(mode, false, mapOf("lunch" to "12:00"), 18, now)
            for (a in listOf(ModeAlarm.BREAKFAST, ModeAlarm.LUNCH, ModeAlarm.DINNER, ModeAlarm.TRAINING)) {
                assertNull("$mode $a", f[a])
                assertEquals(true, f.containsKey(a)) // present, so scheduleAll cancels any armed before
            }
        }
    }
}
