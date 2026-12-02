package dev.avijit.orbithealth.cycle

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.platform.RoomModeStore
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.PartnerRoles
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Makes the next update and shares it, as tapping Share does: only then does it count as sent. */
internal suspend fun PartnerRepository.sendUpdate(today: LocalDate): String = makeUpdate(today).also { markSent(it) }.text

/**
 * Partner sharing on two real (in-memory) databases: hers and his, as two phones. Made-up names, dates and logs only.
 */
@RunWith(RobolectricTestRunner::class)
class PartnerRepositoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** One phone: its own database, clock, zone and profile birthday. */
    private inner class Phone(birthday: LocalDate?) {
        val db: OrbitDatabase = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
        @Volatile var today: LocalDate = LocalDate.of(2026, 12, 1)
        @Volatile var tz: ZoneId = ZoneOffset.UTC
        val clock = object : Clock() {
            override fun getZone(): ZoneId = tz
            override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
            override fun instant(): Instant = today.atTime(12, 0).atZone(tz).toInstant()
        }
        val birth = MutableStateFlow(birthday)
        val gate = RoomCareGate({ db.cycleDao() }, scope)
        val cycle = CycleRepository(db, gate, birth, clock) { tz }
        val modes = RoomModeStore(db, clock, { tz }, body = { 30 to 23.0 }, protecting = { gate.protecting(it) })

        /** A new repository on the same database, as after a restart. */
        fun partners() = PartnerRepository(db, cycle, clock, { tz })
        var repo = partners()

        init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

        fun rows(): List<String> = db.openHelper.writableDatabase.query("SELECT role FROM partner_links ORDER BY role").use { c ->
            List(c.count) { c.moveToPosition(it); c.getString(0) }
        }

        fun link(role: String) = runBlocking { db.cycleDao().linkNow(role) }
    }

    private val her = Phone(LocalDate.of(1994, 5, 6))
    private val him = Phone(LocalDate.of(1992, 2, 3))

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        her.db.close()
        him.db.close()
    }

    private val day: LocalDate get() = her.today

    /** Three made-up periods 28 days apart, the last one started 4 days ago, with fertile estimates on. */
    private suspend fun tracking() {
        for (start in listOf(LocalDate.of(2026, 10, 3), LocalDate.of(2026, 10, 31), LocalDate.of(2026, 11, 28))) {
            for (i in 0L..3L) her.cycle.saveDay(CycleDay(start.plusDays(i), flow = Flow.MEDIUM))
        }
        her.cycle.update { it.copy(enabled = true, usualLength = 28, fertileEstimates = true) }
        her.gate.awaitFirstRead()
        val v = her.cycle.view().first()
        assertNotNull("made-up data should give a fertile range", v.fertile)
        assertNotNull(v.nextPeriod)
    }

    /** Pairs the two phones and confirms. Returns the invite text. */
    private suspend fun pair(choices: ShareChoices = ShareChoices(), name: String = "Alex"): String {
        val invite = her.repo.createInvite(name, choices)
        assertTrue(him.repo.acceptInvite(invite))
        her.repo.confirmInvite()
        return invite
    }

    private suspend fun send(): Decoded = him.repo.receive(her.repo.sendUpdate(her.today), him.today)

    private suspend fun shown(at: LocalDate = him.today) = him.repo.visible(at).first()

    private fun ok(d: Decoded): PartnerUpdate = (d as Decoded.Ok).update

    /** What a STOP or update decodes to, as JSON, read with his key. */
    private suspend fun decodedJson(text: String): String {
        val link = him.link(PartnerRoles.PARTNER)!!
        val d = PartnerCodec.decode(text, PartnerKey(link.linkId, link.secretKey), 0, him.today)
        return StoredUpdate.write(ok(d))
    }

    private fun hisState() = him.link(PartnerRoles.PARTNER)?.let { it.seq to it.lastUpdate }

    // ---- the whole flow ----

    @Test fun pairSendReplaceAndStopAcrossTwoDatabases() = runBlocking {
        tracking()
        val invite = her.repo.createInvite("Alex", ShareChoices(fertile = true))
        assertTrue(him.repo.acceptInvite(invite))
        assertEquals("him", PartnerLink("Alex", 0, false), him.repo.partner.first())
        assertNull("an unconfirmed invite is not a link", her.repo.owner.first())
        assertTrue(runCatching { her.repo.nextUpdate(day) }.exceptionOrNull() is IllegalArgumentException)
        assertFalse("nothing to suggest before it's confirmed", her.repo.updateSuggested.first())

        her.repo.confirmInvite()
        assertEquals(listOf(PartnerRoles.OWNER), her.rows())
        assertTrue("first update suggested", her.repo.updateSuggested.first())

        val first = ok(send())
        assertEquals(1L, first.seq)
        val v = her.cycle.view().first()
        assertEquals(v.fertile!!.from.toString(), shown()!!.fertileFrom)
        assertNull("period wasn't chosen", shown()!!.periodFrom)
        assertFalse(her.repo.updateSuggested.first())

        her.repo.setChoices(ShareChoices(fertile = true, period = true))
        assertTrue("what she shares changed", her.repo.updateSuggested.first())
        val second = ok(send())
        assertEquals(2L, second.seq)
        assertEquals("replaced", v.nextPeriod!!.from.toString(), shown()!!.periodFrom)
        assertEquals(2L, him.repo.partner.first()!!.seq)

        val stop = her.repo.stopSharing(day)!!
        assertNull(her.repo.owner.first())
        assertEquals("her link and key are gone", emptyList<String>(), her.rows())
        assertTrue(him.repo.receive(stop, him.today) is Decoded.Ok)
        assertNull("stopped looks like nothing", shown())
        assertEquals("seq kept, content gone", 3L to null, hisState())
    }

    // ---- what's shared ----

    @Test fun eachChoiceControlsOnlyItsOwnFieldsAndNothingElseStoredLeaks() = runBlocking {
        tracking()
        her.cycle.saveDay(
            CycleDay(day, Flow.HEAVY, setOf(Symptom.CRAMPS, Symptom.LOW_MOOD), bleedingBetween = true, test = OvulationTest.NEGATIVE,
                temperatureC = 36.65, note = "Made-up note: zebra crossing"),
        )
        her.cycle.update { it.copy(goal = CycleGoal.TRYING, tryingSince = LocalDate.of(2026, 3, 9)) }
        pair(ShareChoices(fertile = false, period = false, week = false), name = "Kit")
        val v = her.cycle.view().first()
        // Today is logged too, but it's also the update's "as of" date, so it's left out of the scan.
        val logged = her.cycle.days(LocalDate.EPOCH).first().map { it.date.toString() } - day.toString()
        val others = listOf("zebra", "36.65", "CRAMPS", "LOW_MOOD", "HEAVY", "MEDIUM", "NEGATIVE", "2026-03-09", "Kit", "TRYING", "note", "flow") +
            logged

        for (c in listOf(ShareChoices(false, false), ShareChoices(true, false), ShareChoices(false, true), ShareChoices(true, true))) {
            her.repo.setChoices(c)
            val json = decodedJson(her.repo.nextUpdate(day))
            assertEquals(c.fertile, "fertileFrom" in json)
            assertEquals(c.fertile, v.fertile!!.to.toString() in json)
            assertEquals(c.period, "periodFrom" in json)
            assertEquals(c.period, v.nextPeriod!!.to.toString() in json)
            assertFalse("week" in json)
            val allowed = setOf("v", "seq", "asOf", "expires", "fertileFrom", "fertileTo", "periodFrom", "periodTo")
            val keys = Regex("\"([a-zA-Z]+)\":").findAll(json).map { it.groupValues[1] }.toSet()
            assertTrue("$keys", allowed.containsAll(keys))
            for (other in others) assertFalse("$c leaked $other", other in json)
        }
    }

    @Test fun periodAndFertileDatesAreNeverSharedInCareMode() = runBlocking {
        tracking()
        pair(ShareChoices(fertile = true, period = true))
        assertNotNull(ok(send()).fertileFrom)

        her.cycle.startPregnancy(null) // the switch-like start: no dates, protection on
        var u = ok(send())
        assertNull(u.fertileFrom); assertNull(u.periodFrom)
        assertFalse("nothing new to suggest", her.repo.updateSuggested.first())

        her.cycle.endPregnancy() // protection stays on
        her.cycle.resumeEstimates(day)
        assertTrue(her.cycle.settings.first().care.careMode)
        u = ok(send())
        assertNull(u.fertileFrom); assertNull(u.periodFrom)

        // Protection unreadable counts as on.
        her.db.openHelper.writableDatabase.execSQL("UPDATE cycle_state SET careMode = 'x'")
        u = ok(send())
        assertNull(u.fertileFrom); assertNull(u.periodFrom)
    }

    @Test fun rangesThePartnerWouldRejectAreLeftOut() {
        val s = CycleSettings(
            enabled = true, goal = CycleGoal.TRACK, tryingSince = null, usualLength = 28, declaredLastStart = null, fertileEstimates = true,
            ignoreBefore = null, paused = false, periodReminder = false, coachConsent = false, suggestionDismissed = false, pregnancy = null,
            pregnancyRecorded = false, pregnantSwitch = false, care = CareState(false, false),
        )
        fun view(r: DayRange) = CycleView(1, emptyList(), emptyList(), Confidence.ESTIMATE, r, false, r, FertileBasis.DATES, emptySet(), false)
        val c = ShareChoices(true, true)
        fun shared(r: DayRange) = shareContent(c, s, view(r), day, adult = true).let { it.fertile to it.period }
        val sixty = DayRange(day, day.plusDays(59))
        assertEquals(sixty to sixty, shared(sixty))
        assertEquals("61 days", null to null, shared(DayRange(day, day.plusDays(60))))
        assertEquals("ends 90 days on", true, shared(DayRange(day.plusDays(80), day.plusDays(90))).first != null)
        assertEquals("ends 91 days on", null to null, shared(DayRange(day.plusDays(81), day.plusDays(91))))
        assertEquals("already over", null to null, shared(DayRange(day.minusDays(5), day.minusDays(1))))
        assertEquals("not an adult", null to null, shareContent(c, s, view(sixty), day, adult = false).let { it.fertile to it.period })
        assertEquals("tracking off", null to null, shareContent(c, s.copy(enabled = false), view(sixty), day, true).let { it.fertile to it.period })
        assertEquals("care mode", null to null, shareContent(c, s.copy(care = CareState(true, false)), view(sixty), day, true).let { it.fertile to it.period })
        assertEquals("care unknown", null to null, shareContent(c, s.copy(care = CareState.UNKNOWN), view(sixty), day, true).let { it.fertile to it.period })
        assertEquals("a pregnancy recorded", null to null, shareContent(c, s.copy(pregnancyRecorded = true), view(sixty), day, true).let { it.fertile to it.period })
    }

    @Test fun aPositiveTestIsNeverSharedOnlyTheDateBasedRange() {
        val s = CycleSettings(
            enabled = true, goal = CycleGoal.TRYING, tryingSince = null, usualLength = 28, declaredLastStart = null, fertileEstimates = true,
            ignoreBefore = null, paused = false, periodReminder = false, coachConsent = false, suggestionDismissed = false, pregnancy = null,
            pregnancyRecorded = false, pregnantSwitch = false, care = CareState(false, false),
        )
        val test = DayRange(day, day.plusDays(2))
        val dates = DayRange(day.plusDays(1), day.plusDays(9))
        val c = ShareChoices(true, false)
        fun tested(byDates: DayRange?) =
            CycleView(1, emptyList(), emptyList(), Confidence.ESTIMATE, null, false, test, FertileBasis.TEST, emptySet(), false, datesFertile = byDates)
        assertEquals("the dates' range, not the test's", dates, shareContent(c, s, tested(dates), day, true).fertile)
        assertNull("no date-based range: nothing", shareContent(c, s, tested(null), day, true).fertile)
    }

    // ---- the week ----

    private fun dueIn(days: Long) = PregnancyInfo(day.plusDays(days), fromScan = true)

    @Test fun theWeekNeedsANewChoiceForThisPregnancyAndStopsAtTheDueDate() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        assertFalse("no pregnancy: the week can't be chosen", her.link(PartnerRoles.OWNER)!!.shareWeek)

        her.cycle.startPregnancy(dueIn(150))
        assertNull("not chosen for this pregnancy", ok(send()).week)
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        val week = ok(send()).week
        assertEquals(gestation(day.plusDays(150), day)!!.week, week)
        assertEquals("expires in 7 days with the week", day.plusDays(7).toString(), shown()!!.expires)

        // A due date moved over 42 days is a new pregnancy: asked again.
        her.cycle.startPregnancy(dueIn(150 + 43))
        assertFalse(her.link(PartnerRoles.OWNER)!!.shareWeek)
        assertNull(ok(send()).week)
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        assertNotNull(ok(send()).week)

        // Past the due date: no week, even if the choice was somehow left on.
        her.today = day.plusDays(150 + 44)
        him.today = her.today
        assertNull(ok(send()).week)
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        assertFalse(her.link(PartnerRoles.OWNER)!!.shareWeek)
    }

    @Test fun aWeekChosenBeforeTheDueDateIsNeverSentOncePastDue() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(1))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        assertTrue(her.link(PartnerRoles.OWNER)!!.shareWeek)
        her.today = day.plusDays(2)
        him.today = her.today
        assertNull(ok(send()).week)
        assertNull(her.cycle.settings.first().pregnancy?.let { weekToShare(it.due, her.today) })
    }

    /** Sends a week, then runs [change]: the week choice is off and the week is gone from what she sent. */
    private fun weekClearedBy(change: suspend () -> Unit) = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        assertNotNull(ok(send()).week)
        assertNotNull(her.repo.owner.first()!!.lastSent!!.week)
        assertTrue(her.repo.weekMayShow(day))
        val sentOn = day
        change()
        val link = her.link(PartnerRoles.OWNER)!!
        assertFalse("week choice off", link.shareWeek)
        assertNull("her phone shows no week straight away", her.repo.owner.first()!!.lastSent!!.week)
        assertFalse("week" in link.lastUpdate!!)
        // Important 1: her partner may still have the week until the cleared update's own expiry, so she's told and
        // offered an update.
        assertEquals(sentOn.plusDays(7), her.repo.owner.first()!!.mayStillShowUntil)
        assertTrue("an update is suggested while it may still show", her.repo.updateSuggested.first())
        assertTrue(her.repo.weekMayShow(sentOn))
        // Once it has expired on his phone, nothing more is suggested for it.
        her.today = sentOn.plusDays(8)
        assertFalse(her.repo.updateSuggested.first())
        assertFalse(her.repo.weekMayShow(her.today))
        // Sending an update clears the marker.
        her.today = sentOn
        send()
        assertNull(her.repo.owner.first()!!.mayStillShowUntil)
        assertFalse(her.repo.updateSuggested.first())
    }

    @Test fun aChangeThatClearsNoWeekLeavesNoMarker() = runBlocking {
        tracking()
        pair()
        send()
        her.repo.setChoices(ShareChoices(fertile = true, period = true))
        assertNull(her.repo.owner.first()!!.mayStillShowUntil)
    }

    @Test fun endingClearsTheSentWeek() = weekClearedBy { her.cycle.endPregnancy() }

    @Test fun removingAMistakeClearsTheSentWeek() = weekClearedBy { her.cycle.removeMistakenPregnancy() }

    @Test fun aNewPregnancyClearsTheSentWeek() = weekClearedBy { her.cycle.startPregnancy(dueIn(150 + 43)) }

    @Test fun theWeekSwitchClearsTheSentWeek() = weekClearedBy { her.repo.setChoices(ShareChoices(fertile = false, week = false)) }

    /** The "I'm pregnant" switch, turned off with no dates: the same as ending. */
    @Test fun theImPregnantSwitchClearsTheSentWeek() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.modes.savePregnant(true)
        // A week sent earlier, left in what she sent (made up: switch-only pregnancies have no week to send).
        val sent = PartnerCodec.build(1, day, null, null, 12)
        her.db.openHelper.writableDatabase.execSQL(
            "UPDATE partner_links SET shareWeek = 1, seq = 1, lastUpdate = ? WHERE role = 'OWNER'", arrayOf(StoredUpdate.write(sent)),
        )
        assertEquals(12, her.repo.owner.first()!!.lastSent!!.week)
        assertEquals(false, her.modes.savePregnant(false))
        assertFalse(her.link(PartnerRoles.OWNER)!!.shareWeek)
        assertNull(her.repo.owner.first()!!.lastSent!!.week)
    }

    /** Review Focus 3: on his phone, the week goes on time, after a restart, a clock change or a time-zone change. */
    @Test fun theWeekDisappearsOnTimeOnThePartnersPhone() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send()
        assertNotNull(shown(day.plusDays(7)))
        assertNotNull("not deleted early", hisState()!!.second)

        // A restart, a day after expiry: a new repository on the same database deletes it when the app opens.
        him.repo = him.partners()
        him.repo.purgeExpired(day.plusDays(8))
        assertEquals("content gone, seq kept", 1L to null, hisState())
        assertNull("gone the day after it expires", shown(day.plusDays(8)))
        // The clock turned back afterwards shows nothing.
        assertNull(shown(day.plusDays(2)))
        assertNull(shown(day))
    }

    @Test fun aTimeZoneChangeOrClockJumpDeletesItOnTimeThroughTheAlarm() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send()
        val alerts = PartnerAlerts({ him.repo }, PartnerReminder(ctx), now = { now })
        // 23:30 in London on the expiry day: still shown.
        now = day.plusDays(7).atTime(23, 30).atZone(ZoneId.of("Europe/London"))
        alerts.rearm()
        assertNotNull(hisState()!!.second)
        // He flies east: it's already the next day there, so it's deleted.
        now = now.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
        alerts.rearm()
        assertNull(hisState()!!.second)
        // And back west, with the clock behind: still nothing.
        now = day.plusDays(1).atTime(9, 0).atZone(ZoneId.of("America/New_York"))
        alerts.fired()
        assertNull(him.repo.visible(now.toLocalDate()).first())
    }

    @Volatile private var now: ZonedDateTime = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, ZoneOffset.UTC)

    @Test fun readingAnExpiredUpdateDeletesItsContent() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send()
        assertNull(shown(day.plusDays(8)))
        assertEquals(1L to null, hisState())
    }

    @Test fun endingAPregnancyTurnsTheWeekOffAndOffersOneUpdate() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send()
        assertTrue("she's offered an update because a week may still show", her.repo.weekMayShow(day))
        her.cycle.endPregnancy()
        assertFalse(her.link(PartnerRoles.OWNER)!!.shareWeek)
        val u = ok(send())
        assertNull("the update she sends has no week", u.week)
        assertNull("it clears the week on his phone", shown())
    }

    // ---- stopping and resetting ----

    @Test fun stoppingDeletesTheKeyEvenIfTheLastUpdateIsNeverSentAndKnowsTheLatestExpiry() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send() // expires day + 7
        her.today = day.plusDays(1)
        her.repo.setChoices(ShareChoices(fertile = false, week = false))
        send() // expires day + 36
        her.today = day.plusDays(1)
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send() // expires day + 8: the latest is still day + 36
        assertEquals(LocalDate.of(2027, 1, 6), her.repo.owner.first()!!.lastSentExpires)

        val stop = her.repo.stopSharing(her.today)
        assertNotNull(stop)
        assertEquals(emptyList<String>(), her.rows()) // never sent: still gone
        assertNull("nothing to make another STOP from", her.repo.stopSharing(her.today))
    }

    @Test fun stoppingBeforeAnyUpdateMakesNoStopAndAlsoDeletesAWaitingInvite() = runBlocking {
        pair()
        her.repo.createInvite("Alex", ShareChoices())
        assertEquals(listOf(PartnerRoles.INVITE, PartnerRoles.OWNER), her.rows())
        assertNull(her.repo.stopSharing(day))
        assertEquals(emptyList<String>(), her.rows())
    }

    @Test fun resetMakesANewKeyThatReplacesTheOldOneOnlyWhenConfirmed() = runBlocking {
        tracking()
        val first = pair()
        val oldKey = her.link(PartnerRoles.OWNER)!!.secretKey
        ok(send())
        val second = her.repo.createInvite("Alex", ShareChoices())
        assertNotEquals(first, second)
        assertTrue("the old link still works until she confirms", send() is Decoded.Ok)
        her.repo.cancelInvite()
        assertTrue("cancelling keeps the old link", send() is Decoded.Ok)

        her.repo.createInvite("Alex", ShareChoices())
        her.repo.confirmInvite()
        assertFalse(oldKey.contentEquals(her.link(PartnerRoles.OWNER)!!.secretKey))
        val before = hisState()
        assertEquals("the old key can't read anything new", Decoded.No(Reject.WRONG_LINK), send())
        assertEquals(before, hisState())
    }

    /** Important 2: what the old code's holder keeps is carried across a reset, so she can be told. */
    @Test fun resetCarriesTheLatestExpiry() = runBlocking {
        tracking()
        pair()
        send() // expires day + 35
        val until = day.plusDays(35)
        her.repo.createInvite("Alex", ShareChoices())
        her.repo.confirmInvite()
        val owner = her.repo.owner.first()!!
        assertEquals(0L, owner.seq)
        assertEquals("carried across the reset", until, owner.lastSentExpires)
        assertNull("no STOP can be made for the old key", her.repo.stopSharing(day))
    }

    /** Important 2: a STOP for the old link, made before its key is deleted, then the new code. */
    @Test fun resetCanSendAStopToTheOldLinkFirst() = runBlocking {
        tracking()
        pair()
        send()
        assertNotNull(shown())
        val (stop, invite) = her.repo.resetWithStop(day)
        assertNotNull("a STOP for the old link", stop)
        assertNotNull(PartnerCodec.parseInvite(invite))
        assertEquals("the old link and key are gone; only the new code waits", listOf(PartnerRoles.INVITE), her.rows())
        assertTrue(him.repo.receive(stop!!, him.today) is Decoded.Ok)
        assertNull("the STOP clears his phone", shown())
        her.repo.confirmInvite()
        assertEquals("the expiry is carried", day.plusDays(35), her.repo.owner.first()!!.lastSentExpires)
    }

    /** Important 5: choices she changes while a new code waits are the ones kept. */
    @Test fun confirmingUsesHerCurrentChoices() = runBlocking {
        tracking()
        pair(ShareChoices(fertile = true, period = false))
        her.repo.createInvite("Alex", ShareChoices(fertile = true, period = false))
        her.repo.setChoices(ShareChoices(fertile = false, period = true))
        her.repo.confirmInvite()
        assertEquals(ShareChoices(fertile = false, period = true), her.repo.owner.first()!!.choices)
    }

    /** Minor 1: the in-transaction recheck, as a pure function. */
    @Test fun theFinalCheckOnlyRemovesFields() {
        val r = DayRange(day, day.plusDays(5))
        val content = ShareContent(r, r, 9)
        val due = day.plusDays(150)
        fun f(care: Boolean = false, recorded: Boolean = false, week: Boolean = true, d: LocalDate? = due) =
            finalContent(content, care, recorded, week, d, day)
        assertEquals(r, f().fertile)
        assertEquals(gestation(due, day)!!.week, f().week)
        for (c in listOf(f(care = true), f(recorded = true))) {
            assertNull(c.fertile)
            assertNull(c.period)
        }
        assertNull(f(week = false).week)
        assertNull("past due", f(d = day.minusDays(1)).week)
        assertNull(f(d = null).week)
    }

    // ---- the invite's QR code reads back (R124) ----

    /** Gives [chunks] in turn to nextBytes, then random bytes. */
    private class Scripted(vararg chunks: ByteArray) : java.security.SecureRandom() {
        private val queue: ArrayDeque<ByteArray>? = ArrayDeque(chunks.toList())
        override fun nextBytes(bytes: ByteArray) {
            val next = queue?.removeFirstOrNull()
            if (next != null) next.copyInto(bytes) else super.nextBytes(bytes)
        }
    }

    private fun b64(text: String) = java.util.Base64.getUrlDecoder().decode(text)

    @Test fun anInviteWhoseCodeDoesntReadIsMadeAgainWithANewKey() = runBlocking {
        val checked = mutableListOf<String>()
        val repo = PartnerRepository(her.db, her.cycle, her.clock, { her.tz }, readsBack = { checked += it; checked.size >= 3 })
        val invite = repo.createInvite("Alex", ShareChoices())
        assertEquals(3, checked.size)
        assertEquals("a new key each time", 3, checked.map { PartnerCodec.parseInvite(it)!!.link.key.toList() }.toSet().size)
        assertEquals(checked.last(), invite)
        assertEquals("the one that read is the one saved", invite, repo.inviteText())
        assertEquals(listOf(PartnerRoles.INVITE), her.rows())
        assertTrue(him.repo.acceptInvite(invite))
        repo.confirmInvite()
        assertNotNull(repo.owner.first())
    }

    @Test fun afterFiveCodesThatDontReadItKeepsTheLast() = runBlocking {
        var checks = 0
        val repo = PartnerRepository(her.db, her.cycle, her.clock, { her.tz }, readsBack = { checks++; false })
        val invite = repo.createInvite("Alex", ShareChoices())
        assertEquals(5, checks)
        assertEquals(invite, repo.inviteText())
        assertNotNull(PartnerCodec.parseInvite(invite))
    }

    @Test fun aResetsNewCodeIsCheckedToo() = runBlocking {
        tracking()
        pair()
        send()
        val checked = mutableListOf<String>()
        val repo = PartnerRepository(her.db, her.cycle, her.clock, { her.tz }, readsBack = { checked += it; checked.size >= 2 })
        val (_, invite) = repo.resetWithStop(day)
        assertEquals(2, checked.size)
        assertEquals(checked.last(), invite)
        assertEquals(invite, repo.inviteText())
    }

    /**
     * A real invite whose code zxing's scanner can't find (it takes a pattern in the data for a corner), though every
     * module is right: made first, then made again with a new key that reads. Made-up key.
     */
    @Test fun aRealCodeTheScannerCantFindIsMadeAgain() = runBlocking {
        val badLink = b64("6dkHL01S70p7Nz6FoJLeCg")
        val badKey = b64("rk-ysPvCc7oDL4nlJ62NFNgdKcIiEQN1rBe5F8p79Wo")
        val bad = PartnerCodec.inviteText(PartnerInvite(PartnerKey(badLink, badKey), "Jo"))
        assertFalse("the scanner can't find this one", dev.avijit.orbithealth.ui.cycle.qrReadsBack(bad))
        val (w, px) = dev.avijit.orbithealth.ui.cycle.qrPixels(bad)
        val pure = com.google.zxing.qrcode.QRCodeReader().decode(
            com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(w, w, px))),
            mapOf(com.google.zxing.DecodeHintType.PURE_BARCODE to true),
        )
        assertEquals("every module is right", bad, pure.text)

        val repo = PartnerRepository(her.db, her.cycle, her.clock, { her.tz }, random = Scripted(badLink, badKey))
        val invite = repo.createInvite("Jo", ShareChoices())
        assertNotEquals(bad, invite)
        assertTrue(dev.avijit.orbithealth.ui.cycle.qrReadsBack(invite))
        assertEquals(invite, repo.inviteText())
    }

    // ---- only a share counts as sent (fix round 2, Important 1) ----

    /** After the week is cleared: making the update that clears it changes nothing she's told until she shares it. */
    @Test fun aMadeUpdateCountsAsSentOnlyOnceShared() = runBlocking {
        pair(ShareChoices(fertile = false))
        her.cycle.startPregnancy(dueIn(150))
        her.repo.setChoices(ShareChoices(fertile = false, week = true))
        send()
        her.cycle.endPregnancy()
        val before = her.repo.owner.first()!!
        assertEquals(day.plusDays(7), before.mayStillShowUntil)

        val made = her.repo.makeUpdate(day)
        assertTrue("it holds nothing", StoredUpdate.isStop(made.update))
        assertTrue("and something may still show, so sending it clears that", made.clears)
        val after = her.repo.owner.first()!!
        assertEquals("the number is saved at once", 2L, after.seq)
        assertEquals("what she last sent is unchanged", before.lastSent, after.lastSent)
        assertEquals(before.lastSentExpires, after.lastSentExpires)
        assertEquals("the line stays", day.plusDays(7), after.mayStillShowUntil)
        assertNull(her.link(PartnerRoles.OWNER)!!.lastSentAsOf)
        assertTrue("the prompt stays", her.repo.updateSuggested.first())
        assertTrue("the end offer stays", her.repo.weekMayShow(day))

        her.repo.markSent(made)
        val sent = her.repo.owner.first()!!
        assertNull(sent.mayStillShowUntil)
        assertEquals(made.update, sent.lastSent)
        assertEquals(day.toEpochDay(), her.link(PartnerRoles.OWNER)!!.lastSentAsOf)
        assertFalse(her.repo.updateSuggested.first())
        assertFalse(her.repo.weekMayShow(day))
    }

    /** A made update on a new code is never read as sent: no marker, no new date, nothing "last sent". */
    @Test fun anUpdateMadeOnANewCodeIsntSentUntilShared() = runBlocking {
        tracking()
        pair()
        val start = day
        send() // expires start + 35
        her.repo.createInvite("Alex", ShareChoices())
        her.repo.confirmInvite()
        her.today = start.plusDays(1)
        val made = her.repo.makeUpdate(her.today) // would expire start + 36
        val owner = her.repo.owner.first()!!
        assertEquals(1L, owner.seq)
        assertNull("nothing sent with this code", owner.lastSent)
        assertNull("no marker", owner.mayStillShowUntil)
        assertEquals("only the carried date", start.plusDays(35), owner.lastSentExpires)
        assertFalse(her.repo.weekMayShow(her.today))
        assertFalse("an update with dates clears nothing", made.clears)

        her.repo.markSent(made)
        assertEquals(made.update, her.repo.owner.first()!!.lastSent)
        assertEquals(start.plusDays(36), her.repo.owner.first()!!.lastSentExpires)
    }

    /** Only the latest update made for this link can be marked: an older one, or one for a replaced link, changes nothing. */
    @Test fun markingAnOlderOrReplacedUpdateChangesNothing() = runBlocking {
        tracking()
        pair()
        val older = her.repo.makeUpdate(day)
        val newer = her.repo.makeUpdate(day)
        her.repo.markSent(older)
        assertNull(her.repo.owner.first()!!.lastSent)
        her.repo.createInvite("Alex", ShareChoices())
        her.repo.confirmInvite()
        her.repo.markSent(newer)
        val owner = her.repo.owner.first()!!
        assertNull(owner.lastSent)
        assertNull(owner.lastSentExpires)
    }

    /** "Sending it clears…" only when something she sent on this link may still show. */
    @Test fun anEmptyUpdateClearsSomethingOnlyWhileSomethingMayShow() = runBlocking {
        pair(ShareChoices(fertile = false))
        assertFalse("nothing sent yet", her.repo.makeUpdate(day).clears)
        tracking()
        her.repo.setChoices(ShareChoices(fertile = true))
        send() // dates, expires day + 35
        her.repo.setChoices(ShareChoices(fertile = false))
        assertTrue(her.repo.makeUpdate(day).clears)
        her.today = day.plusDays(36)
        assertFalse("expired", her.repo.makeUpdate(her.today).clears)
    }

    @Test fun aCancelledShareCantReuseItsNumber() = runBlocking {
        pair()
        her.repo.nextUpdate(day) // shared nowhere
        val next = her.repo.nextUpdate(day)
        assertEquals(2L, ok(him.repo.receive(next, him.today)).seq)
        assertEquals(2L, her.link(PartnerRoles.OWNER)!!.seq)
    }

    // ---- what changes nothing ----

    @Test fun replaysOlderUpdatesWrongLinksGarbageOversizedTextAndOrdinaryLinksChangeNothing() = runBlocking {
        tracking()
        pair()
        val older = her.repo.nextUpdate(day)
        val newer = her.repo.nextUpdate(day)
        assertTrue(him.repo.receive(newer, day) is Decoded.Ok)
        val before = hisState()
        val shownBefore = shown()

        val stranger = PartnerCodec.encode(PartnerCodec.build(9, day, DayRange(day, day.plusDays(3)), null, null), PartnerCodec.newKey())
        val flipped = newer.dropLast(3) + (if (newer.takeLast(3) == "AAA") "BBB" else "AAA")
        val inputs = listOf(
            newer, older, stranger, flipped, "", "hello", "ORBIT1.", "ORBIT1.%%%%", "ORBIT1." + "A".repeat(3000),
            "x".repeat(5000), "https://example.com/some/page?id=1", "orbit-partner:1?link=a&key=b&name=c",
        )
        for (text in inputs) {
            assertTrue(him.repo.receive(text, day) is Decoded.No)
            assertEquals(before, hisState())
            assertEquals(shownBefore, shown())
        }
    }

    @Test fun anExpiredNewerUpdateAndALateStopBothReplaceTheStoredOne() = runBlocking {
        tracking()
        pair()
        val first = her.repo.nextUpdate(day)
        val second = her.repo.nextUpdate(day)
        assertTrue(him.repo.receive(first, day) is Decoded.Ok)
        // The second arrives after it has expired: it still replaces the first, and shows nothing.
        assertTrue(him.repo.receive(second, day.plusDays(36)) is Decoded.Ok)
        assertEquals(2L to null, hisState())
        assertNull(shown(day))

        val third = her.repo.nextUpdate(day)
        assertTrue(him.repo.receive(third, day) is Decoded.Ok)
        assertNotNull(shown(day))
        val stop = her.repo.stopSharing(day)!!
        assertTrue("a late STOP is accepted whatever the date", him.repo.receive(stop, day.plusDays(200)) is Decoded.Ok)
        assertEquals(4L to null, hisState())
        assertNull(shown(day))
    }

    @Test fun anUpdateFromAClockTwoDaysAheadIsBadDatesAndChangesNothing() = runBlocking {
        tracking()
        pair()
        her.today = day.plusDays(2)
        val ahead = her.repo.nextUpdate(her.today)
        assertEquals(Decoded.No(Reject.BAD_DATES), him.repo.receive(ahead, LocalDate.of(2026, 12, 1)))
        assertEquals(0L to null, hisState())
    }

    @Test fun withoutALinkNothingCanBeReceived() = runBlocking {
        tracking()
        val invite = her.repo.createInvite("Alex", ShareChoices())
        her.repo.confirmInvite()
        val text = her.repo.nextUpdate(day)
        assertEquals(Decoded.No(Reject.WRONG_LINK), him.repo.receive(text, day))
        assertTrue(him.repo.acceptInvite(invite))
        him.repo.removePartnerLink()
        assertEquals(Decoded.No(Reject.WRONG_LINK), him.repo.receive(text, day))
        assertNull(him.repo.partner.first())
    }

    // ---- age and names ----

    @Test fun bothRolesNeedAnAdultBirthdayButStoppingAndRemovingAlwaysWork() = runBlocking {
        val invite = pair()
        her.repo.nextUpdate(day)
        for (birthday in listOf(LocalDate.of(2009, 1, 1), null)) {
            her.birth.value = birthday
            him.birth.value = birthday
            for (refused in listOf<suspend () -> Unit>(
                { her.repo.createInvite("Alex", ShareChoices()) }, { her.repo.confirmInvite() }, { her.repo.nextUpdate(day) },
                { him.repo.acceptInvite(invite) }, { him.repo.receive("ORBIT1.AAAA", day) },
            )) {
                assertTrue(runCatching { refused() }.exceptionOrNull() is IllegalArgumentException)
            }
            assertNull(her.repo.inviteText())
        }
        assertNotNull(her.repo.stopSharing(day))
        him.repo.removePartnerLink()
        assertEquals(emptyList<String>(), her.rows() + him.rows())
    }

    @Test fun namesHaveUpTo40CodePointsAndSomethingVisible() = runBlocking {
        assertNotNull(her.repo.createInvite("🙂".repeat(40), ShareChoices()))
        for (bad in listOf("a".repeat(41), "   ", "", "​", "Al‮ex")) {
            assertTrue(bad, runCatching { her.repo.createInvite(bad, ShareChoices()) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals("the earlier invite is still the one waiting", "🙂".repeat(40), her.link(PartnerRoles.INVITE)!!.name)
    }

    @Test fun linksNeverShowTheirDataInText() = runBlocking {
        tracking()
        pair(name = "Robin")
        send()
        val text = listOf(her.repo.owner.first(), him.repo.partner.first(), shown(), ShareContent(null, null, 3)).joinToString()
        assertFalse("Robin" in text || "2026" in text || "3" in text)
    }

    @Test fun hisReminderIsClaimedOncePerRange() = runBlocking {
        tracking()
        pair()
        send()
        val start = LocalDate.parse(shown()!!.fertileFrom)
        assertFalse("off by default", him.repo.claimReminder(start) { true })
        him.repo.setReminder(true)
        assertFalse("a failed post doesn't use it up", him.repo.claimReminder(start) { false })
        assertTrue(him.repo.claimReminder(start) { true })
        assertFalse(him.repo.claimReminder(start) { true })
        assertTrue(him.repo.claimReminder(start.plusDays(28)) { true })
        // Minor 7: a start moved by up to 10 days is the same range, as for her own reminder.
        assertFalse(him.repo.claimReminder(start.plusDays(29)) { true })
        assertFalse(him.repo.claimReminder(start.plusDays(38)) { true })
        assertTrue(him.repo.claimReminder(start.plusDays(39)) { true })
    }
}
