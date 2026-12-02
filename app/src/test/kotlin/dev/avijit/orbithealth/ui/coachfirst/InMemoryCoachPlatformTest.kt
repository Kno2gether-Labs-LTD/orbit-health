package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.coach.engine.AddRestDay
import dev.avijit.orbithealth.coach.engine.ReplaceExercise
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.WorkoutSetRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InMemoryCoachPlatformTest {
    @Test fun buildsAProgrammeFromThePackOnFirstUseWithTodaysSession() = runTest {
        val p = TestCoach.platform()
        val program = p.training.activeProgram.first()
        assertNotNull(program)
        assertEquals(TestCoach.monday, program!!.startDate)
        val today = p.training.today(TestCoach.monday).first()
        assertNotNull("Monday is a training day", today?.session)
        assertTrue(program.sessions.flatMap { it.items }.all { TestCoach.pack.exercise(it.exerciseId) != null })
    }

    @Test fun smallChangesApplyByThemselvesAndBigOnesWaitThenUndo() = runTest {
        val p = TestCoach.platform()
        val program = p.training.activeProgram.first()!!
        val rest = p.propose(AddRestDay("r1", "Rest on Wednesday", TestCoach.monday.plusDays(2)))
        assertEquals(ProposalStatus.APPLIED, rest.status)
        assertNull(p.training.activeProgram.first()!!.sessionOn(TestCoach.monday.plusDays(2)))

        val s = program.sessions.first()
        val from = s.items.first().exerciseId
        val to = TestCoach.pack.exercises.first { it.pattern == TestCoach.pack.exercise(from)!!.pattern && it.id != from }.id
        val big = p.propose(ReplaceExercise("x1", "Swap $from for $to", s.id, from, to))
        assertTrue(big.big)
        assertEquals(listOf("x1"), p.proposals.pending.first().map { it.id })
        p.proposals.accept("x1").getOrThrow()
        assertEquals(to, p.training.activeProgram.first()!!.session(s.id)!!.items.first().exerciseId)
        p.proposals.undo("x1").getOrThrow()
        assertEquals(from, p.training.activeProgram.first()!!.session(s.id)!!.items.first().exerciseId)
        assertEquals(ProposalStatus.UNDONE, p.proposals.recent.first().first { it.id == "x1" }.status)
    }

    @Test fun setsAreLoggedAndTheSessionFinishes() = runTest {
        val p = TestCoach.platform()
        val session = p.training.today(TestCoach.monday).first()!!.session!!
        val uid = p.training.startSession(session, session.where)
        p.training.logSet(uid, WorkoutSetRow("a", uid, session.items[0].exerciseId, 0, 10, 20.0, 8, null))
        p.training.finishSession(uid, "solid")
        assertEquals(1, p.training.setsFor(uid).first().size)
        assertEquals("solid", p.training.recentSessions.first().single().feeling)
        assertEquals(1, p.training.history(session.items[0].exerciseId).first().size)
    }
}
