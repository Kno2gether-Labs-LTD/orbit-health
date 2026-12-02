package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.sync.InsightEventDto
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WellbeingTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-23T08:00:00Z"), ZoneOffset.UTC)
    private val today = LocalDate.of(2026, 11, 23)

    private class FakeCheckIns : CheckInStore {
        val all = MutableStateFlow<Map<LocalDate, CheckIn>>(emptyMap())
        override fun forDate(date: LocalDate): Flow<CheckIn?> = all.map { it[date] }
        override suspend fun save(checkIn: CheckIn) { all.value = all.value + (checkIn.date to checkIn) }
    }

    class FakeInsights : InsightLog {
        val logged = mutableListOf<Pair<String, Map<String, Any?>>>()
        override val events: Flow<List<InsightEvent>> = MutableStateFlow(emptyList())
        override suspend fun log(kind: String, attrs: Map<String, Any?>) { logged += kind to attrs }
    }

    private val checkIns = FakeCheckIns()
    private val insights = FakeInsights()
    private val w = Wellbeing(checkIns, insights, clock)

    @Test fun anEveningCheckInGreatNeverClearsPainOrUnwellSetEarlier() = runBlocking {
        // Pain from Today's toggle (feel with the old feeling and pain on).
        w.feel(null, pain = true)
        assertTrue(checkIns.all.value.getValue(today).unwell)
        // The 21:00 moment: "Great".
        val unwell = w.checkIn(CheckIn.FEEL_GREAT, pain = false)
        val c = checkIns.all.value.getValue(today)
        assertTrue("pain kept", c.pain)
        assertTrue("still excused", c.unwell && unwell)
        // Unwell (not pain) is kept too.
        val other = today.plusDays(1)
        w.feel(CheckIn.FEEL_UNWELL, pain = false, date = other)
        w.checkIn(CheckIn.FEEL_OK, pain = false, date = other)
        assertEquals(CheckIn.FEEL_UNWELL, checkIns.all.value.getValue(other).feeling)
        // A fresh day takes the answer as given.
        val fresh = today.plusDays(2)
        assertFalse(w.checkIn(CheckIn.FEEL_GREAT, pain = false, date = fresh))
        assertEquals(CheckIn.FEEL_GREAT, checkIns.all.value.getValue(fresh).feeling)
    }

    @Test fun stopForTodayMarksTheDayUnwellAndKeepsTheMood() = runBlocking {
        checkIns.save(CheckIn(today, "good", 2, null))
        w.stopForToday()
        val c = checkIns.all.value.getValue(today)
        assertTrue(c.unwell)
        assertEquals("good", c.mood)
        assertEquals(2, c.soreness)
        assertEquals(listOf(InsightEventDto.UNWELL), insights.logged.map { it.first })
        w.stopForToday() // once is enough
        assertEquals(1, insights.logged.size)
    }

    @Test fun feelingOkIsACheckInAndPainIsUnwell() = runBlocking {
        assertFalse(w.feel(CheckIn.FEEL_OK, pain = false))
        assertEquals(listOf(InsightEventDto.CHECK_IN), insights.logged.map { it.first })
        assertTrue(w.feel(CheckIn.FEEL_OK, pain = true))
        assertEquals(listOf(InsightEventDto.CHECK_IN, InsightEventDto.CHECK_IN, InsightEventDto.UNWELL), insights.logged.map { it.first })
        assertTrue(w.feel(CheckIn.FEEL_UNWELL, pain = false))
        assertEquals(CheckIn.FEEL_UNWELL, checkIns.all.value.getValue(today).feeling)
    }

    @Test fun todayFollowsTheZoneNotTheClocksZone() = runBlocking {
        // 23:30 UTC on Monday is already Tuesday in Tokyo.
        val utc = Clock.fixed(Instant.parse("2026-11-23T23:30:00Z"), ZoneOffset.UTC)
        val w = Wellbeing(checkIns, insights, utc, zone = { java.time.ZoneId.of("Asia/Tokyo") })
        w.stopForToday()
        assertTrue(checkIns.all.value.getValue(today.plusDays(1)).unwell)
    }
}
