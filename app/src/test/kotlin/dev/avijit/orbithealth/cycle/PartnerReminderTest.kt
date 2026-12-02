package dev.avijit.orbithealth.cycle

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.BatteryNotifier
import dev.avijit.orbithealth.coach.ReminderKind
import dev.avijit.orbithealth.coach.ReminderReceiver
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.PartnerLinkEntity
import dev.avijit.orbithealth.data.PartnerRoles
import dev.avijit.orbithealth.ui.cycle.CycleCopy
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The partner's private reminder and on-time deletion, on a real (in-memory) database. Made-up data only. */
@Config(application = PartnerTestApp::class)
@RunWith(RobolectricTestRunner::class)
class PartnerReminderTest {
    private val app = ApplicationProvider.getApplicationContext<PartnerTestApp>()
    private val db = Room.inMemoryDatabaseBuilder(app, OrbitDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val london = ZoneId.of("Europe/London")

    @Volatile private var now = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, london)
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = now.zone
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
        override fun instant(): Instant = now.toInstant()
    }
    private val birthday = MutableStateFlow<LocalDate?>(LocalDate.of(1990, 4, 4))
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private val cycle = CycleRepository(db, gate, birthday, clock) { now.zone }
    private val repo = PartnerRepository(db, cycle, clock, { now.zone })
    private val alerts = PartnerAlerts({ repo }, PartnerReminder(app), now = { now })

    private val day = LocalDate.of(2026, 12, 1)
    private val start = day.plusDays(5)

    init {
        db.openHelper.writableDatabase // opening it in the background while close() runs can deadlock in Room 2.6
        app.alerts = alerts
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun ours() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .filter { shadowOf(it.operation).savedIntent.action == PartnerReminder.ACTION }
    private fun armedAt(): Long? = ours().singleOrNull()?.triggerAtTime
    private fun posted(): List<Notification> = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
    private fun ZonedDateTime.ms() = toInstant().toEpochMilli()
    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = date.atTime(hour, minute).atZone(london)

    /** His link, holding an update she sent (made up), as receive() stores it. */
    private suspend fun received(u: PartnerUpdate, reminder: Boolean = true) {
        db.cycleDao().saveLink(
            PartnerLinkEntity(
                role = PartnerRoles.PARTNER, linkId = ByteArray(16) { 1 }, secretKey = ByteArray(32) { 2 }, name = "Sam", confirmed = true,
                shareFertile = false, sharePeriod = false, shareWeek = false, seq = u.seq, lastUpdate = StoredUpdate.write(u),
                lastSentAsOf = null, lastSentExpires = null, reminder = reminder,
            ),
        )
    }

    private fun fertile(seq: Long = 1) = PartnerCodec.build(seq, day, DayRange(start, start.plusDays(5)), null, null)
    private fun weekOnly() = PartnerCodec.build(1, day, null, null, 20)

    private fun send(intent: Intent) {
        app.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun until(check: () -> Boolean) = withTimeout(5_000) { while (!check()) delay(10) }

    // ---- ids ----

    @Test fun itsIdsAndRequestCodesAreItsOwn() {
        // The real constants, read from each owner.
        val taken = ReminderKind.entries.flatMap {
            listOf(ReminderScheduler.ALARM_BASE + it.ordinal, ReminderScheduler.OPEN_BASE + it.ordinal, ReminderScheduler.NOTIFY_BASE + it.ordinal)
        } + listOf(BatteryNotifier.RING_ID, BatteryNotifier.SCALE_ID, BatteryNotifier.HELD_REQUEST, BatteryNotifier.BEDTIME_REQUEST, BatteryNotifier.FLAT_REQUEST) +
            dev.avijit.orbithealth.coach.ModeAlarm.entries.map { dev.avijit.orbithealth.coach.ModeAlarms.REQUEST_BASE + it.ordinal } +
            listOf(CycleReminder.NOTIFICATION_ID, CycleReminder.ALARM_REQUEST, CycleReminder.OPEN_REQUEST) +
            dev.avijit.orbithealth.coach.moments.AlarmMomentWaker.REQUEST + dev.avijit.orbithealth.sync.SyncService.NOTIFICATION_ID +
            listOf(dev.avijit.orbithealth.treadmill.TreadmillService.ONGOING_ID, dev.avijit.orbithealth.treadmill.TreadmillService.NUDGE_ID,
                dev.avijit.orbithealth.treadmill.TreadmillService.CONFIRM_ID)
        val ours = setOf(PartnerReminder.NOTIFICATION_ID, PartnerReminder.ALARM_REQUEST, PartnerReminder.OPEN_REQUEST)
        assertEquals(3, ours.size)
        assertTrue((ours intersect taken.toSet()).isEmpty())
        assertTrue(ours.all { it < dev.avijit.orbithealth.coach.moments.AndroidMomentNotifier.ID_BASE })
        assertFalse(PartnerReminder.ACTION in BatteryNotifier.ACTIONS + ReminderScheduler.ACTION + CycleReminder.ACTION)
        for (word in listOf("cycle", "period", "pregnan", "fertile", "partner")) assertFalse(word, word in PartnerReminder.ACTION.lowercase())
    }

    // ---- when ----

    @Test fun itsAt9amOnTheFirstFertileDayAndThereIsNeverAPregnancyReminder() {
        val u = fertile()
        assertEquals(at(start, 9), PartnerReminder.nextFire(u, u, true, at(day, 12)))
        assertEquals("off: only the deletion", day.plusDays(36).atStartOfDay(london), PartnerReminder.nextFire(u, u, false, at(day, 12)))
        // A week alone never arms a reminder: only its deletion, the day after it expires.
        val w = weekOnly()
        assertEquals(day.plusDays(8).atStartOfDay(london), PartnerReminder.nextFire(w, w, true, at(day, 12)))
        assertFalse(PartnerReminder.due(w, true, at(day.plusDays(1), 10)))
        assertNull(PartnerReminder.startOf(w))
        assertNull("nothing stored", PartnerReminder.nextFire(null, null, true, at(day, 12)))
    }

    @Test fun itsDueFrom9amOnTheDayOrTheDayAfter() {
        val u = fertile()
        assertFalse(PartnerReminder.due(u, true, at(start, 8, 59)))
        assertTrue(PartnerReminder.due(u, true, at(start, 9)))
        assertTrue("the phone was off at 9am", PartnerReminder.due(u, true, at(start.plusDays(1), 7)))
        assertFalse(PartnerReminder.due(u, true, at(start.plusDays(2), 9)))
        assertFalse(PartnerReminder.due(u, false, at(start, 10)))
    }

    // ---- quiet hours (Minor 6), the minute before 9am and failed reads (Minor 8) ----

    @Test fun itFollowsQuietHoursLikeHerReminder() {
        val u = fertile()
        val lateMorning = QuietHours(java.time.LocalTime.of(21, 0), java.time.LocalTime.of(10, 0))
        assertEquals("9am is quiet: when they end", at(start, 10), PartnerReminder.nextFire(u, u, true, at(day, 12), lateMorning))
        assertFalse(PartnerReminder.due(u, true, at(start, 9, 30), lateMorning))
        assertTrue(PartnerReminder.due(u, true, at(start, 10), lateMorning))
        // A reboot at 2am the day after: not now, but when quiet hours end.
        val night = QuietHours(java.time.LocalTime.of(22, 0), java.time.LocalTime.of(7, 0))
        assertFalse(PartnerReminder.due(u, true, at(start.plusDays(1), 2), night))
        assertEquals(at(start.plusDays(1), 7), PartnerReminder.nextFire(u, u, true, at(start.plusDays(1), 2), night))
        // An update added late on the start day waits for the morning.
        assertFalse(PartnerReminder.due(u, true, at(start, 23), night))
        assertEquals(at(start.plusDays(1), 7), PartnerReminder.nextFire(u, u, true, at(start, 23), night))
        // Never after the day after the start.
        assertEquals(day.plusDays(36).atStartOfDay(london), PartnerReminder.nextFire(u, u, true, at(start.plusDays(1), 23), night))
    }

    @Test fun theAlarmWaitsForQuietHoursToEnd(): Unit = runBlocking {
        val night = QuietHours(java.time.LocalTime.of(22, 0), java.time.LocalTime.of(7, 0))
        val quiet = PartnerAlerts({ repo }, PartnerReminder(app), now = { now }, quiet = kotlinx.coroutines.flow.flowOf(night))
        received(fertile())
        now = at(start.plusDays(1), 2)
        quiet.fired()
        assertEquals(0, posted().size)
        assertEquals(at(start.plusDays(1), 7).ms(), armedAt())
        now = at(start.plusDays(1), 7)
        quiet.fired()
        assertEquals(1, posted().size)
    }

    @Test fun aCheckJustBefore9amStillArmsIt(): Unit = runBlocking {
        received(fertile())
        now = at(start, 8, 59).plusSeconds(30)
        alerts.rearm()
        assertEquals(at(start, 9).ms(), armedAt())
    }

    @Test fun aFailedReadTriesAgainIn15MinutesAndNeverCancels(): Unit = runBlocking {
        received(fertile())
        alerts.rearm()
        assertEquals(at(start, 9).ms(), armedAt())
        val broken = Room.inMemoryDatabaseBuilder(app, OrbitDatabase::class.java).allowMainThreadQueries().build()
        broken.openHelper.writableDatabase.execSQL("DROP TABLE partner_links")
        try {
            val failing = PartnerAlerts({ PartnerRepository(broken, cycle, clock, { now.zone }) }, PartnerReminder(app), now = { now })
            runCatching { failing.fired() }
            assertEquals(now.plusMinutes(15).ms(), armedAt())
        } finally {
            broken.close()
        }
    }

    /** Minor 2: while reads keep failing it backs off (15 minutes, an hour, then daily), and a good read resets it. */
    @Test fun failedReadsBackOffAndAGoodReadResetsIt(): Unit = runBlocking {
        received(fertile())
        val broken = Room.inMemoryDatabaseBuilder(app, OrbitDatabase::class.java).allowMainThreadQueries().build()
        broken.openHelper.writableDatabase.execSQL("DROP TABLE partner_links")
        try {
            val failing = PartnerRepository(broken, cycle, clock, { now.zone })
            var current = failing
            val alerts = PartnerAlerts({ current }, PartnerReminder(app), now = { now })
            for (wait in listOf(15L, 60L, 24 * 60L, 24 * 60L)) {
                runCatching { alerts.fired() }
                assertEquals(wait, java.time.Duration.ofMillis(armedAt()!! - now.ms()).toMinutes())
                now = now.plusMinutes(wait)
            }
            // A good read arms the real time, and the next failure starts at 15 minutes again.
            current = repo
            alerts.fired()
            assertEquals(at(start, 9).ms(), armedAt())
            current = failing
            runCatching { alerts.fired() }
            assertEquals(now.plusMinutes(15).ms(), armedAt())
        } finally {
            broken.close()
        }
    }

    // ---- what fires ----

    @Test fun itsCheckedAgainWhenItFiresAndShownOnce(): Unit = runBlocking {
        received(fertile())
        alerts.rearm()
        assertEquals(at(start, 9).ms(), armedAt())

        // Turned off before the alarm: nothing shows.
        repo.setReminder(false)
        now = at(start, 9)
        send(Intent(app, ReminderReceiver::class.java).setAction(PartnerReminder.ACTION))
        delay(500)
        assertEquals(0, posted().size)

        repo.setReminder(true)
        alerts.fired()
        assertEquals(1, posted().size)
        alerts.fired()
        now = at(start, 18)
        alerts.rearm()
        assertEquals("once per range", 1, posted().size)
    }

    @Test fun aStopOrRemovedLinkBeforeItFiresShowsNothing(): Unit = runBlocking {
        received(fertile())
        alerts.rearm()
        repo.removePartnerLink()
        now = at(start, 9)
        alerts.fired()
        assertEquals(0, posted().size)
        assertTrue(ours().isEmpty())

        // A STOP leaves nothing to remind about.
        received(fertile())
        db.openHelper.writableDatabase.execSQL("UPDATE partner_links SET lastUpdate = NULL, seq = 2")
        alerts.fired()
        assertEquals(0, posted().size)
    }

    @Test fun anAdultBirthdayIsNeededWhenItFires(): Unit = runBlocking {
        received(fertile())
        birthday.value = LocalDate.of(2010, 1, 1)
        now = at(start, 9)
        alerts.fired()
        assertEquals(0, posted().size)
    }

    @Test fun passing9amNeverLosesIt(): Unit = runBlocking {
        received(fertile())
        // A reboot at 11:00 on the day: sent now, through the boot receiver.
        now = at(start, 11)
        send(Intent(Intent.ACTION_BOOT_COMPLETED))
        until { posted().size == 1 }
    }

    @Test fun theNotificationIsPrivateAndSaysNothing(): Unit = runBlocking {
        received(fertile())
        now = at(start, 9, 30)
        alerts.fired()
        val n = posted().single()
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, n.visibility)
        assertEquals(CycleCopy.REMINDER_TEXT, n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(CycleCopy.REMINDER_TEXT, n.publicVersion.extras.getString(Notification.EXTRA_TITLE))
        assertNull(n.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(CycleReminder.CHANNEL_ID, n.channelId)
        val all = n.extras.keySet().joinToString { "$it=${n.extras.get(it)}" }
        for (word in listOf("Sam", "Dec", "2026", "fertile", "pregnan")) assertFalse(word, word in all)
    }

    // ---- deleting on time ----

    @Test fun theAlarmDeletesAnExpiredUpdateOnTimeAndKeepsItsNumber(): Unit = runBlocking {
        received(weekOnly(), reminder = false)
        alerts.rearm()
        assertEquals(day.plusDays(8).atStartOfDay(london).ms(), armedAt())
        now = day.plusDays(8).atStartOfDay(london)
        send(Intent(app, ReminderReceiver::class.java).setAction(PartnerReminder.ACTION))
        until { runBlocking { db.cycleDao().linkNow(PartnerRoles.PARTNER)?.lastUpdate } == null }
        assertEquals(1L, db.cycleDao().linkNow(PartnerRoles.PARTNER)!!.seq)
        until { ours().isEmpty() }
    }

    @Test fun aClockOrTimeZoneChangeReArmsIt(): Unit = runBlocking {
        received(fertile())
        now = at(day, 12).withZoneSameInstant(ZoneId.of("America/New_York"))
        send(Intent(Intent.ACTION_TIMEZONE_CHANGED))
        until { armedAt() == start.atTime(9, 0).atZone(ZoneId.of("America/New_York")).ms() }
    }

    @Test fun theAppOpeningFollowsTheLink(): Unit = runBlocking {
        val job = scope.launch { alerts.follow() }
        received(fertile())
        until { armedAt() == at(start, 9).ms() }
        repo.removePartnerLink()
        until { ours().isEmpty() }
        job.cancel()
    }
}

class PartnerTestApp : Application(), PartnerAlertsHost {
    lateinit var alerts: PartnerAlerts
    override val partnerAlerts: PartnerAlerts get() = alerts
}
