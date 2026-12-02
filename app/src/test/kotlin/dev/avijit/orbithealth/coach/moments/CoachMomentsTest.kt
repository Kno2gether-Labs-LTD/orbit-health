package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.platform.CheckIn
import dev.avijit.orbithealth.coach.platform.InsightEvent
import dev.avijit.orbithealth.coach.platform.InsightLog
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.MomentRequest as K
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A clock the test moves. */
class MutableClock(var instant: Instant, private val z: ZoneId) : Clock() {
    override fun getZone(): ZoneId = z
    override fun withZone(zone: ZoneId): Clock = MutableClock(instant, zone).also { c -> c.instant = instant }
    override fun instant(): Instant = instant
}

@OptIn(ExperimentalCoroutinesApi::class)
class CoachMomentsTest {
    private val zone = ZoneId.of("Europe/London")
    private val monday = LocalDate.of(2026, 11, 23)
    private val clock = MutableClock(monday.atTime(17, 5).atZone(zone).toInstant(), zone)
    private fun setTime(h: Int, m: Int = 0, day: LocalDate = monday) { clock.instant = day.atTime(h, m).atZone(zone).toInstant() }

    private val actions = FakeMomentActions()

    private inner class Sources : MomentSources {
        var mode = ModeState(CoachMode.PARTNER, monday.minusDays(30), null)
        var session: SessionPlan? = SessionPlan("lower", "Lower body", 1, Where.GYM, emptyList())
        var sessions = emptyList<WorkoutSessionRow>()
        var checkIn: CheckIn? = null
        var scope: String? = null
        val askable = mutableSetOf<String>()
        var blocked = false
        var care = false
        override suspend fun mode() = mode
        var meals = setOf("breakfast", "lunch", "dinner")
        var unreadable = false
        override suspend fun limits() = if (unreadable) error("can't read") else MomentLimits(blocked, care)
        override suspend fun todaySession(today: LocalDate) = session
        override suspend fun places(): List<Place> = actions.places
        override suspend fun sessionsOn(today: LocalDate) = sessions
        override suspend fun checkIn(today: LocalDate) = checkIn
        override suspend fun mealsLogged(today: LocalDate) = meals
        override suspend fun mealTimes() = emptyMap<String, String>()
        override suspend fun answeredTopics() = setOf("food", "schedule", "body", "goals")
        override suspend fun permissionScope() = scope
        override suspend fun canAsk(scope: String) = scope in askable
        override suspend fun weekFacts(today: LocalDate) = emptyMap<String, String>()
    }

    private class Notifier : MomentNotifier {
        var granted = true
        val shown = mutableListOf<CoachMoment>()
        val cancelled = mutableListOf<String>()
        override fun allowed() = granted
        override fun show(m: CoachMoment) { shown += m }
        override fun cancel(m: CoachMoment) { cancelled += m.id }
    }

    private class Log : InsightLog {
        val logged = mutableListOf<Pair<String, Map<String, Any?>>>()
        override val events = MutableStateFlow(emptyList<InsightEvent>())
        override suspend fun log(kind: String, attrs: Map<String, Any?>) { logged += kind to attrs }
    }

    private val sources = Sources()
    private val notifier = Notifier()
    private val log = Log()
    private var serverText: String? = null
    private var serverDelayMs = 0L
    private val worded = mutableListOf<String>()
    private var n = 0
    private val store = CoachThreadStore()
    private val wakes = mutableListOf<Long>()
    private val moments = CoachMoments(
        store, sources, actions, { d, _ -> worded += d.kind; if (serverDelayMs > 0) kotlinx.coroutines.delay(serverDelayMs); serverText }, notifier, log, clock,
        newId = { "m${n++}" }, waker = { wakes += it },
    )

    @Test fun commandersAndSessionMomentsAreHiddenWhenTheyNoLongerApply() {
        val missed = mapOf(MomentFacts.SESSION to "Lower body", MomentFacts.MODE to "COMMANDER")
        val proof = mapOf(MomentFacts.MEAL to "lunch", MomentFacts.PROOF to "true")
        for (care in listOf(false, true)) for (blocked in listOf(false, true)) {
            assertEquals(blocked || care, hiddenNow(K.MISSED_SESSION, missed, blocked, care))
            assertEquals(care, hiddenNow(K.MISSED_SESSION, missed + (MomentFacts.MODE to "PARTNER"), blocked, care))
            assertEquals(care, hiddenNow(K.MORNING_PLAN, mapOf(MomentFacts.SESSION to "Lower body"), blocked, care))
            assertEquals(blocked, hiddenNow(K.MEAL_CHECK, proof, blocked, care))
            assertFalse(hiddenNow(K.MEAL_CHECK, proof - MomentFacts.PROOF, blocked, care))
            assertFalse(hiddenNow(K.EVENING_CHECK, emptyMap(), blocked, care))
        }
    }

    /** Protection on, exercise confirmed, and an approved session today that hasn't been done. */
    private fun protectedWithASession() {
        sources.care = true
        sources.blocked = true
        sources.session = SessionPlan("s1", "Full body", 1, Where.GYM, listOf(dev.avijit.orbithealth.coach.engine.PlannedExercise("goblet_squat", 2, "10", 60, null)))
    }

    @Test fun aHiddenMorningPlanIsntSentForWordingAndDoesntBlockTheNextMoment() = runTest {
        protectedWithASession()
        sources.meals = setOf("breakfast") // lunch's check is due at 17:05 too
        val made = moments.check()
        assertEquals(listOf(K.MEAL_CHECK), made.map { it.kind })
        assertEquals("the hidden one is never sent", listOf(K.MEAL_CHECK), worded)
        assertTrue("nothing else is waiting", wakes.last() > clock.millis() + 5 * 60_000L)
        setTime(17, 12)
        repeat(3) { assertTrue(moments.check().isEmpty()) }
        assertEquals("and nothing is sent again", listOf(K.MEAL_CHECK), worded)
        assertEquals(listOf(made.single().id), notifier.shown.map { it.id })
        assertTrue(log.logged.none { it.second["momentKind"] == K.MORNING_PLAN })
        // With protection off, it's due as usual.
        sources.care = false
        sources.blocked = false
        assertEquals(listOf(K.MORNING_PLAN), moments.check().map { it.kind })
    }

    @Test fun aHiddenMissedSessionDoesntUseADailySlot() {
        protectedWithASession()
        val sunday = monday.plusDays(6)
        // Partner's limit is 4 a day. With 3 used, there's only room for one more.
        val used = (1..3).map { CoachMoment("u$it", K.MEAL_CHECK, createdAt = 0, text = "x", replies = emptyList(), key = "used$it", day = sunday.toString()) }
        fun due(limits: MomentLimits) = MomentRules.due(
            MomentInput(
                now = sunday.atTime(21, 5).atZone(zone), mode = CoachMode.PARTNER, paused = false, prefs = MomentPrefs(), history = used,
                firstDay = monday.minusDays(30), session = sources.session, places = actions.places, sessionsToday = emptyList(), unwellToday = false,
                checkInDone = true, mealsLogged = setOf("breakfast", "lunch", "dinner"), mealTimes = emptyMap(),
                answeredTopics = setOf("food", "schedule", "body", "goals"), limits = limits,
            ),
        ).map { it.kind }
        assertEquals("with protection off, it takes the slot", listOf(K.MISSED_SESSION), due(MomentLimits.NONE))
        for (limits in listOf(MomentLimits(commanderBlocked = true, care = true), MomentLimits.UNREADABLE)) assertEquals(listOf(K.WEEKLY_REVIEW), due(limits))
    }

    @Test fun ifProtectionCantBeReadMomentsAreHiddenAndNotSent() = runTest {
        sources.unreadable = true
        sources.meals = setOf("breakfast")
        assertEquals(listOf(K.MEAL_CHECK), moments.check().map { it.kind })
        assertEquals(listOf(K.MEAL_CHECK), worded)
    }

    @Test fun protectionIsReadAgainJustBeforeWording() = runTest {
        // The first read, when choosing the moment, is off. The next one, just before wording, is on.
        var reads = 0
        val changing = object : MomentSources by sources {
            override suspend fun limits() = if (reads++ == 0) MomentLimits.NONE else MomentLimits(commanderBlocked = true, care = true)
        }
        val m = CoachMoments(store, changing, actions, { d, _ -> worded += d.kind; null }, notifier, log, clock, newId = { "x" })
        assertTrue(m.check().isEmpty())
        assertEquals(emptyList<String>(), worded)
        assertTrue(store.current().moments.isEmpty())
        assertTrue(log.logged.isEmpty())
    }

    @Test fun aHiddenMomentIsntPostedAgainOrAnsweredButIsKept() = runTest {
        val made = moments.check().single()
        assertEquals(K.MORNING_PLAN, made.kind)
        moments.snooze(made.id)
        sources.care = true
        sources.session = null
        val logged = log.logged.size
        val shown = notifier.shown.size
        setTime(18, 21)
        moments.check()
        assertTrue(notifier.shown.drop(shown).none { it.id == made.id })
        assertNull(moments.answer(made.id, made.replies.first().id))
        assertFalse(store.current().moments.single { it.id == made.id }.answered)
        assertTrue(log.logged.drop(logged).none { it.first == InsightEventDto.MOMENT_ANSWERED })
        assertTrue(actions.prechecks.isEmpty())
        // Once it's allowed, it's posted again as usual.
        sources.care = false
        moments.check()
        assertTrue(notifier.shown.any { it.id == made.id && it !== made })
    }

    @Test fun aMomentThatStopsApplyingWhileItsWordedIsntPosted() = runTest {
        serverDelayMs = 1_000
        val check = async { moments.check() }
        runCurrent()
        sources.care = true
        assertTrue(check.await().isEmpty())
        assertTrue(store.current().moments.isEmpty())

        sources.care = false
        sources.mode = ModeState(CoachMode.COMMANDER, monday.minusDays(30), null)
        val second = async { moments.check() }
        runCurrent()
        sources.mode = ModeState(CoachMode.PARTNER, monday.minusDays(30), null) // Commander was blocked meanwhile
        assertTrue(second.await().isEmpty())
        assertTrue(notifier.shown.isEmpty())
    }

    @Test fun aDueMomentLandsInTheThreadAndAsANotificationWithItsKindRecorded() = runTest {
        val made = moments.check().single()
        assertEquals(K.MORNING_PLAN, made.kind)
        assertTrue(made.notified)
        assertEquals(made.id, notifier.shown.single().id)
        assertEquals(made, store.current().moments.single())
        assertEquals(InsightEventDto.MOMENT_SHOWN to mapOf("momentKind" to K.MORNING_PLAN), log.logged.single())
        assertFalse(made.model)
        // A second run the same day makes nothing new.
        setTime(17, 20)
        assertTrue(moments.check().isEmpty())
    }

    @Test fun withoutNotificationPermissionTheMomentIsInTheChatOnly() = runTest {
        notifier.granted = false
        val made = moments.check().single()
        assertFalse(made.notified)
        assertTrue(notifier.shown.isEmpty())
        assertEquals(1, store.current().moments.size)
    }

    @Test fun theServersWordingIsUsedWhenItHasOneElseTheTemplate() = runTest {
        serverText = "Lower body at the gym today?"
        val made = moments.check().single()
        assertEquals("Lower body at the gym today?", made.text)
        assertTrue(made.model)
    }

    @Test fun answeringCollapsesAppliesAndRecordsTheChoice() = runTest {
        val m = moments.check().single()
        val o = moments.answer(m.id, "place:home")!!
        val stored = store.current().moments.single()
        assertEquals("place:home", stored.answeredReply?.id)
        assertEquals(o.outcome, stored.outcome)
        assertEquals("home", actions.prechecks.single().placeId)
        assertEquals(listOf(m.id), notifier.cancelled)
        assertEquals(InsightEventDto.MOMENT_ANSWERED to mapOf("momentKind" to K.MORNING_PLAN, "choice" to "place"), log.logged.last())
        assertNull("answered once", moments.answer(m.id, "place:gym"))
    }

    @Test fun aFollowUpStepComesAsANewMomentAndIsNotifiedWhenAnsweredFromANotification() = runTest {
        sources.session = null
        setTime(21, 5)
        val m = moments.check().single()
        assertEquals(K.EVENING_CHECK, m.kind)
        moments.answer(m.id, "feel:ok", fromNotification = true)
        val next = store.current().moments.last()
        assertEquals(MomentCopy.STEP_SORENESS, next.step)
        assertTrue(next.notified)
        assertEquals("only the first is recorded as shown", 1, log.logged.count { it.first == InsightEventDto.MOMENT_SHOWN })
    }

    @Test fun snoozeHidesAndPostsAgainAnHourLaterAndLessIsRecorded() = runTest {
        val m = moments.check().single()
        moments.snooze(m.id)
        assertEquals(InsightEventDto.MOMENT_SNOOZED to mapOf("momentKind" to K.MORNING_PLAN), log.logged.last())
        assertNull(moments.openMoment())
        setTime(18, 10)
        moments.check()
        assertEquals(2, notifier.shown.count { it.id == m.id })
        assertEquals(m.id, moments.openMoment()?.id)
        moments.less(m.id)
        assertEquals(1, store.current().prefs.less[K.MORNING_PLAN])
        assertEquals(InsightEventDto.MOMENT_LESS to mapOf("momentKind" to K.MORNING_PLAN), log.logged.last())
        moments.less(m.id)
        assertFalse(store.current().prefs.on(K.MORNING_PLAN))
        moments.resetLess()
        assertTrue(store.current().prefs.on(K.MORNING_PLAN))
    }

    @Test fun anInlinePermissionAskOnlyForAListedScopeAndOncePer14Days() = runTest {
        assertNull("the server doesn't list it", moments.askForScope("nutrition"))
        sources.askable += "nutrition"
        val ask = moments.askForScope("nutrition")!!
        assertEquals(K.PERMISSION_ASK, ask.kind)
        assertFalse(ask.notified)
        clock.instant = clock.instant.plusSeconds(13 * 86_400L)
        assertNull(moments.askForScope("nutrition"))
        clock.instant = clock.instant.plusSeconds(2 * 86_400L)
        assertEquals(K.PERMISSION_ASK, moments.askForScope("nutrition")?.kind)
    }

    @Test fun noReplyValueAfterAColonEverReachesTheRecord() = runTest {
        // Every reply any moment offers, answered: the record keeps only safe codes or bare categories.
        val all = mutableListOf<Pair<String, MomentReply>>()
        val d = { kind: String, topic: String?, step: String?, facts: Map<String, String> -> DueMoment(kind, topic, "k", facts, step) }
        val dues = listOf(
            d(K.MORNING_PLAN, null, null, mapOf(MomentFacts.PLACE_ID to "gym")), d(K.GET_TO_KNOW, "food", null, emptyMap()),
            d(K.GET_TO_KNOW, "schedule", null, emptyMap()), d(K.GET_TO_KNOW, "schedule", MomentCopy.STEP_DAYS, emptyMap()),
            d(K.GET_TO_KNOW, "body", null, emptyMap()), d(K.GET_TO_KNOW, "goals", null, emptyMap()),
            d(K.MEAL_CHECK, null, null, mapOf(MomentFacts.PROOF to "true")), d(K.MEAL_CHECK, null, null, emptyMap()),
            d(K.EVENING_CHECK, null, null, emptyMap()), d(K.EVENING_CHECK, null, MomentCopy.STEP_SORENESS, emptyMap()),
            d(K.POST_WORKOUT, null, null, emptyMap()), d(K.MISSED_SESSION, null, null, emptyMap()),
            d(K.WEEKLY_REVIEW, null, null, emptyMap()), d(K.PERMISSION_ASK, null, null, mapOf(MomentFacts.SCOPE to "nutrition")),
        )
        for (due in dues) for (r in MomentCopy.replies(due, actions.places, CoachMode.PARTNER)) all += due.kind to r
        for ((i, pair) in all.withIndex()) {
            val (kind, r) = pair
            val m = CoachMoment("x$i", kind, null, 0, "", listOf(r), key = "k$i", day = monday.toString(),
                facts = mapOf(MomentFacts.SESSION_UID to "s1", MomentFacts.MEAL to "lunch"))
            store.update { it.copy(moments = it.moments + m) }
            moments.answer(m.id, r.id)
        }
        moments.answerText(store.update { it.copy(moments = it.moments + CoachMoment("t", K.GET_TO_KNOW, "body", 0, "", emptyList(), key = "t", day = monday.toString())) }.moments.last().id, "bad knee")
        val choices = log.logged.filter { it.first == InsightEventDto.MOMENT_ANSWERED }.map { it.second["choice"] as String }
        assertEquals(all.size + 1, choices.size)
        for (c in choices) {
            assertFalse("no value after a colon: $c", ':' in c)
            assertTrue("allowlisted or a category: $c", c in CoachMoments.SAFE_CHOICES || c in setOf("limit", "food", "sore", "feel", "goal", "schedule", "other"))
        }
        assertTrue("unwell" !in choices && "knees" !in choices && "halal" !in choices && "8" !in choices)
        // Every attribute value of every event, not just choice.
        for ((_, attrs) in log.logged) for (v in attrs.values) assertFalse("$v", v is String && ':' in v)
        assertEquals("place", CoachMoments.choiceCode("place:gym"))
        assertEquals("limit", CoachMoments.choiceCode("limit:knees"))
        assertEquals("feel", CoachMoments.choiceCode("feel:unwell", K.EVENING_CHECK))
        assertEquals("brutal", CoachMoments.choiceCode("feel:brutal", K.POST_WORKOUT))
        assertEquals("skipped_meal", CoachMoments.choiceCode("skipped"))
    }

    @Test fun typingWhileAGetToKnowIsOpenSavesTheWords() = runTest {
        val m = CoachMoment("g", K.GET_TO_KNOW, "food", 0, "", emptyList(), key = "GET_TO_KNOW:$monday", day = monday.toString())
        store.update { it.copy(moments = listOf(m)) }
        assertEquals("g", moments.openMoment()?.id)
        moments.answerText("g", "Dal and rice")
        assertEquals("Dal and rice", actions.food.loved)
        assertEquals("Dal and rice", store.current().moments.single().answeredReply?.label)
    }

    @Test fun onePerRunTheRestQueuedAndTheCheckArmsItsNextWake() = runTest {
        setTime(21, 5) // evening check and missed session both due
        assertEquals(listOf(K.EVENING_CHECK), moments.check().map { it.kind })
        assertEquals(clock.instant.plusSeconds(5 * 60).toEpochMilli(), wakes.last())
        setTime(21, 10)
        assertEquals(listOf(K.MISSED_SESSION), moments.check().map { it.kind })
        assertTrue(moments.check().isEmpty())
    }

    @Test fun slowServerWordingFallsBackToTheTemplateAfterEightSeconds() = runTest {
        serverText = "late words"
        serverDelayMs = 9_000
        val m = moments.check().single()
        assertFalse(m.model)
        assertEquals(K.MORNING_PLAN, m.kind)
    }

    @Test fun anExpiredOrUnknownAnswerCancelsTheStaleNotification() = runTest {
        val old = CoachMoment("old", K.EVENING_CHECK, null, 0, "", listOf(MomentReply("feel:ok", "OK")), key = "k", day = monday.minusDays(1).toString())
        store.update { it.copy(moments = listOf(old)) }
        assertNull(moments.answer("old", "feel:ok", fromNotification = true))
        assertEquals(listOf("old"), notifier.cancelled)
        val m = moments.check().single()
        assertNull(moments.answer(m.id, "no_such_reply", fromNotification = true))
        assertEquals(m.id, notifier.cancelled.last())
        assertTrue(actions.prechecks.isEmpty())
    }

    @Test fun aSnoozedMomentIsNotPostedAgainDuringAWorkoutOrOnceExpired() = runTest {
        val m = moments.check().single()
        moments.snooze(m.id)
        setTime(18, 10)
        sources.sessions = listOf(WorkoutSessionRow("s1", "lower", "Lower body", Where.GYM, clock.instant.minusSeconds(600), null, null))
        moments.check()
        assertEquals("not during a workout", 1, notifier.shown.count { it.id == m.id })
        // Next day: expired, never posted again.
        sources.sessions = emptyList()
        setTime(10, 0, day = monday.plusDays(1))
        moments.check()
        assertEquals(1, notifier.shown.count { it.id == m.id })
    }

    @Test fun anInlinePermissionAskSendsNoTopic() = runTest {
        sources.askable += "training"
        val ask = moments.askForScope("training")!!
        assertNull(ask.topic)
        assertEquals("training", ask.facts[MomentFacts.SCOPE])
        assertTrue("training" in store.current().permissionAsked)
    }
}
