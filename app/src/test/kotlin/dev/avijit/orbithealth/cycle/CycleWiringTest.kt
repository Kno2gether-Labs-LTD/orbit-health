package dev.avijit.orbithealth.cycle

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.coach.ReminderReceiver
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.BootReceiver
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The private reminder's wiring on a real (in-memory) database: the follower, the alarm receiver and the boot re-arm, as
 * the app runs them. A plain application, so nothing else arms or posts. Made-up dates only.
 */
@Config(application = CycleTestApp::class)
@RunWith(RobolectricTestRunner::class)
class CycleWiringTest {
    private val app = ApplicationProvider.getApplicationContext<CycleTestApp>()
    private val db = Room.inMemoryDatabaseBuilder(app, OrbitDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val london = ZoneId.of("Europe/London")

    @Volatile private var now = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, london)
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = now.zone
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
        override fun instant(): Instant = now.toInstant()
    }
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private val repo = CycleRepository(db, gate, MutableStateFlow<LocalDate?>(LocalDate.of(1994, 5, 6)), clock) { now.zone }
    private val quiet = MutableStateFlow<QuietHours?>(null)
    private val wiring = CycleWiring({ repo }, gate, CycleReminder(app), quiet, now = { now })

    init {
        db.openHelper.writableDatabase // opening it in the background while close() runs can deadlock in Room 2.6
        app.wiring = wiring
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun ours() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .filter { shadowOf(it.operation).savedIntent.action == CycleReminder.ACTION }
    private fun armedAt(): Long? = ours().singleOrNull()?.triggerAtTime
    private fun posted() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size
    private fun clearPosted() = app.getSystemService(NotificationManager::class.java).cancelAll()
    private fun ZonedDateTime.ms() = toInstant().toEpochMilli()
    private fun allowNotifications() = shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    private suspend fun until(check: () -> Boolean) = withTimeout(5_000) { while (!check()) delay(10) }

    /** Gives [check] a second to become true, for things that must not happen. */
    private suspend fun stays(check: () -> Boolean) {
        repeat(50) { assertTrue(check()); delay(20) }
    }

    /** Tracking on with an estimate, and the reminder [on]. The estimated start. */
    private suspend fun tracking(on: Boolean = true): LocalDate {
        repo.update { it.copy(enabled = true, usualLength = 28, declaredLastStart = LocalDate.of(2026, 11, 13), periodReminder = on) }
        gate.awaitFirstRead()
        return repo.view().first().nextPeriod!!.from
    }

    private fun nineAm(start: LocalDate): ZonedDateTime = start.minusDays(2).atTime(9, 0).atZone(now.zone)

    /** As the system delivers them: the alarm to ReminderReceiver, and the others to BootReceiver. */
    private fun send(intent: Intent) {
        app.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun alarm() = send(Intent(app, ReminderReceiver::class.java).setAction(CycleReminder.ACTION))
    private fun boot(action: String = Intent.ACTION_BOOT_COMPLETED) = send(Intent(action))

    @Test fun protectionStartingCancelsTheArmedAlarm(): Unit = runBlocking {
        val start = tracking()
        scope.launch { wiring.follow() }
        until { armedAt() == nineAm(start).ms() }
        repo.startPregnancy(null)
        until { ours().isEmpty() }
        stays { ours().isEmpty() }
    }

    /** The gate alone: protection unknown or on cancels it, even when the stored settings say protection is off. */
    @Test fun unknownOrOnProtectionFromTheGateCancelsIt(): Unit = runBlocking {
        val start = tracking()
        val fake = FakeCareGate()
        fake.known.value = FakeCareGate.OFF
        val gated = CycleWiring({ repo }, fake, CycleReminder(app), quiet, now = { now })
        scope.launch { gated.follow() }
        until { armedAt() == nineAm(start).ms() }
        fake.known.value = null // being read again, or failing
        until { ours().isEmpty() }
        fake.known.value = FakeCareGate.OFF
        until { armedAt() == nineAm(start).ms() }
        fake.known.value = FakeCareGate.ON
        until { ours().isEmpty() }
        // At boot, an unknown read counts as on.
        fake.state.value = CareState.UNKNOWN
        gated.rearm()
        assertTrue(ours().isEmpty())
        fake.state.value = FakeCareGate.OFF
        gated.rearm()
        assertEquals(nineAm(start).ms(), armedAt())
    }

    @Test fun anEditMovesTheAlarm(): Unit = runBlocking {
        val start = tracking()
        scope.launch { wiring.follow() }
        until { armedAt() == nineAm(start).ms() }
        repo.saveDay(CycleDay(LocalDate.of(2026, 11, 30), Flow.MEDIUM)) // a new period started
        val moved = repo.view().first().nextPeriod!!.from
        assertNotEquals(start, moved)
        until { armedAt() == nineAm(moved).ms() }
        repo.update { it.copy(periodReminder = false) }
        until { ours().isEmpty() }
    }

    @Test fun theReceiverPostsOnceAndOnlyWhenStillDue(): Unit = runBlocking {
        allowNotifications()
        val start = tracking(on = false)
        // Turned off by the time it fires: nothing.
        now = nineAm(start)
        alarm()
        stays { posted() == 0 }
        // Fired a day early: nothing, and armed for the right time.
        repo.update { it.copy(periodReminder = true) }
        now = nineAm(start).minusDays(1)
        alarm()
        until { armedAt() == nineAm(start).ms() }
        assertEquals(0, posted())
        // On time: once.
        now = nineAm(start)
        alarm()
        until { posted() == 1 }
        clearPosted()
        alarm()
        stays { posted() == 0 }
        until { ours().isEmpty() }
    }

    @Test fun bootReArms(): Unit = runBlocking {
        val start = tracking()
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) {
            app.getSystemService(AlarmManager::class.java).cancel(CycleReminder.alarm(app))
            assertTrue(ours().isEmpty())
            boot(action)
            until { armedAt() == nineAm(start).ms() }
        }
        // Not for anything else.
        app.getSystemService(AlarmManager::class.java).cancel(CycleReminder.alarm(app))
        BootReceiver.rearmPrivateReminder(Intent.ACTION_SCREEN_ON, app)
        assertTrue(ours().isEmpty())
    }

    @Test fun aRebootAfterNineOnTheDayStillRemindsOnce(): Unit = runBlocking {
        allowNotifications()
        val start = tracking()
        now = nineAm(start).plusHours(2) // the phone was off at 09:00
        boot()
        until { posted() == 1 }
        clearPosted()
        boot()
        stays { posted() == 0 }
    }

    @Test fun aTimeZoneJumpPastNineStillRemindsOnce(): Unit = runBlocking {
        allowNotifications()
        val start = tracking()
        now = nineAm(start).minusMinutes(30)
        boot()
        until { armedAt() == nineAm(start).ms() }
        // She lands where it's already the afternoon of that day.
        now = now.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
        assertEquals(start.minusDays(2), now.toLocalDate())
        assertTrue(now.toLocalTime() > LocalTime.of(9, 0))
        boot(Intent.ACTION_TIMEZONE_CHANGED)
        until { posted() == 1 }
        clearPosted()
        boot(Intent.ACTION_TIMEZONE_CHANGED)
        alarm() // and the old alarm, if it was still pending
        stays { posted() == 0 }
    }

    @Test fun reArmingWhileALateAlarmIsPendingKeepsIt(): Unit = runBlocking {
        allowNotifications()
        val start = tracking()
        scope.launch { wiring.follow() }
        until { armedAt() == nineAm(start).ms() }
        // Android is late with the alarm, and an edit re-arms before it arrives: it isn't lost.
        now = nineAm(start).plusMinutes(40)
        repo.saveDay(CycleDay(now.toLocalDate(), symptoms = setOf(Symptom.HEADACHE)))
        until { posted() == 1 }
        clearPosted()
        alarm() // the late alarm arrives after all
        stays { posted() == 0 }
    }

    @Test fun turningItOnAfterNineSendsItStraightAwayIfItsDue(): Unit = runBlocking {
        allowNotifications()
        val start = tracking(on = false)
        now = nineAm(start).plusHours(3)
        scope.launch { wiring.follow() }
        stays { posted() == 0 }
        repo.update { it.copy(periodReminder = true) }
        until { posted() == 1 }
    }

    @Test fun inQuietHoursItWaitsForTheirEnd(): Unit = runBlocking {
        allowNotifications()
        quiet.value = QuietHours(LocalTime.of(23, 0), LocalTime.of(10, 30))
        val start = tracking()
        scope.launch { wiring.follow() }
        val end = start.minusDays(2).atTime(10, 30).atZone(now.zone)
        until { armedAt() == end.ms() }
        now = nineAm(start).plusMinutes(5) // something fired it inside quiet hours
        alarm()
        until { armedAt() == end.ms() }
        assertEquals(0, posted())
        now = end
        alarm()
        until { posted() == 1 }
    }

    @Test fun theSuggestionsDismissalIsSaved(): Unit = runBlocking {
        assertFalse(repo.settings.first().suggestionDismissed)
        wiring.dismissSuggestion()
        assertTrue(repo.settings.first().suggestionDismissed)
        // On the database itself, so it survives a restart.
        val again = CycleRepository(db, gate, MutableStateFlow<LocalDate?>(null), clock) { now.zone }
        assertTrue(again.settings.first().suggestionDismissed)
    }
}

/** The real app start, for what it must do for everyone. */
@RunWith(RobolectricTestRunner::class)
class CycleAppStartTest {
    @Test fun thePrivateChannelIsMadeAtAppStartForEveryone() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(app is OrbitApp)
        val nm = app.getSystemService(NotificationManager::class.java)
        assertNotNull(nm.getNotificationChannel(CycleReminder.CHANNEL_ID))
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }
}
