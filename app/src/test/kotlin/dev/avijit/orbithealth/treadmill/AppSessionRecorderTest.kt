package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.SetLog
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.platform.InsightEvent
import dev.avijit.orbithealth.coach.platform.InsightLog
import dev.avijit.orbithealth.coach.platform.TrainingStore
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.coach.platform.WorkoutSetRow
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import dev.avijit.orbithealth.ftms.SessionTotals
import dev.avijit.orbithealth.ftms.Source
import dev.avijit.orbithealth.sync.InsightEventDto
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSessionRecorderTest {
    private class Training : TrainingStore {
        val starts = mutableListOf<Pair<SessionPlan, Where>>()
        val sets = mutableListOf<WorkoutSetRow>()
        val finished = mutableListOf<String>()
        override val care get() = error("not used")
        override val activeProgram: Flow<Program?> = emptyFlow()
        override fun today(date: LocalDate): Flow<TodayPlan?> = emptyFlow()
        override val recentSessions: Flow<List<WorkoutSessionRow>> = emptyFlow()
        override suspend fun saveProgram(program: Program) = error("not used")
        override suspend fun buildProgram(): Program = error("not used")
        override suspend fun startSession(plan: SessionPlan, where: Where): String { starts += plan to where; return "uid-${starts.size}" }
        override suspend fun logSet(sessionUid: String, set: WorkoutSetRow) { sets += set }
        override suspend fun finishSession(sessionUid: String, feeling: String?) { finished += sessionUid }
        override fun setsFor(sessionUid: String): Flow<List<WorkoutSetRow>> = emptyFlow()
        override fun history(exerciseId: String): Flow<List<SetLog>> = emptyFlow()
        override suspend fun nextLoad(sessionId: String, exerciseId: String): Double? = null
    }

    private class Insights : InsightLog {
        val logged = mutableListOf<Pair<String, Map<String, Any?>>>()
        override val events: Flow<List<InsightEvent>> = MutableStateFlow(emptyList())
        override suspend fun log(kind: String, attrs: Map<String, Any?>) { logged += kind to attrs }
    }

    private class Summaries : CardioSummaryStore {
        val saved = mutableMapOf<String, CardioSummary>()
        override suspend fun save(summary: CardioSummary) { saved[summary.sessionUid] = summary }
        override suspend fun get(sessionUid: String) = saved[sessionUid]
        val open = mutableMapOf<String, CardioSummary>()
        override suspend fun saveOpen(summary: CardioSummary) { open[summary.sessionUid] = summary }
        override suspend fun openSessions() = open.values.toList()
        override suspend fun clearOpen(sessionUid: String) { open.remove(sessionUid) }
    }

    private val training = Training()
    private val insights = Insights()
    private val summaries = Summaries()
    // Sunday 22 Nov 2026, noon UTC.
    private val clock = java.time.Clock.fixed(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)
    private val recorder = AppSessionRecorder(training, insights, summaries, clock, zone = { ZoneOffset.UTC })

    private val totals = SessionTotals(
        elapsedSec = 1830, elapsedSource = Source.INTEGRATED, distanceM = 1234.6, distanceSource = Source.INTEGRATED,
        steps = 2210, stepsSource = Source.ESTIMATED, kcal = 101.4, kcalSource = Source.ESTIMATED, activeKcal = 70.2,
        speedKmh = 2.5, maxSpeedKmh = 3.0,
    )

    @Test fun deskWalkIsSavedAsAHomeSessionNamedDeskWalk() = runTest {
        val uid = recorder.started(TreadmillMode.Desk(2.0))
        val (plan, where) = training.starts.single()
        assertEquals("Desk walk", plan.name)
        assertEquals(AppSessionRecorder.DESK_PLAN_ID, plan.id)
        assertEquals(Where.HOME, where)
        assertEquals(Where.HOME, plan.where)
        assertEquals(7, plan.dayOfWeek)
        assertTrue(plan.items.isEmpty())
        assertTrue("a desk walk is not a workout: no session events", insights.logged.isEmpty())
        assertTrue("open until finished", uid in summaries.open)

        recorder.finished(uid, TreadmillMode.Desk(2.0), totals, EndReason.USER_STOP)
        val set = training.sets.single()
        assertEquals(AppSessionRecorder.EXERCISE_ID, set.exerciseId)
        assertEquals(1830, set.durationSec)
        assertEquals(0, set.reps)
        assertNull(set.loadKg)
        assertEquals("1.23 km · 2,210 steps (est.) · 101 kcal (est.)", set.note)
        assertEquals(listOf(uid), training.finished)
        assertTrue(insights.logged.isEmpty())
        assertTrue(summaries.open.isEmpty())
        val sum = summaries.saved.getValue(uid)
        assertEquals(1235, sum.distanceM)
        assertEquals(2210, sum.steps)
        assertTrue(sum.stepsEstimated)
        assertTrue(sum.kcalEstimated)
        assertEquals("desk", sum.kind)
    }

    @Test fun aProgrammeIsSavedUnderItsName() = runTest {
        val p = CardioProgramme("pyramid_24", "Pyramid", "treadmill", listOf(CardioSegment(1440, 3.0, "Walk")), 24)
        val uid = recorder.started(TreadmillMode.Guided(p))
        assertEquals("Pyramid", training.starts.single().first.name)
        assertEquals(InsightEventDto.SESSION_STARTED, insights.logged.single().first)
        assertEquals("treadmill:pyramid_24", training.starts.single().first.id)
        recorder.finished(uid, TreadmillMode.Guided(p), totals.copy(stepsSource = Source.MACHINE, kcal = null, kcalSource = null, activeKcal = null), EndReason.SAFETY_KEY)
        assertEquals("1.23 km · 2,210 steps", training.sets.single().note)
        val (kind, attrs) = insights.logged.last()
        assertEquals(InsightEventDto.SESSION_FINISHED, kind)
        assertEquals(31, attrs["minutes"])
        assertEquals("safety_key", attrs["reason"])
        assertEquals("ids, kinds and counts only", setOf("sessionId", "machine", "minutes", "reason"), attrs.keys)
        val sum = summaries.saved.getValue(uid)
        assertEquals("pyramid_24", sum.programmeId)
        assertEquals("safety_key", sum.reason)
        assertNull(sum.kcal)
    }

    @Test fun summariesRoundTripAndKeepTheNewest() {
        val many = (1..(CardioSummaryCodec.KEEP + 5)).map { CardioSummary("u$it", "desk", null, 100, false, 10, true, null, false, 60, 2.0, 2.0, "user_stop", it.toLong()) }
        var text: String? = null
        for (s in many) text = CardioSummaryCodec.put(text, s)
        val all = CardioSummaryCodec.decode(text)
        assertEquals(CardioSummaryCodec.KEEP, all.size)
        assertNull(all["u1"])
        assertEquals(many.last(), all["u${many.size}"])
        assertTrue(CardioSummaryCodec.decode("not json").isEmpty())
    }

    @Test fun aWalkTheAppNeverFinishedIsClosedFromItsCheckpointAtLaunch() = runTest {
        val p = CardioProgramme("pyramid_24", "Pyramid", "treadmill", listOf(CardioSegment(1440, 3.0, "Walk")), 24)
        val uid = recorder.started(TreadmillMode.Guided(p))
        recorder.checkpoint(uid, TreadmillMode.Guided(p), totals)
        // The app dies here. At the next launch:
        val fresh = AppSessionRecorder(training, insights, summaries, clock, zone = { ZoneOffset.UTC })
        assertEquals(listOf(uid), fresh.recoverOrphans())
        assertEquals(listOf(uid), training.finished)
        assertEquals(1830, training.sets.single().durationSec)
        assertEquals("interrupted", summaries.saved.getValue(uid).reason)
        assertEquals(1235, summaries.saved.getValue(uid).distanceM)
        assertTrue(summaries.open.isEmpty())
        assertTrue("nothing left to close", fresh.recoverOrphans().isEmpty())
    }

    @Test fun aCheckpointRacingTheFinishNeverReopensTheWalk() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : CardioSummaryStore by summaries {
            override suspend fun saveOpen(summary: CardioSummary) { if (summary.elapsedSec > 0) gate.await(); summaries.saveOpen(summary) }
        }
        val rec = AppSessionRecorder(training, insights, slow, clock, zone = { ZoneOffset.UTC })
        val desk = TreadmillMode.Desk(2.0)
        val uid = rec.started(desk)
        val cp = launch { rec.checkpoint(uid, desk, totals) }
        val fin = launch { rec.finished(uid, desk, totals, EndReason.USER_STOP) }
        testScheduler.runCurrent()
        gate.complete(Unit)
        cp.join(); fin.join()
        assertTrue("finished leaves nothing open", summaries.open.isEmpty())
        rec.checkpoint(uid, desk, totals)
        assertTrue("a late checkpoint is ignored", summaries.open.isEmpty())
        rec.finished(uid, desk, totals, EndReason.USER_STOP)
        assertEquals("finishing twice saves once", 1, training.sets.size)
    }

    @Test fun theWalkIsSavedBeforeItsCheckpointIsCleared() = runTest {
        val order = mutableListOf<String>()
        val watching = object : CardioSummaryStore by summaries {
            override suspend fun save(summary: CardioSummary) { order += "save"; summaries.save(summary) }
            override suspend fun clearOpen(sessionUid: String) { order += "clear"; summaries.clearOpen(sessionUid) }
        }
        val rec = AppSessionRecorder(training, insights, watching, clock, zone = { ZoneOffset.UTC })
        val uid = rec.started(TreadmillMode.Desk(2.0))
        rec.finished(uid, TreadmillMode.Desk(2.0), totals, EndReason.USER_STOP)
        assertEquals(listOf("save", "clear"), order)
    }

    @Test fun aWalkSavedJustBeforeACrashIsNotSavedTwice() = runTest {
        val uid = recorder.started(TreadmillMode.Desk(2.0))
        recorder.finished(uid, TreadmillMode.Desk(2.0), totals, EndReason.USER_STOP)
        // The app died between saving and clearing: the checkpoint is still there.
        summaries.saveOpen(summaries.saved.getValue(uid).copy(reason = "interrupted"))
        assertTrue(AppSessionRecorder(training, insights, summaries, clock, zone = { ZoneOffset.UTC }).recoverOrphans().isEmpty())
        assertEquals(1, training.sets.size)
        assertTrue(summaries.open.isEmpty())
        assertEquals("user_stop", summaries.saved.getValue(uid).reason)
    }
}
