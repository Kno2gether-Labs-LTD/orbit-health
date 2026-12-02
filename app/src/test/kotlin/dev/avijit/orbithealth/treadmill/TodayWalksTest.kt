package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.coach.engine.AddTreadmillSession
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.TreadmillPlan
import dev.avijit.orbithealth.coach.engine.TreadmillReason
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.StoredProposal
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayWalksTest {
    private val today = LocalDate.of(2026, 11, 25)
    private fun walk(id: String) = CardioProgramme(id, id.replace('_', ' '), "treadmill", listOf(CardioSegment(600, 3.0, "Walk")), 10)
    private val programmes = listOf(walk("pyramid_24"), walk("steady_walk_20"))
    private fun stored(p: AddTreadmillSession, status: ProposalStatus) = StoredProposal(p.id, p, true, status, Instant.EPOCH, "brain")
    private val engine = TreadmillPlan(walk("steady_walk_20"), Place("home", "Home", PlaceKind.HOME, setOf("treadmill")), TreadmillReason.CARDIO_DAY)

    @Test fun anAcceptedCoachWalkComesFirst() {
        val recent = listOf(
            stored(AddTreadmillSession("a", "x", today, "pyramid_24"), ProposalStatus.APPLIED),
            stored(AddTreadmillSession("b", "x", today, "steady_walk_20"), ProposalStatus.UNDONE),
        )
        val w = TodayWalks.pick(today, recent, programmes, engine)!!
        assertEquals("pyramid_24", w.programme.id)
        assertTrue(w.planned)
    }

    @Test fun undoneDeclinedOtherDaysAndUnknownProgrammesAreIgnored() {
        val recent = listOf(
            stored(AddTreadmillSession("a", "x", today, "pyramid_24"), ProposalStatus.UNDONE),
            stored(AddTreadmillSession("b", "x", today, "pyramid_24"), ProposalStatus.PENDING),
            stored(AddTreadmillSession("c", "x", today.plusDays(1), "pyramid_24"), ProposalStatus.APPLIED),
            stored(AddTreadmillSession("d", "x", today, "gone_walk"), ProposalStatus.APPLIED),
        )
        val w = TodayWalks.pick(today, recent, programmes, engine)!!
        assertEquals("steady_walk_20", w.programme.id)
        assertEquals(false, w.planned)
        assertNull(TodayWalks.pick(today, recent, programmes, null))
    }
}
