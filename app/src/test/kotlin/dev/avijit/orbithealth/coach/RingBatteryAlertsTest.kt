package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.coach.BatteryAlerts.RingAction
import dev.avijit.orbithealth.coach.BatteryAlerts.RingMessage
import dev.avijit.orbithealth.coach.BatteryAlerts.RingSituation
import dev.avijit.orbithealth.coach.BatteryAlerts.RingState
import dev.avijit.orbithealth.sync.SyncState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Task 11: current levels, the bedtime check, flat-ring alerts and held alerts. Made-up readings only. */
class RingBatteryAlertsTest {
    private val zone = ZoneId.of("Europe/London")
    private val day = LocalDate.of(2026, 11, 30)
    private val bed = LocalTime.of(23, 0)
    private val quiet = bed to LocalTime.of(8, 0)

    private fun at(h: Int, m: Int = 0, d: LocalDate = day): ZonedDateTime = d.atTime(h, m).atZone(zone)

    private fun sit(
        pct: Int?, readAt: Instant?, linked: Boolean = true, unlinkedSince: Instant? = null, exclusive: Boolean = true,
        bluetoothOn: Boolean = true, threshold: Int = 25, enabled: Boolean = true, paired: Boolean = true,
        q: Pair<LocalTime, LocalTime> = quiet, bedtime: LocalTime = bed, connectFailing: Boolean = true,
    ) = RingSituation(paired, pct, readAt, linked, unlinkedSince, exclusive, bluetoothOn, threshold, enabled, q, bedtime, connectFailing)

    private fun notified(a: RingAction): RingMessage = (a as RingAction.Notify).message

    // ---- Rule 2: one shared status ----

    @Test fun aLevelIsCurrentOnlyWhileLinkedAndUnderAnHourOld() {
        val now = at(12).toInstant()
        assertTrue(RingBatteryStatus.isCurrent(true, now.minus(Duration.ofMinutes(59)), now))
        assertFalse(RingBatteryStatus.isCurrent(true, now.minus(Duration.ofMinutes(60)), now))
        assertFalse(RingBatteryStatus.isCurrent(false, now, now)) // a paired address is not a link
        assertFalse(RingBatteryStatus.isCurrent(true, null, now))
        assertFalse(RingBatteryStatus.isCurrent(true, now.plusSeconds(60), now)) // a time in the future is unknown
    }

    @Test fun oldOrUnlinkedLevelsSayWhenTheyWereSeen() {
        val now = at(12).toInstant()
        val current = RingBatteryStatus.battery(20, now.minus(Duration.ofMinutes(59)), linked = true, now = now)
        assertEquals(RingBatteryStatus.Shown(20, true, "20%", "Battery 20 percent"), current)
        val old = RingBatteryStatus.battery(20, now.minus(Duration.ofMinutes(60)), linked = true, now = now)
        assertEquals(RingBatteryStatus.Shown(20, false, "Last seen 20% · 1 hr ago", "Battery, last seen 20% · 1 hr ago"), old)
        // TalkBack hears the screen's words after the tile's label (Minor 8).
        assertEquals("Battery, last seen 20%", RingBatteryStatus.battery(20, null, true, now).spoken)
        val unlinked = RingBatteryStatus.battery(20, now.minus(Duration.ofHours(3)), linked = false, now = now)
        assertEquals("Last seen 20% · 3 hr ago", unlinked.text)
        assertFalse(unlinked.current)
        assertEquals("Last seen 20%", RingBatteryStatus.battery(20, null, true, now).text)
        assertEquals("Last seen 20%", RingBatteryStatus.battery(20, now.plusSeconds(600), true, now).text)
        assertFalse(RingBatteryStatus.battery(20, now.plusSeconds(600), true, now).current)
        assertEquals("—", RingBatteryStatus.battery(null, null, true, now).text)
    }

    @Test fun connectedOnlyWhileLinked() {
        val now = at(12).toInstant()
        val synced = now.minus(Duration.ofHours(3))
        assertEquals("Connected", RingBatteryStatus.connection(SyncState.Synced(synced), linked = true, lastSyncedAt = synced, now = now))
        assertEquals("Not connected · last synced 3 hr ago", RingBatteryStatus.connection(SyncState.Synced(synced), false, synced, now))
        assertEquals("Not connected · last synced 3 hr ago", RingBatteryStatus.connection(SyncState.Failed("connect: timeout"), false, synced, now))
        assertEquals("Syncing", RingBatteryStatus.connection(SyncState.Connecting, false, synced, now))
        assertEquals("Ring busy", RingBatteryStatus.connection(SyncState.RingBusy, false, synced, now))
        assertEquals("Not synced yet", RingBatteryStatus.connection(SyncState.Idle, false, null, now))
    }

    // ---- Rule 6: history ----

    @Test fun historyKeepsOneRowPer15MinutesUnlessThePercentChanged() {
        val t = 1_000_000_000L
        val m = 60_000L
        assertTrue(RingBatteryHistory.shouldStore(null, null, 50, t))
        assertFalse(RingBatteryHistory.shouldStore(t, 50, 50, t + 14 * m))
        assertTrue(RingBatteryHistory.shouldStore(t, 50, 50, t + 15 * m))
        assertTrue(RingBatteryHistory.shouldStore(t, 50, 49, t + 1 * m))
        assertEquals(t - 30L * 24 * 60 * m, RingBatteryHistory.keepFromMs(t))
    }

    // ---- The low alert ----

    @Test fun lowAlertThreshold25Alerts26DoesNot() {
        val now = at(12)
        val r = now.toInstant().minusSeconds(5)
        val (s, a) = BatteryAlerts.onRing(now, sit(25, r), RingState())
        assertEquals(RingMessage.Low(25, nearBedtime = false), notified(a))
        assertTrue(s.notified)
        assertEquals(now.toInstant(), s.lastAlertAt)
        assertEquals(RingAction.None, BatteryAlerts.onRing(now, sit(26, r), RingState()).second)
        assertEquals("Your ring is at 25% · charge it today so tonight's sleep is recorded.", notified(a).body)
    }

    @Test fun aRechargeBetweenAlertsReArmsThem() {
        val (s1, a1) = BatteryAlerts.onRing(at(18), sit(20, at(18).toInstant()), RingState())
        assertTrue(a1 is RingAction.Notify)
        assertEquals(RingAction.None, BatteryAlerts.onRing(at(18, 30), sit(18, at(18, 30).toInstant()), s1).second)
        // Charged to 80%: re-armed. Then it runs down again: a new alert.
        val (s2, _) = BatteryAlerts.onRing(at(19), sit(80, at(19).toInstant()), s1)
        assertFalse(s2.notified)
        assertFalse(s2.flatNotified)
        val (_, a3) = BatteryAlerts.onRing(at(22), sit(20, at(22).toInstant()), s2)
        assertTrue(a3 is RingAction.Notify)
    }

    // ---- Rule 3: bedtime check ----

    @Test fun bedtimeCheckRuns90MinutesBeforeBedtime() {
        assertEquals(at(21, 30), BatteryAlerts.nextBedtimeCheck(at(12), bed, quiet))
        // Already past today's: tomorrow's.
        assertEquals(at(21, 30, day.plusDays(1)), BatteryAlerts.nextBedtimeCheck(at(21, 30), bed, quiet))
    }

    @Test fun bedtimesAfterMidnight() {
        val late = LocalTime.of(0, 30)
        assertEquals(LocalTime.of(23, 0), BatteryAlerts.bedtimeCheckTime(late, late to LocalTime.of(8, 0)))
        assertEquals(at(23, 0), BatteryAlerts.nextBedtimeCheck(at(22), late, late to LocalTime.of(8, 0)))
        // 01:00 bedtime with fixed quiet hours from 23:30 (across midnight): 15 minutes before they start.
        assertEquals(LocalTime.of(23, 15), BatteryAlerts.bedtimeCheckTime(LocalTime.of(1, 0), LocalTime.of(23, 30) to LocalTime.of(7, 0)))
    }

    @Test fun quietHoursMoveTheBedtimeCheckBeforeThem() {
        assertEquals(LocalTime.of(20, 45), BatteryAlerts.bedtimeCheckTime(LocalTime.of(23, 0), LocalTime.of(21, 0) to LocalTime.of(7, 0)))
        // Not in quiet hours: unchanged.
        assertEquals(LocalTime.of(21, 30), BatteryAlerts.bedtimeCheckTime(LocalTime.of(23, 0), LocalTime.of(22, 0) to LocalTime.of(7, 0)))
    }

    @Test fun bedtimeCheckAcrossClockChanges() {
        // 29 Mar 2026: 01:00 GMT jumps to 02:00 BST. A 03:00 bedtime's 01:30 check doesn't exist that night: it runs at 02:30.
        val spring = LocalDate.of(2026, 3, 29)
        val next = BatteryAlerts.nextBedtimeCheck(LocalDate.of(2026, 3, 28).atTime(23, 0).atZone(zone), LocalTime.of(3, 0), LocalTime.of(3, 0) to LocalTime.of(9, 0))
        assertEquals(spring.atTime(2, 30).atZone(zone), next)
        // 25 Oct 2026: clocks go back. The check stays at 21:30 local, 25 hours after the day before's.
        val autumn = LocalDate.of(2026, 10, 25)
        val before = BatteryAlerts.nextBedtimeCheck(autumn.minusDays(1).atTime(12, 0).atZone(zone), bed, quiet)
        val after = BatteryAlerts.nextBedtimeCheck(before, bed, quiet)
        assertEquals(LocalTime.of(21, 30), after.toLocalTime())
        assertEquals(Duration.ofHours(25), Duration.between(before.toInstant(), after.toInstant()))
    }

    @Test fun bedtimeCheckAt40AlertsAt41DoesNot() {
        val now = at(21, 30)
        val r = now.toInstant().minusSeconds(300)
        val (s, a) = BatteryAlerts.bedtimeCheckDue(now, sit(40, r), RingState())
        assertEquals("Your ring is at 40% · charge it before bed so tonight's sleep is recorded.", notified(a).body)
        assertEquals(BatteryAlerts.BEDTIME_TITLE, notified(a).title)
        assertEquals(now.toInstant(), s.bedtimeSentAt)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(41, r), RingState()).second)
        // A higher threshold wins over 40.
        assertTrue(BatteryAlerts.bedtimeCheckDue(now, sit(50, r, threshold = 50), RingState()).second is RingAction.Notify)
    }

    @Test fun bedtimeCheckNeedsAReadingUnder24HoursOld() {
        val now = at(21, 30)
        val oldButOk = now.toInstant().minus(Duration.ofHours(24)).plusSeconds(60)
        val (_, a) = BatteryAlerts.bedtimeCheckDue(now, sit(30, oldButOk, linked = false), RingState())
        assertEquals("Your ring was at 30% when last seen, 23 hr ago · charge it before bed so tonight's sleep is recorded.", notified(a).body)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(30, now.toInstant().minus(Duration.ofHours(24))), RingState()).second)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(30, null), RingState()).second)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(30, now.toInstant().plusSeconds(60)), RingState()).second)
    }

    @Test fun bedtimeCheckStaysQuietWhenItWouldRepeat() {
        val now = at(21, 30)
        val r = now.toInstant().minusSeconds(60)
        // Once a night.
        val (s, _) = BatteryAlerts.bedtimeCheckDue(now, sit(30, r), RingState())
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(21, 45), sit(30, r), s).second)
        assertTrue(BatteryAlerts.bedtimeCheckDue(at(21, 30, day.plusDays(1)), sit(30, at(21, 29, day.plusDays(1)).toInstant()), s).second is RingAction.Notify)
        // Not within 3 hours of the low alert.
        val lowAt = now.toInstant().minus(Duration.ofHours(3)).plusSeconds(60)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(20, r), RingState(notified = true, lastAlertAt = lowAt)).second)
        assertTrue(BatteryAlerts.bedtimeCheckDue(now, sit(20, r), RingState(notified = true, lastAlertAt = now.toInstant().minus(Duration.ofHours(3)))).second is RingAction.Notify)
        // Alerts off or no ring: nothing.
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(30, r, enabled = false), RingState()).second)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(30, r, paired = false), RingState()).second)
        // Already sent tonight, and asked again late inside quiet hours (22:30 with quiet hours from 22:15): nothing more.
        val q = LocalTime.of(22, 15) to LocalTime.of(8, 0)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(22, 30), sit(30, at(22, 29).toInstant(), q = q), s).second)
    }

    // ---- Rule 4: ring dropped after a low reading ----

    @Test fun flatAlertAfter30MinutesUnlinked() {
        val read = at(10).toInstant()
        val now = at(11, 20)
        val gone29 = now.toInstant().minus(Duration.ofMinutes(29))
        val gone30 = now.toInstant().minus(Duration.ofMinutes(30))
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(now, sit(20, read, linked = false, unlinkedSince = gone29), RingState()).second)
        val (s, a) = BatteryAlerts.checkFlat(now, sit(20, read, linked = false, unlinkedSince = gone30), RingState())
        assertEquals("Your ring may be flat or out of range · last seen at 20%, 1 hr ago.", notified(a).body)
        assertTrue(s.flatNotified)
        assertTrue(s.notified) // the low alert won't follow it
        // Once per discharge.
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(12), sit(20, read, linked = false, unlinkedSince = gone30), s).second)
    }

    @Test fun noFlatAlertWhenItIsntAFlatRing() {
        val read = at(10).toInstant()
        val now = at(12)
        val gone = now.toInstant().minus(Duration.ofHours(1))
        fun none(s: RingSituation) = assertEquals(RingAction.None, BatteryAlerts.checkFlat(now, s, RingState()).second)
        none(sit(20, read, linked = false, unlinkedSince = gone, bluetoothOn = false)) // Bluetooth off or no permission
        none(sit(20, read, linked = false, unlinkedSince = gone, exclusive = false)) // the vendor app may hold it
        none(sit(20, read, linked = true, unlinkedSince = gone)) // reconnected
        none(sit(41, read, linked = false, unlinkedSince = gone)) // not low: above max(threshold, 40) (R104)
        none(sit(20, read, linked = false, unlinkedSince = gone, connectFailing = false)) // no failed connect yet (Minor 1)
        none(sit(20, read, linked = false, unlinkedSince = gone, paired = false)) // forgotten or replaced
        none(sit(20, read, linked = false, unlinkedSince = gone, enabled = false))
        none(sit(20, now.toInstant().minus(Duration.ofHours(24)), linked = false, unlinkedSince = gone)) // 24 hours old
        none(sit(20, null, linked = false, unlinkedSince = gone))
        assertTrue(BatteryAlerts.checkFlat(now, sit(20, now.toInstant().minus(Duration.ofHours(24)).plusSeconds(60), linked = false, unlinkedSince = gone), RingState()).second is RingAction.Notify)
    }

    @Test fun anotherRingPairedNeverAlertsOnTheOldRingsReading() {
        // Pairing another ring clears the stored reading (Settings.pairRing): nothing is left to alert on.
        val now = at(12)
        val s = sit(null, null, linked = false, unlinkedSince = now.toInstant().minus(Duration.ofHours(2)))
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(now, s, RingState()).second)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(21, 30), s, RingState()).second)
        assertEquals(RingAction.None, BatteryAlerts.deliverHeld(at(12), s, RingState(held = true, heldUntil = at(8).toInstant())).second)
    }

    @Test fun processDeathWhileUnlinkedStillAlerts() {
        // Only what is stored survives: the time the link dropped and the alert state. A fresh process checks on start.
        val stored = RingState()
        val droppedAt = at(9).toInstant()
        val (s, a) = BatteryAlerts.checkFlat(at(9, 40), sit(20, at(8, 50).toInstant(), linked = false, unlinkedSince = droppedAt), stored)
        assertTrue(notified(a) is RingMessage.Flat)
        assertTrue(s.flatNotified)
    }

    @Test fun flatAlertInQuietHoursWaitsAndIsDroppedIfTheRingCameBack() {
        val read = at(23, 30).toInstant()
        val gone = at(0, 10, day.plusDays(1)).toInstant()
        val night = at(1, 0, day.plusDays(1))
        val (held, a) = BatteryAlerts.checkFlat(night, sit(20, read, linked = false, unlinkedSince = gone), RingState(notified = true))
        assertEquals(RingAction.Hold(at(8, 0, day.plusDays(1))), a)
        assertTrue(held.held)
        // Reconnected before it was due, with a current low reading: the low alert already went out, so nothing.
        val due = at(8, 0, day.plusDays(1))
        val back = sit(19, due.toInstant().minusSeconds(300), linked = true, unlinkedSince = null)
        val (after, d) = BatteryAlerts.deliverHeld(due, back, held)
        assertEquals(RingAction.None, d)
        assertFalse(after.held)
        assertNull(after.heldUntil)
    }

    // ---- Rule 5: held alerts ----

    @Test fun heldAlertsAreRecheckedWhenDue() {
        val (held, a) = BatteryAlerts.onRing(at(23, 40), sit(20, at(23, 40).toInstant()), RingState())
        assertEquals(RingAction.Hold(at(8, 0, day.plusDays(1))), a)
        val due = at(8, 0, day.plusDays(1))
        // Still linked with a current reading: "is at".
        val (_, cur) = BatteryAlerts.deliverHeld(due, sit(18, due.toInstant().minusSeconds(120)), held)
        assertEquals(RingMessage.Low(18, nearBedtime = false), notified(cur))
        // Linked, but the reading is an hour old: when it was seen, never "is at".
        val (_, stale) = BatteryAlerts.deliverHeld(due, sit(18, due.toInstant().minus(Duration.ofMinutes(60))), held)
        assertEquals("Your ring was at 18% when last seen, 1 hr ago · charge it so tonight's sleep is recorded.", notified(stale).body)
        // Unlinked for long enough: the flat-ring words.
        val (s, flat) = BatteryAlerts.deliverHeld(due, sit(18, at(23, 40).toInstant(), linked = false, unlinkedSince = at(6, 0, day.plusDays(1)).toInstant()), held)
        assertTrue(notified(flat) is RingMessage.Flat)
        assertTrue(s.notified && s.flatNotified && !s.held)
        // Charged overnight: dropped.
        assertEquals(RingAction.None, BatteryAlerts.deliverHeld(due, sit(80, due.toInstant()), held).second)
        // Nothing held: nothing.
        assertEquals(RingAction.None, BatteryAlerts.deliverHeld(due, sit(18, due.toInstant()), RingState()).second)
    }

    @Test fun notificationsOffClearsTheHoldWithoutCountingItAsSent() {
        val held = RingState(held = true, heldUntil = at(8).toInstant())
        val (s, a) = BatteryAlerts.deliverHeld(at(8), sit(20, at(7, 55).toInstant(), enabled = false), held)
        assertEquals(RingAction.None, a)
        assertFalse(s.held)
        assertFalse(s.notified)
    }

    @Test fun aRebootWhileHeldDeliversOrReArmsIt() {
        val held = RingState(held = true, heldUntil = at(8).toInstant())
        // Back up inside quiet hours: held again until they end.
        assertEquals(RingAction.Hold(at(8)), BatteryAlerts.deliverHeld(at(5), sit(20, at(4, 50).toInstant(), linked = false), held).second)
        assertFalse(BatteryAlerts.heldOverdue(held, at(5), sit(20, null)))
        // Back up after it was due: delivered straight away.
        assertTrue(BatteryAlerts.heldOverdue(held, at(9), sit(20, null)))
        assertTrue(BatteryAlerts.deliverHeld(at(9), sit(20, at(4, 50).toInstant(), linked = false), held).second is RingAction.Notify)
    }

    @Test fun aHoldNeverBlocksLaterAlerts() {
        // Held by 0.9.0 (no due time stored) and its alarm lost: the next low reading outside quiet hours sends it.
        val legacy = RingState(held = true)
        val (s, a) = BatteryAlerts.onRing(at(10), sit(22, at(10).toInstant()), legacy)
        assertEquals(RingMessage.Low(22, nearBedtime = false), notified(a))
        assertFalse(s.held)
        // And the flat check delivers an overdue hold too.
        assertTrue(BatteryAlerts.checkFlat(at(10), sit(22, at(9).toInstant(), linked = true), legacy).second is RingAction.Notify)
    }

    // ---- Replays ----

    /** Plays a night: readings, link changes, sync attempts every [attemptEvery] while unlinked, and the held alarm. */
    private class Night(val test: RingBatteryAlertsTest) {
        var state = RingState()
        val sent = mutableListOf<Pair<ZonedDateTime, RingMessage>>()
        var heldAlarm: ZonedDateTime? = null
        fun apply(now: ZonedDateTime, r: Pair<RingState, RingAction>) {
            state = r.first
            when (val a = r.second) {
                is RingAction.Notify -> sent += now to a.message
                is RingAction.Hold -> heldAlarm = a.until
                RingAction.None, RingAction.Clear -> Unit
            }
        }
    }

    @Test fun replay30NovGivesExactlyOneFlatRingAlertWithItsAgeThenOneBedtimeNotice() {
        val n = Night(this)
        play30Nov(n)
        assertEquals(n.sent.joinToString { "${it.first.toLocalDateTime()} ${it.second.body}" }, 2, n.sent.size)
        val (when_, msg) = n.sent[0]
        assertEquals(at(8, 0), when_)
        assertTrue(msg is RingMessage.Flat)
        assertTrue(msg.body, msg.body.startsWith("Your ring may be flat or out of range · last seen at 20%, "))
        assertTrue(msg.body, msg.body.endsWith("1 hr ago.")) // 06:43 was the last reading
        // That evening's bedtime check, from the alarm at 21:30, says how old the reading is. Nothing else, to 08:00.
        val (eveningAt, evening) = n.sent[1]
        assertEquals(at(21, 30), eveningAt)
        assertEquals("Your ring was at 20% when last seen, 14 hr ago · charge it before bed so tonight's sleep is recorded.", evening.body)
        for ((_, m) in n.sent) assertFalse(m.body, m.body.contains("is at"))
    }

    /** 30 Nov from 04:43 to 08:00 on 1 Dec: readings, the drop at 06:50, every sync attempt and alarm. */
    private fun play30Nov(n: Night) {
        val next = day // 30 Nov; quiet hours 23:00-08:00
        val readAt = at(4, 43, next)
        // 04:43: linked, a low reading. Quiet hours: held.
        n.apply(readAt, BatteryAlerts.onRing(readAt, sit(20, readAt.toInstant()), n.state))
        assertTrue(n.state.held)
        // Syncs over the held link until 06:50 read the same 20% (one reading saved each time).
        var t = readAt
        var lastRead = readAt.toInstant()
        while (t.isBefore(at(6, 50, next))) {
            t = t.plusMinutes(15)
            if (t.isAfter(at(6, 50, next))) break
            lastRead = t.toInstant()
            n.apply(t, BatteryAlerts.onRing(t, sit(20, lastRead), n.state))
        }
        // 06:50: the link drops. Reconnects fail, with the backoff; each attempt checks the flat ring and the bedtime
        // check, and the alarms (held alert, bedtime check) fire on time. On until 08:00 the next morning.
        val dropped = at(6, 50, next).toInstant()
        val gone = { sit(20, lastRead, linked = false, unlinkedSince = dropped) }
        var bedtimeAlarm: ZonedDateTime? = BatteryAlerts.nextBedtimeCheck(at(6, 50, next), bed, quiet)
        assertEquals(at(21, 30, next), bedtimeAlarm)
        fun alarmsUpTo(until: ZonedDateTime) {
            n.heldAlarm?.takeIf { !until.isBefore(it) }?.let { due ->
                n.heldAlarm = null
                n.apply(due, BatteryAlerts.deliverHeld(due, gone(), n.state))
            }
            bedtimeAlarm?.takeIf { !until.isBefore(it) }?.let { due ->
                n.apply(due, BatteryAlerts.bedtimeCheckDue(due, gone(), n.state))
                bedtimeAlarm = BatteryAlerts.nextBedtimeCheck(due, bed, quiet)
            }
        }
        t = at(6, 50, next)
        val waits = listOf(0L, 1, 2, 4, 8) + List(200) { 15L }
        for (wait in waits) {
            t = t.plusMinutes(wait).plusSeconds(30)
            if (t.isAfter(at(8, 0, next.plusDays(1)))) break
            alarmsUpTo(t)
            n.apply(t, BatteryAlerts.checkFlat(t, gone(), n.state))
            n.apply(t, BatteryAlerts.bedtimeCheckDue(t, gone(), n.state))
        }
    }

    @Test fun replayAnEveningAt35PercentGivesExactlyOneBedtimeAlert() {
        val n = Night(this)
        val bedtime = LocalTime.of(23, 15)
        val q = bedtime to LocalTime.of(7, 0)
        var t = at(18)
        val check = BatteryAlerts.nextBedtimeCheck(t, bedtime, q)
        assertEquals(at(21, 45), check)
        while (t.isBefore(at(23, 59))) {
            val s = sit(35, t.toInstant(), q = q, bedtime = bedtime)
            n.apply(t, BatteryAlerts.onRing(t, s, n.state)) // 35% is above the 25% low alert
            if (t == check || t == check.plusMinutes(15)) n.apply(t, BatteryAlerts.bedtimeCheckDue(t, s, n.state)) // re-armed after a time change
            t = t.plusMinutes(15)
        }
        assertEquals(1, n.sent.size)
        assertEquals(at(21, 45), n.sent.single().first)
        assertEquals("Your ring is at 35% · charge it before bed so tonight's sleep is recorded.", n.sent.single().second.body)
    }

    // ---- Fix round 1: the bedtime check is never lost silently (Important 1, R103) ----

    @Test fun theBedtimeCheckKeepsAtLeast15MinutesBeforeQuietHours() {
        // Quiet from 21:35: 21:30 would leave 5 minutes, so it moves to 21:20.
        assertEquals(LocalTime.of(21, 20), BatteryAlerts.bedtimeCheckTime(bed, LocalTime.of(21, 35) to LocalTime.of(8, 0)))
        assertEquals(LocalTime.of(21, 29), BatteryAlerts.bedtimeCheckTime(bed, LocalTime.of(21, 44) to LocalTime.of(8, 0)))
        // Exactly 15 minutes, or more: unchanged.
        assertEquals(LocalTime.of(21, 30), BatteryAlerts.bedtimeCheckTime(bed, LocalTime.of(21, 45) to LocalTime.of(8, 0)))
        assertEquals(LocalTime.of(21, 30), BatteryAlerts.bedtimeCheckTime(bed, quiet))
        // Across midnight: bedtime 00:30 (check 23:00), quiet from 23:05.
        assertEquals(LocalTime.of(22, 50), BatteryAlerts.bedtimeCheckTime(LocalTime.of(0, 30), LocalTime.of(23, 5) to LocalTime.of(7, 0)))
    }

    @Test fun theReviewersQuiet2135CaseIsSentSilently() {
        // Bedtime 23:00, quiet 21:35-08:00: the check is at 21:20. Its alarm comes 16 minutes late, inside quiet hours.
        val q = LocalTime.of(21, 35) to LocalTime.of(8, 0)
        assertEquals(at(21, 20), BatteryAlerts.nextBedtimeCheck(at(12), bed, q))
        val now = at(21, 36)
        val (s, a) = BatteryAlerts.bedtimeCheckDue(now, sit(35, at(21, 0).toInstant(), q = q), RingState())
        val notify = a as RingAction.Notify
        assertTrue("silent inside quiet hours", notify.silent)
        assertEquals(BatteryAlerts.BEDTIME_TITLE, notify.message.title)
        assertEquals(now.toInstant(), s.bedtimeSentAt)
    }

    @Test fun aBedtimeCheckDeliveredAt2136IsSentWithSound() {
        val (s, a) = BatteryAlerts.bedtimeCheckDue(at(21, 36), sit(35, at(21, 0).toInstant()), RingState())
        assertFalse((a as RingAction.Notify).silent)
        assertEquals(at(21, 36).toInstant(), s.bedtimeSentAt)
    }

    @Test fun aRestartBetweenTheCheckAndBedtimeStillSendsIt() {
        // The phone restarted at 21:00 and came back at 22:10: the 21:30 check runs from the re-arm, 40 minutes late.
        val (s, a) = BatteryAlerts.bedtimeCheckDue(at(22, 10), sit(30, at(20, 0).toInstant(), linked = false), RingState())
        assertEquals("Your ring was at 30% when last seen, 2 hr ago · charge it before bed so tonight's sleep is recorded.", notified(a).body)
        assertFalse((a as RingAction.Notify).silent)
        assertEquals(at(22, 10).toInstant(), s.bedtimeSentAt)
        // Exactly 60 minutes late still counts.
        assertTrue(BatteryAlerts.bedtimeCheckDue(at(22, 30), sit(30, at(20, 0).toInstant()), RingState()).second is RingAction.Notify)
        // Once sent, a later sync attempt doesn't send it again.
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(22, 25), sit(30, at(20, 0).toInstant()), s).second)
    }

    @Test fun aBedtimeCheck61MinutesLateIsSkipped() {
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(22, 31), sit(30, at(20, 0).toInstant()), RingState()).second)
        // Before tonight's check time, yesterday's is long gone: nothing yet.
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(21, 29), sit(30, at(20, 0).toInstant()), RingState()).second)
        // Late into quiet hours (61 minutes after a 21:20 check): skipped, not sent silently.
        val q = LocalTime.of(21, 35) to LocalTime.of(8, 0)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(22, 21), sit(30, at(20, 0).toInstant(), q = q), RingState()).second)
    }

    @Test fun aLateCheckAcrossMidnightCounts() {
        // Bedtime 00:30: the check is at 23:00 and quiet hours start at 00:30. A sync attempt at 23:50 sends it.
        val late = LocalTime.of(0, 30)
        val q = late to LocalTime.of(8, 0)
        val (_, a) = BatteryAlerts.bedtimeCheckDue(at(23, 50), sit(30, at(23, 0).toInstant(), q = q, bedtime = late), RingState())
        assertTrue(a is RingAction.Notify)
        // 00:01 is 61 minutes after 23:00: skipped.
        val after = at(0, 1, day.plusDays(1))
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(after, sit(30, at(23, 0).toInstant(), q = q, bedtime = late), RingState()).second)
    }

    // ---- Minor 5: a timestamp in the future counts as unknown ----

    @Test fun futureTimesNeverSuppressTheBedtimeCheck() {
        val now = at(21, 30)
        val r = now.toInstant().minusSeconds(60)
        val future = now.toInstant().plus(Duration.ofDays(2))
        assertTrue(BatteryAlerts.bedtimeCheckDue(now, sit(30, r), RingState(bedtimeSentAt = future)).second is RingAction.Notify)
        assertTrue(BatteryAlerts.bedtimeCheckDue(now, sit(30, r), RingState(notified = true, lastAlertAt = future)).second is RingAction.Notify)
    }

    // ---- R104 and Minor 11: rule 4 uses max(threshold, 40) ----

    @Test fun flatAlertAt40AlertsAt41DoesNot() {
        val read = at(10).toInstant()
        val now = at(12)
        val gone = now.toInstant().minus(Duration.ofMinutes(30))
        val (_, a) = BatteryAlerts.checkFlat(now, sit(40, read, linked = false, unlinkedSince = gone), RingState())
        assertEquals("Your ring may be flat or out of range · last seen at 40%, 2 hr ago.", notified(a).body)
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(now, sit(41, read, linked = false, unlinkedSince = gone), RingState()).second)
        // A higher threshold wins over 40.
        assertTrue(BatteryAlerts.checkFlat(now, sit(50, read, linked = false, unlinkedSince = gone, threshold = 50), RingState()).second is RingAction.Notify)
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(now, sit(51, read, linked = false, unlinkedSince = gone, threshold = 50), RingState()).second)
        // Plan follows the same rule.
        assertTrue(BatteryAlerts.chargeFirst(sit(40, read, linked = false, unlinkedSince = gone), now.toInstant()))
        assertFalse(BatteryAlerts.chargeFirst(sit(41, read, linked = false, unlinkedSince = gone), now.toInstant()))
    }

    @Test fun aHeldFlatAlertBetweenTheThresholdAnd40IsStillSent() {
        // 35% with a 25% threshold: the flat alert was held for quiet hours and is still due at 08:00.
        val gone = at(6).toInstant()
        val (held, h) = BatteryAlerts.checkFlat(at(7), sit(35, at(5).toInstant(), linked = false, unlinkedSince = gone), RingState())
        assertEquals(RingAction.Hold(at(8)), h)
        val (s, a) = BatteryAlerts.deliverHeld(at(8), sit(35, at(5).toInstant(), linked = false, unlinkedSince = gone), held)
        assertTrue(notified(a) is RingMessage.Flat)
        assertTrue(s.flatNotified)
    }

    @Test fun theFlatAlertDoesntRepeatBetween35And40() {
        // Threshold 25: the low alert re-arms above 35, but the flat alert only after a real recharge (above 50).
        val (s, _) = BatteryAlerts.checkFlat(at(12), sit(38, at(11).toInstant(), linked = false, unlinkedSince = at(11, 30).toInstant()), RingState())
        assertTrue(s.flatNotified)
        val (back, _) = BatteryAlerts.onRing(at(13), sit(37, at(13).toInstant()), s)
        assertFalse("re-armed when the ring is back (R113 point 3)", back.flatNotified)
        // ...but never repeated within 3 hours of the last one.
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(14), sit(37, at(13).toInstant(), linked = false, unlinkedSince = at(13, 10).toInstant()), back).second)
    }

    @Test fun bedtimeCheckThreshold50Reading51GivesNothing() {
        val now = at(21, 30)
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(now, sit(51, now.toInstant().minusSeconds(60), threshold = 50), RingState()).second)
    }

    @Test fun flatAfterLowOutsideQuietHoursReplacesIt() {
        // The low alert went out at 10:00; the ring dropped at 11:00 and is still gone at 11:30.
        val (s, a) = BatteryAlerts.checkFlat(at(11, 30), sit(20, at(10).toInstant(), linked = false, unlinkedSince = at(11).toInstant()), RingState(notified = true, lastAlertAt = at(10).toInstant()))
        assertTrue(notified(a) is RingMessage.Flat)
        assertTrue(s.flatNotified)
        assertEquals(at(11, 30).toInstant(), s.lastAlertAt)
    }

    // ---- Minor 1: only after reconnects have really been failing ----

    @Test fun theThirtyMinutesRestartOnlyWhileBluetoothIsUnusable() {
        val now = at(12).toInstant()
        val gone = now.minus(Duration.ofHours(1))
        fun restarts(s: RingSituation) = BatteryAlerts.restartUnlinkedClock(s, now)
        assertTrue(restarts(sit(20, gone, linked = false, unlinkedSince = gone, bluetoothOn = false)))
        // No attempt made yet (fix round 2): the clock is kept, there's just no alert until an attempt fails.
        assertFalse(restarts(sit(20, gone, linked = false, unlinkedSince = gone, connectFailing = false)))
        assertTrue("a drop time in the future is unknown", restarts(sit(20, gone, linked = false, unlinkedSince = now.plusSeconds(600))))
        assertFalse(restarts(sit(20, gone, linked = false, unlinkedSince = gone)))
        assertFalse("a failed sync after a connect is not a reason to restart", restarts(sit(20, gone, linked = false, unlinkedSince = gone, connectFailing = false)))
        assertFalse(restarts(sit(20, gone, linked = true, unlinkedSince = null)))
        assertFalse(restarts(sit(20, gone, linked = false, unlinkedSince = null, bluetoothOn = false)))
        assertFalse(restarts(sit(20, gone, linked = false, unlinkedSince = gone, bluetoothOn = false, paired = false)))
    }

    // ---- Minor 4: a hold outside quiet hours can always be delivered ----

    @Test fun aBackwardClockCorrectionNeverBlocksTheHold() {
        // The clock was two days ahead when the alert was held; now it's right, and outside quiet hours.
        val held = RingState(held = true, heldUntil = at(8, 0, day.plusDays(2)).toInstant())
        assertTrue(BatteryAlerts.heldOverdue(held, at(10), sit(20, null)))
        val (s, a) = BatteryAlerts.onRing(at(10), sit(20, at(10).toInstant()), held)
        assertEquals(RingMessage.Low(20, nearBedtime = false), notified(a))
        assertFalse(s.held)
        assertNull(s.heldUntil)
    }

    @Test fun aTimeZoneChangeDeliversOrMovesTheHold() {
        // Held at 23:40 in London until 08:00 London time.
        val (held, _) = BatteryAlerts.onRing(at(23, 40), sit(20, at(23, 40).toInstant()), RingState())
        assertEquals(at(8, 0, day.plusDays(1)).toInstant(), held.heldUntil)
        // Now in Tokyo it's 09:00 (00:00 in London): outside quiet hours there, so it goes out now.
        val tokyo = at(0, 0, day.plusDays(1)).withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
        assertEquals(9, tokyo.hour)
        val (s, a) = BatteryAlerts.deliverHeld(tokyo, sit(20, at(23, 40).toInstant(), linked = false), held)
        assertTrue(a is RingAction.Notify)
        assertFalse(s.held)
        // Now in New York at 02:00 local (07:00 London): still quiet there, held until 08:00 New York time.
        val ny = at(7, 0, day.plusDays(1)).withZoneSameInstant(ZoneId.of("America/New_York"))
        val (again, h) = BatteryAlerts.deliverHeld(ny, sit(20, at(23, 40).toInstant(), linked = false), held)
        val until = ny.toLocalDate().atTime(8, 0).atZone(ZoneId.of("America/New_York"))
        assertEquals(RingAction.Hold(until), h)
        assertEquals(until.toInstant(), again.heldUntil)
    }

    // ---- Minor 3: a recharge withdraws the ring notice ----

    @Test fun aRechargeWithdrawsTheNotice() {
        val sent = RingState(notified = true, flatNotified = true, lastAlertAt = at(8).toInstant())
        val (s, a) = BatteryAlerts.onRing(at(12), sit(51, at(12).toInstant()), sent)
        assertEquals(RingAction.Clear, a)
        assertFalse(s.notified || s.flatNotified || s.held)
        // 50% with a 25% threshold: the low alert re-arms, but the notice may still be the bedtime check's (40%): kept.
        val (half, b) = BatteryAlerts.onRing(at(12), sit(50, at(12).toInstant()), sent)
        assertEquals(RingAction.None, b)
        assertFalse(half.notified)
        assertFalse("the ring is back, so the flat alert re-arms too (R113 point 3)", half.flatNotified)
    }

    // ---- Fix round 2, Important 1 (R113): an out-of-range notice can't silence the night ----

    @Test fun theReviewersEveningStillGetsTheBedtimeCheckAndTheLowAlert() {
        // Threshold 25, bedtime 23:00. 20:00: the phone is left in another room with the ring at 35%.
        val (s1, a1) = BatteryAlerts.checkFlat(at(20, 30), sit(35, at(19, 55).toInstant(), linked = false, unlinkedSince = at(20).toInstant()), RingState())
        assertTrue(notified(a1) is RingMessage.Flat)
        assertFalse("a flat notice above the threshold isn't the low alert (point 1)", s1.notified)
        val (s2, _) = BatteryAlerts.onRing(at(20, 45), sit(35, at(20, 45).toInstant()), s1) // back in range
        assertFalse(s2.flatShowing)
        assertNull("a withdrawn flat notice doesn't count for the 3-hour rule (point 2)", s2.lastAlertAt)
        assertTrue(BatteryAlerts.bedtimeCheckDue(at(21, 30), sit(35, at(21, 15).toInstant()), s2).second is RingAction.Notify)
        assertTrue(BatteryAlerts.onRing(at(22), sit(25, at(22).toInstant()), s2).second is RingAction.Notify)
    }

    @Test fun aWithdrawnFlatThatReplacedALowNoticePutsTheLowWordsBackSilently() {
        // 10:00: the low alert at 20%. 10:05 the link drops; 10:35 the flat notice replaces the low one.
        val (s1, _) = BatteryAlerts.onRing(at(10), sit(20, at(10).toInstant()), RingState())
        val (s2, a2) = BatteryAlerts.checkFlat(at(10, 35), sit(20, at(10).toInstant(), linked = false, unlinkedSince = at(10, 5).toInstant()), s1)
        assertTrue(notified(a2) is RingMessage.Flat)
        assertTrue(s2.notified && s2.flatShowing)
        // 10:50: back, with a fresh 19%. The low words return without a sound; the 3-hour rule counts the low alert.
        val (s3, a3) = BatteryAlerts.onRing(at(10, 50), sit(19, at(10, 50).toInstant()), s2)
        assertEquals(RingAction.Notify(RingMessage.Low(19, nearBedtime = false), silent = true), a3)
        assertFalse(s3.flatShowing || s3.replaceFlat)
        assertEquals(at(10).toInstant(), s3.lastAlertAt)
        // The other order: the link comes up before the reading. The flat notice goes; the reading brings the low words.
        val (s4, a4) = BatteryAlerts.onReconnect(at(10, 50), sit(20, at(10).toInstant()), s2)
        assertEquals(RingAction.None, a4)
        assertFalse(s4.flatShowing || s4.flatNotified)
        assertTrue(s4.replaceFlat)
        val (s5, a5) = BatteryAlerts.onRing(at(10, 51), sit(19, at(10, 51).toInstant()), s4)
        assertEquals(RingAction.Notify(RingMessage.Low(19, nearBedtime = false), silent = true), a5)
        assertFalse(s5.replaceFlat)
        // Above the threshold in the morning (no bedtime check tonight yet): the notice is cancelled (R115).
        val (s6, a6) = BatteryAlerts.onRing(at(10, 51), sit(26, at(10, 51).toInstant()), s4)
        assertEquals(RingAction.Clear, a6)
        assertFalse(s6.replaceFlat)
        // R115: every withdrawn flat notice is replaced by the honest status, above the threshold too.
        val (f, _) = BatteryAlerts.checkFlat(at(10, 35), sit(35, at(10).toInstant(), linked = false, unlinkedSince = at(10, 5).toInstant()), RingState())
        assertTrue(BatteryAlerts.onReconnect(at(10, 50), sit(35, at(10).toInstant()), f).first.replaceFlat)
    }

    @Test fun noRepeatedFlatNoticeWithin3Hours() {
        val (s1, a1) = BatteryAlerts.checkFlat(at(12), sit(35, at(11, 25).toInstant(), linked = false, unlinkedSince = at(11, 30).toInstant()), RingState())
        assertTrue(a1 is RingAction.Notify)
        assertEquals(at(12).toInstant(), s1.flatAt)
        val (s2, _) = BatteryAlerts.onRing(at(12, 15), sit(35, at(12, 15).toInstant()), s1) // back: re-armed
        assertFalse(s2.flatNotified)
        val gone = sit(35, at(12, 15).toInstant(), linked = false, unlinkedSince = at(12, 20).toInstant())
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(13), gone, s2).second)
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(14, 59), gone, s2).second)
        assertTrue(BatteryAlerts.checkFlat(at(15), gone, s2).second is RingAction.Notify)
        // A held flat alert follows the same rule.
        val held = s2.copy(held = true, heldUntil = at(13).toInstant())
        assertEquals(RingAction.None, BatteryAlerts.deliverHeld(at(13), gone, held).second)
    }

    @Test fun replay30NovWithAnOutOfRangeNoticeTheEveningBeforeStillAlertsInTheMorning() {
        val n = Night(this)
        val eve = day.minusDays(1) // 29 Nov
        // 20:00: out of range at 35%; 20:30 the flat notice; 20:45 back in range at 35%; not charged since.
        n.apply(at(20, 30, eve), BatteryAlerts.checkFlat(at(20, 30, eve), sit(35, at(19, 55, eve).toInstant(), linked = false, unlinkedSince = at(20, 0, eve).toInstant()), n.state))
        n.apply(at(20, 45, eve), BatteryAlerts.onRing(at(20, 45, eve), sit(35, at(20, 45, eve).toInstant()), n.state))
        // 21:30: that evening's bedtime check goes out.
        n.apply(at(21, 30, eve), BatteryAlerts.bedtimeCheckDue(at(21, 30, eve), sit(35, at(21, 15, eve).toInstant()), n.state))
        assertEquals(listOf(at(20, 30, eve), at(21, 30, eve)), n.sent.map { it.first })
        n.sent.clear()
        play30Nov(n)
        // Then the 30 Nov night exactly as without it: the flat notice at 08:00 and the bedtime notice at 21:30.
        assertEquals(n.sent.joinToString { "${it.first.toLocalDateTime()} ${it.second.body}" }, listOf(at(8, 0), at(21, 30)), n.sent.map { it.first })
        assertTrue(n.sent[0].second is RingMessage.Flat)
    }

    // ---- Fix round 2, Minor 1: the flat alarm is armed only while rule 4 can still fire ----

    @Test fun theFlatAlarmIsWantedOnlyWhileRule4CanStillFire() {
        val now = at(12).toInstant()
        val read = at(11).toInstant()
        fun wanted(s: RingSituation, st: RingState = RingState()) = BatteryAlerts.flatAlarmWanted(s, st, now)
        assertTrue(wanted(sit(40, read, linked = false)))
        assertFalse("Bluetooth off", wanted(sit(20, read, linked = false, bluetoothOn = false)))
        assertFalse("alerts off", wanted(sit(20, read, linked = false, enabled = false)))
        assertFalse("coexistence", wanted(sit(20, read, linked = false, exclusive = false)))
        assertFalse("already sent", wanted(sit(20, read, linked = false), RingState(flatNotified = true)))
        assertFalse("above 40%", wanted(sit(41, read, linked = false)))
        assertFalse("24 hours old", wanted(sit(20, now.minus(Duration.ofHours(24)), linked = false)))
        assertFalse("no reading", wanted(sit(null, null, linked = false)))
        assertFalse("no ring", wanted(sit(20, read, linked = false, paired = false)))
    }

    @Test fun theFirstFailedAttemptAfterARestartAlertsIfTheDropIs30MinutesOld() {
        // A new process: nothing tried yet (Idle or Connecting look the same), so no alert and the drop time is kept.
        val untried = sit(20, at(9).toInstant(), linked = false, unlinkedSince = at(9, 30).toInstant(), connectFailing = false)
        assertFalse(BatteryAlerts.restartUnlinkedClock(untried, at(10).toInstant()))
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(10), untried, RingState()).second)
        // The first attempt fails at 10:01: the drop was 31 minutes ago, so the alert goes out now.
        assertTrue(BatteryAlerts.checkFlat(at(10, 1), untried.copy(connectFailing = true), RingState()).second is RingAction.Notify)
    }

    // ---- Fix round 2, Minor 5: no flat notice right after a bedtime notice ----

    @Test fun noFlatNoticeWithin30MinutesOfABedtimeNotice() {
        // 21:00 last seen at 35%, unlinked since 21:01. 21:30: the bedtime check says so.
        val gone = sit(35, at(21).toInstant(), linked = false, unlinkedSince = at(21, 1).toInstant())
        val (s, b) = BatteryAlerts.bedtimeCheckDue(at(21, 30), gone, RingState())
        assertTrue(b is RingAction.Notify)
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(21, 31), gone, s).second)
        assertEquals(RingAction.None, BatteryAlerts.checkFlat(at(21, 59), gone, s).second)
        assertTrue(BatteryAlerts.checkFlat(at(22), gone, s).second is RingAction.Notify)
    }

    // ---- Fix round 3 (R115): a reconnect shows the honest status ----

    @Test fun reviewersEvening1ABathAfterTheBedtimeNotice() {
        // Evening 1
        val gone = sit(35, at(21, 10).toInstant(), linked = false, unlinkedSince = at(21, 15).toInstant())
        val (s1, _) = BatteryAlerts.bedtimeCheckDue(at(21, 30), gone, RingState())
        val (s2, f) = BatteryAlerts.checkFlat(at(22, 1), gone, s1)
        assertTrue(notified(f) is RingMessage.Flat)
        val (_, back) = BatteryAlerts.onRing(at(22, 15), sit(34, at(22, 15).toInstant()), s2)
        assertTrue((back as? RingAction.Notify)?.message is RingMessage.Bedtime)
    }

    @Test fun reviewersEvening2AwayAcrossTheWholeCheckHour() {
        // Evening 2
        val away = sit(35, at(20, 10).toInstant(), linked = false, unlinkedSince = at(20, 15).toInstant())
        val (t1, _) = BatteryAlerts.checkFlat(at(20, 45), away, RingState())
        assertEquals(RingAction.None, BatteryAlerts.bedtimeCheckDue(at(21, 30), away, t1).second)
        val (t2, a) = BatteryAlerts.onRing(at(22, 40), sit(34, at(22, 40).toInstant()), t1)
        val b = BatteryAlerts.bedtimeCheckDue(at(22, 40), sit(34, at(22, 40).toInstant()), t2).second
        assertTrue(a is RingAction.Notify || b is RingAction.Notify)
    }

    @Test fun aReconnectReplacesTheFlatNoticeWithTheHonestStatus() {
        // Evening 1: the bedtime notice at 21:30, the flat notice at 22:01, back at 22:15.
        val gone = sit(35, at(21, 10).toInstant(), linked = false, unlinkedSince = at(21, 15).toInstant())
        val (s1, _) = BatteryAlerts.bedtimeCheckDue(at(21, 30), gone, RingState())
        val (sent, _) = BatteryAlerts.checkFlat(at(22, 1), gone, s1)
        val (e1, b1) = BatteryAlerts.onRing(at(22, 15), sit(34, at(22, 15).toInstant()), sent)
        assertEquals("already had: silent", RingAction.Notify(RingMessage.Bedtime(34, null, current = true), silent = true), b1)
        assertEquals("not a second bedtime check", at(21, 30).toInstant(), e1.bedtimeSentAt)
        assertFalse(e1.flatShowing || e1.replaceFlat)
        assertEquals("Your ring is at 34% · charge it before bed so tonight's sleep is recorded.", notified(b1).body)
        // Above 40%: cancelled.
        assertEquals(RingAction.Clear, BatteryAlerts.onRing(at(22, 15), sit(41, at(22, 15).toInstant()), sent).second)
        // At or below the threshold: the low words (the flat notice above the threshold wasn't the low alert, so outside
        // quiet hours this is the low alert itself, with its sound).
        val (l, low) = BatteryAlerts.onRing(at(22, 15), sit(25, at(22, 15).toInstant()), sent)
        assertEquals(RingAction.Notify(RingMessage.Low(25, nearBedtime = true), silent = false), low)
        assertTrue(l.notified)
        // Alerts switched off meanwhile: cancelled, nothing posted.
        assertEquals(RingAction.Clear, BatteryAlerts.onRing(at(22, 15), sit(34, at(22, 15).toInstant(), enabled = false), sent).second)

        // Evening 2: the flat notice at 20:45 held the 21:30 check back.
        val away = sit(35, at(20, 10).toInstant(), linked = false, unlinkedSince = at(20, 15).toInstant())
        val (held, _) = BatteryAlerts.checkFlat(at(20, 45), away, RingState())
        // Back at 22:40, after the 60 minutes: tonight's check runs now, with sound (it never went out).
        val (e2, b2) = BatteryAlerts.onRing(at(22, 40), sit(34, at(22, 40).toInstant()), held)
        assertEquals(RingAction.Notify(RingMessage.Bedtime(34, null, current = true), silent = false), b2)
        assertEquals("stamped with the check time it stands for (fix round 4)", at(21, 30).toInstant(), e2.bedtimeSentAt)
        assertEquals("and only once", RingAction.None, BatteryAlerts.bedtimeCheckDue(at(22, 41), sit(34, at(22, 40).toInstant()), e2).second)
        // Back at 23:30, inside quiet hours: the same, silently.
        assertEquals(RingAction.Notify(RingMessage.Bedtime(34, null, current = true), silent = true),
            BatteryAlerts.onRing(at(23, 30), sit(34, at(23, 30).toInstant()), held).second)
        // Back at 07:59 next day: still tonight. At 08:05 quiet hours have ended: the night is over, cancelled.
        assertTrue(BatteryAlerts.onRing(at(7, 59, day.plusDays(1)), sit(34, at(7, 59, day.plusDays(1)).toInstant()), held).second is RingAction.Notify)
        assertEquals(RingAction.Clear, BatteryAlerts.onRing(at(8, 5, day.plusDays(1)), sit(34, at(8, 5, day.plusDays(1)).toInstant()), held).second)
        // Back at 21:00, before tonight's check: cancelled, and the check at 21:30 runs as usual.
        val (early, c) = BatteryAlerts.onRing(at(21), sit(34, at(21).toInstant()), held)
        assertEquals(RingAction.Clear, c)
        assertTrue(BatteryAlerts.bedtimeCheckDue(at(21, 30), sit(34, at(21, 15).toInstant()), early).second is RingAction.Notify)
        // At or below the threshold at 23:30: the low words now without a sound, and the low alert itself at 08:00.
        val (night, n1) = BatteryAlerts.onRing(at(23, 30), sit(24, at(23, 30).toInstant()), held)
        assertEquals(RingAction.Notify(RingMessage.Low(24, nearBedtime = false), silent = true), n1)
        assertTrue(night.held)
        assertEquals(at(8, 0, day.plusDays(1)).toInstant(), night.heldUntil)
        val (_, morning) = BatteryAlerts.deliverHeld(at(8, 0, day.plusDays(1)), sit(24, at(7, 55, day.plusDays(1)).toInstant()), night)
        assertEquals(RingAction.Notify(RingMessage.Low(24, nearBedtime = false), silent = false), morning)
    }

    @Test fun aReconnectBeforeTheFreshReadingWaitsForIt() {
        // Evening 1, the link event first: the flat notice goes; the fresh reading brings the bedtime words.
        val gone = sit(35, at(21, 10).toInstant(), linked = false, unlinkedSince = at(21, 15).toInstant())
        val (s1, _) = BatteryAlerts.bedtimeCheckDue(at(21, 30), gone, RingState())
        val (s2, _) = BatteryAlerts.checkFlat(at(22, 1), gone, s1)
        // The stored reading (21:10) is over an hour old at 22:15: not current, so it waits.
        val (s3, a3) = BatteryAlerts.onReconnect(at(22, 15), sit(35, at(21, 10).toInstant()), s2)
        assertEquals(RingAction.None, a3)
        assertTrue(s3.replaceFlat)
        assertEquals(RingAction.None, BatteryAlerts.onRing(at(22, 15), sit(35, at(21, 10).toInstant()), s3).second)
        assertEquals(RingAction.Notify(RingMessage.Bedtime(34, null, current = true), silent = true),
            BatteryAlerts.onRing(at(22, 16), sit(34, at(22, 16).toInstant()), s3).second)
    }

    // ---- Fix round 4 (R120): a late check counts for its own night ----

    @Test fun aLateCheckInTheMorningLeavesTheNextEveningsCheck() {
        val d1 = day.plusDays(1)
        val away = sit(35, at(20, 10).toInstant(), linked = false, unlinkedSince = at(20, 15).toInstant())
        val (held, _) = BatteryAlerts.checkFlat(at(20, 45), away, RingState())
        val (m, late) = BatteryAlerts.onRing(at(7, 0, d1), sit(34, at(7, 0, d1).toInstant()), held)
        assertEquals(RingAction.Notify(RingMessage.Bedtime(34, null, current = true), silent = true), late)
        assertTrue(BatteryAlerts.bedtimeCheckDue(at(21, 30, d1), sit(30, at(21, 20, d1).toInstant()), m).second is RingAction.Notify)
    }

    /**
     * [Night] with the notifier's side as well, still pure: the link, the HELD, FLAT and BEDTIME alarms, notice 7300 and
     * every post with its sound. It drives the rules as BatteryNotifier does (decideLocked, onLinked, checkFlat,
     * onSyncAttempt, the alarms).
     */
    private class Wired(val test: RingBatteryAlertsTest) {
        var state = RingState()
        var pct: Int? = null
        var readAt: Instant? = null
        var linked = false
        var unlinkedSince: Instant? = null
        var connectFailing = false
        var shade: RingAction.Notify? = null
        val posts = mutableListOf<Pair<ZonedDateTime, RingAction.Notify>>()
        var heldAlarm: Instant? = null
        var flatAlarm: Instant? = null
        var bedtimeAlarm: ZonedDateTime? = null

        fun sit() = test.sit(pct, readAt, linked = linked, unlinkedSince = unlinkedSince, connectFailing = connectFailing)

        fun decide(now: ZonedDateTime, f: (ZonedDateTime, RingSituation, RingState) -> Pair<RingState, RingAction>) {
            val before = state
            val (s, a) = f(now, sit(), before)
            state = s
            when (a) {
                is RingAction.Notify -> { shade = a; posts += now to a }
                is RingAction.Hold -> heldAlarm = a.until.toInstant()
                RingAction.Clear -> shade = null
                RingAction.None -> Unit
            }
            if (before.flatShowing && !s.flatShowing && a !is RingAction.Notify && !s.replaceFlat && shade?.message is RingMessage.Flat) shade = null
            if (before.held && !s.held) heldAlarm = null
            if (!before.held && s.held && a !is RingAction.Hold) s.heldUntil?.let { heldAlarm = it }
        }

        fun checkFlat(now: ZonedDateTime) {
            decide(now, BatteryAlerts::checkFlat)
            BatteryAlerts.flatRecheckAt(now, sit(), state)?.let { flatAlarm = it }
        }

        fun syncAttempt(now: ZonedDateTime) {
            checkFlat(now)
            decide(now, BatteryAlerts::bedtimeCheckDue)
        }

        fun linkUp(now: ZonedDateTime) {
            linked = true; connectFailing = false; unlinkedSince = null; flatAlarm = null
            decide(now, BatteryAlerts::onReconnect)
        }

        fun linkDown(now: ZonedDateTime) {
            linked = false
            if (unlinkedSince == null) unlinkedSince = now.toInstant()
            flatAlarm = if (BatteryAlerts.flatAlarmWanted(sit(), state, now.toInstant())) unlinkedSince!!.plus(BatteryAlerts.UNLINKED_FOR) else null
        }

        fun reading(now: ZonedDateTime, p: Int) {
            pct = p; readAt = now.toInstant()
            decide(now, BatteryAlerts::onRing)
        }

        /** Every alarm due by [now], in time order, each run at its own time. */
        fun alarmsUpTo(now: ZonedDateTime) {
            while (true) {
                val due = listOfNotNull(heldAlarm?.let { it to 0 }, flatAlarm?.let { it to 1 }, bedtimeAlarm?.let { it.toInstant() to 2 })
                    .filter { !it.first.isAfter(now.toInstant()) }.minByOrNull { it.first } ?: return
                val t = due.first.atZone(test.zone)
                when (due.second) {
                    0 -> { heldAlarm = null; decide(t, BatteryAlerts::deliverHeld) }
                    1 -> { flatAlarm = null; checkFlat(t) }
                    else -> { decide(t, BatteryAlerts::bedtimeCheckDue); bedtimeAlarm = BatteryAlerts.nextBedtimeCheck(t, test.bed, test.quiet) }
                }
            }
        }
    }

    /**
     * One grid case: linked at [level], a sync every 15 minutes, the last reading 5 minutes before the link drops at
     * [drop]; away, a failed sync attempt every 15 minutes; back at [back] one point lower ([linkFirst]: the link event
     * before the handshake's reading), then a sync every 15 minutes, at 30% from noon, to 21:30 the next evening.
     * Returns the wiring and what 7300 showed once the night ended (08:00, after that minute's alarms and sync).
     */
    private fun gridNight(level: Int, drop: ZonedDateTime, back: ZonedDateTime, linkFirst: Boolean): Pair<Wired, RingAction.Notify?> {
        val w = Wired(this)
        val d1 = day.plusDays(1)
        val nightEnd = at(8, 0, d1)
        var atNightEnd: RingAction.Notify? = null
        val lastRead = drop.minusMinutes(5)
        var t = lastRead
        while (!t.minusMinutes(15).isBefore(at(16))) t = t.minusMinutes(15)
        w.bedtimeAlarm = BatteryAlerts.nextBedtimeCheck(t, bed, quiet)
        w.linked = true
        while (!t.isAfter(lastRead)) { w.alarmsUpTo(t); w.reading(t, level); w.syncAttempt(t); t = t.plusMinutes(15) }
        w.alarmsUpTo(drop)
        w.linkDown(drop)
        t = drop.plusMinutes(15)
        while (t.isBefore(back)) { w.alarmsUpTo(t); w.connectFailing = true; w.syncAttempt(t); t = t.plusMinutes(15) }
        w.alarmsUpTo(back)
        if (linkFirst) { w.linkUp(back); w.reading(back, level - 1) }
        else { w.linked = true; w.connectFailing = false; w.reading(back, level - 1); w.linkUp(back) }
        w.syncAttempt(back)
        if (back == nightEnd) atNightEnd = w.shade
        t = back.plusMinutes(15)
        while (!t.isAfter(at(21, 30, d1))) {
            w.alarmsUpTo(t)
            w.reading(t, if (t.isBefore(at(12, 0, d1))) level - 1 else 30)
            w.syncAttempt(t)
            if (t == nightEnd) atNightEnd = w.shade
            t = t.plusMinutes(15)
        }
        return w to atNightEnd
    }

    /**
     * Grid cases left for the owner (R120): a failing case is listed here, never fixed with a new rule. Owner decision:
     * at 26% the flat alert held from 23:00 sounds at 08:00, and the ring back at 25% in that same minute sounds the
     * first low alert too, so two sounds at 08:00 ((c)). Back at 08:15 instead, the same two sounds are 15 minutes apart.
     */
    private val ownerDecision: Set<String> = setOf(
        "level 26, lost 22:30, back 2026-12-01T08:00, link first",
        "level 26, lost 22:30, back 2026-12-01T08:00, reading first",
        "level 26, lost 22:45, back 2026-12-01T08:00, link first",
        "level 26, lost 22:45, back 2026-12-01T08:00, reading first",
        "level 26, lost 23:00, back 2026-12-01T08:00, link first",
        "level 26, lost 23:00, back 2026-12-01T08:00, reading first",
        "level 26, lost 23:15, back 2026-12-01T08:00, link first",
        "level 26, lost 23:15, back 2026-12-01T08:00, reading first",
        "level 26, lost 23:30, back 2026-12-01T08:00, link first",
        "level 26, lost 23:30, back 2026-12-01T08:00, reading first",
        "level 26, lost 23:45, back 2026-12-01T08:00, link first",
        "level 26, lost 23:45, back 2026-12-01T08:00, reading first",
    )

    @Test fun theGridEveryAwayAndBackTimeEndsTonightRightAndKeepsTomorrowsCheck() {
        val d1 = day.plusDays(1)
        val nightEnd = at(8, 0, d1)
        val step = 15L
        var cases = 0
        var skipped = 0
        val failures = mutableListOf<String>()
        for (level in listOf(26, 30, 35, 40)) {
            var drop = at(18)
            while (!drop.isAfter(at(23, 45))) {
                var back = drop.plusMinutes(15)
                while (!back.isAfter(at(9, 0, d1))) {
                    for (linkFirst in listOf(true, false)) {
                        val name = "level $level, lost ${drop.toLocalTime()}, back ${back.toLocalDateTime()}, ${if (linkFirst) "link first" else "reading first"}"
                        cases++
                        if (name in ownerDecision) { skipped++; continue }
                        val (w, shown) = gridNight(level, drop, back, linkFirst)
                        val words = { m: RingMessage -> m is RingMessage.Bedtime || m is RingMessage.Low }
                        // (a) Back before quiet hours end, at or below max(25, 40): the words with sound, or on 7300.
                        if (back.isBefore(nightEnd) && level - 1 <= maxOf(25, BatteryAlerts.BEDTIME_PCT)) {
                            val sounded = w.posts.any { (t, a) -> !t.isAfter(nightEnd) && !a.silent && words(a.message) }
                            if (!sounded && shown?.message?.let(words) != true) failures += "$name: (a) tonight ends with ${shown?.message}"
                        }
                        // (b) The next evening's check goes out at 21:30, with the ring linked at 30%.
                        if (w.posts.none { (t, a) -> t == at(21, 30, d1) && a.message is RingMessage.Bedtime && !a.silent }) {
                            failures += "$name: (b) no check at 21:30 next evening"
                        }
                        // (c) In quiet hours, no sound but the 08:00 held alert, and at most one.
                        val sounds = w.posts.filter { (t, a) -> !a.silent && !t.isBefore(at(23)) && !t.isAfter(nightEnd) }
                        if (sounds.size > 1 || sounds.any { it.first != nightEnd }) {
                            failures += "$name: (c) sounds ${sounds.map { "${it.first.toLocalTime()} ${it.second.message.title}" }}"
                        }
                    }
                    back = back.plusMinutes(step)
                }
                drop = drop.plusMinutes(step)
            }
        }
        println("battery grid: $cases cases, $skipped skipped for the owner, ${failures.size} failing")
        assertEquals("every owner case is still in the grid", ownerDecision.size, skipped)
        assertEquals("$cases cases; first failures:\n" + failures.take(40).joinToString("\n"), 0, failures.size)
    }

    // ---- Fix round 3, Minor 1: the flat alarm is armed for when a time block ends ----

    @Test fun theFlatRecheckIsWhenTheTimeBlockEnds() {
        // Inside 30 minutes of a bedtime notice: at 22:00.
        val gone = sit(35, at(21).toInstant(), linked = false, unlinkedSince = at(21, 1).toInstant())
        val (s, _) = BatteryAlerts.bedtimeCheckDue(at(21, 30), gone, RingState())
        assertEquals(at(22).toInstant(), BatteryAlerts.flatRecheckAt(at(21, 31), gone, s))
        // Inside 3 hours of the last flat notice: at its end (15:00).
        val (f1, _) = BatteryAlerts.checkFlat(at(12), sit(35, at(11, 25).toInstant(), linked = false, unlinkedSince = at(11, 30).toInstant()), RingState())
        val (f2, _) = BatteryAlerts.onRing(at(12, 15), sit(35, at(12, 15).toInstant()), f1)
        val again = sit(35, at(12, 15).toInstant(), linked = false, unlinkedSince = at(12, 20).toInstant())
        assertEquals(at(15).toInstant(), BatteryAlerts.flatRecheckAt(at(13), again, f2))
        // Both: the later end.
        assertEquals(at(15).toInstant(), BatteryAlerts.flatRecheckAt(at(13), again, f2.copy(bedtimeSentAt = at(12, 50).toInstant())))
        // Not only time: no recheck.
        assertNull("nothing blocks it", BatteryAlerts.flatRecheckAt(at(15), again, f2))
        assertNull("not 30 minutes yet", BatteryAlerts.flatRecheckAt(at(12, 40), again, f2))
        assertNull("already sent", BatteryAlerts.flatRecheckAt(at(13), again, f2.copy(flatNotified = true)))
        assertNull("Bluetooth off", BatteryAlerts.flatRecheckAt(at(13), again.copy(bluetoothOn = false), f2))
        assertNull("alerts off", BatteryAlerts.flatRecheckAt(at(13), again.copy(enabled = false), f2))
        assertNull("linked", BatteryAlerts.flatRecheckAt(at(13), sit(35, at(12, 55).toInstant()), f2))
    }

    // ---- Rule 7 ----

    @Test fun chargeFirstWhileLowOrPossiblyFlat() {
        val now = at(12).toInstant()
        assertTrue(BatteryAlerts.chargeFirst(sit(20, now.minusSeconds(60)), now))
        // A low reading 7 hours old isn't "low now" for Plan, but the ring having dropped after it is.
        val old = now.minus(Duration.ofHours(7))
        assertFalse(BatteryAlerts.chargeFirst(sit(20, old, linked = true), now))
        assertTrue(BatteryAlerts.chargeFirst(sit(20, old, linked = false, unlinkedSince = now.minus(Duration.ofHours(1))), now))
        assertFalse(BatteryAlerts.chargeFirst(sit(20, now, paired = false), now))
    }
}
