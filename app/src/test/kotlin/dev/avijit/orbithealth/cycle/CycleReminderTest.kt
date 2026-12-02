package dev.avijit.orbithealth.cycle

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.coach.BatteryNotifier
import dev.avijit.orbithealth.coach.ReminderKind
import dev.avijit.orbithealth.coach.ReminderReceiver
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.sync.BootReceiver
import dev.avijit.orbithealth.ui.cycle.CycleCopy
import dev.avijit.orbithealth.ui.nav.Routes
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The private period reminder. Made-up dates only. A plain application, so the app's own start-up (which re-arms the
 * reminder from its database) can't race these alarms.
 */
@Config(application = CycleTestApp::class)
@RunWith(RobolectricTestRunner::class)
class CycleReminderTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val london = ZoneId.of("Europe/London")
    private val next = DayRange(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 15))
    private val view = CycleView(20, emptyList(), listOf(28, 29), Confidence.ESTIMATE, next, false, null, null, emptySet(), false)
    private val now = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, london)
    private val reminder = CycleReminder(app)

    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    @Test fun itsAt9amLocalTwoDaysBeforeTheEarliestStart() {
        assertEquals(ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london), CycleReminder.nextFire(view, true, now))
        val tokyo = now.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
        assertEquals(ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, ZoneId.of("Asia/Tokyo")), CycleReminder.nextFire(view, true, tokyo))
    }

    @Test fun itNeverRepeatsAndIsOffWithoutAnEstimate() {
        val at = CycleReminder.nextFire(view, true, now)!!
        assertNull(CycleReminder.nextFire(view, true, at))
        assertNull(CycleReminder.nextFire(view, true, at.plusMinutes(1)))
        assertNull(CycleReminder.nextFire(view, false, now))
        assertNull(CycleReminder.nextFire(view.copy(nextPeriod = null), true, now))
        assertNull(CycleReminder.nextFire(view.copy(late = true), true, now))
    }

    @Test fun itsCheckedAgainWhenItFires() {
        assertTrue(CycleReminder.shouldPost(view, true, LocalDate.of(2026, 12, 8)))
        assertTrue("a late alarm still counts", CycleReminder.shouldPost(view, true, LocalDate.of(2026, 12, 9)))
        assertFalse(CycleReminder.shouldPost(view, true, LocalDate.of(2026, 12, 7)))
        assertFalse(CycleReminder.shouldPost(view, true, LocalDate.of(2026, 12, 10)))
        assertFalse(CycleReminder.shouldPost(view, false, LocalDate.of(2026, 12, 8)))
        assertFalse(CycleReminder.shouldPost(view.copy(nextPeriod = null), true, LocalDate.of(2026, 12, 8)))
    }

    @Test fun reschedulingArmsOneAlarmAndCancelsIt() {
        reminder.reschedule(view, true, now)
        val alarm = alarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london).toInstant().toEpochMilli(), alarm.triggerAtTime)
        val intent = shadowOf(alarm.operation).savedIntent
        assertEquals(CycleReminder.ACTION, intent.action)
        assertEquals(ReminderReceiver::class.java.name, intent.component?.className)
        assertTrue("no dates in the alarm", intent.extras == null || intent.extras!!.isEmpty)
        assertEquals(CycleReminder.ALARM_REQUEST, shadowOf(alarm.operation).requestCode)
        // After an edit moves the estimate, it moves too; still one alarm.
        reminder.reschedule(view.copy(nextPeriod = DayRange(next.from.plusDays(3), next.to)), true, now)
        assertEquals(ZonedDateTime.of(2026, 12, 11, 9, 0, 0, 0, london).toInstant().toEpochMilli(), alarms.single().triggerAtTime)
        // Turned off, or protection on (the caller passes enabled = false): cancelled.
        reminder.reschedule(view, false, now)
        assertTrue(alarms.isEmpty())
    }

    @Test fun itLeavesOtherAlarmsAlone() {
        val other = android.app.PendingIntent.getBroadcast(
            app, 7303, Intent(app, dev.avijit.orbithealth.coach.BatteryReceiver::class.java).setAction(BatteryNotifier.ACTION_BEDTIME),
            android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        app.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, 1_000, other)
        reminder.reschedule(view, true, now)
        reminder.reschedule(view, false, now)
        assertEquals(BatteryNotifier.ACTION_BEDTIME, shadowOf(alarms.single().operation).savedIntent.action)
    }

    @Test fun itsIdsAndChannelAreItsOwn() {
        // The real constants, read from each owner, as they are now (Task 11's battery ids included).
        val notificationIds = ReminderKind.entries.map { ReminderScheduler.NOTIFY_BASE + it.ordinal } +
            listOf(BatteryNotifier.RING_ID, BatteryNotifier.SCALE_ID, dev.avijit.orbithealth.sync.SyncService.NOTIFICATION_ID) +
            listOf(dev.avijit.orbithealth.treadmill.TreadmillService.ONGOING_ID, dev.avijit.orbithealth.treadmill.TreadmillService.NUDGE_ID,
                dev.avijit.orbithealth.treadmill.TreadmillService.CONFIRM_ID)
        val requestCodes = ReminderKind.entries.flatMap { listOf(ReminderScheduler.ALARM_BASE + it.ordinal, ReminderScheduler.OPEN_BASE + it.ordinal) } +
            listOf(BatteryNotifier.RING_ID, BatteryNotifier.SCALE_ID, BatteryNotifier.HELD_REQUEST, BatteryNotifier.BEDTIME_REQUEST, BatteryNotifier.FLAT_REQUEST) +
            dev.avijit.orbithealth.coach.ModeAlarm.entries.map { dev.avijit.orbithealth.coach.ModeAlarms.REQUEST_BASE + it.ordinal } +
            dev.avijit.orbithealth.coach.moments.AlarmMomentWaker.REQUEST
        val ours = setOf(CycleReminder.NOTIFICATION_ID, CycleReminder.ALARM_REQUEST, CycleReminder.OPEN_REQUEST)
        assertEquals(3, ours.size)
        assertTrue((ours intersect (notificationIds + requestCodes).toSet()).isEmpty())
        // Coach moments use their base and up, for notifications and their request codes.
        assertTrue(ours.all { it < dev.avijit.orbithealth.coach.moments.AndroidMomentNotifier.ID_BASE })
        assertFalse(CycleReminder.CHANNEL_ID == BatteryNotifier.CHANNEL_ID || CycleReminder.CHANNEL_ID in ReminderKind.entries.map { it.channelId })
        assertFalse(CycleReminder.ACTION in BatteryNotifier.ACTIONS + ReminderScheduler.ACTION)
        val name = (CycleReminder.CHANNEL_ID + CycleReminder.CHANNEL_NAME + CycleReminder.ACTION).lowercase()
        for (word in listOf("cycle", "period", "pregnan", "fertile")) assertFalse(word, word in name)
    }

    @Test fun inQuietHoursItsDeliveredWhenTheyEnd() {
        val late = QuietHours(java.time.LocalTime.of(23, 0), java.time.LocalTime.of(10, 30))
        assertEquals(ZonedDateTime.of(2026, 12, 8, 10, 30, 0, 0, london), CycleReminder.nextFire(view, true, now, late))
        val usual = QuietHours(java.time.LocalTime.of(22, 0), java.time.LocalTime.of(7, 0))
        assertEquals(ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london), CycleReminder.nextFire(view, true, now, usual))
        // Due, but it's quiet now: not sent, and armed for the end of the quiet hours.
        val nineThirty = ZonedDateTime.of(2026, 12, 8, 9, 30, 0, 0, london)
        assertFalse(CycleReminder.due(view, true, nineThirty, late))
        assertTrue(CycleReminder.due(view, true, nineThirty, usual))
        assertEquals(ZonedDateTime.of(2026, 12, 8, 10, 30, 0, 0, london), CycleReminder.nextFire(view, true, nineThirty, late))
        assertTrue(CycleReminder.due(view, true, ZonedDateTime.of(2026, 12, 8, 10, 30, 0, 0, london), late))
    }

    /**
     * R114 c: still unsent when quiet hours begin on the eve of the start day, and they end on the start day. It's
     * dropped: by then "before my period" no longer holds, and Today's own line covers the start day.
     */
    @Test fun quietHoursEndingOnTheStartDayDropIt() {
        val usual = QuietHours(java.time.LocalTime.of(22, 0), java.time.LocalTime.of(7, 0))
        val eve = ZonedDateTime.of(2026, 12, 9, 23, 0, 0, 0, london)
        assertTrue(CycleReminder.shouldPost(view, true, eve.toLocalDate()))
        assertFalse(CycleReminder.due(view, true, eve, usual))
        assertNull(CycleReminder.nextFire(view, true, eve, usual))
        val end = ZonedDateTime.of(2026, 12, 10, 7, 0, 0, 0, london)
        assertFalse(CycleReminder.due(view, true, end, usual))
        assertNull(CycleReminder.nextFire(view, true, end, usual))
        reminder.reschedule(view, true, eve, usual)
        assertTrue(alarms.isEmpty())
    }

    /** R114 e: the re-arm is in a finally. Nothing was shown, so a retry is armed; it's never armed for the start day. */
    @Test fun aPostThatThrowsStillLeavesAnAlarmArmed() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val due = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london)
        val failed = runCatching { reminder.fired(view, true, due, null) { _, _ -> throw IllegalStateException("made up") } }
        assertTrue(failed.isFailure)
        assertTrue(notifications.allNotifications.isEmpty())
        assertEquals(due.plusMinutes(CycleReminder.RETRY_MINUTES).toInstant().toEpochMilli(), alarms.single().triggerAtTime)
        // The retry goes the usual way: due, so sent once.
        val retry = due.plusMinutes(CycleReminder.RETRY_MINUTES)
        assertTrue(CycleReminder.due(view, true, retry))
        assertTrue(reminder.fired(view, true, retry, null) { _, send -> send() })
        assertEquals(1, notifications.allNotifications.size)
        assertTrue(alarms.isEmpty())
        // It fails again: a retry is armed again.
        app.getSystemService(NotificationManager::class.java).cancelAll()
        assertTrue(runCatching { reminder.fired(view, true, due, null) { _, _ -> error("made up") } }.isFailure)
        assertEquals(1, alarms.size)
        reminder.reschedule(view, false, now)
        // Too close to the start day for a retry: nothing armed, as before.
        val lateEve = ZonedDateTime.of(2026, 12, 9, 23, 55, 0, 0, london)
        assertTrue(runCatching { reminder.fired(view, true, lateEve, null) { _, _ -> error("made up") } }.isFailure)
        assertTrue(alarms.isEmpty())
    }

    /**
     * R116 (3): the post throws at 21:50 and quiet hours start at 22:00. The retry at 22:05 lands inside them: nothing
     * shows, and the alarm moves to the end of quiet hours, when it's sent.
     */
    @Test fun aRetryThatLandsInQuietHoursWaitsForThemToEnd() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val usual = QuietHours(java.time.LocalTime.of(22, 0), java.time.LocalTime.of(7, 0))
        val failedAt = ZonedDateTime.of(2026, 12, 8, 21, 50, 0, 0, london)
        assertTrue(CycleReminder.due(view, true, failedAt, usual))
        assertTrue(runCatching { reminder.fired(view, true, failedAt, usual) { _, _ -> error("made up") } }.isFailure)
        val retry = ZonedDateTime.of(2026, 12, 8, 22, 5, 0, 0, london)
        assertEquals(retry.toInstant().toEpochMilli(), alarms.single().triggerAtTime)
        var asked = false
        assertFalse(reminder.fired(view, true, retry, usual) { _, send -> asked = true; send() })
        assertFalse("not even claimed in quiet hours", asked)
        assertTrue(notifications.allNotifications.isEmpty())
        val end = ZonedDateTime.of(2026, 12, 9, 7, 0, 0, 0, london)
        assertEquals(end.toInstant().toEpochMilli(), alarms.single().triggerAtTime)
        // When they end, it's sent the usual way, once.
        assertTrue(reminder.fired(view, true, end, usual) { _, send -> send() })
        assertEquals(1, notifications.allNotifications.size)
        assertTrue(alarms.isEmpty())
    }

    /** Shown, then saving the claim threw: no retry, so a retry can't show it again. */
    @Test fun aSaveThatThrowsAfterItWasShownArmsNoRetry() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val due = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london)
        assertTrue(runCatching { reminder.fired(view, true, due, null) { _, send -> send(); error("made up") } }.isFailure)
        assertEquals(1, notifications.allNotifications.size)
        assertTrue(alarms.isEmpty())
    }

    @Test fun theChannelCanBeMadeBeforeAnythingIsSent() {
        CycleReminder.ensureChannel(app)
        assertEquals(CycleReminder.CHANNEL_NAME, app.getSystemService(NotificationManager::class.java).getNotificationChannel(CycleReminder.CHANNEL_ID)?.name)
        assertTrue(notifications.allNotifications.isEmpty())
    }

    @Test fun theNotificationIsPrivateAndOpensTodayBehindTheLock() {
        reminder.post()
        val n: Notification = notifications.getNotification(CycleReminder.NOTIFICATION_ID)
        assertEquals("You have an Orbit reminder", CycleCopy.REMINDER_TEXT)
        assertEquals(CycleCopy.REMINDER_TEXT, n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(n.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, n.visibility)
        assertEquals(CycleCopy.REMINDER_TEXT, n.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(n.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(CycleReminder.CHANNEL_ID, n.channelId)
        val open = shadowOf(n.contentIntent)
        assertTrue(open.isActivityIntent)
        assertEquals(MainActivity::class.java.name, open.savedIntent.component?.className)
        assertEquals(Routes.TODAY, open.savedIntent.getStringExtra(ReminderScheduler.EXTRA_OPEN))
        assertEquals(setOf(ReminderScheduler.EXTRA_OPEN), open.savedIntent.extras!!.keySet())
        // MainActivity shows every route inside the app lock (a source check: the lock needs a device to test).
        val main = File("src/main/kotlin/dev/avijit/orbithealth/MainActivity.kt").readText()
        assertTrue(main.indexOf("LockGate(") in 0 until main.indexOf("OrbitNavHost(startDestination"))
    }

    @Test fun itShowsOncePerPeriodAndIsReArmed() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val claimed = mutableSetOf<LocalDate>()
        val claim: suspend (LocalDate, suspend () -> Boolean) -> Boolean = { start, send -> start !in claimed && send() && claimed.add(start) }
        val due = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london)
        assertTrue(reminder.fired(view, true, due, null, claim))
        assertEquals(1, notifications.allNotifications.size)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        assertFalse("not twice", reminder.fired(view, true, due.plusMinutes(5), null, claim))
        assertTrue(notifications.allNotifications.isEmpty())
        assertTrue("nothing more to arm for this period", alarms.isEmpty())
        // Turned off or protection on by the time it fires: nothing shows, and it's cancelled.
        reminder.reschedule(view, true, now)
        assertFalse(reminder.fired(view, false, due, null) { _, _ -> true })
        assertTrue(notifications.allNotifications.isEmpty())
        assertTrue(alarms.isEmpty())
        // The estimate moved on: re-armed for the new date.
        val later = view.copy(nextPeriod = DayRange(next.from.plusDays(28), next.to.plusDays(28)))
        assertFalse(reminder.fired(later, true, due, null, claim))
        assertEquals(due.plusDays(28).toInstant().toEpochMilli(), alarms.single().triggerAtTime)
    }

    @Test fun theClaimIsOnlyKeptIfItWasShown() = runBlocking {
        // Notifications are off: nothing is shown, so nothing is claimed.
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var claims = 0
        val due = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, london)
        assertFalse(reminder.fired(view, true, due, null) { _, send -> claims++; send() })
        assertEquals(0, claims)
        // Shown: send() is called inside the claim, so the claim is recorded only once it has been sent.
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var sentFirst = false
        assertTrue(reminder.fired(view, true, due, null) { _, send -> send().also { sentFirst = it && notifications.allNotifications.size == 1 } })
        assertTrue(sentFirst)
    }
}

/** A plain application for the cycle's Android tests: none of the app's start-up, and its own [CycleWiring]. */
class CycleTestApp : Application(), CycleWiringHost {
    lateinit var wiring: CycleWiring
    override val cycleWiring: CycleWiring get() = wiring
}
