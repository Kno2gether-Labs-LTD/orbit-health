package dev.avijit.orbithealth.cycle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PregnancyDatesTest {
    private val today = d("2026-11-30")

    @Test fun `due date from the last period`() {
        assertEquals(d("2026-10-08"), dueFromLmp(d("2026-01-01")))
        assertEquals(d("2026-10-12"), dueFromLmp(d("2026-01-01"), 32))
        assertEquals(d("2026-10-01"), dueFromLmp(d("2026-01-01"), 21))
    }

    @Test fun `usual length must be 21 to 35`() {
        assertEquals(d("2026-10-15"), dueFromLmp(d("2026-01-01"), 35))
        for (length in listOf(20, 36, 0, -1, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { dueFromLmp(d("2026-01-01"), length) }
        }
    }

    @Test fun `week and day from the due date`() {
        assertEquals(Gestation(40, 0, pastDue = false), gestation(today, today))
        assertEquals(Gestation(40, 1, pastDue = true), gestation(today.minusDays(1), today))
        assertEquals(Gestation(0, 0, pastDue = false), gestation(today.plusDays(280), today))
        assertEquals(Gestation(39, 6, pastDue = false), gestation(today.plusDays(1), today))
        assertEquals(Gestation(43, 0, pastDue = true), gestation(today.minusDays(21), today))
    }

    @Test fun `due dates out of range are not valid`() {
        for (due in listOf(today.minusDays(21), today, today.plusDays(280))) assertTrue(isValidDue(due, today))
        val invalid = listOf(today.minusDays(22), today.plusDays(281), java.time.LocalDate.MIN, java.time.LocalDate.MAX)
        for (due in invalid) {
            assertFalse(isValidDue(due, today))
            assertNull(gestation(due, today))
        }
    }
}
