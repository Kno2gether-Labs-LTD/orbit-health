package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.coach.BatteryAlerts.RingAction
import dev.avijit.orbithealth.coach.BatteryAlerts.RingState
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryAlertsTest {
    private val zone = ZoneId.of("Europe/London")
    private val day = LocalDate.of(2026, 11, 20)
    private val bed = LocalTime.of(23, 15)
    private val quiet = bed to LocalTime.of(7, 0)
    private val fresh = RingState()

    private fun at(h: Int, m: Int = 0) = day.atTime(h, m).atZone(zone)

    private fun ring(pct: Int?, now: java.time.ZonedDateTime, state: RingState = fresh, readAgo: Duration = Duration.ofMinutes(5), enabled: Boolean = true) =
        BatteryAlerts.onRing(
            now, BatteryAlerts.RingSituation(true, pct, now.toInstant().minus(readAgo), true, null, true, true, 25, enabled, quiet, bed, true), state,
        )

    private fun low(pct: Int, near: Boolean) = RingAction.Notify(BatteryAlerts.RingMessage.Low(pct, near))

    @Test fun notifiesOncePerDischarge() {
        val (s1, a1) = ring(22, at(10))
        assertEquals(low(22, near = false), a1)
        assertTrue(s1.notified)
        // Lower still, same discharge: quiet.
        assertEquals(RingAction.None, ring(18, at(12), s1).second)
        // Charged a little (30%, not above 35): still not re-armed.
        val (s2, _) = ring(30, at(13), s1)
        assertTrue(s2.notified)
        assertEquals(RingAction.None, ring(20, at(14), s2).second)
        // Above threshold + 10: re-armed, so the next discharge alerts again.
        val (s3, _) = ring(36, at(15), s2)
        assertFalse(s3.notified)
        assertTrue(ring(24, at(16), s3).second is RingAction.Notify)
        assertEquals(RingAction.None, ring(26, at(16)).second)
        assertEquals(RingAction.None, ring(25, at(16), enabled = false).second)
    }

    @Test fun onlyFreshReadings() {
        assertEquals(RingAction.None, ring(10, at(10), readAgo = Duration.ofHours(6)).second)
        assertTrue(ring(10, at(10), readAgo = Duration.ofHours(5)).second is RingAction.Notify)
        assertEquals(RingAction.None, ring(null, at(10)).second)
        assertFalse(BatteryAlerts.ringLow(20, at(1).toInstant(), at(8).toInstant(), 25))
        assertTrue(BatteryAlerts.ringLow(20, at(7).toInstant(), at(8).toInstant(), 25))
    }

    @Test fun closeToBedtimeSaysSo() {
        val (_, a) = ring(22, at(21))
        assertEquals(low(22, near = true), a)
        assertEquals("Your ring is at 22% and bedtime is close · charge it now so tonight's sleep is recorded.", BatteryAlerts.ringMessage(22, true))
        assertEquals("Your ring is at 22% · charge it today so tonight's sleep is recorded.", BatteryAlerts.ringMessage(22, false))
        assertTrue(BatteryAlerts.nearBedtime(LocalTime.of(22, 30), LocalTime.of(0, 30)))
        assertFalse(BatteryAlerts.nearBedtime(LocalTime.of(19, 0), bed))
    }

    @Test fun quietHoursHoldTheRingAlertUntilTheyEnd() {
        val (held, a) = ring(20, at(23, 40))
        val due = day.plusDays(1).atTime(7, 0).atZone(zone)
        assertEquals(RingAction.Hold(due), a)
        assertTrue(held.held)
        assertFalse(held.notified)
        // Another low reading in the night doesn't stack.
        assertEquals(RingAction.None, ring(18, at(2).plusDays(1), held).second)
        // At 07:00 still linked and low, with a reading from the last hour: delivered as current.
        fun sit(pct: Int) = BatteryAlerts.RingSituation(true, pct, due.toInstant().minusSeconds(60), true, null, true, true, 25, true, quiet, bed, true)
        val (after, d) = BatteryAlerts.deliverHeld(due, sit(18), held)
        assertEquals(low(18, near = false), d)
        assertTrue(after.notified)
        assertFalse(after.held)
        // Charged overnight: nothing, and the hold is dropped.
        val (dropped, n) = BatteryAlerts.deliverHeld(due, sit(80), held)
        assertEquals(RingAction.None, n)
        assertFalse(dropped.held)
        assertEquals(RingAction.None, BatteryAlerts.deliverHeld(due, sit(18), fresh).second)
    }

    @Test fun scaleOnlyWarnsFromATrustedPercentOrItsOwnFlag() {
        assertEquals(true to true, BatteryAlerts.onScale(18, percentTrusted = true, lowFlag = false, notified = false, enabled = true))
        assertEquals(true to false, BatteryAlerts.onScale(15, true, false, notified = true, enabled = true))
        assertEquals(false to false, BatteryAlerts.onScale(90, true, false, notified = true, enabled = true)) // new batteries
        assertEquals(true to false, BatteryAlerts.onScale(25, true, false, notified = true, enabled = true)) // not yet re-armed
        // An unproven report (the Renpho 55AA byte) never warns; the scale's own flag would.
        assertEquals(false to false, BatteryAlerts.onScale(10, percentTrusted = false, lowFlag = false, notified = false, enabled = true))
        assertEquals(true to true, BatteryAlerts.onScale(null, false, lowFlag = true, notified = false, enabled = true))
        assertEquals(false to false, BatteryAlerts.onScale(10, true, false, notified = false, enabled = false))
    }

    @Test fun weightScreenWarningFallsBackToFailedConnections() {
        assertEquals(BatteryAlerts.SCALE_MESSAGE, BatteryAlerts.weightWarning(15, true, 0))
        assertNull(BatteryAlerts.weightWarning(15, false, 2))
        assertEquals(BatteryAlerts.SCALE_HINT, BatteryAlerts.weightWarning(100, false, 3))
        assertNull(BatteryAlerts.weightWarning(80, true, 5))
        assertFalse(dev.avijit.orbithealth.renpho55.Renpho55Family.batteryIsPercent)
    }

    @Test fun chargeRingJoinsTodaysPlanWhileLow() {
        val now = at(15)
        val f = DayFacts(
            today = day, now = now.toLocalTime(), goals = CoachGoals(setOf(GoalKind.SLEEP_BETTER, GoalKind.MOVE_MORE)), bedtime = bed,
            scalePaired = false, ringPaired = true, weighedToday = false, mealsToday = emptySet(),
            lastSyncedAt = now.toInstant(), nowInstant = now.toInstant(),
            ringBatteryPct = 21, ringBatteryAt = now.toInstant().minusSeconds(600), ringLinked = true,
        )
        val plan = CoachPlan.build(f)
        assertEquals(ActionKind.CHARGE_RING, plan.first().kind)
        assertEquals("At 21% · so tonight's sleep is recorded", plan.first().detail)
        // Not linked (or over an hour old): when it was seen, never "At 21%" as if it were now.
        assertEquals("Last seen at 21%, 10 min ago · so tonight's sleep is recorded", CoachPlan.build(f.copy(ringLinked = false)).first().detail)
        // Rule 4's condition: shown with its words, even once the reading is too old to count as low.
        val flat = f.copy(ringLinked = false, ringMayBeFlat = true, ringBatteryAt = now.toInstant().minus(Duration.ofHours(7)))
        assertEquals(ActionKind.CHARGE_RING, CoachPlan.build(flat).first().kind)
        assertEquals("Your ring may be flat or out of range · last seen at 21%, 7 hr ago", CoachPlan.build(flat).first().detail)
        assertEquals(ActionKind.CHARGE_RING, CoachPlan.primary(plan, f.now, f).kind)
        assertFalse(CoachPlan.build(f.copy(ringBatteryPct = 60)).any { it.kind == ActionKind.CHARGE_RING })
        assertFalse(CoachPlan.build(f.copy(ringBatteryAt = now.toInstant().minus(Duration.ofHours(7)))).any { it.kind == ActionKind.CHARGE_RING })
    }

    @Test fun theRemindersCaptionCoversTheNightlyCheck() {
        val c = dev.avijit.orbithealth.ui.coach.BATTERY_ALERTS_CAPTION
        assertTrue(c, c.contains("before bed"))
        assertFalse(c, c.contains("never in quiet hours")) // a late bedtime check may show, silently
        assertTrue(c, c.endsWith("no sound in quiet hours")) // low and flat alerts wait; only a late bedtime check shows (Minor 8)
    }
}
