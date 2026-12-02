package dev.avijit.orbithealth.cycle

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class CyclePromptsTest {
    private val s1 = d("2026-09-01")

    private fun prompts(input: CycleInput, today: LocalDate, tryingSince: LocalDate? = null) =
        gpPrompts(estimateCycle(input, today), input, tryingSince, today)

    @Test fun `gp prompts thresholds`() {
        val expected = mapOf(
            20 to setOf(GpPrompt.SHORT_CYCLE),
            21 to emptySet(),
            35 to emptySet(),
            36 to setOf(GpPrompt.LONG_CYCLE),
        )
        for ((length, want) in expected) {
            assertEquals("$length days", want, prompts(input(periods(s1, length)), s1.plusDays(length + 5L)))
        }

        assertEquals(emptySet<GpPrompt>(), prompts(input(period(s1, 7)), s1.plusDays(10)))
        assertEquals(setOf(GpPrompt.LONG_PERIOD), prompts(input(period(s1, 8)), s1.plusDays(10)))

        val today = d("2026-11-30")
        val trying = input(emptyList(), goal = CycleGoal.TRYING)
        assertEquals(setOf(GpPrompt.TRYING_12_MONTHS), prompts(trying, today, d("2025-11-30")))
        assertEquals(emptySet<GpPrompt>(), prompts(trying, today, d("2025-12-01")))
        assertEquals(emptySet<GpPrompt>(), prompts(trying, today))
        assertEquals(emptySet<GpPrompt>(), prompts(input(emptyList()), today, d("2025-11-30")))

        val spread8 = periods(s1, 24, 32)
        assertEquals(
            setOf(GpPrompt.IRREGULAR_TRYING),
            prompts(input(spread8, goal = CycleGoal.TRYING), s1.plusDays(60)),
        )
        assertEquals(emptySet<GpPrompt>(), prompts(input(spread8), s1.plusDays(60)))
        assertEquals(
            emptySet<GpPrompt>(),
            prompts(input(periods(s1, 24, 31), goal = CycleGoal.TRYING), s1.plusDays(60)),
        )
    }

    @Test fun `a length outside 21 to 35 is irregular while trying`() {
        assertEquals(
            setOf(GpPrompt.LONG_CYCLE, GpPrompt.IRREGULAR_TRYING),
            prompts(input(periods(s1, 36), goal = CycleGoal.TRYING), s1.plusDays(40)),
        )
    }

    @Test fun `log prompts look back 180 days`() {
        // Each event's last day is exactly 180 days ago, then 181. Regular periods follow it, so "no new periods"
        // doesn't apply.
        fun check(want: GpPrompt, days: List<CycleDay>, eventDay: LocalDate) {
            val input = input(days + (1L..6L).flatMap { period(eventDay.plusDays(28 * it)) })
            assertEquals(setOf(want), prompts(input, eventDay.plusDays(180)))
            assertEquals(emptySet<GpPrompt>(), prompts(input, eventDay.plusDays(181)))
        }
        check(GpPrompt.SHORT_CYCLE, periods(s1, 20), s1.plusDays(20))
        check(GpPrompt.LONG_CYCLE, periods(s1, 36), s1.plusDays(36))
        check(GpPrompt.LONG_PERIOD, period(s1, 8), s1.plusDays(7))
        check(GpPrompt.BLEEDING_BETWEEN, listOf(CycleDay(s1, bleedingBetween = true)), s1)
        // Dates that give no length: the later start is the event.
        check(GpPrompt.BLEEDING_BETWEEN, periods(s1, 14), s1.plusDays(14))
        check(GpPrompt.LONG_CYCLE, periods(s1, 91), s1.plusDays(91))
    }

    @Test fun `starts under 15 days apart count as bleeding between periods`() {
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(input(periods(s1, 14)), s1.plusDays(20)))
        assertEquals(setOf(GpPrompt.SHORT_CYCLE), prompts(input(periods(s1, 15)), s1.plusDays(20)))

        // Only logged bleeding of LIGHT or more counts, not spotting or a declared start.
        val spotting = period(s1) + CycleDay(s1.plusDays(14), flow = Flow.SPOTTING)
        assertEquals(emptySet<GpPrompt>(), prompts(input(spotting), s1.plusDays(20)))
        val declared = input(period(s1), declaredLastStart = s1.plusDays(12))
        assertEquals(emptySet<GpPrompt>(), prompts(declared, s1.plusDays(20)))
    }

    @Test fun `starts over 90 days apart count as a long cycle`() {
        for ((gap, lengths) in mapOf(90 to listOf(90), 91 to emptyList())) {
            val input = input(periods(s1, gap))
            val today = s1.plusDays(gap + 5L)
            assertEquals(lengths, estimateCycle(input, today).lengths)
            assertEquals(setOf(GpPrompt.LONG_CYCLE), prompts(input, today))
        }
    }

    @Test fun `frequent bleeding mid cycle hides every estimate but not the advice`() {
        // A 28-day cycle with bleeding on day 15 every time.
        val input = input(periods(s1, 14, 14, 14, 14, 14, 14, 14), usualLength = 28)
        val today = s1.plusDays(100)
        val v = estimateCycle(input, today)
        assertEquals(emptyList<Int>(), v.lengths)
        assertEquals(Confidence.LEARNING, v.confidence)
        assertEquals(null, v.nextPeriod)
        assertEquals(null, v.fertile)
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(input, today))
    }

    @Test fun `a long gap after unclear starts is still a long cycle`() {
        // Starts at 0, 10 and 70: at least 60 days, whichever of the first two is right. On day 200 the close pair is
        // more than 180 days old, but the long gap isn't. Regular periods follow.
        val input = input(periods(s1, 10, 60, 28, 28, 28, 28))
        assertEquals(setOf(GpPrompt.LONG_CYCLE), prompts(input, s1.plusDays(200)))
        // 45 days from the first start but 35 from the second, so it may not be long.
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(input(periods(s1, 10, 35)), s1.plusDays(50)))
    }

    @Test fun `pairs across a pregnancy give no prompt`() {
        for (gap in listOf(14, 91)) {
            val input = input(periods(s1, gap))
            val today = s1.plusDays(gap + 5L)
            assertEquals(1, prompts(input.copy(ignoreBefore = s1), today).size)
            assertEquals(emptySet<GpPrompt>(), prompts(input.copy(ignoreBefore = s1.plusDays(4)), today))
        }
    }

    private fun resumed(days: List<CycleDay>) = input(days, declaredLastStart = s1, ignoreBefore = s1)

    @Test fun `the first run up to ten days after the chosen day is not bleeding between periods`() {
        for (after in listOf(1L, 2L, 10L)) {
            assertEquals(emptySet<GpPrompt>(), prompts(resumed(period(s1.plusDays(after), 2)), s1.plusDays(13)))
        }

    }

    @Test fun `close logged runs are bleeding between periods even when the chosen date is further away`() {
        // Chosen day, then runs on days 10 and 15.
        val example = resumed(period(s1.plusDays(10), 2) + period(s1.plusDays(15), 2))
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(example, s1.plusDays(17)))

        // First logged days 14 apart, then 15. The adjusted starts are 16 and 17 apart.
        val first = period(s1.plusDays(2), 2)
        val fourteen = first + period(s1.plusDays(16), 2)
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(resumed(fourteen), s1.plusDays(18)))
        val fifteen = first + period(s1.plusDays(17), 2)
        assertEquals(setOf(GpPrompt.SHORT_CYCLE), prompts(resumed(fifteen), s1.plusDays(19)))

        // The 180-day limit counts from the later run. Regular periods follow it.
        val followed = resumed(fourteen + (1L..6L).flatMap { period(s1.plusDays(16 + 28 * it)) })
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(followed, s1.plusDays(196)))
        assertEquals(emptySet<GpPrompt>(), prompts(followed, s1.plusDays(197)))
    }

    @Test fun `a second run within ten days of the chosen day is bleeding between periods`() {
        for (first in listOf(0L, 2L)) {
            val two = period(s1.plusDays(first), 2) + period(s1.plusDays(8), 3)
            assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(resumed(two), s1.plusDays(13)))
        }
    }

    @Test fun `no new period for over 90 days is a long cycle`() {
        val logged = input(period(s1))
        val declared = input(emptyList(), declaredLastStart = s1)
        for (input in listOf(logged, declared)) {
            assertEquals(emptySet<GpPrompt>(), prompts(input, s1.plusDays(90)))
            assertEquals(setOf(GpPrompt.LONG_CYCLE), prompts(input, s1.plusDays(91)))
            assertEquals(emptySet<GpPrompt>(), prompts(input.copy(paused = true), s1.plusDays(91)))
        }
        // Counted from the latest start, even when it's unclear.
        val unclear = input(periods(s1, 14))
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(unclear, s1.plusDays(104)))
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN, GpPrompt.LONG_CYCLE), prompts(unclear, s1.plusDays(105)))
        // Nothing logged or declared.
        assertEquals(emptySet<GpPrompt>(), prompts(input(emptyList()), s1))
    }

    @Test fun `lengths before a long gap still give advice`() {
        // The gap empties CycleView.lengths, but not the GP prompts.
        val input = input(periods(s1, 20, 91), goal = CycleGoal.TRYING)
        val today = s1.plusDays(115)
        assertEquals(emptyList<Int>(), estimateCycle(input, today).lengths)
        assertEquals(setOf(GpPrompt.SHORT_CYCLE, GpPrompt.LONG_CYCLE, GpPrompt.IRREGULAR_TRYING), prompts(input, today))
    }

    @Test fun `spotting inside a period counts for long period`() {
        fun around(last: Int) = period(s1, 3) + spotting(s1.plusDays(3), 2) + period(s1.plusDays(5), last)
        assertEquals(emptySet<GpPrompt>(), prompts(input(around(2)), s1.plusDays(10)))
        assertEquals(setOf(GpPrompt.LONG_PERIOD), prompts(input(around(3)), s1.plusDays(10)))
    }

    @Test fun `prompts come from the log, not the view passed in`() {
        val input = input(period(s1, 8) + periods(s1.plusDays(24), 32), goal = CycleGoal.TRYING)
        val today = s1.plusDays(60)
        val want = setOf(GpPrompt.LONG_PERIOD, GpPrompt.IRREGULAR_TRYING)
        assertEquals(want, gpPrompts(emptyView(), input, null, today))
        assertEquals(want, prompts(input, today))
    }

    @Test fun `flow 11 to 14 days after the chosen day needs two runs to be bleeding between periods`() {
        for (after in listOf(11L, 14L)) {
            val late = period(s1.plusDays(after), 2)
            assertEquals(emptySet<GpPrompt>(), prompts(resumed(late), s1.plusDays(17)))
            for (first in listOf(0L, 2L)) {
                val days = period(s1.plusDays(first), 2) + late
                assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(resumed(days), s1.plusDays(17)))
            }
        }
    }

    @Test fun `long period counts only logged flow from the chosen day on`() {
        val today = s1.plusDays(13)
        // Seven days of flow, whether it starts before the chosen day or two days after it.
        assertEquals(emptySet<GpPrompt>(), prompts(resumed(period(s1.minusDays(3), 10)), today))
        assertEquals(emptySet<GpPrompt>(), prompts(resumed(period(s1.plusDays(2), 7)), today))
        assertEquals(setOf(GpPrompt.LONG_PERIOD), prompts(resumed(period(s1.minusDays(3), 11)), today))
        assertEquals(setOf(GpPrompt.LONG_PERIOD), prompts(resumed(period(s1.plusDays(2), 8)), today))
    }

    @Test fun `nothing before ignoreBefore gives a prompt`() {
        val before = periods(s1.minusDays(160), 91, 20, 16, 10) + period(s1.minusDays(9), 9) +
            CycleDay(s1.minusDays(20), bleedingBetween = true)
        val input = input(before + period(s1), goal = CycleGoal.TRYING)
        val today = s1.plusDays(5)
        assertEquals(GpPrompt.entries.toSet() - GpPrompt.TRYING_12_MONTHS, prompts(input, today))
        for (declared in listOf(null, s1)) {
            val cut = input.copy(declaredLastStart = declared, ignoreBefore = s1)
            assertEquals(emptySet<GpPrompt>(), prompts(cut, today))
        }
    }

    @Test fun `a short cycle counts even when it isn't in the latest six`() {
        val days = periods(s1, 20, 22, 22, 22, 22, 22, 22)
        assertEquals(setOf(GpPrompt.SHORT_CYCLE), prompts(input(days), s1.plusDays(155)))
    }

    @Test fun `bleeding between ignores future days and days before a pregnancy ended`() {
        val bleeding = input(listOf(CycleDay(s1, bleedingBetween = true)))
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), prompts(bleeding, s1))
        assertEquals(emptySet<GpPrompt>(), prompts(bleeding, s1.minusDays(1)))
        assertEquals(emptySet<GpPrompt>(), prompts(bleeding.copy(ignoreBefore = s1.plusDays(1)), s1.plusDays(5)))
    }

    @Test fun `paused gives no prompts`() {
        val days = period(s1, 8) + period(s1.plusDays(14)) + period(s1.plusDays(34)) + period(s1.plusDays(54)) +
            period(s1.plusDays(145)) + CycleDay(s1.plusDays(20), bleedingBetween = true)
        val active = input(days, goal = CycleGoal.TRYING)
        val today = s1.plusDays(150)
        val tryingSince = today.minusYears(1)
        assertEquals(GpPrompt.entries.toSet(), prompts(active, today, tryingSince))
        assertEquals(emptySet<GpPrompt>(), prompts(active.copy(paused = true), today, tryingSince))
    }
}
