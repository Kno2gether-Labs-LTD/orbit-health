package dev.avijit.orbithealth.coach

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Streaks from the days an action was done. */
object Streaks {
    /** Milestones worth a quiet celebration. */
    /** Weekly streaks run from the waist check-in's day, so a Sunday check-in opens its week, not closes it. */
    val WEEK_START: DayOfWeek = ReminderSchedule.WAIST_DAY

    val MILESTONES = listOf(3, 7, 14, 21, 30, 50, 75, 100, 150, 200, 365)

    /**
     * Days (or, [weekly], weeks starting on [WEEK_START]) in a row ending today. Not done yet today still counts the run up to
     * yesterday: the streak is alive until the day is over.
     */
    fun current(days: Set<LocalDate>, today: LocalDate, weekly: Boolean = false): Int {
        if (days.isEmpty()) return 0
        return if (weekly) {
            val weeks = days.map { it.with(TemporalAdjusters.previousOrSame(WEEK_START)) }.toSet()
            var w = today.with(TemporalAdjusters.previousOrSame(WEEK_START))
            if (w !in weeks) w = w.minusWeeks(1)
            var n = 0
            while (w in weeks) { n++; w = w.minusWeeks(1) }
            n
        } else {
            var d = if (today in days) today else today.minusDays(1)
            var n = 0
            while (d in days) { n++; d = d.minusDays(1) }
            n
        }
    }

    /** The longest run in [days] (daily). */
    fun best(days: Set<LocalDate>, weekly: Boolean = false): Int {
        if (days.isEmpty()) return 0
        val units = if (weekly) days.map { it.with(TemporalAdjusters.previousOrSame(WEEK_START)) }.toSortedSet() else days.toSortedSet()
        var best = 0
        var run = 0
        var prev: LocalDate? = null
        for (u in units) {
            run = if (prev != null && (if (weekly) prev.plusWeeks(1) else prev.plusDays(1)) == u) run + 1 else 1
            best = maxOf(best, run)
            prev = u
        }
        return best
    }

    /** The milestone just reached today ([streak] is today's, and today is done), or null. */
    fun milestone(streak: Int, doneToday: Boolean): Int? = if (doneToday && streak in MILESTONES) streak else null
}
