package dev.avijit.orbithealth.coach

import android.content.Intent
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SampleSource
import dev.avijit.orbithealth.sync.BootReceiver
import dev.avijit.orbithealth.ui.nav.Routes
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The feat/coach review: reminders gate, steps streak, quiet hours, waist weeks, routes and boot actions. */
class ReviewFixesTest {
    private val today = LocalDate.of(2026, 11, 20) // a Friday
    private val zone = ZoneId.of("Europe/London")
    private val bed = LocalTime.of(23, 15)

    private fun facts(now: LocalTime, goals: CoachGoals, chosen: Boolean = true) = DayFacts(
        today = today, now = now, goals = goals, bedtime = bed, scalePaired = true, ringPaired = true,
        weighedToday = false, mealsToday = emptySet(), lastSyncedAt = today.atTime(now).toInstant(ZoneOffset.UTC),
        nowInstant = today.atTime(now).toInstant(ZoneOffset.UTC), goalsChosen = chosen,
    )

    @Test fun nothingIsArmedOrPostedBeforeGoalsAreChosen() {
        val now = today.atTime(6, 0).atZone(zone)
        assertTrue(ReminderSchedule.nextFires(ReminderPrefs(), null, bed, now).values.all { it == null })
        assertTrue(ReminderSchedule.nextFires(ReminderPrefs(), CoachGoals(setOf(GoalKind.MAINTAIN)), bed, now)[ReminderKind.WEIGH_IN] != null)
        val g = CoachGoals(setOf(GoalKind.MAINTAIN))
        assertTrue(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, ReminderPrefs(), facts(LocalTime.of(7, 15), g)))
        assertFalse(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, ReminderPrefs(), facts(LocalTime.of(7, 15), g, chosen = false)))
    }

    @Test fun quietHoursFollowBedtimeAndWakeSoAnEarlyRiserIsStillNudged() {
        val early = CoachGoals(setOf(GoalKind.MAINTAIN), wakeTime = LocalTime.of(6, 0))
        val p = ReminderPrefs()
        assertEquals(bed to LocalTime.of(6, 0), p.quiet(early, bed))
        assertTrue(ReminderSchedule.shouldNotify(ReminderKind.WEIGH_IN, p, facts(LocalTime.of(6, 15), early)))
        assertFalse(ReminderSchedule.conflictsWithQuiet(ReminderKind.WEIGH_IN, p, early, bed))
        // A custom time before waking conflicts, and Me › Reminders says so.
        val custom = p.with(ReminderKind.WEIGH_IN, ReminderSetting(true, LocalTime.of(5, 30)))
        assertTrue(ReminderSchedule.conflictsWithQuiet(ReminderKind.WEIGH_IN, custom, early, bed))
        // Fixed quiet hours still win when set.
        val fixed = p.copy(quietStart = LocalTime.of(22, 0), quietEnd = LocalTime.of(7, 0))
        assertFalse(fixed.quietFollowsSleep)
        assertTrue(ReminderSchedule.conflictsWithQuiet(ReminderKind.WEIGH_IN, fixed, early, bed))
    }

    @Test fun waistWeeksStartOnTheCheckInDay() {
        val sun = LocalDate.of(2026, 11, 15)
        // Saturday then Sunday: two consecutive weeks.
        assertEquals(2, Streaks.current(setOf(sun.minusDays(1), sun), sun, weekly = true))
        // Sunday then Monday: the same week.
        assertEquals(1, Streaks.current(setOf(sun, sun.plusDays(1)), sun.plusDays(1), weekly = true))
        assertEquals(1, Streaks.best(setOf(sun, sun.plusDays(6)), weekly = true))
    }

    @Test fun pastDaysStepsComeFromStoredBucketsAndTotals() {
        val z = ZoneOffset.UTC
        fun s(m: Metric, d: LocalDate, h: Int, v: Double) = Sample(m, d.atTime(h, 0).toInstant(z), v, SampleSource.HISTORY)
        val buckets = listOf(s(Metric.STEPS, today.minusDays(2), 9, 4000.0), s(Metric.STEPS, today.minusDays(2), 18, 5000.0))
        // A running total read just after midnight belongs to the day before.
        val totals = listOf(
            Sample(Metric.STEPS_DAY_TOTAL, today.minusDays(1).atStartOfDay(z).toInstant().plusSeconds(300), 6100.0, SampleSource.HISTORY),
            s(Metric.STEPS_DAY_TOTAL, today, 12, 3000.0),
        )
        val d = CoachRepository.dailySteps(buckets, totals, today.minusDays(5), today, z)
        assertEquals(mapOf(today.minusDays(2) to 9000, today to 3000), d)
    }

    @Test fun onlyListedMealsReachTheFoodLog() {
        assertNull(Routes.mealOf(""))
        assertEquals(Meal.LUNCH, Routes.mealOf("LUNCH"))
        assertEquals(Meal.SNACK, Routes.mealOf("WATER"))
        assertEquals(Meal.SNACK, Routes.mealOf("DROP TABLE"))
        assertTrue(Routes.isOpenable(Routes.food(Meal.DINNER)))
        assertTrue(Routes.isOpenable(Routes.food()))
        assertFalse(Routes.isOpenable("coach/food?meal=WATER"))
        assertFalse(Routes.isOpenable("coach/food?meal=junk"))
    }

    @Test fun relaunchFromRecentsIgnoresTheReminderExtra() {
        assertEquals(Routes.WEIGH_IN, ReminderScheduler.openRouteOf(Routes.WEIGH_IN, 0))
        assertNull(ReminderScheduler.openRouteOf(Routes.WEIGH_IN, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertFalse(ReminderScheduler.PUBLIC_TEXT.any { it.isDigit() })
    }

    @Test fun clockAndZoneChangesReArmRemindersButNeverStartSync() {
        for (a in listOf(Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) {
            assertTrue(BootReceiver.shouldRearmReminders(a))
            assertFalse(BootReceiver.shouldStartSync(a, paired = true, bluetoothGranted = true))
        }
        assertTrue(BootReceiver.shouldRearmReminders(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(BootReceiver.shouldRearmReminders("other"))
    }
}
