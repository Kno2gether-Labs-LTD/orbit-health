package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.sync.MomentRequest as K
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentRulesTest {
    private val zone = ZoneId.of("Europe/London")
    private val monday = LocalDate.of(2026, 11, 23)
    private val saturday = LocalDate.of(2026, 11, 28)
    private val sunday = LocalDate.of(2026, 11, 29)
    private fun at(d: LocalDate, h: Int, m: Int = 0) = ZonedDateTime.of(d.atTime(h, m), zone)

    private val gym = Place("gym", "Gym", PlaceKind.GYM, setOf("barbell"), usualHour = 18)
    private val home = Place("home", "Home", PlaceKind.HOME, emptySet())
    private val lower = SessionPlan("lower", "Lower body", 1, Where.GYM, emptyList())

    private fun input(
        now: ZonedDateTime,
        mode: CoachMode = CoachMode.PARTNER,
        session: SessionPlan? = lower,
        history: List<CoachMoment> = emptyList(),
        prefs: MomentPrefs = MomentPrefs(),
        sessionsToday: List<WorkoutSessionRow> = emptyList(),
        unwell: Boolean = false,
        meals: Set<String> = setOf("breakfast", "lunch", "dinner"),
        answered: Set<String> = setOf("food", "schedule", "body", "goals"),
        firstDay: LocalDate = now.toLocalDate().minusDays(30),
        paused: Boolean = false,
        checkInDone: Boolean = true,
        permissionScope: String? = null,
        permissionAsked: Map<String, Long> = emptyMap(),
    ) = MomentInput(
        now = now, mode = mode, paused = paused, prefs = prefs, history = history, firstDay = firstDay, session = session,
        places = listOf(gym, home), sessionsToday = sessionsToday, unwellToday = unwell, checkInDone = checkInDone,
        mealsLogged = meals, mealTimes = emptyMap(), answeredTopics = answered,
        permissionScope = permissionScope, permissionAsked = permissionAsked,
    )

    private fun shown(kind: String, day: LocalDate, sub: String? = null, step: String? = null) = CoachMoment(
        id = "$kind$day$sub$step", kind = kind, createdAt = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), text = "",
        replies = emptyList(), key = MomentRules.key(kind, day, sub, step), day = day.toString(), step = step,
    )

    private fun kinds(i: MomentInput) = MomentRules.due(i).map { it.kind }

    @Test fun morningPlanComesAnHourBeforeTheUsualHourOnATrainingDay() {
        assertEquals(emptyList<String>(), kinds(input(at(monday, 16, 50))))
        val due = MomentRules.due(input(at(monday, 17, 5)))
        assertEquals(listOf(K.MORNING_PLAN), due.map { it.kind })
        assertEquals("gym", due.single().facts[MomentFacts.PLACE_ID])
        // Not on a rest day.
        assertTrue(kinds(input(at(monday, 17, 5), session = null)).isEmpty())
    }

    @Test fun weekendMorningPlanAlwaysAsksWhereAndNeverAssumesAPlace() {
        val due = MomentRules.due(input(at(saturday, 17, 10))).single()
        assertEquals(K.MORNING_PLAN, due.kind)
        assertEquals("true", due.facts[MomentFacts.WEEKEND])
        assertFalse(MomentFacts.PLACE_ID in due.facts)
        val replies = MomentCopy.replies(due, listOf(gym, home), CoachMode.PARTNER)
        assertEquals(listOf("place:gym", "place:home", MomentCopy.NOT_TODAY, MomentCopy.SHORT), replies.map { it.id })
    }

    @Test fun quietHoursHoldEverythingBackAndAreASetting() {
        // 07:00 is before quiet hours end (07:30): the default-hour morning plan waits until 07:30.
        val noHour = input(at(monday, 7, 10)).copy(places = listOf(gym.copy(usualHour = null), home))
        assertTrue(kinds(noHour).isEmpty())
        assertEquals(listOf(K.MORNING_PLAN), kinds(noHour.copy(now = at(monday, 7, 35))))
        // A wider quiet window (until 08:00) holds it back too.
        assertTrue(kinds(noHour.copy(now = at(monday, 7, 35), prefs = MomentPrefs(quietEnd = "08:00"))).isEmpty())
        // 21:45 is inside 21:30–07:30.
        assertTrue(kinds(input(at(monday, 21, 45), session = null, checkInDone = false)).isEmpty())
        assertTrue(MomentRules.inQuiet(java.time.LocalTime.of(23, 0), MomentPrefs()))
        assertTrue(MomentRules.inQuiet(java.time.LocalTime.of(3, 0), MomentPrefs()))
        assertFalse(MomentRules.inQuiet(java.time.LocalTime.of(12, 0), MomentPrefs()))
    }

    @Test fun dedupesByKindAndDay() {
        val first = MomentRules.due(input(at(monday, 17, 5))).single()
        val again = input(at(monday, 17, 20), history = listOf(shown(K.MORNING_PLAN, monday)))
        assertTrue(kinds(again).isEmpty())
        assertEquals(MomentRules.key(K.MORNING_PLAN, monday), first.key)
        // The next training day asks again.
        assertEquals(listOf(K.MORNING_PLAN), kinds(input(at(monday.plusDays(1), 17, 5), history = listOf(shown(K.MORNING_PLAN, monday)))))
    }

    @Test fun dailyCapsPerModeAndMorningPlanAndPermissionDoNotCount() {
        // 21:05 on a training day with nothing done: evening check and missed session are both due.
        fun evening(mode: CoachMode, history: List<CoachMoment>) =
            kinds(input(at(monday, 21, 5), mode = mode, checkInDone = false, history = history, meals = setOf("breakfast", "lunch", "dinner")))
        val two = listOf(shown(K.MEAL_CHECK, monday, "breakfast"), shown(K.MEAL_CHECK, monday, "lunch"))
        assertTrue("Guide's cap of 2 is used up", evening(CoachMode.GUIDE, two).isEmpty())
        assertEquals(2, evening(CoachMode.PARTNER, two).size)
        val three = two + shown(K.MEAL_CHECK, monday, "dinner")
        assertEquals("Partner's 4th and last", 1, evening(CoachMode.PARTNER, three).size)
        assertEquals(2, evening(CoachMode.COMMANDER, three + shown(K.POST_WORKOUT, monday, "x")).size)
        // MORNING_PLAN and PERMISSION_ASK (and follow-up steps) are free.
        val free = listOf(shown(K.MORNING_PLAN, monday), shown(K.PERMISSION_ASK, monday, "nutrition"), shown(K.GET_TO_KNOW, monday, step = "days"))
        assertEquals(2, evening(CoachMode.GUIDE, free).size)
        assertEquals(2, MomentRules.cap(CoachMode.GUIDE))
        assertEquals(4, MomentRules.cap(CoachMode.PARTNER))
        assertEquals(6, MomentRules.cap(CoachMode.COMMANDER))
    }

    @Test fun anUnwellDayGetsOnlyTheEveningCheck() {
        val i = input(at(monday, 21, 5), unwell = true, checkInDone = false)
        assertEquals(listOf(K.EVENING_CHECK), kinds(i))
        assertTrue(kinds(input(at(monday, 17, 5), unwell = true)).isEmpty())
    }

    @Test fun nothingWhileAWorkoutIsRunning() {
        val running = WorkoutSessionRow("s1", "lower", "Lower body", Where.GYM, at(monday, 20, 30).toInstant(), null, null)
        assertTrue(kinds(input(at(monday, 21, 5), checkInDone = false, sessionsToday = listOf(running))).isEmpty())
        // Finished: the evening check comes, and 10 minutes after the end the post-workout ask.
        val done = running.copy(endedAt = at(monday, 20, 50).toInstant())
        assertEquals(setOf(K.EVENING_CHECK, K.POST_WORKOUT), kinds(input(at(monday, 21, 5), checkInDone = false, sessionsToday = listOf(done))).toSet())
        assertFalse(K.POST_WORKOUT in kinds(input(at(monday, 20, 55), sessionsToday = listOf(done))))
        assertFalse("a recorded feeling needs no ask", K.POST_WORKOUT in kinds(input(at(monday, 21, 5), sessionsToday = listOf(done.copy(feeling = "solid")))))
    }

    @Test fun mealChecksFollowTheMode() {
        // Partner: 90 minutes after the usual lunch (12:30) if lunch isn't logged.
        assertEquals(listOf(K.MEAL_CHECK), kinds(input(at(monday, 14, 5), session = null, meals = setOf("breakfast"))))
        assertEquals("lunch", MomentRules.due(input(at(monday, 14, 5), session = null, meals = setOf("breakfast"))).single().facts[MomentFacts.MEAL])
        assertTrue(kinds(input(at(monday, 13, 55), session = null, meals = setOf("breakfast"))).isEmpty())
        // Guide: once at 20:00 when nothing at all is logged.
        assertTrue(kinds(input(at(monday, 14, 5), mode = CoachMode.GUIDE, session = null, meals = emptySet())).isEmpty())
        assertEquals(listOf(K.MEAL_CHECK), kinds(input(at(monday, 20, 5), mode = CoachMode.GUIDE, session = null, meals = emptySet())))
        assertTrue(kinds(input(at(monday, 20, 5), mode = CoachMode.GUIDE, session = null, meals = setOf("lunch"))).isEmpty())
        // Commander asks for proof; a pause stops proof asks (Guide-style check only).
        val c = MomentRules.due(input(at(monday, 14, 5), mode = CoachMode.COMMANDER, session = null, meals = setOf("breakfast"))).single()
        assertEquals("true", c.facts[MomentFacts.PROOF])
        assertTrue(kinds(input(at(monday, 14, 5), mode = CoachMode.COMMANDER, paused = true, session = null, meals = setOf("breakfast"))).isEmpty())
        val p = MomentRules.due(input(at(monday, 20, 5), mode = CoachMode.COMMANDER, paused = true, session = null, meals = emptySet())).single()
        assertFalse(MomentFacts.PROOF in p.facts)
    }

    @Test fun aSkippedMealIsNotAskedAgain() {
        val skipped = shown(K.MEAL_CHECK, monday, "lunch").copy(answeredReply = MomentReply(MomentCopy.SKIPPED, "Skipped"), facts = mapOf(MomentFacts.MEAL to "lunch"))
        assertTrue(kinds(input(at(monday, 14, 5), session = null, meals = setOf("breakfast"), history = listOf(skipped))).isEmpty())
    }

    @Test fun getToKnowSkipsAnsweredTopicsAndOnlyRunsTheFirstWeek() {
        val d = MomentRules.due(input(at(monday, 18, 35), session = null, answered = setOf("food"), firstDay = monday.minusDays(1))).single()
        assertEquals(K.GET_TO_KNOW, d.kind)
        assertEquals("schedule", d.topic)
        assertTrue(kinds(input(at(monday, 18, 35), session = null, answered = setOf("food"), firstDay = monday.minusDays(7))).isEmpty())
        assertTrue(kinds(input(at(monday, 18, 25), session = null, answered = emptySet(), firstDay = monday)).isEmpty())
        // A topic asked before (unanswered) goes after the ones never asked.
        val asked = shown(K.GET_TO_KNOW, monday.minusDays(1)).copy(topic = "food")
        assertEquals("schedule", MomentRules.due(input(at(monday, 18, 35), session = null, answered = emptySet(), firstDay = monday.minusDays(2), history = listOf(asked))).single().topic)
    }

    @Test fun eveningCheckSkipsGuideDaysAndADoneCheckIn() {
        val tue = monday.plusDays(1)
        assertTrue(K.EVENING_CHECK !in kinds(input(at(tue, 21, 5), mode = CoachMode.GUIDE, session = null, checkInDone = false)))
        assertTrue(K.EVENING_CHECK in kinds(input(at(monday, 21, 5), mode = CoachMode.GUIDE, session = null, checkInDone = false)))
        assertTrue(K.EVENING_CHECK !in kinds(input(at(monday, 21, 5), session = null, checkInDone = true)))
    }

    @Test fun missedSessionAndWeeklyReview() {
        assertTrue(K.MISSED_SESSION in kinds(input(at(monday, 21, 5))))
        val started = WorkoutSessionRow("s1", "lower", "Lower body", Where.GYM, at(monday, 9).toInstant(), at(monday, 10).toInstant(), "solid")
        assertFalse(K.MISSED_SESSION in kinds(input(at(monday, 21, 5), sessionsToday = listOf(started))))
        assertEquals(listOf(K.WEEKLY_REVIEW), kinds(input(at(sunday, 18, 5), session = null)))
        assertTrue(kinds(input(at(sunday, 17, 55), session = null)).isEmpty())
    }

    @Test fun lessOfThisHalvesThenTurnsOffAndSwitchesTurnKindsOff() {
        val half = MomentPrefs(less = mapOf(K.MORNING_PLAN to 1))
        val yesterday = listOf(shown(K.MORNING_PLAN, monday.minusDays(1)))
        assertTrue(kinds(input(at(monday, 17, 5), prefs = half, history = yesterday)).isEmpty())
        assertEquals(listOf(K.MORNING_PLAN), kinds(input(at(monday, 17, 5), prefs = half, history = listOf(shown(K.MORNING_PLAN, monday.minusDays(2))))))
        assertTrue(kinds(input(at(monday, 17, 5), prefs = MomentPrefs(less = mapOf(K.MORNING_PLAN to 2)))).isEmpty())
        assertTrue(kinds(input(at(monday, 17, 5), prefs = MomentPrefs(off = setOf(K.MORNING_PLAN)))).isEmpty())
    }

    @Test fun permissionAskAtMostOncePerScopeIn14Days() {
        val now = at(monday, 12, 5)
        assertEquals(listOf(K.PERMISSION_ASK), kinds(input(now, session = null, permissionScope = "nutrition")))
        val recently = mapOf("nutrition" to now.minusDays(13).toInstant().toEpochMilli())
        assertTrue(kinds(input(now, session = null, permissionScope = "nutrition", permissionAsked = recently)).isEmpty())
        val long = mapOf("nutrition" to now.minusDays(15).toInstant().toEpochMilli())
        assertEquals(listOf(K.PERMISSION_ASK), kinds(input(now, session = null, permissionScope = "nutrition", permissionAsked = long)))
    }

    private fun morningAt(hour: Int, h: Int, m: Int) =
        kinds(input(at(monday, h, m)).copy(places = listOf(gym.copy(usualHour = hour), home))).contains(K.MORNING_PLAN)

    @Test fun morningPlanFiresForMorningTrainersAtQuietEnd() {
        // 06:00 and 07:00 are inside quiet hours (until 07:30): asked as they end, for 30 minutes.
        for (hour in listOf(6, 7)) {
            assertFalse("$hour at 07:25", morningAt(hour, 7, 25))
            assertTrue("$hour at 07:30", morningAt(hour, 7, 30))
            assertTrue("$hour at 07:55", morningAt(hour, 7, 55))
            assertFalse("$hour at 08:00", morningAt(hour, 8, 0))
        }
        // 08:00: from 07:30 (not 07:00, quiet) until 08:30.
        assertFalse(morningAt(8, 7, 20))
        assertTrue(morningAt(8, 7, 30))
        assertTrue(morningAt(8, 8, 20))
        assertFalse(morningAt(8, 8, 30))
        // 18:00: 17:00 until 18:30.
        assertFalse(morningAt(18, 16, 55))
        assertTrue(morningAt(18, 17, 0))
        assertTrue(morningAt(18, 18, 25))
        assertFalse(morningAt(18, 18, 30))
        assertEquals(java.time.LocalTime.of(7, 30) to java.time.LocalTime.of(8, 0), MomentRules.morningWindow(6, MomentPrefs()))
    }

    @Test fun mealChecksRunUntilQuietHoursIncludingCommandersDinner() {
        val c = input(at(monday, 21, 20), mode = CoachMode.COMMANDER, session = null, meals = setOf("breakfast", "lunch"))
        val due = MomentRules.due(c)
        assertEquals("dinner", due.single { it.kind == K.MEAL_CHECK }.facts[MomentFacts.MEAL])
        assertTrue(MomentRules.due(c.copy(now = at(monday, 21, 35))).isEmpty())
        // Lunch is still asked late in the afternoon.
        assertTrue(K.MEAL_CHECK in kinds(input(at(monday, 18, 0), session = null, meals = setOf("breakfast", "dinner"))))
    }

    @Test fun onlyOneMomentIsPostedPerRunAndTheRestAreWokenSoon() {
        val i = input(at(monday, 21, 5), checkInDone = false)
        assertEquals(2, MomentRules.due(i).size)
        assertEquals(K.EVENING_CHECK, MomentRules.next(i)?.kind)
        assertEquals(at(monday, 21, 10), MomentRules.nextWake(i, queued = true))
    }

    @Test fun theNextWakeIsTheNextWindowAndNeverInQuietHours() {
        // 14:05 Monday, Partner defaults: lunch +90 passed; next is 17:00 (gym 18:00 − 1 h).
        assertEquals(at(monday, 17, 0), MomentRules.nextWake(input(at(monday, 14, 5)), queued = false))
        // After 21:00 the next window is tomorrow's: quiet hours push nothing earlier than 07:30.
        val late = MomentRules.nextWake(input(at(monday, 21, 20)), queued = false)
        assertEquals("tomorrow's breakfast check", at(monday.plusDays(1), 9, 30), late)
        val early = MomentRules.nextWake(input(at(monday, 21, 20)).copy(places = listOf(gym.copy(usualHour = 7), home)), queued = false)
        assertEquals("a 07:00 trainer is asked as quiet hours end", at(monday.plusDays(1), 7, 30), early)
        // A session that just ended: its post-workout ask 10 minutes on.
        val ended = WorkoutSessionRow("s1", "lower", "Lower body", Where.GYM, at(monday, 15, 0).toInstant(), at(monday, 16, 0).toInstant(), null)
        assertEquals(at(monday, 16, 10), MomentRules.nextWake(input(at(monday, 16, 1), sessionsToday = listOf(ended)), queued = false))
    }

    @Test fun anUnansweredGetToKnowExpiresAfterTwoDaysAndIsAskedAgainLater() {
        val asked = shown(K.GET_TO_KNOW, monday).copy(topic = "food")
        assertTrue(asked.open(monday) && asked.open(monday.plusDays(1)))
        assertFalse(asked.open(monday.plusDays(2)))
        // While open, its topic isn't asked again; once expired, it can be.
        val base = input(at(monday.plusDays(1), 18, 35), session = null, answered = setOf("schedule", "body", "goals"), firstDay = monday.minusDays(1), history = listOf(asked))
        assertTrue(kinds(base).isEmpty())
        val later = base.copy(now = at(monday.plusDays(2), 18, 35))
        assertEquals("food", MomentRules.due(later).single().topic)
    }

    @Test fun permissionAskPutsTheScopeInFactsNotTopic() {
        val d = MomentRules.due(input(at(monday, 12, 5), session = null, permissionScope = "nutrition")).single()
        assertNull(d.topic)
        assertEquals("nutrition", d.facts[MomentFacts.SCOPE])
    }
}
