package dev.avijit.orbithealth.scale

import dev.avijit.orbithealth.scale.StoredAssignment.Decision.OWNER
import dev.avijit.orbithealth.scale.StoredAssignment.Decision.UNASSIGNED
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class StoredAssignmentTest {
    private val now = Instant.parse("2027-01-15T08:00:00Z")
    private fun daysAgo(d: Long) = now.minus(Duration.ofDays(d))

    /** Sam's last fortnight: about 71 kg, drifting down slowly. */
    private val sam = (14 downTo 1).map { d -> RawWeighIn(daysAgo(d.toLong()).plusSeconds(3600), 71.6 - (14 - d) * 0.05, 540) }

    @Test fun realCaptureStyleFourRecordsMinutesApartAreAllTheOwners() {
        // Shaped like a real offline batch: four records ~20 minutes ago, minutes apart, same slot, ±0.5 kg.
        val batch = listOf(1290L to 71.0, 1240L to 71.2, 1190L to 70.9, 1140L to 71.6).map { (ago, kg) -> now.minusSeconds(ago) to kg }
        assertEquals(List(4) { OWNER }, batch.map { (at, kg) -> StoredAssignment.decide(at, kg, sam, profileKg = null) })
    }

    @Test fun theSameFourRecordsFromSomeoneHeavierWaitForTheOwner() {
        val batch = listOf(86.4, 86.7, 86.1, 87.0).map { now.minusSeconds(1200) to it }
        assertEquals(List(4) { UNASSIGNED }, batch.map { (at, kg) -> StoredAssignment.decide(at, kg, sam, null) })
    }

    @Test fun mixedBatchSplits() {
        val decisions = listOf(70.8, 58.2, 73.4, 74.5, 68.4).map { StoredAssignment.decide(now.minusSeconds(600), it, sam, null) }
        // 70.8 fits; 58.2 no; 73.4 within 3 kg of ~71; 74.5 too far; 68.4 within 3 kg.
        assertEquals(listOf(OWNER, UNASSIGNED, OWNER, UNASSIGNED, OWNER), decisions)
    }

    @Test fun anOlderRecordFitsTheTrendAroundItsOwnTime() {
        // Sam lost 8 kg over two months; a record from 50 days ago matches the weight Sam had then, not today's.
        val history = (60 downTo 0).map { d -> RawWeighIn(daysAgo(d.toLong()), 79.0 - (60 - d) * (8.0 / 60), null) }
        val oldAt = daysAgo(50)
        assertEquals(OWNER, StoredAssignment.decide(oldAt, 78.0, history, null))
        assertEquals(UNASSIGNED, StoredAssignment.decide(now.minusSeconds(60), 78.0, history, null))
    }

    @Test fun withNoHistoryTheProfileWeightStandsIn() {
        assertEquals(OWNER, StoredAssignment.decide(now, 68.5, emptyList(), profileKg = 70.0))
        assertEquals(UNASSIGNED, StoredAssignment.decide(now, 74.0, emptyList(), profileKg = 70.0))
        assertEquals("nothing to compare with", UNASSIGNED, StoredAssignment.decide(now, 70.0, emptyList(), null))
    }

    @Test fun boundaryIsInclusive() {
        val h = listOf(RawWeighIn(daysAgo(1), 70.0, null))
        assertEquals(OWNER, StoredAssignment.decide(now, 73.0, h, null))
        assertEquals(OWNER, StoredAssignment.decide(now, 67.0, h, null))
        assertEquals(UNASSIGNED, StoredAssignment.decide(now, 73.1, h, null))
    }
}
