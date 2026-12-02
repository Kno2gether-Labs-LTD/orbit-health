package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.MAIN_MEALS
import dev.avijit.orbithealth.coach.engine.MealEvidence
import dev.avijit.orbithealth.coach.engine.Miss
import dev.avijit.orbithealth.coach.engine.MissAction
import dev.avijit.orbithealth.coach.engine.MissKind
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.ProofRequest
import dev.avijit.orbithealth.sync.ProofResponse
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.time.Clock
import java.time.Instant
import org.junit.Assert.assertFalse
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The daily mode check (Task A3): engine evaluation on fakes. Synthetic ("Sam"). */
class ModeEnforcerTest {
    private val monday = TestCoach.monday // Mon 23 Nov 2026, a training day (Mon/Wed/Fri)
    private val tuesday = monday.plusDays(1)
    private val clock = Clock.fixed(Instant.parse("2026-11-24T00:15:00Z"), ZoneOffset.UTC)

    class FakeModes(initial: ModeState?) : ModeStore {
        val stored = MutableStateFlow(initial)
        var evaluated: LocalDate? = null
        val elig = MutableStateFlow(Eligibility(30, 23.0, false, false))
        override val state: Flow<ModeState> = stored.map { it ?: defaultModeState(LocalDate.of(2026, 11, 23)) }
        override val chosen: Flow<Boolean> = stored.map { it != null }
        override suspend fun current() = stored.value ?: defaultModeState(LocalDate.of(2026, 11, 23))
        override suspend fun save(state: ModeState) { stored.value = state }
        override val eligibility: Flow<Eligibility> = elig
        override suspend fun saveEligibility(pregnant: Boolean, eatingDisorderHistory: Boolean) { elig.value = elig.value.copy(pregnant = pregnant, eatingDisorderHistory = eatingDisorderHistory) }
        /** Whether dates keep a pregnancy recorded after the switch is turned off. Null: the save can't tell. */
        var datesRecorded: Boolean? = false
        override suspend fun savePregnant(pregnant: Boolean): Boolean? {
            elig.value = elig.value.copy(pregnant = pregnant)
            return if (pregnant) true else datesRecorded
        }
        override suspend fun lastEvaluated() = evaluated
        override suspend fun markEvaluated(date: LocalDate) { evaluated = date }
    }

    private val platform = TestCoach.platform()
    private val insights = WellbeingTest.FakeInsights()
    private var meals: Map<String, MealEvidence> = MAIN_MEALS.associateWith { MealEvidence.PHOTO_FOOD }

    private var marks: Map<LocalDate, DayMarks> = emptyMap()

    private fun enforcer(modes: ModeStore, screen: Int? = null) =
        ModeEnforcer(modes, platform.training, platform.checkIns, insights, meals = { meals }, screenMinutes = { screen }, clock = clock, marks = { marks[it] ?: DayMarks() })

    @Test fun trainedElsewhereCountsAsDoneForTheModeCheck() = runBlocking {
        platform.training.activeProgram.first()
        val modes = FakeModes(commander())
        marks = mapOf(monday to DayMarks(doneElsewhere = true))
        val r = enforcer(modes).run(tuesday)
        assertEquals(emptyList<MissAction>(), r.actions)
        assertTrue(modes.stored.value!!.misses.isEmpty())
        assertTrue(platform.training.activeProgram.first()!!.extras.isEmpty())
    }

    @Test fun partnerSkipThisWeekIsNotRescheduledButCommanderStillStrikes() = runBlocking {
        platform.training.activeProgram.first()
        marks = mapOf(monday to DayMarks(skipped = true))
        val partner = FakeModes(changeMode(null, CoachMode.PARTNER, monday.minusDays(7)))
        val r = enforcer(partner).run(tuesday)
        assertEquals(0, r.rescheduled)
        assertTrue(platform.training.activeProgram.first()!!.overrides.isEmpty())
        // Commander: the strike logic is unchanged.
        val c = FakeModes(commander())
        assertEquals(listOf(MissAction.STRIKE), enforcer(c).run(tuesday).actions)
    }

    @Test fun dayMarksAreReadFromTheRecord() {
        val at = monday.atTime(21, 10).toInstant(ZoneOffset.UTC)
        val events = listOf(
            InsightEvent("1", at, InsightEventDto.OFF_PLAN, "PARTNER", mapOf("where" to "elsewhere")),
            InsightEvent("2", at, InsightEventDto.SESSION_SKIPPED, "PARTNER", mapOf("sessionId" to "s1")), // the enforcer's own
        )
        assertEquals(DayMarks(doneElsewhere = true, skipped = false), DayMarks.from(events, monday, ZoneOffset.UTC))
        val skip = events + InsightEvent("3", at, InsightEventDto.SESSION_SKIPPED, "PARTNER", mapOf("source" to "moment"))
        assertTrue(DayMarks.from(skip, monday, ZoneOffset.UTC).skipped)
        assertEquals(DayMarks(), DayMarks.from(skip, tuesday, ZoneOffset.UTC))
    }

    private fun commander() = changeMode(null, CoachMode.COMMANDER, monday.minusDays(7))

    @Test fun commanderMissedSessionIsAStrikeAndAMakeUpOnTheNextTrainingDay() = runBlocking {
        platform.training.activeProgram.first()
        val modes = FakeModes(commander())
        val r = enforcer(modes).run(tuesday)
        assertEquals(listOf(monday), r.days)
        assertEquals(listOf(MissAction.STRIKE), r.actions)
        assertEquals(listOf(Miss(monday, MissKind.SESSION_SKIPPED)), modes.stored.value!!.misses)
        val program = platform.training.activeProgram.first()!!
        assertEquals(monday.plusDays(2), program.extras.single().date) // Wednesday
        assertTrue(program.extras.single().maxMinutes <= 20)
        val kinds = insights.logged.map { it.first }
        assertEquals(listOf(InsightEventDto.MISS, InsightEventDto.SESSION_SKIPPED, InsightEventDto.STRIKE, InsightEventDto.MAKEUP_ADDED), kinds)
        // The make-up shows on Wednesday's plan.
        assertEquals(1, platform.training.today(monday.plusDays(2)).first()!!.extras.size)
        // Run again the same day: nothing evaluated twice.
        assertTrue(enforcer(modes).run(tuesday).days.isEmpty())
        assertEquals(monday, modes.evaluated)
    }

    @Test fun anUnwellDayIsNeverAMissAndGetsNoMakeUp() = runBlocking {
        platform.training.activeProgram.first()
        platform.checkIns.save(CheckIn(monday, null, null, null, feeling = CheckIn.FEEL_UNWELL))
        val modes = FakeModes(commander())
        val r = enforcer(modes).run(tuesday)
        assertTrue(r.actions.isEmpty())
        assertTrue(modes.stored.value!!.misses.isEmpty())
        assertTrue(platform.training.activeProgram.first()!!.extras.isEmpty())
    }

    @Test fun missingMealPhotosAndTheSessionPausesCommander() = runBlocking {
        platform.training.activeProgram.first()
        meals = emptyMap()
        val modes = FakeModes(commander())
        val r = enforcer(modes, screen = 200).run(tuesday)
        // Session + three meals + screen time over 180: strike, strike, warning, pause, then nothing while paused.
        assertEquals(listOf(MissAction.STRIKE, MissAction.STRIKE, MissAction.WARNING, MissAction.PAUSE, MissAction.NONE), r.actions)
        assertTrue(modes.stored.value!!.paused)
        assertEquals(0, r.makeups) // a pause stops make-ups
        assertTrue(InsightEventDto.SCREEN_TIME in insights.logged.map { it.first })
        assertEquals(ModeCard.Paused(false, tuesday.plusDays(3)), modeCard(modes.stored.value!!, true, tuesday))
    }

    @Test fun partnerMovesTheMissedSessionWithinThreeDaysAndCountsNoStrike() = runBlocking {
        platform.training.activeProgram.first()
        val modes = FakeModes(changeMode(null, CoachMode.PARTNER, monday.minusDays(7)))
        val r = enforcer(modes).run(tuesday)
        assertEquals(listOf(MissAction.NONE), r.actions)
        assertEquals(1, r.rescheduled)
        val program = platform.training.activeProgram.first()!!
        assertEquals(tuesday, program.overrides.single().date)
        assertEquals(program.sessionOn(monday)!!.id, program.sessionOn(tuesday)!!.id)
        assertNull(modeCard(modes.stored.value!!, true, tuesday))
    }

    @Test fun guideReplansQuietly() = runBlocking {
        platform.training.activeProgram.first()
        val modes = FakeModes(changeMode(null, CoachMode.GUIDE, monday.minusDays(7)))
        val r = enforcer(modes).run(tuesday)
        assertEquals(listOf(MissAction.NONE), r.actions)
        assertEquals(0, r.makeups + r.rescheduled)
        assertEquals(ModeCard.Offer, modeCard(FakeModes(null).current(), false, tuesday))
    }

    @Test fun mealEvidenceTakesTheBestOfTheLogAndTheProofs() {
        fun proof(meal: String, judged: Boolean, verdict: String, c: Double) =
            ProofRecord("p$meal$verdict$c", monday, meal, ProofRequest.MEAL, judged, verdict, c, null, null, Instant.EPOCH)
        val e = mealEvidence(
            logs = listOf(MealLog("breakfast", photo = false), MealLog("dinner", photo = false)),
            proofs = listOf(
                proof("breakfast", false, ProofResponse.UNCLEAR, 0.0),
                proof("lunch", true, ProofResponse.NOT_FOOD, 0.6),
                proof("dinner", true, ProofResponse.NOT_FOOD, 0.9),
            ),
        )
        assertEquals(MealEvidence.PHOTO_UNJUDGED, e["breakfast"])
        assertEquals(MealEvidence.PHOTO_UNCLEAR, e["lunch"]) // low confidence: allowed this time
        assertEquals(MealEvidence.TEXT, e["dinner"]) // words beat a not-food photo
        assertEquals(MealEvidence.NONE, mealEvidence(emptyList(), emptyList())["lunch"])
    }

    @Test fun todaysCardFollowsTheStrikes() {
        val s = commander()
        assertNull(modeCard(s, true, tuesday))
        val one = s.copy(misses = listOf(Miss(monday, MissKind.SESSION_SKIPPED)))
        assertEquals(ModeCard.Strike(1, 4), modeCard(one, true, tuesday))
        val three = one.copy(misses = one.misses + Miss(monday, MissKind.MEAL_UNLOGGED, "lunch") + Miss(tuesday, MissKind.MEAL_UNLOGGED, "lunch"))
        assertEquals(ModeCard.Warning, modeCard(three, true, tuesday))
    }

    @Test fun theDayTheModeIsChosenIsNeverEvaluated() = runBlocking {
        platform.training.activeProgram.first()
        meals = emptyMap()
        val modes = FakeModes(changeMode(null, CoachMode.COMMANDER, monday))
        val r = enforcer(modes).run(tuesday)
        assertEquals(listOf(monday), r.days)
        assertTrue(r.actions.isEmpty())
        assertTrue(modes.stored.value!!.misses.isEmpty())
        assertEquals(monday, modes.evaluated)
    }

    @Test fun anyWorkoutWithSetsThatDayCountsWhateverItsSessionId() = runBlocking {
        platform.training.activeProgram.first()
        val planned = platform.training.today(monday).first()!!.session!!
        // A recovery variant (another id) started Monday 09:00 with one set logged.
        val uid = platform.training.startSession(planned.copy(id = planned.id + "_recovery"), planned.where)
        platform.training.logSet(uid, WorkoutSetRow("set00001", uid, planned.items[0].exerciseId, 0, 10, null, null, null))
        val modes = FakeModes(commander())
        val r = enforcer(modes).run(tuesday)
        assertTrue(r.actions.isEmpty())
        // Started but nothing logged is still a skip.
        val other = TestCoach.platform()
        other.training.activeProgram.first()
        other.training.startSession(planned, planned.where)
        val m2 = FakeModes(commander())
        val r2 = ModeEnforcer(m2, other.training, other.checkIns, insights, meals = { meals }, screenMinutes = { null }, clock = clock).run(tuesday)
        assertEquals(listOf(MissAction.STRIKE), r2.actions)
    }

    private fun treadmillRecorder(training: TrainingStore) = dev.avijit.orbithealth.treadmill.AppSessionRecorder(
        training, insights,
        object : dev.avijit.orbithealth.treadmill.CardioSummaryStore {
            override suspend fun save(summary: dev.avijit.orbithealth.treadmill.CardioSummary) = Unit
            override suspend fun get(sessionUid: String) = null
        },
        clock, zone = { ZoneOffset.UTC },
    )
    private val walked = dev.avijit.orbithealth.ftms.SessionTotals(
        1800, dev.avijit.orbithealth.ftms.Source.INTEGRATED, 1000.0, dev.avijit.orbithealth.ftms.Source.INTEGRATED, 1500,
        dev.avijit.orbithealth.ftms.Source.ESTIMATED, null, null, null, 2.0, 2.0,
    )

    @Test fun aDeskWalkIsActivityNotTheDaysSession() = runBlocking {
        platform.training.activeProgram.first()
        val rec = treadmillRecorder(platform.training)
        val desk = dev.avijit.orbithealth.treadmill.TreadmillMode.Desk(2.0)
        rec.finished(rec.started(desk), desk, walked, dev.avijit.orbithealth.treadmill.EndReason.USER_STOP)
        val row = platform.training.recentSessions.first().single()
        assertEquals(DESK_WALK_SESSION_ID, row.sessionId)
        assertTrue(!countsAsTraining(row))
        val r = enforcer(FakeModes(commander())).run(tuesday)
        assertEquals("a desk walk doesn't excuse Monday's session", listOf(MissAction.STRIKE), r.actions)
    }

    @Test fun aGuidedWalkDoesTodaysSessionForTodayButADeskWalkNever() {
        fun row(id: String?) = WorkoutSessionRow("u", id, "x", dev.avijit.orbithealth.coach.engine.Where.HOME, Instant.EPOCH, Instant.EPOCH, null)
        assertTrue(doesSession(row("s1"), "s1"))
        assertTrue(doesSession(row("treadmill:pyramid_24"), "s1"))
        assertFalse(doesSession(row(DESK_WALK_SESSION_ID), "s1"))
        assertFalse(doesSession(row("s2"), "s1"))
        assertFalse(doesSession(row(null), "s1"))
    }

    @Test fun aGuidedTreadmillWalkCountsAsTheDaysSession() = runBlocking {
        platform.training.activeProgram.first()
        val rec = treadmillRecorder(platform.training)
        val guided = dev.avijit.orbithealth.treadmill.TreadmillMode.Guided(
            dev.avijit.orbithealth.content.CardioProgramme("steady_walk_20", "Steady walk", "treadmill", listOf(dev.avijit.orbithealth.content.CardioSegment(1200, 4.0, "Steady")), 20),
        )
        rec.finished(rec.started(guided), guided, walked, dev.avijit.orbithealth.treadmill.EndReason.USER_STOP)
        assertTrue(countsAsTraining(platform.training.recentSessions.first().single()))
        val r = enforcer(FakeModes(commander())).run(tuesday)
        assertTrue(r.actions.isEmpty())
    }

    @Test fun theDailyCheckStepsAnIneligibleCommanderDown() = runBlocking {
        platform.training.activeProgram.first()
        val modes = FakeModes(commander())
        modes.elig.value = Eligibility(30, 18.2, false, false) // the latest weigh-in moved the BMI under 18.5
        enforcer(modes).run(tuesday)
        assertEquals(CoachMode.PARTNER, modes.stored.value!!.mode)
        val e = insights.logged.first { it.first == InsightEventDto.MODE_CHANGED }
        assertEquals("user", e.second["reason"])
    }
}

class MakeupBlockTest {
    private val monday = TestCoach.monday

    @Test fun todayHidesTheMakeUpWhenUnwellInPainOrVerySore() = runBlocking {
        val platform = TestCoach.platform()
        var program = platform.training.activeProgram.first()!!
        val wed = monday.plusDays(2)
        program = dev.avijit.orbithealth.coach.engine.makeupFor(program, program.sessionOn(monday)!!.id, monday, monday.plusDays(1), blocked = false)!!
        platform.training.saveProgram(program)
        val plan = platform.training.today(wed).first()!!
        fun shown(c: CheckIn?) = dev.avijit.orbithealth.ui.today.CoachBriefing.timeline(emptyList(), plan, null, TestCoach.pack, false, c).count { it.title.startsWith("Make-up") }
        assertEquals(1, shown(null))
        assertEquals(1, shown(CheckIn(wed, null, 5, null)))
        assertEquals(0, shown(CheckIn(wed, null, 8, null)))
        assertEquals(0, shown(CheckIn(wed, null, null, null, pain = true)))
        assertEquals(0, shown(CheckIn(wed, null, null, null, feeling = CheckIn.FEEL_UNWELL)))
    }

    @Test fun verySoreTheMissedDayAddsNoMakeUp() = runBlocking {
        val platform = TestCoach.platform()
        platform.training.activeProgram.first()
        val insights = WellbeingTest.FakeInsights()
        val w = Wellbeing(platform.checkIns, insights, TestCoach.clock)
        w.soreness(8, monday)
        assertEquals(8, platform.checkIns.forDate(monday).first()!!.soreness)
        val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.COMMANDER, monday.minusDays(7)))
        val r = ModeEnforcer(
            modes, platform.training, platform.checkIns, insights, meals = { MAIN_MEALS.associateWith { MealEvidence.PHOTO_FOOD } },
            screenMinutes = { null }, clock = Clock.fixed(Instant.parse("2026-11-24T00:15:00Z"), ZoneOffset.UTC),
        ).run(monday.plusDays(1))
        assertEquals(listOf(MissAction.STRIKE), r.actions) // soreness doesn't excuse the miss, it only blocks the make-up
        assertEquals(0, r.makeups)
        w.soreness(8, monday) // the same chip again clears it
        assertEquals(null, platform.checkIns.forDate(monday).first()!!.soreness)
    }
}
