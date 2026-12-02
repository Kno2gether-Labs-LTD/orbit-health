package dev.avijit.orbithealth.coach

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemindersTest {
    private val goals = CoachGoals(setOf(GoalKind.MAINTAIN, GoalKind.SLEEP_BETTER), wakeTime = LocalTime.of(7, 0))
    private val bed = LocalTime.of(23, 15)
    private val zone = ZoneId.of("Europe/London")
    private val today = LocalDate.of(2026, 11, 20)

    private fun facts(now: LocalTime, weighed: Boolean = false, meals: Set<Meal> = emptySet()) = DayFacts(
        today = today, now = now, goals = goals, bedtime = bed, scalePaired = true, ringPaired = true,
        weighedToday = weighed, mealsToday = meals, lastSyncedAt = today.atTime(now).toInstant(ZoneOffset.UTC),
        nowInstant = today.atTime(now).toInstant(ZoneOffset.UTC),
    )

    @Test fun defaultTimesFollowWakeAndBedtime() {
        assertEquals(LocalTime.of(7, 15), ReminderSchedule.defaultTime(ReminderKind.WEIGH_IN, goals, bed))
        assertEquals(LocalTime.of(22, 30), ReminderSchedule.defaultTime(ReminderKind.WIND_DOWN, goals, bed))
        val p = ReminderPrefs().with(ReminderKind.WEIGH_IN, ReminderSetting(true, LocalTime.of(6, 50)))
        assertEquals(LocalTime.of(6, 50), ReminderSchedule.timeFor(ReminderKind.WEIGH_IN, p, goals, bed))
    }

    @Test fun nextFireIsTomorrowOncePassedAndWaistIsWeekly() {
        val p = ReminderPrefs()
        val now = today.atTime(8, 0).atZone(zone)
        assertEquals(today.plusDays(1).atTime(7, 15).atZone(zone), ReminderSchedule.nextFire(ReminderKind.WEIGH_IN, p, goals, bed, now))
        assertEquals(today.atTime(22, 30).atZone(zone), ReminderSchedule.nextFire(ReminderKind.WIND_DOWN, p, goals, bed, now))
        val waist = ReminderSchedule.nextFire(ReminderKind.WAIST, p, goals, bed, now)!!
        assertEquals(DayOfWeek.SUNDAY, waist.dayOfWeek)
        assertEquals(LocalTime.of(8, 30), waist.toLocalTime())
        // Off: never.
        assertNull(ReminderSchedule.nextFire(ReminderKind.BREAKFAST, p, goals, bed, now))
    }

    @Test fun quietHoursWrapMidnight() {
        val s = LocalTime.of(23, 0)
        val e = LocalTime.of(6, 30)
        assertTrue(ReminderSchedule.inQuietHours(LocalTime.of(23, 30), s, e))
        assertTrue(ReminderSchedule.inQuietHours(LocalTime.of(3, 0), s, e))
        assertFalse(ReminderSchedule.inQuietHours(LocalTime.of(6, 30), s, e))
        assertFalse(ReminderSchedule.inQuietHours(LocalTime.of(22, 30), s, e))
        assertTrue(ReminderSchedule.inQuietHours(LocalTime.of(13, 0), LocalTime.of(12, 0), LocalTime.of(14, 0)))
        assertFalse(ReminderSchedule.inQuietHours(LocalTime.of(13, 0), s, s))
    }

    @Test fun neverNotifiesForWhatIsAlreadyDone() {
        val p = ReminderPrefs()
        assertTrue(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, p, facts(LocalTime.of(7, 15))))
        assertFalse(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, p, facts(LocalTime.of(7, 15), weighed = true)))
        assertTrue(ReminderSchedule.shouldNotify(ReminderKind.LUNCH, p, facts(LocalTime.of(12, 30), meals = setOf(Meal.BREAKFAST))))
        assertFalse(ReminderSchedule.shouldNotify(ReminderKind.LUNCH, p, facts(LocalTime.of(12, 30), meals = setOf(Meal.LUNCH))))
        // In quiet hours, or switched off: silent.
        assertFalse(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, p.copy(quietEnd = LocalTime.of(8, 0)), facts(LocalTime.of(7, 15))))
        assertFalse(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, p.with(ReminderKind.WEIGH_IN, ReminderSetting(false)), facts(LocalTime.of(7, 15))))
        // Not in the plan (no steps goal and plan is full without it): silent.
        assertFalse(ReminderSchedule.shouldNotify(ReminderKind.RING, p, facts(LocalTime.of(20, 0))))
    }

    @Test fun prefsRoundTrip() {
        val m = mapOf(ReminderKind.WEIGH_IN to ReminderSetting(true, LocalTime.of(6, 50)), ReminderKind.LUNCH to ReminderSetting(false))
        assertEquals("WEIGH_IN=1@06:50;LUNCH=0", ReminderPrefs.encode(m))
        assertEquals(m, ReminderPrefs.decode(ReminderPrefs.encode(m)))
        assertEquals(emptyMap<ReminderKind, ReminderSetting>(), ReminderPrefs.decode("junk;FOO=1;WEIGH_IN"))
        assertEquals(ReminderKind.entries.size, ReminderKind.entries.map { it.channelId }.toSet().size)
    }

    @Test fun messagesSpeakToTheMoment() {
        val (title, body) = ReminderSchedule.message(ReminderKind.LUNCH, today)
        assertTrue(title.contains("lunch"))
        assertFalse(body.contains("miss you"))
    }
}
