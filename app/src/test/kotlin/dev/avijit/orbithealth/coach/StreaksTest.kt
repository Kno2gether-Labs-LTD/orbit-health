package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.ring.SleepSession
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreaksTest {
    private val today = LocalDate.of(2026, 11, 20) // a Friday

    @Test fun dailyRunEndsTodayOrYesterday() {
        val run = (0L..4L).map { today.minusDays(it) }.toSet()
        assertEquals(5, Streaks.current(run, today))
        assertEquals(4, Streaks.current(run - today, today))
        assertEquals(0, Streaks.current(setOf(today.minusDays(2)), today))
        assertEquals(0, Streaks.current(emptySet(), today))
    }

    @Test fun weeklyRunCountsWeeks() {
        val days = setOf(today, today.minusWeeks(1).minusDays(2), today.minusWeeks(2))
        assertEquals(3, Streaks.current(days, today, weekly = true))
        // Not done yet this week: last week's run is still alive.
        assertEquals(2, Streaks.current(days - today, today, weekly = true))
    }

    @Test fun bestRun() {
        val days = setOf(1L, 2L, 3L, 7L, 8L).map { today.minusDays(20 - it) }.toSet()
        assertEquals(3, Streaks.best(days))
        assertEquals(0, Streaks.best(emptySet()))
    }

    @Test fun milestonesOnlyOnTheDayTheyAreReached() {
        assertEquals(7, Streaks.milestone(7, doneToday = true))
        assertNull(Streaks.milestone(7, doneToday = false))
        assertNull(Streaks.milestone(8, doneToday = true))
    }

    @Test fun windDownCountsNightsStartedByBedtimePlusHalfAnHour() {
        val z = ZoneOffset.UTC
        fun night(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).toInstant(z).let { SleepSession(it, it.plusSeconds(7 * 3600), emptyList()) }
        val sessions = listOf(
            night(today.minusDays(1), 23, 0), // on time
            night(today.minusDays(2), 23, 50), // 35 min late
            night(today.minusDays(2), 0, 10).let { it }, // 00:10 on the 18th = evening of the 17th, late
            night(today.minusDays(4), 22, 30),
        )
        assertEquals(
            setOf(today.minusDays(1), today.minusDays(4)),
            CoachRepository.windDownDays(sessions, LocalTime.of(23, 15), z),
        )
        // A bedtime after midnight: 00:20 is on time for 00:00.
        assertEquals(setOf(today.minusDays(3)), CoachRepository.windDownDays(listOf(night(today.minusDays(2), 0, 20)), LocalTime.MIDNIGHT, z))
    }
}
