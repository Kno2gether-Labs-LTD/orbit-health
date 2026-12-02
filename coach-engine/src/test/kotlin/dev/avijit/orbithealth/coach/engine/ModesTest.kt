package dev.avijit.orbithealth.coach.engine

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModesTest {
    private val sunday = LocalDate.of(2026, 11, 22)
    private val monday = LocalDate.of(2026, 11, 23)
    private val nextSaturday = LocalDate.of(2026, 11, 28)
    private val nextSunday = LocalDate.of(2026, 11, 29)
    private val sam = Eligibility(age = 34, bmi = 23.4, pregnant = false, eatingDisorderHistory = false)

    private fun commander(on: LocalDate = sunday) = changeMode(null, CoachMode.COMMANDER, on)

    // ---- policy table ----

    @Test fun guidePolicy() {
        val p = policyFor(CoachMode.GUIDE)
        assertEquals(MealLogRule.OPTIONAL, p.mealLog)
        assertFalse(p.portionProof)
        assertFalse(p.dailyCheckIn)
        assertEquals(MissedRule.REPLAN, p.missed)
        assertNull(p.freeMissesPerWeek)
        assertNull(p.warnAt)
        assertNull(p.pauseAt)
        assertNull(p.windowMin)
        assertFalse(p.screenTimeRule)
    }

    @Test fun partnerPolicy() {
        val p = policyFor(CoachMode.PARTNER)
        assertEquals(MealLogRule.EACH_MEAL, p.mealLog)
        assertFalse(p.portionProof)
        assertTrue(p.dailyCheckIn)
        assertEquals(MissedRule.RESCHEDULE_3D, p.missed)
        assertNull(p.freeMissesPerWeek)
        assertNull(p.warnAt)
        assertNull(p.pauseAt)
        assertEquals(120, p.windowMin)
        assertFalse(p.screenTimeRule)
    }

    @Test fun commanderPolicy() {
        val p = policyFor(CoachMode.COMMANDER)
        assertEquals(MealLogRule.PHOTO_EACH_MEAL, p.mealLog)
        assertTrue(p.portionProof)
        assertTrue(p.dailyCheckIn)
        assertEquals(MissedRule.MAKEUP, p.missed)
        assertEquals(2, p.freeMissesPerWeek)
        assertEquals(3, p.warnAt)
        assertEquals(4, p.pauseAt)
        assertEquals(45, p.windowMin)
        assertTrue(p.screenTimeRule)
    }

    @Test fun modeWireNamesMatchTheProtocol() {
        assertEquals(listOf("GUIDE", "PARTNER", "COMMANDER"), CoachMode.entries.map { it.name })
    }

    // ---- eligibility guard ----

    @Test fun commanderEligibility() {
        assertNull(commanderBlockedReason(sam))
        assertNull(commanderBlockedReason(Eligibility(null, null, false, false)))
        assertNull(commanderBlockedReason(sam.copy(age = 18, bmi = 18.5)))
        assertNotNull(commanderBlockedReason(sam.copy(age = 17)))
        assertNotNull(commanderBlockedReason(sam.copy(bmi = 18.4)))
        assertNotNull(commanderBlockedReason(sam.copy(pregnant = true)))
        assertNotNull(commanderBlockedReason(sam.copy(eatingDisorderHistory = true)))
    }

    @Test fun careModeBlocksCommanderAndTheReasonNeverSaysWhy() {
        val care = commanderBlockedReason(sam.copy(careMode = true))
        assertNotNull(care)
        assertEquals("the same text, so it can't show which one it was", care, commanderBlockedReason(sam.copy(pregnant = true)))
        assertTrue(listOf("pregnan", "care").none { it in care!!.lowercase() })
    }

    @Test fun ineligibleCannotChooseCommander() {
        val s = changeMode(null, CoachMode.PARTNER, sunday)
        val c = canChange(s, CoachMode.COMMANDER, monday, false, sam.copy(age = 16))
        assertTrue(c is ModeChange.NotEligible)
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.COMMANDER, monday, false, sam))
    }

    // ---- Review Focus 1: lock edges ----

    @Test fun changeModeStartsASevenDayLock() {
        val s = commander()
        assertEquals(CoachMode.COMMANDER, s.mode)
        assertEquals(sunday, s.chosenOn)
        assertEquals(nextSunday, s.lockedUntil)
        assertFalse(s.paused)
        assertEquals(180, s.screenTargetMin)
    }

    @Test fun softerIsLockedOnTheSeventhDayAndFreeOnTheEighth() {
        val s = commander()
        assertEquals(ModeChange.Locked(nextSunday), canChange(s, CoachMode.PARTNER, nextSaturday, false, sam))
        assertEquals(ModeChange.Locked(nextSunday), canChange(s, CoachMode.GUIDE, monday, false, sam))
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.PARTNER, nextSunday, false, sam))
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.GUIDE, nextSunday, false, sam))
    }

    @Test fun stricterIsAlwaysAllowed() {
        val guide = changeMode(null, CoachMode.GUIDE, sunday)
        val partner = changeMode(null, CoachMode.PARTNER, sunday)
        assertEquals(ModeChange.Allowed, canChange(guide, CoachMode.PARTNER, sunday, false, sam))
        assertEquals(ModeChange.Allowed, canChange(guide, CoachMode.COMMANDER, monday, false, sam))
        assertEquals(ModeChange.Allowed, canChange(partner, CoachMode.COMMANDER, monday, false, sam))
        assertEquals(ModeChange.Allowed, canChange(partner, CoachMode.PARTNER, monday, false, sam))
    }

    @Test fun unwellUnlocksOneStepDown() {
        val s = commander()
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.PARTNER, monday, true, sam))
        assertEquals(ModeChange.Locked(nextSunday), canChange(s, CoachMode.GUIDE, monday, true, sam))
        val p = changeMode(null, CoachMode.PARTNER, sunday)
        assertEquals(ModeChange.Allowed, canChange(p, CoachMode.GUIDE, monday, true, sam))
    }

    @Test fun noLockAfterUpgrade() {
        val upgraded = ModeState(CoachMode.GUIDE, sunday, null)
        assertEquals(ModeChange.Allowed, canChange(upgraded, CoachMode.COMMANDER, sunday, false, sam))
        val partner = ModeState(CoachMode.PARTNER, sunday, null)
        assertEquals(ModeChange.Allowed, canChange(partner, CoachMode.GUIDE, sunday, false, sam))
    }

    @Test fun changeModeKeepsMissesAndClearsPause() {
        val miss = Miss(monday, MissKind.SESSION_SKIPPED)
        val s = commander().copy(paused = true, pausedOn = monday, misses = listOf(miss), screenTargetMin = 120)
        val p = changeMode(s, CoachMode.PARTNER, monday)
        assertEquals(CoachMode.PARTNER, p.mode)
        assertEquals(monday.plusDays(7), p.lockedUntil)
        assertFalse(p.paused)
        assertNull(p.pausedOn)
        assertEquals(listOf(miss), p.misses)
        assertEquals(120, p.screenTargetMin)
    }

    // ---- strikes, warning, pause ----

    private fun miss(d: LocalDate, kind: MissKind = MissKind.SESSION_SKIPPED, ref: String? = null) = Miss(d, kind, ref)

    @Test fun commanderStrikesThenWarnsThenPauses() {
        var s = commander()
        val actions = (0 until 4).map { i ->
            val o = recordMiss(s, miss(monday.plusDays(i.toLong())), monday.plusDays(i.toLong()))
            s = o.state
            o.action
        }
        assertEquals(listOf(MissAction.STRIKE, MissAction.STRIKE, MissAction.WARNING, MissAction.PAUSE), actions)
        assertTrue(s.paused)
        assertEquals(monday.plusDays(3), s.pausedOn)
        assertEquals(4, missesThisWeek(s, monday.plusDays(3)))
        // Paused: further misses change nothing.
        val after = recordMiss(s, miss(monday.plusDays(4)), monday.plusDays(4))
        assertEquals(MissAction.NONE, after.action)
        assertSame(s, after.state)
    }

    @Test fun recordMissDedupesByDateKindAndRef() {
        val s = commander()
        val first = recordMiss(s, miss(monday, MissKind.MEAL_UNLOGGED, "lunch"), monday)
        assertEquals(MissAction.STRIKE, first.action)
        val again = recordMiss(first.state, miss(monday, MissKind.MEAL_UNLOGGED, "lunch"), monday)
        assertEquals(MissAction.NONE, again.action)
        assertSame(first.state, again.state)
        val dinner = recordMiss(first.state, miss(monday, MissKind.MEAL_UNLOGGED, "dinner"), monday)
        assertEquals(MissAction.STRIKE, dinner.action)
        assertEquals(2, missesThisWeek(dinner.state, monday))
    }

    @Test fun modesWithoutCountsIgnoreMisses() {
        for (mode in listOf(CoachMode.GUIDE, CoachMode.PARTNER)) {
            val s = changeMode(null, mode, sunday)
            val o = recordMiss(s, miss(monday), monday)
            assertEquals(MissAction.NONE, o.action)
            assertSame(s, o.state)
        }
    }

    // ---- Review Focus 2: ISO weeks, time zones, pause across the week change ----

    @Test fun sundayLateAndMondayEarlyAreDifferentWeeks() {
        val zone = ZoneId.of("Europe/London")
        val sunLate = Instant.parse("2026-11-29T23:30:00Z").atZone(zone).toLocalDate()
        val monEarly = Instant.parse("2026-11-30T00:10:00Z").atZone(zone).toLocalDate()
        assertEquals(nextSunday, sunLate)
        var s = commander(monday)
        s = recordMiss(s, miss(sunLate), sunLate).state
        val o = recordMiss(s, miss(monEarly), monEarly)
        assertEquals(MissAction.STRIKE, o.action)
        assertEquals(1, missesThisWeek(o.state, monEarly))
        assertEquals(1, missesThisWeek(o.state, sunLate))
    }

    @Test fun theLocalDateDecidesTheWeekInEveryZone() {
        // 23:30 UTC on Sunday is already Monday in Kolkata: the phone's local date is what counts.
        val at = Instant.parse("2026-11-29T23:30:00Z")
        val kolkata = at.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate()
        val newYork = at.atZone(ZoneId.of("America/New_York")).toLocalDate()
        assertEquals(LocalDate.of(2026, 11, 30), kolkata)
        assertEquals(nextSunday, newYork)
        var s = commander(monday)
        for (i in 0 until 3) s = recordMiss(s, miss(monday.plusDays(i.toLong())), monday.plusDays(i.toLong())).state
        // New York: the 4th miss in the week of 23 Nov pauses. Kolkata: it is the 1st of the next week.
        assertEquals(MissAction.PAUSE, recordMiss(s, miss(newYork), newYork).action)
        assertEquals(MissAction.STRIKE, recordMiss(s, miss(kolkata), kolkata).action)
    }

    @Test fun aLateMissCountsInItsOwnWeek() {
        var s = commander(monday)
        for (i in 0 until 3) s = recordMiss(s, miss(monday.plusDays(i.toLong())), monday.plusDays(i.toLong())).state
        // Sunday's end-of-day miss recorded on Monday morning is the 4th of the old week.
        val o = recordMiss(s, miss(nextSunday), nextSunday.plusDays(1))
        assertEquals(MissAction.PAUSE, o.action)
        assertEquals(0, missesThisWeek(o.state, nextSunday.plusDays(1)))
    }

    @Test fun pauseHoldsAcrossTheWeekChangeUntilRestartOrStepDown() {
        // Chosen on Thursday: the lock (to 3 Dec) outlasts the ISO week, so stepping down below is inside the lock.
        val thursday = LocalDate.of(2026, 11, 26)
        var s = commander(thursday)
        for (i in 0 until 4) s = recordMiss(s, miss(thursday.plusDays(i.toLong())), thursday.plusDays(i.toLong())).state
        assertTrue(s.paused)
        val pausedOn = nextSunday
        assertEquals(pausedOn, s.pausedOn)
        val nextWeek = LocalDate.of(2026, 12, 1)
        assertEquals(0, missesThisWeek(s, nextWeek))
        assertTrue(s.paused)
        assertEquals(MissAction.NONE, recordMiss(s, miss(nextWeek), nextWeek).action)
        // Stepping down ends the pause, even inside the lock.
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.PARTNER, nextWeek, false, sam))
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.GUIDE, nextWeek, false, sam))
        assertFalse(changeMode(s, CoachMode.PARTNER, nextWeek).paused)
    }

    @Test fun restartCommanderAfterThreeDaysResetsStrikes() {
        var s = commander(monday)
        for (i in 0 until 4) s = recordMiss(s, miss(monday.plusDays(i.toLong())), monday.plusDays(i.toLong())).state
        val pausedOn = monday.plusDays(3)
        assertFalse(canRestartCommander(s, pausedOn.plusDays(2)))
        assertEquals(ModeChange.Locked(pausedOn.plusDays(3)), canChange(s, CoachMode.COMMANDER, pausedOn.plusDays(2), false, sam))
        assertTrue(canRestartCommander(s, pausedOn.plusDays(3)))
        assertEquals(ModeChange.Allowed, canChange(s, CoachMode.COMMANDER, pausedOn.plusDays(3), false, sam))
        val restarted = changeMode(s, CoachMode.COMMANDER, pausedOn.plusDays(3))
        assertFalse(restarted.paused)
        assertEquals(pausedOn.plusDays(10), restarted.lockedUntil)
        assertEquals(4, restarted.misses.size)
        assertEquals(0, missesThisWeek(restarted, pausedOn.plusDays(3)))
        assertEquals(MissAction.STRIKE, recordMiss(restarted, miss(pausedOn.plusDays(3)), pausedOn.plusDays(3)).action)
        assertFalse(canRestartCommander(commander(), sunday))
    }

    // ---- evaluateDay ----

    private val allMeals = mapOf("breakfast" to MealEvidence.PHOTO_FOOD, "lunch" to MealEvidence.PHOTO_FOOD, "dinner" to MealEvidence.PHOTO_FOOD)
    private fun facts(
        planned: Boolean = true, done: Boolean = true, meals: Map<String, MealEvidence> = allMeals,
        screen: Int? = 100, unwell: Boolean = false,
    ) = DayFacts(monday, planned, done, meals, screen, unwell)

    @Test fun aGoodDayHasNoMisses() {
        for (mode in CoachMode.entries) assertEquals(emptyList<Miss>(), evaluateDay(policyFor(mode), facts(), 180))
    }

    @Test fun unwellDaysNeverMiss() {
        val bad = facts(done = false, meals = emptyMap(), screen = 600, unwell = true)
        for (mode in CoachMode.entries) assertEquals(emptyList<Miss>(), evaluateDay(policyFor(mode), bad, 180))
    }

    @Test fun skippedSessionIsAMiss() {
        val m = evaluateDay(policyFor(CoachMode.COMMANDER), facts(done = false), 180)
        assertEquals(listOf(Miss(monday, MissKind.SESSION_SKIPPED)), m)
        assertEquals(emptyList<Miss>(), evaluateDay(policyFor(CoachMode.COMMANDER), facts(planned = false, done = false), 180))
    }

    @Test fun commanderNeedsAPhotoForEachMainMeal() {
        val p = policyFor(CoachMode.COMMANDER)
        val meals = mapOf("breakfast" to MealEvidence.TEXT, "lunch" to MealEvidence.PHOTO_NOT_FOOD, "snack" to MealEvidence.NONE)
        val m = evaluateDay(p, facts(meals = meals), 180)
        assertEquals(
            setOf(
                Miss(monday, MissKind.MEAL_UNLOGGED, "breakfast"),
                Miss(monday, MissKind.MEAL_NOT_FOOD, "lunch"),
                Miss(monday, MissKind.MEAL_UNLOGGED, "dinner"),
            ),
            m.toSet(),
        )
        // Unjudged and unclear photos count as logged.
        val soft = mapOf("breakfast" to MealEvidence.PHOTO_UNJUDGED, "lunch" to MealEvidence.PHOTO_UNCLEAR, "dinner" to MealEvidence.PHOTO_FOOD)
        assertEquals(emptyList<Miss>(), evaluateDay(p, facts(meals = soft), 180))
    }

    @Test fun partnerAcceptsTextOrPhoto() {
        val p = policyFor(CoachMode.PARTNER)
        val meals = mapOf("breakfast" to MealEvidence.TEXT, "lunch" to MealEvidence.PHOTO_UNJUDGED)
        assertEquals(listOf(Miss(monday, MissKind.MEAL_UNLOGGED, "dinner")), evaluateDay(p, facts(meals = meals), 180))
    }

    @Test fun guideNeverAsksForMeals() {
        assertEquals(emptyList<Miss>(), evaluateDay(policyFor(CoachMode.GUIDE), facts(meals = emptyMap()), 180))
    }

    @Test fun screenTimeOnlyCountsInCommanderAndWhenRead() {
        val over = facts(screen = 181)
        assertEquals(listOf(Miss(monday, MissKind.SCREEN_TIME_OVER)), evaluateDay(policyFor(CoachMode.COMMANDER), over, 180))
        assertEquals(emptyList<Miss>(), evaluateDay(policyFor(CoachMode.COMMANDER), facts(screen = 180), 180))
        assertEquals(emptyList<Miss>(), evaluateDay(policyFor(CoachMode.COMMANDER), facts(screen = null), 180))
        assertEquals(emptyList<Miss>(), evaluateDay(policyFor(CoachMode.PARTNER), over, 180))
    }

    // ---- make-up sessions ----

    private val program = Program(
        "p", "t", "Test", monday, 4,
        listOf(
            SessionPlan("s1", "Full body A", 1, Where.HOME, (1..6).map { PlannedExercise("bodyweight_squat", 3, "10", 60, null) }),
            SessionPlan("s2", "Full body B", 3, Where.HOME, listOf(PlannedExercise("glute_bridge", 3, "12", 60, null))),
            SessionPlan("s3", "Full body C", 5, Where.HOME, listOf(PlannedExercise("plank", 3, "30s", 30, null))),
        ),
        1,
    )

    @Test fun moveItGoesToTheNextFreeDayAndLeavesARestDay() {
        // Mon/Wed/Fri: Monday's session moves to Tuesday (free), Monday becomes rest.
        val (p, to) = moveSession(program, "s1", monday)!!
        assertEquals(monday.plusDays(1), to)
        assertNull(p.sessionOn(monday))
        assertEquals("s1", p.sessionOn(monday.plusDays(1))!!.id)
        assertEquals("s2", p.sessionOn(monday.plusDays(2))!!.id) // Wednesday untouched (not a swap)
        assertEquals(program.version + 1, p.version)
    }

    @Test fun moveItWithNoFreeDayWithinThreeIsAnExtraSessionTomorrow() {
        val busy = program.copy(sessions = (1..7).map { d -> SessionPlan("d$d", "Day $d", d, Where.HOME, listOf(PlannedExercise("plank", 3, "30s", 30, null))) })
        assertNull(nextFreeDay(busy, monday))
        val (p, to) = moveSession(busy, "d1", monday)!!
        assertEquals(monday.plusDays(1), to)
        assertNull(p.sessionOn(monday))
        assertEquals("d2", p.sessionOn(monday.plusDays(1))!!.id) // tomorrow's own session stays
        assertEquals(listOf(DateExtra(monday.plusDays(1), "d1", MOVED, MOVED_MAX_MINUTES)), p.extras)
        assertNull(moveSession(busy, "nope", monday))
    }

    @Test fun makeupGoesOnTheNextTrainingDay() {
        val p = makeupFor(program, "s1", monday, monday, blocked = false)!!
        assertEquals(listOf(DateExtra(monday.plusDays(2), "s1", "makeup", 20)), p.extras)
        assertEquals(program.version + 1, p.version)
        // Detected the next morning on a rest day: still the next training day.
        assertEquals(monday.plusDays(2), makeupFor(program, "s1", monday, monday.plusDays(1), false)!!.extras.single().date)
    }

    @Test fun makeupIsSkippedWhenBlocked() {
        assertNull(makeupFor(program, "s1", monday, monday, blocked = true))
    }

    @Test fun atMostOneMakeupPerIsoWeek() {
        val once = makeupFor(program, "s1", monday, monday, false)!!
        assertNull(makeupFor(once, "s2", monday.plusDays(2), monday.plusDays(2), false))
        // Friday's miss lands on next Monday: a new ISO week, so it is allowed.
        val friday = monday.plusDays(4)
        val twice = makeupFor(once, "s3", friday, friday, false)!!
        assertEquals(monday.plusDays(7), twice.extras.last().date)
        assertEquals(2, twice.extras.size)
    }

    @Test fun noMakeupForAnUnknownSessionOrPastTheProgramme() {
        assertNull(makeupFor(program, "nope", monday, monday, false))
        val lastFriday = monday.plusWeeks(3).plusDays(4)
        assertNull(makeupFor(program, "s3", lastFriday, lastFriday, false))
    }

    @Test fun programWithoutExtrasStillParses() {
        val text = EngineJson.encodeToString(Program.serializer(), program).replace(",\"extras\":[]", "")
        assertFalse(text.contains("extras"))
        assertEquals(program, Program.parse(text))
        val withExtra = makeupFor(program, "s1", monday, monday, false)!!
        assertEquals(withExtra, Program.parse(EngineJson.encodeToString(Program.serializer(), withExtra)))
    }

    @Test fun modeStateRoundTrips() {
        val s = commander().copy(misses = listOf(Miss(monday, MissKind.MEAL_NOT_FOOD, "lunch")), paused = true, pausedOn = monday)
        val text = EngineJson.encodeToString(ModeState.serializer(), s)
        assertTrue(text, "\"chosenOn\":\"2026-11-22\"" in text)
        assertEquals(s, EngineJson.decodeFromString(ModeState.serializer(), text))
    }

    @Test fun todayPlannerReturnsTheMakeupAfterTheSessionTrimmedTo20Minutes() {
        val p = makeupFor(program, "s1", monday, monday, false)!!
        val wednesday = monday.plusDays(2)
        val t = planToday(p, wednesday, 80, null)
        assertEquals("s2", t.session!!.id)
        val extra = t.extras.single()
        assertTrue(extra.items.isNotEmpty())
        assertTrue(extra.items.sumOf { estimateMinutes(it) } <= 20)
        assertTrue(extra.items.size < program.session("s1")!!.items.size)
        assertEquals(emptyList<SessionPlan>(), planToday(p, monday.plusDays(4), 80, null).extras)
        // Low readiness: recovery only, no make-up.
        assertEquals(emptyList<SessionPlan>(), planToday(p, wednesday, 20, null).extras)
    }
}
