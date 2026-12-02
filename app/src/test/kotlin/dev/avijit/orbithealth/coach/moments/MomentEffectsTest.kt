package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.engine.ChangeLoad
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.Proposal
import dev.avijit.orbithealth.coach.engine.SwapSession
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.platform.CoachSetup
import dev.avijit.orbithealth.coach.platform.FoodPrefs
import dev.avijit.orbithealth.coach.platform.PrecheckAnswer
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.MomentRequest as K
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Records what each reply changes. */
class FakeMomentActions : MomentActions {
    val places = listOf(Place("gym", "Gym", PlaceKind.GYM, setOf("barbell"), usualHour = 18, usualMinutes = 60), Place("home", "Home", PlaceKind.HOME, emptySet()))
    val prechecks = mutableListOf<PrecheckAnswer>()
    val suggested = mutableListOf<Proposal>()
    val applied = mutableListOf<Proposal>()
    var food = FoodPrefs()
    var setup = CoachSetup(Kit.NONE, Limits.NONE, Where.HOME, Gender.FEMALE, setOf(1, 3, 5), null, autoApplySmall = true, learnFromChats = true)
    var usualHour: Int? = null
    val facts = mutableListOf<Pair<String, String>>()
    val goals = mutableListOf<GoalKind>()
    val feelings = mutableListOf<Pair<String?, Boolean>>()
    val soreness = mutableListOf<Int>()
    val sessionFeelings = mutableListOf<Pair<String, String>>()
    var heaviest: Pair<String, Double>? = "back_squat" to 60.0
    val elsewhere = mutableListOf<String>()
    val logs = mutableListOf<Pair<String, Map<String, Any?>>>()
    val scopes = mutableListOf<String>()
    var scopeWorks = true

    override suspend fun places() = places
    override suspend fun lastAnswer(placeId: String): PrecheckAnswer? = if (placeId == "gym") PrecheckAnswer("gym", 45, setOf("barbell"), busy = true) else null
    override suspend fun savePrecheck(answer: PrecheckAnswer) { prechecks += answer }
    override suspend fun suggest(proposal: Proposal): String? { suggested += proposal; return proposal.id }
    var freeDay: LocalDate? = LocalDate.of(2026, 11, 24)
    val moved = mutableListOf<Pair<String, LocalDate>>()
    var movedTo: LocalDate? = LocalDate.of(2026, 11, 24)
    override suspend fun nextFreeDay(from: LocalDate) = freeDay
    override suspend fun moveSession(sessionId: String, from: LocalDate): LocalDate? { moved += sessionId to from; return movedTo }
    override suspend fun editFoodPrefs(change: (FoodPrefs) -> FoodPrefs) { food = change(food) }
    override suspend fun editSetup(change: (CoachSetup) -> CoachSetup) { setup = change(setup) }
    override suspend fun setUsualHour(hour: Int) { usualHour = hour }
    override suspend fun remember(text: String, kind: String) { facts += text to kind }
    override suspend fun addGoal(goal: GoalKind) { goals += goal }
    override suspend fun feel(feeling: String?, pain: Boolean): Boolean { feelings += feeling to pain; return feeling == "unwell" || pain }
    override suspend fun soreness(value: Int) { soreness += value }
    override suspend fun sessionFeeling(sessionUid: String, feeling: String) { sessionFeelings += sessionUid to feeling }
    override suspend fun heaviestLoad(sessionUid: String) = heaviest
    override suspend fun trainedElsewhere(sessionId: String) { elsewhere += sessionId }
    override suspend fun log(kind: String, attrs: Map<String, Any?>) { logs += kind to attrs }
    override suspend fun enableScope(scope: String): Boolean { scopes += scope; return scopeWorks }
}

class MomentEffectsTest {
    private val today = LocalDate.of(2026, 11, 23)
    private val a = FakeMomentActions()
    private val effects = MomentEffects(a)

    private fun moment(kind: String, topic: String? = null, facts: Map<String, String> = emptyMap(), step: String? = null) = CoachMoment(
        id = "m1", kind = kind, topic = topic, createdAt = 0, text = "", replies = emptyList(),
        key = MomentRules.key(kind, today, null, step), day = today.toString(), facts = facts, step = step,
    )

    private fun r(id: String) = MomentReply(id, id)
    private val morning = moment(K.MORNING_PLAN, facts = mapOf(MomentFacts.SESSION to "Lower body", MomentFacts.SESSION_ID to "lower", MomentFacts.PLACE_ID to "gym"))

    @Test fun morningPlanPlaceSavesTodaysPrecheckAnswerThere() = runTest {
        val o = effects.apply(morning, r("place:home"), today)
        assertEquals(PrecheckAnswer("home", 45, emptySet(), false), a.prechecks.single())
        assertEquals("Lower body will be shaped for Home.", o.outcome)
        // At a place with a last answer: its minutes and unticked kit, not "busy".
        effects.apply(morning, r("place:gym"), today)
        assertEquals(PrecheckAnswer("gym", 45, setOf("barbell"), false), a.prechecks.last())
    }

    @Test fun shortOnTimeShapesThirtyMinutes() = runTest {
        effects.apply(morning, r(MomentCopy.SHORT), today)
        assertEquals(30, a.prechecks.single().minutes)
        assertEquals("gym", a.prechecks.single().placeId)
    }

    @Test fun notTodayOffersAMoveToTheNextFreeDayCardThatStillNeedsATap() = runTest {
        val o = effects.apply(morning, r(MomentCopy.NOT_TODAY), today)
        val p = a.suggested.single() as SwapSession
        assertEquals(today, p.fromDate)
        assertEquals(LocalDate.of(2026, 11, 24), p.toDate) // a free day: the swap is a move
        assertEquals("Move Lower body to Tue", p.summary)
        assertTrue(a.applied.isEmpty())
        assertEquals(p.id, o.proposalId)
        assertEquals("Move it to Tue? Tap Accept on the card below.", o.outcome)
        // No free day within 3: no card (tonight's missed-session check offers the move).
        a.freeDay = null
        val none = effects.apply(morning.copy(key = "other"), r(MomentCopy.NOT_TODAY), today)
        assertEquals(1, a.suggested.size)
        assertNull(none.proposalId)
    }

    @Test fun getToKnowSavesFoodScheduleLimitsAndGoals() = runTest {
        effects.apply(moment(K.GET_TO_KNOW, "food"), r("food:vegetarian"), today)
        assertEquals(setOf("vegetarian"), a.food.rules)
        effects.applyText(moment(K.GET_TO_KNOW, "food"), "Fish curry")
        assertEquals("Fish curry", a.food.loved)

        val s = effects.apply(moment(K.GET_TO_KNOW, "schedule"), r("time:evening"), today)
        assertEquals("evening", a.setup.preferredTime)
        assertEquals(18, a.usualHour)
        assertEquals(MomentCopy.STEP_DAYS, s.followUp?.step)
        effects.apply(moment(K.GET_TO_KNOW, "schedule", step = MomentCopy.STEP_DAYS), r("days:246"), today)
        assertEquals(setOf(2, 4, 6), a.setup.trainingDays)

        effects.apply(moment(K.GET_TO_KNOW, "body"), r("limit:knees"), today)
        assertTrue(a.setup.limits.knees)
        effects.applyText(moment(K.GET_TO_KNOW, "body"), "Old shoulder injury")
        assertEquals("Old shoulder injury" to "limitation", a.facts.last())

        effects.apply(moment(K.GET_TO_KNOW, "goals"), r("goal:BUILD_MUSCLE"), today)
        assertEquals(listOf(GoalKind.BUILD_MUSCLE), a.goals)
        effects.applyText(moment(K.GET_TO_KNOW, "goals"), "Run a 10k")
        assertEquals("Run a 10k" to "goal", a.facts.last())
    }

    @Test fun mealCheckOpensTheRightPlaceOrLogsSkipped() = runTest {
        val m = moment(K.MEAL_CHECK, facts = mapOf(MomentFacts.MEAL to "lunch"))
        assertEquals(MomentOpen.SNAP_PLATE, effects.apply(m, r(MomentCopy.PHOTO), today).open)
        assertEquals(MomentOpen.PROOF, effects.apply(m, r(MomentCopy.PROOF), today).open)
        assertEquals(MomentOpen.MANUAL_ENTRY, effects.apply(m, r(MomentCopy.TYPE), today).open)
        val s = effects.apply(m, r(MomentCopy.SKIPPED), today)
        assertNull(s.open)
        assertEquals("Noted as skipped.", s.outcome)
    }

    @Test fun eveningCheckSavesMoodThenSorenessAndUnwellOpensTheSheet() = runTest {
        val first = effects.apply(moment(K.EVENING_CHECK), r("feel:ok"), today)
        assertEquals("ok" to false, a.feelings.single())
        assertEquals(MomentCopy.STEP_SORENESS, first.followUp?.step)
        effects.apply(moment(K.EVENING_CHECK, step = MomentCopy.STEP_SORENESS), r("sore:5"), today)
        assertEquals(listOf(5), a.soreness)
        assertEquals(MomentOpen.NOT_FEELING_RIGHT, effects.apply(moment(K.EVENING_CHECK), r("feel:unwell"), today).open)
        val pain = effects.apply(moment(K.EVENING_CHECK, step = MomentCopy.STEP_SORENESS), r(MomentCopy.PAIN), today)
        assertEquals(MomentOpen.NOT_FEELING_RIGHT, pain.open)
        assertEquals(null to true, a.feelings.last())
    }

    @Test fun postWorkoutSavesTheFeelingAndBrutalSuggestsALighterLoad() = runTest {
        val m = moment(K.POST_WORKOUT, facts = mapOf(MomentFacts.SESSION_UID to "s1", MomentFacts.SESSION to "Lower body"))
        effects.apply(m, r("feel:solid"), today)
        assertEquals("s1" to "solid", a.sessionFeelings.single())
        assertTrue(a.suggested.isEmpty())
        val o = effects.apply(m, r("feel:brutal"), today)
        val p = a.suggested.single() as ChangeLoad
        assertEquals("back_squat", p.exerciseId)
        assertEquals(55.0, p.loadKg, 0.0) // 54 rounded to 2.5
        assertTrue("a tap is still needed", a.applied.isEmpty())
        assertEquals(p.id, o.proposalId)
    }

    @Test fun missedSessionMovesSkipsOrMarksDoneElsewhere() = runTest {
        val m = moment(K.MISSED_SESSION, facts = mapOf(MomentFacts.SESSION_ID to "lower", MomentFacts.SESSION to "Lower body", MomentFacts.MODE to "PARTNER"))
        val o = effects.apply(m, r(MomentCopy.MOVE), today)
        assertEquals(listOf("lower" to today), a.moved)
        assertEquals("Moved to Tue.", o.outcome)
        a.movedTo = null
        assertEquals("That couldn't be moved. Your plan is as it was.", effects.apply(m, r(MomentCopy.MOVE), today).outcome)
        val skip = effects.apply(m, r(MomentCopy.SKIP), today)
        assertEquals(InsightEventDto.SESSION_SKIPPED to mapOf<String, Any?>("source" to "moment", "sessionId" to "lower"), a.logs.last())
        assertEquals("Skipped for this week.", skip.outcome)
        val commander = m.copy(facts = m.facts + (MomentFacts.MODE to "COMMANDER"))
        assertEquals("Noted. It counts as a miss this week.", effects.apply(commander, r(MomentCopy.SKIP), today).outcome)
        effects.apply(m, r(MomentCopy.ELSEWHERE), today)
        assertEquals(listOf("lower"), a.elsewhere)
        assertEquals(InsightEventDto.OFF_PLAN, a.logs.last().first)
    }

    @Test fun weeklyReviewOpensThePlanAndPermissionAskPatchesJustThatScope() = runTest {
        assertEquals(MomentOpen.PLAN, effects.apply(moment(K.WEEKLY_REVIEW), r(MomentCopy.SEE_PLAN), today).open)
        effects.apply(moment(K.PERMISSION_ASK, facts = mapOf(MomentFacts.SCOPE to "nutrition")), r(MomentCopy.TURN_ON), today)
        assertEquals(listOf("nutrition"), a.scopes)
        effects.apply(moment(K.PERMISSION_ASK, facts = mapOf(MomentFacts.SCOPE to "training")), r(MomentCopy.NOT_NOW), today)
        assertEquals(listOf("nutrition"), a.scopes)
    }
}
