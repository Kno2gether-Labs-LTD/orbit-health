package dev.avijit.orbithealth.ui.home

import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ui.nav.Routes
import dev.avijit.orbithealth.ui.onboarding.FirstPlan
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckInTest {
    private val today = LocalDate.of(2026, 11, 20)

    @Test fun logRoundTripsAndOneAnswerPerDay() {
        val log = CheckInLog.with(CheckInLog.with(null, today, Mood.LOW), today, Mood.GOOD)
        assertEquals(mapOf(today to Mood.GOOD), CheckInLog.decode(log))
        val two = CheckInLog.with(log, today.minusDays(1), Mood.OKAY)
        assertEquals(listOf(today.minusDays(1), today), CheckInLog.decode(two).keys.toList())
    }

    @Test fun malformedEntriesAreSkipped() {
        val s = "${today.toEpochDay()}:BRIGHT;junk;12:NOPE;abc:GOOD;"
        assertEquals(mapOf(today to Mood.BRIGHT), CheckInLog.decode(s))
        assertTrue(CheckInLog.decode("").isEmpty())
    }

    @Test fun logKeepsOnlyTheNewestDays() {
        var s: String? = null
        repeat(CheckInLog.KEEP + 10) { s = CheckInLog.with(s, today.minusDays(it.toLong()), Mood.OKAY) }
        val log = CheckInLog.decode(s)
        assertEquals(CheckInLog.KEEP, log.size)
        assertTrue(today in log)
    }

    @Test fun streakCountsBackFromTodayOrYesterday() {
        val log = mapOf(today to Mood.OKAY, today.minusDays(1) to Mood.LOW, today.minusDays(3) to Mood.GOOD)
        assertEquals(2, CheckInLog.streak(log, today))
        // Not answered yet today: yesterday's run still counts.
        assertEquals(3, CheckInLog.streak(log - today + (today.minusDays(2) to Mood.OKAY), today))
        assertEquals(0, CheckInLog.streak(emptyMap(), today))
    }

    @Test fun weekIsSevenDaysOldestFirst() {
        val w = CheckInLog.week(mapOf(today to Mood.BRIGHT), today)
        assertEquals(7, w.size)
        assertEquals(today.minusDays(6), w.first().first)
        assertEquals(today to Mood.BRIGHT, w.last())
        assertNull(w.first().second)
    }

    @Test fun responsesVaryByDayButAreStableWithinOne() {
        assertEquals(CheckInCopy.response(Mood.GOOD, today), CheckInCopy.response(Mood.GOOD, today))
        val week = (0L..6L).map { CheckInCopy.response(Mood.GOOD, today.plusDays(it)) }.toSet()
        assertTrue("a variable reward, not one canned line", week.size > 1)
    }

    @Test fun aLowDaySoftensThePlanLine() {
        assertEquals("Low day: one small thing counts.", CheckInCopy.planLine(Mood.DRAINED, "Go for it"))
        assertEquals("Go for it", CheckInCopy.planLine(Mood.GOOD, "Go for it"))
        assertEquals("Go for it", CheckInCopy.planLine(null, "Go for it"))
    }

    @Test fun homeStateReadsTheLogAndDevices() {
        val s = SettingsSnapshot(
            name = "Sam", ringAddress = null, checkInLog = CheckInLog.with(null, today, Mood.OKAY),
            onboarded = true, whatsNewSeen = "0.8.0-beta1",
        )
        val h = HomeUi.state(s, null, emptyList(), today, "0.8.0-beta1")
        assertEquals(Mood.OKAY, h.mood)
        assertEquals(1, h.streak)
        assertFalse(h.ringPaired)
        assertFalse(h.showWhatsNew)
    }

    @Test fun upgradersSeeWhatsNewOnceFreshInstallsNever() {
        val upgrader = SettingsSnapshot(ringAddress = "AA:BB")
        assertTrue(HomeUi.state(upgrader, null, emptyList(), today, "0.8.0-beta1").showWhatsNew)
        assertFalse(HomeUi.state(upgrader.copy(whatsNewSeen = "0.8.0-beta1"), null, emptyList(), today, "0.8.0-beta1").showWhatsNew)
        assertFalse(HomeUi.state(SettingsSnapshot(onboarded = true), null, emptyList(), today, "0.8.0-beta1").showWhatsNew)
    }

    @Test fun upgradersSeeSetupTwoOnceThenToday() {
        // Setup 2 runs once for everyone below version 2, prefilled; then (or once put off) Today.
        assertEquals(Routes.ONBOARDING, Routes.start(SettingsSnapshot(ringAddress = "AA:BB")))
        assertEquals(Routes.ONBOARDING, Routes.start(SettingsSnapshot(onboarded = true)))
        assertEquals(Routes.ONBOARDING, Routes.start(SettingsSnapshot()))
        assertEquals(Routes.TODAY, Routes.start(SettingsSnapshot(ringAddress = "AA:BB", onboardingVersion = 2, coachIntroSeen = true)))
        assertEquals(Routes.TODAY, Routes.start(SettingsSnapshot(ringAddress = "AA:BB", onboardingPostponed = true)))
        // 0.9: setup finished before the coach existed: Meet your coach once (kit, limits, athlete), then Today.
        assertEquals(Routes.COACH_INTRO, Routes.start(SettingsSnapshot(ringAddress = "AA:BB", onboardingVersion = 2)))
    }

    @Test fun foodTabIsOpenableFromAReminder() {
        assertTrue(Routes.isOpenable(Routes.FOOD_TAB))
        // 0.9: Food moved under You; it still opens like a tab (the bar stays, You lit).
        assertTrue(Routes.FOOD_TAB in Routes.YOU_SCREENS)
        assertEquals(Routes.YOU, Routes.barTabOf(Routes.FOOD_TAB))
        assertFalse(Routes.isOpenable(Routes.ASK))
    }

    @Test fun firstPlanStartsWithSomethingDoneAndFollowsTheGoals() {
        val goals = CoachGoals(setOf(GoalKind.SLEEP_BETTER, GoalKind.LOSE_FAT))
        val items = FirstPlan.items(goals, checkedIn = false, scaleWanted = true, ringPaired = false, stepGoal = 8000, bedtime = LocalTime.of(23, 0))
        assertTrue(items.first().done)
        assertFalse(items[1].done)
        assertTrue(items.any { it.title == "Wind down by 23:00" })
        assertTrue(items.any { it.title == "Log your meals" })
        assertTrue(items.any { it.title == "Step on your scale" })
        assertFalse(items.any { it.title.startsWith("Walk") })
        assertTrue(FirstPlan.items(goals, true, false, false, 8000, LocalTime.of(23, 0))[1].done)
    }

    @Test fun totalsOutliveTheLogWindow() {
        var log: String? = null
        var stats: String? = null
        // 150 days in a row: the log keeps 120, the totals keep everything.
        for (n in 149 downTo 0) {
            val (l, st) = checkInWrite(log, stats, today.minusDays(n.toLong()), Mood.OKAY)
            log = l; stats = st
        }
        val s = CheckInStats.decode(stats)
        assertEquals(150, s.total)
        assertEquals(150, s.streak)
        assertEquals(150, s.best)
        assertEquals(CheckInLog.KEEP, CheckInLog.decode(log).size)
        val home = HomeUi.state(SettingsSnapshot(checkInLog = log, checkInStats = stats, onboarded = true), null, emptyList(), today, WhatsNew.KEY)
        assertEquals(150, home.totalCheckIns)
        assertEquals(150, home.streak)
    }

    @Test fun aSecondAnswerTheSameDayIsNotASecondCheckIn() {
        val (l1, s1) = checkInWrite(null, null, today, Mood.LOW)
        val (_, s2) = checkInWrite(l1, s1, today, Mood.GOOD)
        assertEquals(1, CheckInStats.decode(s2).total)
    }

    @Test fun aMissedDayResetsTheRunButKeepsTheBest() {
        var st = CheckInStats()
        for (n in 5 downTo 3) st = st.record(today.minusDays(n.toLong()))
        st = st.record(today)
        assertEquals(1, st.streak)
        assertEquals(3, st.best)
        assertEquals(4, st.total)
        assertEquals(0, st.currentStreak(today.plusDays(2)))
        assertEquals(CheckInStats(), CheckInStats.decode("junk"))
    }

    @Test fun aBetaLogWithoutTotalsStillCounts() {
        val log = (0L..4L).fold(null as String?) { acc, n -> CheckInLog.with(acc, today.minusDays(n), Mood.GOOD) }
        val m = CheckInStats.merged(CheckInStats(), CheckInLog.decode(log))
        assertEquals(5, m.total)
        assertEquals(5, m.best)
        assertEquals(5, m.currentStreak(today))
    }

    @Test fun whatsNewIsForUpgradersOnlyByAFixedKey() {
        val upgrader = SettingsSnapshot(ringAddress = "AA:BB")
        assertTrue(HomeUi.state(upgrader, null, emptyList(), today, WhatsNew.KEY).showWhatsNew)
        assertFalse(HomeUi.state(upgrader.copy(whatsNewSeen = WhatsNew.KEY), null, emptyList(), today, WhatsNew.KEY).showWhatsNew)
        // Paired a ring during the 0.8 onboarding, then quit before Open Today: not an upgrader.
        assertFalse(HomeUi.state(upgrader.copy(onboardingStarted = true), null, emptyList(), today, WhatsNew.KEY).showWhatsNew)
        assertFalse(HomeUi.state(SettingsSnapshot(), null, emptyList(), today, WhatsNew.KEY).showWhatsNew)
    }

    @Test fun aRingPairedMidOnboardingResumesOnboarding() {
        assertEquals(Routes.ONBOARDING, Routes.start(SettingsSnapshot(ringAddress = "AA:BB", onboardingStarted = true)))
        assertEquals(Routes.TODAY, Routes.start(SettingsSnapshot(ringAddress = "AA:BB", onboarded = true, onboardingStarted = true, onboardingVersion = 2, coachIntroSeen = true)))
    }

    @Test fun aPostponedSetupShowsTheResumeCardNotWhatsNew() {
        val s = SettingsSnapshot(ringAddress = "AA:BB", onboardingPostponed = true, onboardingStep = "onboarding/devices")
        val ui = HomeUi.state(s, null, emptyList(), today, WhatsNew.KEY)
        assertTrue(ui.showFinishSetup)
        assertEquals(8, ui.setupStep) // Devices is step 8 of 11 since 0.9 added "Food you love" and the coach mode
        assertFalse(ui.showWhatsNew)
        assertFalse(HomeUi.state(s.copy(onboardingVersion = 2), null, emptyList(), today, WhatsNew.KEY).showFinishSetup)
        assertFalse(HomeUi.state(SettingsSnapshot(ringAddress = "AA:BB"), null, emptyList(), today, WhatsNew.KEY).showFinishSetup)
    }

    @Test fun remindersWaitOutOnboardingAndRingSetup() {
        assertFalse(Routes.opensFrom(listOf(Routes.PAIR, Routes.ONBOARDING), setupOnStack = true))
        assertFalse(Routes.opensFrom(listOf(Routes.RING_SETUP_PAIR, Routes.RING_SETUP), setupOnStack = false))
        assertTrue(Routes.opensFrom(listOf(Routes.TODAY), setupOnStack = false))
        assertTrue(Routes.opensFrom(listOf(Routes.ME), setupOnStack = false))
    }

    /** The pregnancy page and coach mode settings open over setup, outside its graph. A reminder still waits. */
    @Test fun aReminderNeverSkipsSetupWhileAPageIsOpenOverIt() {
        for (over in listOf(Routes.PREGNANCY, Routes.COACH_MODE, Routes.GET_HELP)) {
            assertFalse(over, Routes.opensFrom(listOf(over), setupOnStack = true))
            assertTrue(over, Routes.opensFrom(listOf(over), setupOnStack = false))
        }
    }

    @Test fun theBirthYearIsTypedAndChecked() {
        val bu = dev.avijit.orbithealth.ui.onboarding.BirthYear
        assertEquals(1991, bu.parse("1991", 1926, 2013))
        assertNull(bu.parse("199", 1926, 2013))
        assertNull(bu.parse("2020", 1926, 2013))
        assertEquals("Year must be 1926–2013", bu.error("2020", 1926, 2013))
        assertEquals("Enter the year you were born", bu.error("", 1926, 2013))
        assertNull(bu.error("1991", 1926, 2013))
    }
}
