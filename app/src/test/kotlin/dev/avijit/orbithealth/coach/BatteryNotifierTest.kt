package dev.avijit.orbithealth.coach

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.BatteryAlerts.RingState
import dev.avijit.orbithealth.coach.BatteryNotifier.RingLive
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.RingBatteryEntity
import dev.avijit.orbithealth.prefs.PairedRing
import dev.avijit.orbithealth.prefs.Settings
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.sync.BootReceiver
import dev.avijit.orbithealth.sync.SyncState
import dev.avijit.orbithealth.sync.TransportKind
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The ring battery's Android wiring (fix round 1, Important 2): a real DataStore, the shadow alarm and notification
 * managers, and a fake link. Made-up readings only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BatteryNotifierTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val settings = Settings(app)
    private val zone = ZoneId.of("Europe/London")
    private val day = LocalDate.of(2026, 11, 30)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day): ZonedDateTime = d.atTime(h, m).atZone(zone)

    /** Unlinked, the app alone reaching for the ring, and its reconnects failing. */
    private val gone = RingLive(linked = false, exclusive = true, connectFailing = true)
    private val up = RingLive(linked = true, exclusive = true, connectFailing = false)
    private var live = gone
    private var seen: SettingsSnapshot? = null
    private var bluetooth = true
    private fun notifier() = BatteryNotifier(app, settings, live = { s -> seen = s; live }, bluetoothUsable = { bluetooth })

    private val alarmManager get() = app.getSystemService(AlarmManager::class.java)
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private fun alarms(action: String) = shadowOf(alarmManager).scheduledAlarms.filter { shadowOf(it.operation).savedIntent.action == action }

    /** The ring notices showing now (id 7300), then cleared, so each step's posts can be counted. */
    private fun posted(): List<Notification> {
        val shown = shadowOf(nm).allNotifications.toList()
        nm.cancelAll()
        return shown
    }
    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val Notification.body get() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    private fun state() = runBlocking { settings.current().ringAlertState }

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        runBlocking {
            settings.clearAll()
            settings.setPairedRing(PairedRing("ycbt", "C3:1A:00:00:A1:B2", null))
            settings.setBedtimeTarget(LocalTime.of(23, 0))
            settings.setQuietHours(LocalTime.of(23, 0), LocalTime.of(8, 0))
        }
    }

    /** The settings store is one per process: leave no paired ring behind for the next test class's app. */
    @After fun tearDown() {
        BatteryNotifier.forTests = null
        runBlocking { settings.clearAll() }
    }

    // ---- 1. The drop time is stored, and survives a new notifier (process death) ----

    @Test fun theDropTimeIsStoredAcrossANewNotifier() = runBlocking {
        val t0 = at(6, 50).toInstant()
        settings.setRingBattery(20, at(6, 43).toInstant()) // low enough for rule 4, so the alarm is worth arming
        notifier().onLinked(false, t0)
        // A new process: the link is seen down again ten minutes later. The first moment is kept.
        notifier().onLinked(false, t0.plus(Duration.ofMinutes(10)))
        assertEquals(t0, settings.current().ringUnlinkedSince)
        assertEquals(t0.plus(Duration.ofMinutes(30)).toEpochMilli(), alarms(BatteryNotifier.ACTION_FLAT).single().triggerAtTime)
        // Linked again: both cleared.
        notifier().onLinked(true, t0.plus(Duration.ofMinutes(20)))
        assertNull(settings.current().ringUnlinkedSince)
        assertTrue(alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
    }

    @Test fun noDropTimeWithoutAPairedRing() = runBlocking {
        settings.setPairedRing(null)
        notifier().onLinked(false, at(7).toInstant())
        assertNull(settings.current().ringUnlinkedSince)
        assertTrue(alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
    }

    // ---- 2. rearm() with past and future holds ----

    @Test fun rearmSendsAPastHoldOnceAndNeverSaysIsAt() = runBlocking {
        settings.setRingBattery(20, at(4, 43).toInstant())
        settings.setRingAlertState(RingState(held = true, heldUntil = at(8).toInstant()))
        notifier().rearm(at(9))
        val shown = posted()
        assertEquals(1, shown.size)
        assertFalse(shown.single().body, shown.single().body.contains("is at"))
        assertEquals("Your ring was at 20% when last seen, 4 hr ago · charge it so tonight's sleep is recorded.", shown.single().body)
        assertFalse(state().held)
        assertTrue(state().notified)
        assertTrue(alarms(BatteryNotifier.ACTION_HELD).isEmpty())
        // And again: nothing more.
        notifier().rearm(at(9, 5))
        assertTrue(posted().isEmpty())
    }

    @Test fun rearmInsideQuietHoursKeepsAFutureHold() = runBlocking {
        settings.setRingBattery(20, at(4, 43).toInstant())
        settings.setRingAlertState(RingState(held = true, heldUntil = at(8).toInstant()))
        notifier().rearm(at(5))
        assertTrue(posted().isEmpty())
        assertEquals(at(8).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_HELD).single().triggerAtTime)
        assertTrue(state().held)
    }

    @Test fun rearmDeliversAHoldAfterABackwardClockCorrection() = runBlocking {
        // The clock was two days fast when it was held. Now it's right, and outside quiet hours.
        settings.setRingBattery(20, at(9).toInstant())
        settings.setRingAlertState(RingState(held = true, heldUntil = at(8, 0, day.plusDays(2)).toInstant()))
        notifier().rearm(at(10))
        assertEquals(1, posted().size)
        assertFalse(state().held)
        assertTrue(alarms(BatteryNotifier.ACTION_HELD).isEmpty())
    }

    @Test fun rearmAfterATimeZoneChangeDeliversOrMovesTheHold() = runBlocking {
        settings.setRingBattery(20, at(23, 40).toInstant())
        settings.setRingAlertState(RingState(held = true, heldUntil = at(8, 0, day.plusDays(1)).toInstant()))
        // New York at 02:00 (07:00 in London): still quiet there, so the hold moves to 08:00 New York time.
        val ny = at(7, 0, day.plusDays(1)).withZoneSameInstant(ZoneId.of("America/New_York"))
        notifier().rearm(ny)
        assertTrue(posted().isEmpty())
        val until = ny.toLocalDate().atTime(8, 0).atZone(ny.zone).toInstant()
        assertEquals(until, state().heldUntil)
        assertEquals(until.toEpochMilli(), alarms(BatteryNotifier.ACTION_HELD).single().triggerAtTime)
        // Then Tokyo at 18:00 (09:00 in London): outside quiet hours, so it goes out now.
        notifier().rearm(at(9, 0, day.plusDays(1)).withZoneSameInstant(ZoneId.of("Asia/Tokyo")))
        assertEquals(1, posted().size)
        assertFalse(state().held)
    }

    // ---- 3. The 30 Nov night, through the notifier ----

    @Test fun the30NovNightGivesExactlyOneFlatNotice() = runBlocking {
        val n = notifier()
        // 04:43, linked: a low reading in quiet hours is held until 08:00.
        live = up
        settings.setRingBattery(20, at(4, 43).toInstant())
        n.onRingReading(at(4, 43))
        assertTrue(posted().isEmpty())
        assertEquals(at(8).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_HELD).single().triggerAtTime)
        // Syncs over the held link read 20% until 06:43.
        var t = at(4, 58)
        while (!t.isAfter(at(6, 43))) {
            settings.setRingBattery(20, t.toInstant()); n.onRingReading(t); t = t.plusMinutes(15)
        }
        // 06:50: the link drops; reconnects fail with the backoff, and each attempt checks.
        live = gone
        n.onLinked(false, at(6, 50).toInstant())
        for (attempt in listOf(at(6, 51), at(6, 52), at(6, 54), at(6, 58), at(7, 6), at(7, 21), at(7, 36), at(7, 51))) {
            n.onSyncAttempt(attempt)
            assertTrue("held in quiet hours at $attempt", posted().isEmpty())
        }
        // The held alarm fires at 08:00: the flat-ring words with the age.
        n.deliverHeld(at(8))
        val shown = posted()
        assertEquals(1, shown.size)
        assertEquals(BatteryAlerts.FLAT_TITLE, shown.single().title)
        assertEquals("Your ring may be flat or out of range · last seen at 20%, 1 hr ago.", shown.single().body)
        // The flat alarm and more attempts until noon: nothing more.
        n.checkFlat(at(8, 1))
        t = at(8, 6)
        while (t.isBefore(at(12))) { n.onSyncAttempt(t); t = t.plusMinutes(15) }
        assertTrue(posted().isEmpty())
        assertTrue(state().flatNotified)
    }

    // ---- 4. Forgetting the ring ----

    @Test fun forgetRingCancelsItsAlarmsAndNotice() = runBlocking {
        val n = notifier()
        live = up
        settings.setRingBattery(20, at(9).toInstant())
        n.onRingReading(at(9, 30)) // a notice
        assertEquals(1, shadowOf(nm).allNotifications.size)
        settings.setRingAlertState(RingState(held = true, heldUntil = at(8, 0, day.plusDays(1)).toInstant()))
        n.rearm(at(23, 30)) // held until 08:00: an alarm
        n.onLinked(false, at(23, 30).toInstant()) // the flat check: an alarm
        assertEquals(1, alarms(BatteryNotifier.ACTION_HELD).size)
        assertEquals(1, alarms(BatteryNotifier.ACTION_FLAT).size)
        n.forgetRing()
        assertTrue(alarms(BatteryNotifier.ACTION_HELD).isEmpty())
        assertTrue(alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    // ---- The bedtime check (Important 1) ----

    @Test fun theBedtimeAlarmAlwaysArmsTomorrowsEvenIfTheCheckFails() = runBlocking {
        settings.setRingBattery(30, at(21).toInstant())
        val broken = BatteryNotifier(app, settings, live = { throw IllegalStateException("made-up failure") }, bluetoothUsable = { true })
        runCatching { broken.bedtimeCheck(at(21, 30)) }
        assertEquals(at(21, 30, day.plusDays(1)).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_BEDTIME).single().triggerAtTime)
    }

    @Test fun aLateBedtimeAlarmInQuietHoursIsSilentWithThePublicVersion() = runBlocking {
        // The reviewer's case: bedtime 23:00, quiet from 21:35, so the check is at 21:20. The alarm comes at 21:36.
        settings.setQuietHours(LocalTime.of(21, 35), LocalTime.of(8, 0))
        settings.setRingBattery(35, at(21).toInstant())
        live = up
        notifier().bedtimeCheck(at(21, 36))
        val n = posted().single()
        assertEquals(BatteryAlerts.BEDTIME_TITLE, n.title)
        assertEquals("silent", Notification.GROUP_ALERT_SUMMARY, n.groupAlertBehavior)
        assertEquals("in the silent group", androidx.core.app.NotificationCompat.GROUP_KEY_SILENT, n.group)
        assertEquals(ReminderScheduler.PUBLIC_TEXT, n.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        assertEquals(at(21, 20, day.plusDays(1)).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_BEDTIME).single().triggerAtTime)
        // An on-time one has its usual sound.
        settings.setQuietHours(LocalTime.of(23, 0), LocalTime.of(8, 0))
        settings.setRingBattery(35, at(21, 0, day.plusDays(1)).toInstant())
        notifier().bedtimeCheck(at(21, 30, day.plusDays(1)))
        val loud = posted().single()
        assertFalse(loud.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY)
        assertNull(loud.group)
    }

    @Test fun aRestartAfterTheCheckTimeStillSendsIt() = runBlocking {
        settings.setRingBattery(30, at(20).toInstant())
        notifier().rearm(at(22, 10))
        assertEquals(BatteryAlerts.BEDTIME_TITLE, posted().single().title)
        assertEquals(at(21, 30, day.plusDays(1)).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_BEDTIME).single().triggerAtTime)
        // A sync attempt soon after doesn't send it again.
        notifier().onSyncAttempt(at(22, 20))
        assertTrue(posted().isEmpty())
    }

    @Test fun aSyncAttemptCatchesUpALostBedtimeAlarm() = runBlocking {
        settings.setRingBattery(30, at(20).toInstant())
        notifier().onSyncAttempt(at(21, 50))
        assertEquals(BatteryAlerts.BEDTIME_TITLE, posted().single().title)
        assertNotNull(state().bedtimeSentAt)
    }

    // ---- Minor 1: the 30 minutes restart while Bluetooth is unusable or nothing was tried ----

    @Test fun theThirtyMinutesRestartWhileBluetoothIsOffWithNoAlarmLoop() = runBlocking {
        settings.setRingBattery(20, at(9).toInstant())
        settings.setRingUnlinkedSince(at(10).toInstant())
        bluetooth = false
        notifier().onLinked(false, at(10).toInstant())
        notifier().rearm(at(10, 1))
        assertTrue("no alarm while Bluetooth is off", alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
        notifier().checkFlat(at(11))
        assertTrue(posted().isEmpty())
        assertEquals(at(11).toInstant(), settings.current().ringUnlinkedSince)
        assertTrue("the restart doesn't arm another alarm", alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
        // Bluetooth back on, reconnects failing: the alert comes 30 minutes from then, not at once.
        bluetooth = true
        notifier().onSyncAttempt(at(11, 10))
        assertTrue(posted().isEmpty())
        notifier().onSyncAttempt(at(11, 30))
        assertEquals(BatteryAlerts.FLAT_TITLE, posted().single().title)
    }

    @Test fun withNoAttemptMadeTheClockIsKeptAndTheFirstFailedAttemptAlerts() = runBlocking {
        settings.setRingBattery(20, at(9).toInstant())
        settings.setRingUnlinkedSince(at(10).toInstant())
        // The cold-start race (Minor 2): the check may see Idle or Connecting. Both give the same answer.
        for (seen in listOf(SyncState.Idle, SyncState.Connecting)) {
            live = BatteryNotifier.ringLive(seen, linked = false, kind = TransportKind.BLE, vendorAppInstalled = false)
            notifier().checkFlat(at(11))
            assertTrue("$seen", posted().isEmpty())
            assertEquals("$seen", at(10).toInstant(), settings.current().ringUnlinkedSince)
        }
        // The first attempt fails to connect at 11:01: the drop is an hour old, so the alert goes out now.
        live = BatteryNotifier.ringLive(SyncState.Failed("${SyncState.Failed.CONNECT}timeout"), false, TransportKind.BLE, false)
        notifier().onSyncAttempt(at(11, 1))
        assertEquals(BatteryAlerts.FLAT_TITLE, posted().single().title)
    }

    @Test fun noFlatAlarmWithAlertsOffInCoexistenceOrOnceSent() = runBlocking {
        settings.setRingBattery(20, at(9).toInstant())
        // Alerts off.
        settings.setBatteryAlerts(false)
        notifier().onLinked(false, at(10).toInstant())
        notifier().checkFlat(at(10, 30)); notifier().rearm(at(10, 31))
        assertTrue(alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
        // Coexistence: the vendor app may hold the ring.
        settings.setBatteryAlerts(true)
        live = gone.copy(exclusive = false)
        notifier().onLinked(false, at(10, 40).toInstant())
        notifier().checkFlat(at(11)); notifier().rearm(at(11, 1))
        assertTrue(alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
        // Exclusive: armed; once the flat alert has gone out, not again.
        live = gone
        notifier().rearm(at(11, 2))
        assertEquals(1, alarms(BatteryNotifier.ACTION_FLAT).size)
        notifier().checkFlat(at(11, 3))
        assertEquals(BatteryAlerts.FLAT_TITLE, posted().single().title)
        notifier().rearm(at(11, 4))
        assertTrue(alarms(BatteryNotifier.ACTION_FLAT).isEmpty())
    }

    // ---- Fix round 2, Important 1 (R113), through the notifier ----

    @Test fun theReviewersEveningGetsTheBedtimeNoticeAndTheLowAlert() = runBlocking {
        val n = notifier()
        val shade = { shadowOf(nm).allNotifications.map { it.title } }
        live = up
        settings.setRingBattery(35, at(19, 55).toInstant()); n.onRingReading(at(19, 55))
        // 20:00: the phone is left in another room. 20:30: "may be flat or out of range".
        live = gone
        n.onLinked(false, at(20).toInstant())
        n.onSyncAttempt(at(20, 10)); n.onSyncAttempt(at(20, 30)); n.checkFlat(at(20, 30))
        assertEquals(listOf(BatteryAlerts.FLAT_TITLE), shade())
        // 20:45: back in range at 35%. The flat notice goes.
        live = up
        n.onLinked(true, at(20, 45).toInstant())
        settings.setRingBattery(35, at(20, 45).toInstant()); n.onRingReading(at(20, 45))
        assertTrue(shade().isEmpty())
        settings.setRingBattery(35, at(21, 15).toInstant()); n.onRingReading(at(21, 15))
        // 21:30: notice 7300 is the bedtime check, not empty.
        n.bedtimeCheck(at(21, 30))
        assertEquals(listOf(BatteryAlerts.BEDTIME_TITLE), shade())
        assertEquals(1, shadowOf(nm).activeNotifications.count { it.id == BatteryNotifier.RING_ID })
        nm.cancelAll()
        // 22:00: 25%, the low alert still fires.
        settings.setRingBattery(25, at(22).toInstant()); n.onRingReading(at(22))
        assertEquals("Your ring is at 25% and bedtime is close · charge it now so tonight's sleep is recorded.", posted().single().body)
    }

    @Test fun aWithdrawnFlatThatReplacedTheLowNoticePutsItBackSilently() = runBlocking {
        for (linkFirst in listOf(true, false)) {
            settings.setRingAlertState(RingState()); nm.cancelAll()
            val n = notifier()
            live = up
            settings.setRingBattery(20, at(10).toInstant()); n.onRingReading(at(10)) // the low alert, with sound
            assertFalse(posted().single().groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY)
            live = gone
            n.onLinked(false, at(10, 5).toInstant())
            n.onSyncAttempt(at(10, 35)) // the flat notice replaces it
            assertEquals(BatteryAlerts.FLAT_TITLE, shadowOf(nm).allNotifications.single().title)
            // 10:50: back with 19%, the link event and the handshake's reading in either order.
            live = up
            settings.setRingBattery(19, at(10, 50).toInstant())
            if (linkFirst) { n.onLinked(true, at(10, 50).toInstant()); n.onRingReading(at(10, 50)) }
            else { n.onRingReading(at(10, 50)); n.onLinked(true, at(10, 50).toInstant()) }
            val back = posted().single()
            assertEquals("linkFirst=$linkFirst", "Your ring is at 19% · charge it today so tonight's sleep is recorded.", back.body)
            assertEquals("silent", Notification.GROUP_ALERT_SUMMARY, back.groupAlertBehavior)
            settings.setRingUnlinkedSince(null)
        }
    }

    // ---- Fix round 3 (R115): a reconnect shows the honest status, through the notifier ----

    @Test fun evening1ThroughTheNotifierLeavesTheBedtimeWordsSilentlyAfterTheReconnect() = runBlocking {
        for (linkFirst in listOf(true, false)) {
            settings.setRingAlertState(RingState()); settings.setRingUnlinkedSince(null); nm.cancelAll()
            val n = notifier()
            val ring = { shadowOf(nm).activeNotifications.filter { it.id == BatteryNotifier.RING_ID }.map { it.notification } }
            live = up
            settings.setRingBattery(35, at(21, 10).toInstant()); n.onRingReading(at(21, 10))
            // 21:15: a bath; the phone stays in another room.
            live = gone
            n.onLinked(false, at(21, 15).toInstant())
            n.bedtimeCheck(at(21, 30))
            assertEquals(BatteryAlerts.BEDTIME_TITLE, ring().single().title)
            n.onSyncAttempt(at(22, 1))
            assertEquals(BatteryAlerts.FLAT_TITLE, ring().single().title)
            // 22:15: back in range at 34%, the link event and the handshake's reading in either order.
            live = up
            settings.setRingBattery(34, at(22, 15).toInstant())
            if (linkFirst) { n.onLinked(true, at(22, 15).toInstant()); n.onRingReading(at(22, 15)) }
            else { n.onRingReading(at(22, 15)); n.onLinked(true, at(22, 15).toInstant()) }
            val shown = ring()
            assertEquals("linkFirst=$linkFirst: 7300 isn't empty", 1, shown.size)
            assertEquals("Your ring is at 34% · charge it before bed so tonight's sleep is recorded.", shown.single().body)
            assertEquals("silent", Notification.GROUP_ALERT_SUMMARY, shown.single().groupAlertBehavior)
        }
    }

    @Test fun aLowReconnectInQuietHoursIsSilentNowAndTheLowAlertSoundsAt8() = runBlocking {
        val n = notifier()
        live = up
        settings.setRingBattery(35, at(20, 10).toInstant()); n.onRingReading(at(20, 10))
        live = gone
        n.onLinked(false, at(20, 15).toInstant())
        n.onSyncAttempt(at(20, 45))
        assertEquals(BatteryAlerts.FLAT_TITLE, posted().single().title)
        // 23:30: back at 24% inside quiet hours. The low words, without a sound, and the alert held for 08:00.
        live = up
        settings.setRingBattery(24, at(23, 30).toInstant())
        n.onLinked(true, at(23, 30).toInstant()); n.onRingReading(at(23, 30))
        val night = posted().single()
        assertEquals("Your ring is at 24% · charge it today so tonight's sleep is recorded.", night.body)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, night.groupAlertBehavior)
        assertEquals(at(8, 0, day.plusDays(1)).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_HELD).single().triggerAtTime)
        settings.setRingBattery(24, at(7, 55, day.plusDays(1)).toInstant())
        n.deliverHeld(at(8, 0, day.plusDays(1)))
        val morning = posted().single()
        assertEquals(BatteryAlerts.ringTitle(), morning.title)
        assertFalse("with sound", morning.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY)
    }

    // ---- Fix round 3, Minor 1: the flat alarm is armed for when a time block ends ----

    @Test fun aFlatAlarmInsideTheBedtimeBlockIsArmedForItsEnd() = runBlocking {
        val n = notifier()
        live = up
        settings.setRingBattery(35, at(21).toInstant()); n.onRingReading(at(21))
        live = gone
        n.onLinked(false, at(21, 1).toInstant())
        assertEquals(at(21, 31).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_FLAT).single().triggerAtTime)
        n.bedtimeCheck(at(21, 30))
        posted()
        // The alarm fires at 21:31, inside the 30 minutes after the bedtime notice: nothing now, armed for 22:00.
        n.checkFlat(at(21, 31))
        assertTrue(posted().isEmpty())
        assertEquals(at(22).toInstant().toEpochMilli(), alarms(BatteryNotifier.ACTION_FLAT).single().triggerAtTime)
        n.checkFlat(at(22))
        assertEquals(BatteryAlerts.FLAT_TITLE, posted().single().title)
    }

    // ---- Minor 2: the mode comes from the settings step read ----

    @Test fun theLinkIsJudgedFromTheSnapshotStepRead() = runBlocking {
        settings.setRingBattery(20, at(9).toInstant())
        notifier().checkFlat(at(10))
        assertEquals("C3:1A:00:00:A1:B2", seen?.ringAddress)
    }

    // ---- Minor 3: stale ring notices are withdrawn ----

    @Test fun aReconnectLeavesTheFlatNoticeToTheHonestStatusAndNeverTouchesABedtimeOne() = runBlocking {
        settings.setRingBattery(20, at(9).toInstant())
        settings.setRingUnlinkedSince(at(10).toInstant())
        val n = notifier()
        n.checkFlat(at(10, 30))
        assertEquals(BatteryAlerts.FLAT_TITLE, shadowOf(nm).allNotifications.single().title)
        // Fix round 4 (R120, Minor 1): the link alone doesn't withdraw it; the next current reading replaces it.
        n.onLinked(true, at(10, 40).toInstant())
        assertEquals(BatteryAlerts.FLAT_TITLE, shadowOf(nm).allNotifications.single().title)
        live = up
        settings.setRingBattery(20, at(10, 41).toInstant())
        n.onRingReading(at(10, 41))
        assertEquals(BatteryAlerts.ringTitle(), shadowOf(nm).allNotifications.single().title)
        // A bedtime notice stays when the ring reconnects.
        settings.setRingBattery(30, at(21).toInstant())
        live = up
        n.bedtimeCheck(at(21, 30))
        n.onLinked(false, at(21, 40).toInstant())
        n.onLinked(true, at(21, 45).toInstant())
        assertEquals(BatteryAlerts.BEDTIME_TITLE, shadowOf(nm).allNotifications.single().title)
    }

    // ---- Fix round 4 (R120, Minor 1): a link with no reading leaves the flat notice to the honest status ----

    /** Evening 2: the flat notice at 20:45 is on the shade and held the 21:30 check back. */
    private suspend fun evening2FlatShowingOnTheShade(n: BatteryNotifier) {
        live = up
        settings.setRingBattery(35, at(20, 10).toInstant()); n.onRingReading(at(20, 10))
        live = gone
        n.onLinked(false, at(20, 15).toInstant())
        n.onSyncAttempt(at(20, 45))
        n.bedtimeCheck(at(21, 30))
        val ring = shadowOf(nm).activeNotifications.filter { it.id == BatteryNotifier.RING_ID }
        assertEquals("the check was held back", BatteryAlerts.FLAT_TITLE, ring.single().notification.title)
    }

    @Test fun aLinkWithNoReadingLeavesTheFlatNoticeShowing() = runBlocking {
        val n = notifier()
        evening2FlatShowingOnTheShade(n)
        // 22:40: the link comes up, but no reading comes with it (a light handshake).
        live = up
        n.onLinked(true, at(22, 40).toInstant())
        val ring = shadowOf(nm).activeNotifications.filter { it.id == BatteryNotifier.RING_ID }
        assertEquals("7300 isn't emptied by the link alone", BatteryAlerts.FLAT_TITLE, ring.single().notification.title)
        assertTrue(state().replaceFlat)
    }

    @Test fun aLinkThenAReadingReplacesTheFlatNoticeWithTheHonestStatus() = runBlocking {
        val n = notifier()
        evening2FlatShowingOnTheShade(n)
        live = up
        n.onLinked(true, at(22, 40).toInstant())
        settings.setRingBattery(34, at(22, 41).toInstant())
        n.onRingReading(at(22, 41))
        val shown = shadowOf(nm).activeNotifications.filter { it.id == BatteryNotifier.RING_ID }.single().notification
        assertEquals(BatteryAlerts.BEDTIME_TITLE, shown.title)
        assertEquals("Your ring is at 34% · charge it before bed so tonight's sleep is recorded.", shown.body)
        assertFalse("tonight's check never went out: with sound", shown.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY)
        assertFalse(state().replaceFlat)
    }

    @Test fun aRechargeWithdrawsTheNotice() = runBlocking {
        live = up
        settings.setRingBattery(20, at(10).toInstant())
        val n = notifier()
        n.onRingReading(at(10))
        assertEquals(1, shadowOf(nm).allNotifications.size)
        settings.setRingBattery(80, at(11).toInstant())
        n.onRingReading(at(11))
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
        assertFalse(state().notified)
    }

    // ---- BootReceiver really re-arms ----

    @Test fun bootRearmsTheBatteryAlarms() = runBlocking {
        // The receiver uses the real clock: a reading and a due time a minute ago.
        val minuteAgo = Instant.now().minusSeconds(60)
        settings.setRingBattery(20, minuteAgo)
        settings.setRingAlertState(RingState(held = true, heldUntil = minuteAgo))
        BootReceiver.rearmBattery(Intent.ACTION_SCREEN_ON, notifier())
        assertTrue(posted().isEmpty())
        assertTrue(alarms(BatteryNotifier.ACTION_BEDTIME).isEmpty())
        BootReceiver.rearmBattery(Intent.ACTION_BOOT_COMPLETED, notifier())
        // ZonedDateTime.now(): whatever the time, the bedtime check is armed and the hold is either sent or re-armed.
        assertEquals(1, alarms(BatteryNotifier.ACTION_BEDTIME).size)
        assertTrue(shadowOf(nm).allNotifications.size + alarms(BatteryNotifier.ACTION_HELD).size == 1)
    }

    /** Delivers [intent] to its receiver as the system would, then waits for the receiver's background work. */
    private fun broadcast(intent: Intent, done: () -> Boolean) {
        app.sendBroadcast(intent)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val until = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < until) {
            Thread.sleep(20)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test fun bootReceiverOnReceiveRearmsTheBatteryAlarms() = runBlocking {
        BatteryNotifier.forTests = notifier()
        // A screen-on broadcast to the same receiver: ignored.
        broadcast(Intent(Intent.ACTION_SCREEN_ON).setClass(app, BootReceiver::class.java)) { false }
        assertTrue(alarms(BatteryNotifier.ACTION_BEDTIME).isEmpty())
        // A reboot: the bedtime check is armed by onReceive itself.
        broadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setClass(app, BootReceiver::class.java)) { alarms(BatteryNotifier.ACTION_BEDTIME).isNotEmpty() }
        assertEquals(1, alarms(BatteryNotifier.ACTION_BEDTIME).size)
    }

    // ---- Fix round 2, Minor 3: each battery alarm reaches the right method ----

    private fun batteryAlarm(action: String) = Intent(action).setClass(app, BatteryReceiver::class.java)

    @Test fun theHeldAlarmDeliversTheHeldAlertAndNothingElse() = runBlocking {
        settings.setQuietHours(LocalTime.of(3, 0), LocalTime.of(3, 0)) // none: the receiver uses the real clock
        settings.setRingBattery(20, Instant.now().minusSeconds(60))
        settings.setRingAlertState(RingState(held = true, heldUntil = Instant.now().minusSeconds(60)))
        val dropped = Instant.now().minus(Duration.ofHours(1))
        settings.setRingUnlinkedSince(dropped)
        bluetooth = false // unlinked with Bluetooth off, the flat check would restart the drop time; delivering the hold doesn't
        live = gone
        BatteryNotifier.forTests = notifier()
        broadcast(batteryAlarm(BatteryNotifier.ACTION_HELD)) { shadowOf(nm).allNotifications.isNotEmpty() }
        assertEquals("Ring battery low", shadowOf(nm).allNotifications.single().title)
        assertFalse(state().held)
        assertEquals(dropped.toEpochMilli(), settings.current().ringUnlinkedSince?.toEpochMilli())
        assertTrue(alarms(BatteryNotifier.ACTION_BEDTIME).isEmpty())
    }

    @Test fun theBedtimeAlarmRunsTheBedtimeCheck() = runBlocking {
        BatteryNotifier.forTests = notifier()
        broadcast(batteryAlarm(BatteryNotifier.ACTION_BEDTIME)) { alarms(BatteryNotifier.ACTION_BEDTIME).isNotEmpty() }
        assertEquals("tomorrow's is armed", 1, alarms(BatteryNotifier.ACTION_BEDTIME).size)
    }

    @Test fun theFlatAlarmRunsTheFlatCheck() = runBlocking {
        settings.setQuietHours(LocalTime.of(3, 0), LocalTime.of(3, 0))
        settings.setRingBattery(20, Instant.now().minus(Duration.ofHours(2)))
        settings.setRingUnlinkedSince(Instant.now().minus(Duration.ofHours(1)))
        live = gone
        BatteryNotifier.forTests = notifier()
        broadcast(batteryAlarm(BatteryNotifier.ACTION_FLAT)) { shadowOf(nm).allNotifications.isNotEmpty() }
        assertEquals(BatteryAlerts.FLAT_TITLE, shadowOf(nm).allNotifications.single().title)
        assertTrue(alarms(BatteryNotifier.ACTION_BEDTIME).isEmpty())
    }

    @Test fun ringLiveIsAPureFunctionOfTheEnginesStateTheLinkAndTheMode() {
        val failed = SyncState.Failed("${SyncState.Failed.CONNECT}timeout")
        assertEquals(RingLive(linked = false, exclusive = true, connectFailing = true), BatteryNotifier.ringLive(failed, false, TransportKind.BLE, false))
        assertEquals(RingLive(linked = true, exclusive = true, connectFailing = false), BatteryNotifier.ringLive(SyncState.Synced(Instant.EPOCH), true, TransportKind.BLE, false))
        assertFalse("the vendor app is installed", BatteryNotifier.ringLive(failed, false, TransportKind.BLE, true).exclusive)
        assertFalse("the developer bridge", BatteryNotifier.ringLive(failed, false, TransportKind.DEBUG_BRIDGE, false).exclusive)
        assertFalse("the ring is busy", BatteryNotifier.ringLive(SyncState.RingBusy, false, TransportKind.BLE, false).exclusive)
        assertFalse("a failed sync isn't a failed connect", BatteryNotifier.ringLive(SyncState.Failed("sync: x"), false, TransportKind.BLE, false).connectFailing)
        // Idle and Connecting (the cold-start race) are judged the same.
        assertEquals(BatteryNotifier.ringLive(SyncState.Idle, false, TransportKind.BLE, false), BatteryNotifier.ringLive(SyncState.Connecting, false, TransportKind.BLE, false))
    }

    // ---- 5. History on Room, and clear-on-forget ----

    @Test fun historyIsSavedPrunedAndClearedWhenTheRingIsForgotten() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, OrbitDatabase::class.java).build()
        db.openHelper.writableDatabase // open it first
        try {
            val dao = db.ringBatteryDao()
            val n = notifier()
            val log = RingBatteryLog(settings, { dao }, n)
            val t = at(10)
            dao.insert(RingBatteryEntity(t.minusDays(31).toInstant().toEpochMilli(), 90)) // older than 30 days
            dao.insert(RingBatteryEntity(t.minusDays(29).toInstant().toEpochMilli(), 88))
            live = up
            log.record(60, t)
            log.record(60, t.plusMinutes(5)) // same %, under 15 minutes: no row
            log.record(59, t.plusMinutes(6)) // changed: a row
            log.record(59, t.plusMinutes(21)) // 15 minutes on: a row
            log.record(20, t.plusMinutes(30)) // low: stored, then the alert
            val rows = dao.since(0)
            assertEquals(listOf(88, 60, 59, 59, 20), rows.map { it.pct })
            assertEquals(t.plusMinutes(30).toInstant(), settings.current().ringBatteryAt)
            assertEquals(20, settings.current().ringBatteryPct)
            assertEquals(1, shadowOf(nm).allNotifications.size)
            // The ring is replaced: alarms, notice and history go.
            settings.setRingAlertState(RingState(held = true, heldUntil = at(8, 0, day.plusDays(1)).toInstant()))
            n.rearm(at(23, 30))
            log.followPairedRing(flowOf("C3:1A:00:00:A1:B2", "C3:1A:00:00:A1:B2", "D4:2B:00:00:C3:D4"))
            assertTrue(dao.since(0).isEmpty())
            assertTrue(shadowOf(nm).allNotifications.isEmpty())
            assertTrue(alarms(BatteryNotifier.ACTION_HELD).isEmpty())
            // First seen (app start) is not a change: nothing is cleared.
            dao.insert(RingBatteryEntity(t.toInstant().toEpochMilli(), 50))
            log.followPairedRing(flowOf("D4:2B:00:00:C3:D4"))
            assertEquals(1, dao.since(0).size)
            log.followPairedRing(flowOf(null))
            assertEquals(1, dao.since(0).size)
            log.followPairedRing(flowOf("D4:2B:00:00:C3:D4", null)) // forgotten
            assertTrue(dao.since(0).isEmpty())
        } finally {
            db.close() // nothing runs in the background: every call above has returned
        }
    }
}
