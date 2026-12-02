package dev.avijit.orbithealth.cycle

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.platform.RoomModeStore
import dev.avijit.orbithealth.data.CoachModeEntity
import dev.avijit.orbithealth.data.CycleStateEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.RingBatteryEntity
import dev.avijit.orbithealth.prefs.Settings
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow as DataFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Cycle storage on Room, and what can and can't change protection. Made-up data only. */
@RunWith(RobolectricTestRunner::class)
class CycleRepositoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var today = LocalDate.of(2026, 12, 1)
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
        override fun instant(): Instant = Instant.parse("${today}T12:00:00Z")
    }
    private val birthday = MutableStateFlow<LocalDate?>(LocalDate.of(1994, 5, 6))
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private val repo = repository(birthday)
    private val modes = RoomModeStore(db, clock, { ZoneOffset.UTC }, body = { 30 to 23.0 }, protecting = { gate.protecting(it) })

    private fun repository(birthDate: DataFlow<LocalDate?>) = CycleRepository(db, gate, birthDate, clock) { ZoneOffset.UTC }

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private val due: LocalDate get() = today.plusDays(100)
    /** A pregnancy that was recorded and then ended today. */
    private suspend fun recordAndEnd() { repo.startPregnancy(null); repo.endPregnancy() }

    private suspend fun settings() = repo.settings.first()
    private suspend fun pregnantAnswer() = db.coachModeDao().rowNow()?.pregnant
    private suspend fun state() = db.cycleDao().rowNow().state

    /** The message may reach a crash log, so it's fixed text: no digits, and nothing about a pregnancy. */
    private suspend fun refused(action: suspend () -> Unit) {
        val error = runCatching { action() }.exceptionOrNull()
        assertTrue("should be refused", error is IllegalArgumentException)
        assertFalse(error!!.message!!, Regex("[0-9]|pregnan|cycle|period|fertile", RegexOption.IGNORE_CASE) in error.message!!)
    }

    /** Makes any later write of this kind fail, as a full disk would. */
    private fun failOn(write: String) =
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_write $write BEGIN SELECT RAISE(ABORT, 'test failure'); END")

    private fun stopFailing() = db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_write")

    private fun addShareLink() = db.openHelper.writableDatabase.execSQL(
        "INSERT INTO partner_links(role, linkId, secretKey, name, confirmed, shareFertile, sharePeriod, shareWeek, seq, reminder) " +
            "VALUES ('OWNER', x'01', x'02', 'Sam', 1, 1, 1, 1, 4, 0)",
    )

    private fun shareChoices(): List<Int> = db.openHelper.writableDatabase
        .query("SELECT shareFertile, sharePeriod, shareWeek FROM partner_links").use { c -> c.moveToFirst(); List(3) { c.getInt(it) } }

    private suspend fun logPeriods(vararg starts: LocalDate) {
        for (start in starts) for (i in 0L..3L) repo.saveDay(CycleDay(start.plusDays(i), flow = Flow.MEDIUM))
    }

    // ---- days ----

    @Test fun aDayRoundTripsAndCanBeEditedAndCleared() = runBlocking {
        val full = CycleDay(
            today, Flow.HEAVY, setOf(Symptom.CRAMPS, Symptom.LOW_MOOD), bleedingBetween = true,
            test = OvulationTest.POSITIVE, temperatureC = 36.65, note = "Long walk, \"tired\"\n🙂",
        )
        val small = CycleDay(today.minusDays(3), flow = Flow.SPOTTING)
        repo.saveDay(full)
        repo.saveDay(small)
        assertEquals(listOf(small, full), repo.days(today.minusDays(3)).first())
        assertEquals(listOf(full), repo.days(today.minusDays(2)).first())

        val edited = full.copy(flow = null, symptoms = emptySet(), test = OvulationTest.NEGATIVE, temperatureC = null, note = null)
        repo.saveDay(edited)
        assertEquals(listOf(edited), repo.days(today).first())
        repo.clearDay(today)
        assertEquals(listOf(small), repo.days(today.minusDays(9)).first())
    }

    @Test fun aDayWithNothingLoggedIsntKept() = runBlocking {
        repo.saveDay(CycleDay(today, flow = Flow.LIGHT))
        repo.saveDay(CycleDay(today, note = "  "))
        assertEquals(emptyList<CycleDay>(), repo.days(today.minusDays(9)).first())
    }

    @Test fun limitsOnDates() = runBlocking {
        refused { repo.saveDay(CycleDay(today.plusDays(1), flow = Flow.LIGHT)) }
        assertEquals(emptyList<CycleDay>(), repo.days(LocalDate.of(2000, 1, 1)).first())
        repo.saveDay(CycleDay(today, flow = Flow.LIGHT))
        refused { repo.update { it.copy(declaredLastStart = today.plusDays(1)) } }
        refused { repo.update { it.copy(tryingSince = today.plusDays(1)) } }
        repo.update { it.copy(declaredLastStart = today, tryingSince = today) }
    }

    @Test fun temperatureLimits() = runBlocking {
        for (bad in listOf(33.9, 42.1, Double.NaN)) refused { repo.saveDay(CycleDay(today, temperatureC = bad)) }
        for (ok in listOf(34.0, 42.0)) {
            repo.saveDay(CycleDay(today, temperatureC = ok))
            assertEquals(ok, repo.days(today).first().single().temperatureC!!, 0.0)
        }
    }

    @Test fun noteLimits() = runBlocking {
        refused { repo.saveDay(CycleDay(today, note = "a".repeat(501))) }
        refused { repo.saveDay(CycleDay(today, note = "🙂".repeat(501))) }
        for (ok in listOf("a".repeat(500), "🙂".repeat(500))) {
            repo.saveDay(CycleDay(today, note = ok))
            assertEquals(ok, repo.days(today).first().single().note)
        }
    }

    @Test fun anUnreadableDayCodeIsLeftOut() = runBlocking {
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO cycle_days(day, flow, symptoms, bleedingBetween, test) VALUES (${today.toEpochDay()}, '?', 'CRAMPS,?', 0, '?')",
        )
        assertEquals(listOf(CycleDay(today, symptoms = setOf(Symptom.CRAMPS))), repo.days(today).first())
    }

    // ---- settings ----

    @Test fun everythingStartsOff() = runBlocking {
        assertEquals(
            CycleSettings(
                enabled = false, goal = CycleGoal.TRACK, tryingSince = null, usualLength = null, declaredLastStart = null,
                fertileEstimates = false, ignoreBefore = null, paused = false, periodReminder = false, coachConsent = false,
                suggestionDismissed = false, pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false,
                care = CareState(careMode = false, exerciseCleared = false),
            ),
            settings(),
        )
    }

    /** Every setting update() can change, with a value that isn't the default. */
    private fun allSettings(s: CycleSettings) = s.copy(
        enabled = true, goal = CycleGoal.TRYING, tryingSince = today.minusDays(60), usualLength = 29,
        declaredLastStart = today.minusDays(10), fertileEstimates = true, periodReminder = true, coachConsent = true,
        suggestionDismissed = true,
    )

    @Test fun updateSavesEverySettingItCanChange() = runBlocking {
        val wanted = allSettings(settings())
        repo.update { wanted }
        assertEquals(wanted, settings())
        repo.update { it.copy(declaredLastStart = null) }
        assertEquals(wanted.copy(declaredLastStart = null), settings())
    }

    @Test fun usualLengthIs21To35() = runBlocking {
        for (bad in listOf(20, 36)) refused { repo.update { it.copy(usualLength = bad) } }
        for (ok in listOf(21, 35, null)) {
            repo.update { it.copy(usualLength = ok) }
            assertEquals(ok, settings().usualLength)
        }
    }

    private suspend fun updateCantChange(change: (CycleSettings) -> CycleSettings) {
        val before = settings()
        assertTrue("the test must try to change something", change(before) != before)
        repo.update { change(it).copy(enabled = !it.enabled) }
        assertEquals("only the allowed part is saved", before.copy(enabled = !before.enabled), settings())
    }

    @Test fun updateCantChangeCare() = runBlocking {
        updateCantChange { it.copy(care = CareState(careMode = true, exerciseCleared = true)) }
        repo.startPregnancy(null)
        updateCantChange { it.copy(care = CareState(careMode = false, exerciseCleared = false)) }
        updateCantChange { it.copy(care = it.care.copy(exerciseCleared = true)) }
    }

    @Test fun updateCantChangePregnancy() = runBlocking {
        updateCantChange { it.copy(pregnancy = PregnancyInfo(due, true)) }
        repo.startPregnancy(PregnancyInfo(due, true))
        updateCantChange { it.copy(pregnancy = null) }
        updateCantChange { it.copy(pregnancy = PregnancyInfo(due.plusDays(1), false)) }
    }

    @Test fun updateCantChangePregnancyRecorded() = runBlocking {
        updateCantChange { it.copy(pregnancyRecorded = true) }
        repo.startPregnancy(null)
        updateCantChange { it.copy(pregnancyRecorded = false) }
    }

    @Test fun anUnreadableSwitchCountsAsARecordedPregnancy() = runBlocking {
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false)
        assertFalse(settings().pregnancyRecorded)
        db.openHelper.writableDatabase.execSQL("UPDATE coach_mode SET pregnant = '?'")
        val s = repository(birthday).settings.first()
        assertTrue(s.pregnancyRecorded)
        assertTrue(s.care.careMode)
        assertNull("the switch alone can't be read", s.pregnantSwitch)
    }

    @Test fun theSwitchIsReadOnItsOwn() = runBlocking {
        assertEquals("no answer saved", false, settings().pregnantSwitch)
        repo.startPregnancy(PregnancyInfo(due, true))
        assertEquals(true, settings().pregnantSwitch)
        modes.savePregnant(false)
        val s = settings()
        assertEquals("dates with the switch off", false to true, s.pregnantSwitch to s.pregnancyRecorded)
    }

    // ---- Minor 2: saving either private answer keeps the other one ----

    private fun answerColumn(name: String): String = db.openHelper.writableDatabase.query("SELECT typeof($name) || ':' || $name FROM coach_mode").use {
        it.moveToFirst(); it.getString(0)
    }

    @Test fun thePregnancyAnswerKeepsTheOtherOneEvenIfItsUnreadable() = runBlocking {
        modes.saveEatingDisorder(true)
        assertEquals(true, modes.savePregnant(true))
        assertEquals(true to true, db.coachModeDao().rowNow()!!.let { it.pregnant to it.eatingDisorderHistory })
        db.openHelper.writableDatabase.execSQL("UPDATE coach_mode SET eatingDisorderHistory = 'x'")
        assertEquals("only the switch recorded it", false, modes.savePregnant(false))
        assertEquals("text:x", answerColumn("eatingDisorderHistory"))
        assertEquals("integer:0", answerColumn("pregnant"))
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.endPregnancy()
        assertEquals("the repository keeps it too", "text:x", answerColumn("eatingDisorderHistory"))
    }

    @Test fun savingThePregnancyAnswerSaysWhetherAPregnancyIsStillRecorded() = runBlocking {
        assertEquals(true, modes.savePregnant(true))
        assertEquals("switch only: it ends", false, modes.savePregnant(false))
        repo.startPregnancy(PregnancyInfo(due, true))
        assertEquals("the dates keep it", true, modes.savePregnant(false))
        assertTrue(settings().pregnancyRecorded)
    }

    @Test fun twoAnswersSavedAtOnceAreBothKept() = runBlocking {
        repeat(20) { i ->
            val pregnant = i % 2 == 0
            val other = i % 3 == 0
            val jobs = listOf(
                launch(Dispatchers.IO) { modes.savePregnant(pregnant) },
                launch(Dispatchers.IO) { modes.saveEatingDisorder(other) },
            )
            jobs.forEach { it.join() }
            assertEquals("round $i", pregnant to other, db.coachModeDao().rowNow()!!.let { it.pregnant to it.eatingDisorderHistory })
        }
    }

    @Test fun updateCantChangePaused() = runBlocking {
        updateCantChange { it.copy(paused = true) }
        recordAndEnd()
        updateCantChange { it.copy(paused = false) }
    }

    @Test fun updateCantChangeIgnoreBefore() = runBlocking {
        updateCantChange { it.copy(ignoreBefore = today) }
        recordAndEnd()
        updateCantChange { it.copy(ignoreBefore = null) }
        updateCantChange { it.copy(ignoreBefore = today.minusDays(1)) }
    }

    @Test fun updateCantChangeDeclaredLastStartOnceIgnoreBeforeIsSet() = runBlocking {
        repo.update { it.copy(declaredLastStart = today.minusDays(5)) }
        recordAndEnd()
        updateCantChange { it.copy(declaredLastStart = today) }
        // Not even by also asking to remove ignoreBefore.
        updateCantChange { it.copy(declaredLastStart = today, ignoreBefore = null) }
        assertTrue(repo.resumeEstimates(today))
        updateCantChange { it.copy(declaredLastStart = null) }
        updateCantChange { it.copy(declaredLastStart = today.minusDays(1)) }
    }

    @Test fun updateNeverMakesAnUnreadableProtectionValueReadable() = runBlocking {
        db.cycleDao().saveState(CycleStateEntity())
        db.openHelper.writableDatabase.execSQL("UPDATE cycle_state SET careMode = '?'")
        repo.update { it.copy(enabled = true) }
        assertEquals(CareState.UNKNOWN, settings().care)
    }

    // ---- age ----

    @Test fun ageIsCheckedToTheDay() = runBlocking {
        val cases = listOf(
            today.minusYears(18).plusDays(1) to AgeCheck.UNDER_18, // 17 years and 364 days
            today.minusYears(18) to AgeCheck.ADULT,
            null to AgeCheck.UNKNOWN,
            today.plusDays(1) to AgeCheck.UNDER_18,
        )
        for ((date, wanted) in cases) {
            birthday.value = date
            assertEquals(wanted, repo.ageCheck())
        }
        assertEquals("unreadable", AgeCheck.UNKNOWN, repository(flow { throw IOException("settings") }).ageCheck())
    }

    @Test fun withoutAnAdultBirthdayTheseAreRefusedButTheSwitchStillProtects() = runBlocking {
        for (date in listOf(today.minusYears(17), null)) {
            db.clearAllTables()
            birthday.value = date
            refused { repo.startPregnancy(PregnancyInfo(due, true)) }
            refused { repo.startPregnancy(null) }
            refused { repo.update { it.copy(goal = CycleGoal.TRYING) } }
            refused { repo.update { it.copy(fertileEstimates = true) } }
            assertNull("nothing saved", state())
            assertNull(pregnantAnswer())
            repo.update { it.copy(enabled = true) } // period tracking has no age limit

            modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
            assertEquals(CareState(careMode = true, exerciseCleared = false), gate.current())
        }
    }

    @Test fun ifTheBirthdayChangesToUnder18ThereAreNoFertileDates() = runBlocking {
        logPeriods(today.minusDays(66), today.minusDays(38), today.minusDays(10))
        repo.update { it.copy(goal = CycleGoal.TRYING, tryingSince = today.minusYears(2), fertileEstimates = true) }
        assertNotNull(repo.view().first().fertile)
        assertTrue(GpPrompt.TRYING_12_MONTHS in repo.prompts().first())
        for (date in listOf(today.minusYears(17), null)) {
            birthday.value = date
            assertNull(repo.view().first().fertile)
            assertNotNull("period estimates have no age limit", repo.view().first().nextPeriod)
            assertFalse(GpPrompt.TRYING_12_MONTHS in repo.prompts().first())
            repo.update { it.copy(periodReminder = !it.periodReminder) } // other settings can still change
        }
    }

    @Test fun datesUseHerTimeZone() = runBlocking {
        // 14 hours ahead of UTC (already tomorrow), then 11 hours behind it (still yesterday).
        for ((zone, time) in listOf("Pacific/Kiritimati" to "2026-12-01T12:00:00Z", "Pacific/Pago_Pago" to "2026-12-01T05:00:00Z")) {
            db.clearAllTables()
            val z = ZoneId.of(zone)
            val fixed = Clock.fixed(Instant.parse(time), ZoneOffset.UTC)
            val local = LocalDate.now(fixed.withZone(z))
            assertTrue(local != LocalDate.now(fixed))
            val here = CycleRepository(db, gate, birthday, fixed) { z }
            val hereModes = RoomModeStore(db, fixed, { z }, body = { 30 to 23.0 })

            here.saveDay(CycleDay(local, flow = Flow.LIGHT))
            refused { here.saveDay(CycleDay(local.plusDays(1), flow = Flow.LIGHT)) }
            here.update { it.copy(declaredLastStart = local) }
            refused { here.update { it.copy(tryingSince = local.plusDays(1)) } }

            here.startPregnancy(PregnancyInfo(local.plusDays(280), true))
            refused { here.startPregnancy(PregnancyInfo(local.plusDays(281), true)) }
            here.endPregnancy()
            assertEquals(local.toEpochDay(), state()!!.pregnancyEndedOn)
            assertEquals(local, settings().ignoreBefore)
            assertFalse(here.resumeEstimates(local.plusDays(1)))
            assertTrue(here.resumeEstimates(local))

            db.clearAllTables()
            hereModes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
            hereModes.saveEligibility(pregnant = false, eatingDisorderHistory = false)
            assertEquals(local.toEpochDay(), state()!!.pregnancyEndedOn)

            birthday.value = local.minusYears(18)
            assertEquals(AgeCheck.ADULT, here.ageCheck())
            birthday.value = local.minusYears(18).plusDays(1)
            assertEquals(AgeCheck.UNDER_18, here.ageCheck())
            birthday.value = LocalDate.of(1994, 5, 6)
        }
    }

    // ---- pregnancy ----

    @Test fun startPregnancyChangesExactlyTheseThings() = runBlocking {
        addShareLink()
        modes.save(changeMode(null, CoachMode.PARTNER, today))
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        repo.update { allSettings(it) }
        val before = settings()
        repo.startPregnancy(PregnancyInfo(due, fromScan = true))
        assertEquals(
            before.copy(tryingSince = null, pregnancy = PregnancyInfo(due, true), pregnancyRecorded = true, pregnantSwitch = true, care = CareState(careMode = true, exerciseCleared = false)),
            settings(),
        )
        assertEquals(true, pregnantAnswer())
        assertEquals("only the week", listOf(1, 1, 0), shareChoices())
        assertTrue("the other answer is kept", db.coachModeDao().rowNow()!!.eatingDisorderHistory)
        assertEquals("the mode is kept", CoachMode.PARTNER, modes.current().mode)
        assertEquals(settings().care, gate.current())
    }

    @Test fun startPregnancyWorksWithoutDatesAndAddingThemKeepsHerChoices() = runBlocking {
        addShareLink()
        repo.startPregnancy(null)
        assertNull(settings().pregnancy)
        assertTrue(settings().pregnancyRecorded)
        assertTrue(settings().care.careMode)
        assertEquals(true, pregnantAnswer())
        confirmBothChoices()
        repo.startPregnancy(PregnancyInfo(due, fromScan = false))
        assertEquals(PregnancyInfo(due, false), settings().pregnancy)
        assertChoices(kept = true)
    }

    private suspend fun confirmBothChoices() {
        repo.setExerciseCleared(true)
        db.openHelper.writableDatabase.execSQL("UPDATE partner_links SET shareWeek = 1")
    }

    private suspend fun assertChoices(kept: Boolean) {
        assertEquals(CareState(careMode = true, exerciseCleared = kept), settings().care)
        assertEquals(listOf(1, 1, if (kept) 1 else 0), shareChoices())
    }

    @Test fun aDueDateMovedMoreThan42DaysIsANewPregnancy() = runBlocking {
        addShareLink()
        val old = today.plusDays(100)
        for ((days, kept) in listOf(0L to true, 42L to true, -42L to true, 43L to false, -43L to false)) {
            db.cycleDao().saveState(CycleStateEntity())
            repo.startPregnancy(PregnancyInfo(old, fromScan = false))
            confirmBothChoices()
            repo.update { it.copy(tryingSince = today) }
            repo.startPregnancy(PregnancyInfo(old.plusDays(days), fromScan = true))
            assertEquals(PregnancyInfo(old.plusDays(days), true), settings().pregnancy)
            assertChoices(kept)
            assertNull("$days", settings().tryingSince)
        }
    }

    @Test fun startingWithoutDatesKeepsRecordedOnes() = runBlocking {
        addShareLink()
        repo.startPregnancy(PregnancyInfo(due, fromScan = true))
        confirmBothChoices()
        repo.update { it.copy(tryingSince = today) }
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false) // the dates keep it recorded
        db.openHelper.writableDatabase.execSQL("UPDATE cycle_state SET careMode = 0")
        repo.startPregnancy(null)
        assertEquals(PregnancyInfo(due, true), settings().pregnancy)
        assertNull(settings().tryingSince)
        assertEquals(true, pregnantAnswer())
        assertTrue("saved, not just read as on", state()!!.careMode)
        assertChoices(kept = true)
        assertEquals(settings().care, gate.current())
    }

    @Test fun onlyValidDueDatesAreSaved() = runBlocking {
        for (bad in listOf(-22L, 281L)) refused { repo.startPregnancy(PregnancyInfo(today.plusDays(bad), true)) }
        assertNull(state())
        for (ok in listOf(-21L, 280L)) {
            repo.startPregnancy(PregnancyInfo(today.plusDays(ok), true))
            assertEquals(today.plusDays(ok), settings().pregnancy!!.due)
        }
    }

    @Test fun theSwitchTurningOnStartsAPregnancy() = runBlocking {
        addShareLink()
        db.cycleDao().saveState(CycleStateEntity(careMode = true, exerciseCleared = true, tryingSince = 20_000))
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        assertEquals(CareState(careMode = true, exerciseCleared = false), settings().care)
        assertNull(settings().tryingSince)
        assertEquals(listOf(1, 1, 0), shareChoices())
        // Changing the other answer isn't a new pregnancy.
        repo.setExerciseCleared(true)
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = true)
        assertTrue(settings().care.exerciseCleared)
    }

    @Test fun theSwitchTurningOffWithoutDatesDoesTheSameAsEndPregnancy() = runBlocking {
        suspend fun endedBy(end: suspend () -> Unit): List<Any?> {
            db.clearAllTables()
            addShareLink()
            repo.startPregnancy(null)
            repo.update { allSettings(it) }
            repo.setExerciseCleared(true)
            db.openHelper.writableDatabase.execSQL("UPDATE partner_links SET shareWeek = 1")
            end()
            return listOf(state(), db.coachModeDao().rowNow(), shareChoices())
        }
        val ended = endedBy { repo.endPregnancy() }
        assertEquals(ended, endedBy { modes.saveEligibility(pregnant = false, eatingDisorderHistory = false) })
        assertTrue(settings().paused)
        assertEquals(today, settings().ignoreBefore)
        assertTrue(gate.current().careMode)
        // Off again on a later day isn't another ending, so the date she can resume from doesn't move.
        val before = state()
        today = today.plusDays(9)
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        assertEquals(before, state())
    }

    @Test fun theOtherAnswerNeverChangesThePregnancyOneEvenIfItsUnreadable() = runBlocking {
        modes.saveEatingDisorder(true) // with no row yet
        assertEquals(false to true, db.coachModeDao().rowNow()!!.let { it.pregnant to it.eatingDisorderHistory })
        assertFalse(settings().care.careMode)
        repo.startPregnancy(null)
        modes.saveEatingDisorder(false)
        assertEquals(true to false, db.coachModeDao().rowNow()!!.let { it.pregnant to it.eatingDisorderHistory })
        db.openHelper.writableDatabase.execSQL("UPDATE coach_mode SET pregnant = 'x'")
        modes.saveEatingDisorder(true)
        assertTrue(settings().pregnancyRecorded && gate.current().careMode)
    }

    @Test fun theSwitchTurningOffWithDatesKeepsThePregnancy() = runBlocking {
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.setExerciseCleared(true)
        val before = state()
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false)
        assertEquals(false, pregnantAnswer())
        assertEquals(before, state())
        // It's still the same pregnancy when the switch goes back on.
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        assertEquals(before, state())
    }

    @Test fun endPregnancyChangesExactlyTheseThings() = runBlocking {
        addShareLink()
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.update { allSettings(it) } // after the start, which clears tryingSince
        repo.setExerciseCleared(true)
        db.openHelper.writableDatabase.execSQL("UPDATE partner_links SET shareWeek = 1")
        val before = settings()

        repo.endPregnancy()
        assertEquals(
            before.copy(
                tryingSince = null, pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false, fertileEstimates = false, paused = true, ignoreBefore = today, pregnancyEndedOn = today,
                declaredLastStart = null, care = CareState(careMode = true, exerciseCleared = false),
            ),
            settings(),
        )
        assertEquals(false, pregnantAnswer())
        assertTrue("the other answer is kept", db.coachModeDao().rowNow()!!.eatingDisorderHistory)
        assertEquals(listOf(1, 1, 0), shareChoices())
        assertTrue(gate.current().careMode)
    }

    @Test fun resumeUsesTheFirstPeriodAndChangesNothingElse() = runBlocking {
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.endPregnancy()
        val ended = today
        today = ended.plusDays(40)
        val before = settings()
        val first = ended.plusDays(30)
        assertTrue(repo.resumeEstimates(first))
        assertEquals(before.copy(paused = false, ignoreBefore = first, declaredLastStart = first), settings())
        assertFalse(settings().fertileEstimates)
        assertTrue(settings().care.careMode)
        assertEquals(ended.toEpochDay(), state()!!.pregnancyEndedOn)
    }

    @Test fun theFirstPeriodCanBeMovedEarlierAndLater() = runBlocking {
        recordAndEnd()
        val ended = today
        today = ended.plusDays(60)
        suspend fun resume(date: LocalDate, allowed: Boolean) {
            val before = settings()
            assertEquals("$date", allowed, repo.resumeEstimates(date))
            assertEquals(if (allowed) before.copy(paused = false, ignoreBefore = date, declaredLastStart = date) else before, settings())
            assertEquals(ended.toEpochDay(), state()!!.pregnancyEndedOn)
        }
        resume(ended.plusDays(40), allowed = true)
        resume(ended.plusDays(30), allowed = true)
        resume(ended, allowed = true)
        resume(ended.minusDays(1), allowed = false)
        resume(ended.plusDays(50), allowed = true)
        resume(today, allowed = true)
        resume(today.plusDays(1), allowed = false)
    }

    @Test fun onlyEndingSetsTheEndDate() = runBlocking {
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        repo.update { allSettings(it) }
        assertNull(state()!!.pregnancyEndedOn)
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false)
        val first = today.toEpochDay()
        assertEquals(first, state()!!.pregnancyEndedOn)
        today = today.plusDays(30)
        assertTrue(repo.resumeEstimates(today))
        repo.update { it.copy(enabled = false) }
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.removeMistakenPregnancy()
        repo.returnToUsualPlans()
        assertEquals(first, state()!!.pregnancyEndedOn)
        recordAndEnd()
        assertEquals(today.toEpochDay(), state()!!.pregnancyEndedOn)
    }

    @Test fun endingOrRemovingDoesNothingIfNoneIsRecorded() = runBlocking {
        addShareLink()
        suspend fun nothingChanges() {
            for (action in listOf<suspend () -> Unit>({ repo.endPregnancy() }, { repo.removeMistakenPregnancy() })) {
                val before = listOf(state(), db.coachModeDao().rowNow(), shareChoices())
                action()
                assertEquals(before, listOf(state(), db.coachModeDao().rowNow(), shareChoices()))
            }
        }
        nothingChanges() // a new install, with no rows
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        repo.update { allSettings(it) }
        nothingChanges()
        // Protection is still on, and her first period back is chosen.
        recordAndEnd()
        val ended = today
        today = ended.plusDays(30)
        assertTrue(repo.resumeEstimates(ended.plusDays(20)))
        confirmBothChoices()
        nothingChanges()
    }

    // ---- recorded by mistake ----

    private suspend fun removes(record: suspend () -> Unit) {
        val before = state() ?: CycleStateEntity()
        record()
        confirmBothChoices()
        repo.removeMistakenPregnancy()
        // Protection stays on, and starting it already cleared tryingSince.
        assertEquals(before.copy(careMode = true, exerciseCleared = false, tryingSince = null), state())
        assertEquals(false, pregnantAnswer())
        assertFalse(settings().pregnancyRecorded)
        assertEquals(listOf(1, 1, 0), shareChoices())
        assertEquals(CareState(careMode = true, exerciseCleared = false), gate.current())
    }

    @Test fun removingAMistakeKeepsEstimatesAndEarlierPeriods() = runBlocking {
        addShareLink()
        logPeriods(today.minusDays(66), today.minusDays(38), today.minusDays(10))
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        val ways = listOf<suspend () -> Unit>(
            { repo.startPregnancy(PregnancyInfo(due, true)) },
            { repo.startPregnancy(null) },
            { modes.saveEligibility(pregnant = true, eatingDisorderHistory = true) },
            { // dates, then the switch turned off
                repo.startPregnancy(PregnancyInfo(due, true))
                modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
            },
        )
        repo.update { allSettings(it).copy(goal = CycleGoal.TRACK) }
        val view = repo.view().first()
        assertEquals(listOf(28, 28), view.lengths)
        assertNotNull(view.fertile)
        for (way in ways) {
            removes(way)
            assertEquals("her earlier periods still count", view, repo.view().first())
        }
        assertTrue("the other answer is kept", db.coachModeDao().rowNow()!!.eatingDisorderHistory)
    }

    @Test fun removingAMistakeKeepsAnEarlierPregnancysEnding() = runBlocking {
        addShareLink()
        recordAndEnd()
        val ended = today
        today = ended.plusDays(100)
        removes { repo.startPregnancy(PregnancyInfo(due, true)) } // estimates are still paused
        assertTrue(settings().paused)

        assertTrue(repo.resumeEstimates(ended.plusDays(30)))
        logPeriods(ended.plusDays(30), ended.plusDays(58), ended.plusDays(86))
        val view = repo.view().first()
        assertEquals(listOf(28, 28), view.lengths)
        removes { modes.saveEligibility(pregnant = true, eatingDisorderHistory = false) }
        assertEquals(view, repo.view().first())
        assertTrue("she can still correct the date", repo.resumeEstimates(ended))
    }

    @Test fun removingAMistakeSavesProtectionEvenIfItOnlyReadAsOn() = runBlocking {
        for (record in listOf<suspend () -> Unit>(
            { db.cycleDao().saveState(CycleStateEntity(dueDay = 20_700)) },
            {
                db.cycleDao().saveState(CycleStateEntity())
                db.coachModeDao().upsert(CoachModeEntity(stateJson = null, pregnant = true, eatingDisorderHistory = false, updatedAtMs = 1))
            },
        )) {
            for (clear in listOf<suspend () -> Unit>({ repo.removeMistakenPregnancy() }, { repo.endPregnancy() })) {
                db.clearAllTables()
                record()
                clear()
                assertFalse(settings().pregnancyRecorded)
                assertTrue(gate.current().careMode)
            }
        }
    }

    @Test fun resumeIsRefusedWithNoChanges() = runBlocking {
        suspend fun refusedOn(date: LocalDate) {
            val before = state()
            assertFalse(repo.resumeEstimates(date))
            assertEquals(before, state())
        }
        refusedOn(today) // no pregnancy has ended, so this would only hide her history
        recordAndEnd()
        val ended = today
        today = ended.plusDays(40)
        refusedOn(ended.minusDays(1))
        refusedOn(today.plusDays(1))
        repo.startPregnancy(PregnancyInfo(due, true))
        refusedOn(today)
        repo.endPregnancy()
        repo.startPregnancy(null) // no dates, but still recorded
        refusedOn(today)
        repo.endPregnancy()
        assertTrue("the day it ended", repo.resumeEstimates(today))
    }

    @Test fun onceEstimatesAreBackTheChosenDayAlwaysMatches() = runBlocking {
        suspend fun check() = settings().let {
            if (it.ignoreBefore != null && !it.paused) assertEquals(it.ignoreBefore, it.declaredLastStart)
        }
        val steps = listOf<suspend () -> Unit>(
            { repo.update { it.copy(declaredLastStart = today.minusDays(3)) } },
            { repo.startPregnancy(null) }, { repo.endPregnancy() },
            { repo.update { it.copy(declaredLastStart = today, paused = false) } },
            { today = today.plusDays(50); assertTrue(repo.resumeEstimates(today.minusDays(5))) },
            { repo.update { it.copy(declaredLastStart = null, ignoreBefore = null) } },
            { repo.startPregnancy(PregnancyInfo(due, true)) },
            { repo.update { it.copy(declaredLastStart = null) } },
            { modes.saveEligibility(pregnant = false, eatingDisorderHistory = false) },
            { repo.endPregnancy() }, { repo.returnToUsualPlans() },
            { assertTrue(repo.resumeEstimates(today)) },
            { modes.saveEligibility(pregnant = true, eatingDisorderHistory = false) },
            { modes.saveEligibility(pregnant = false, eatingDisorderHistory = false) },
            { assertTrue(repo.resumeEstimates(today)) },
        )
        for (step in steps) { step(); check() }
        assertEquals(today, settings().declaredLastStart)
    }

    @Test fun viewIsPausedWhileAPregnancyIsRecordedAndAfterItEnds() = runBlocking {
        logPeriods(today.minusDays(66), today.minusDays(38), today.minusDays(10))
        repo.update { it.copy(fertileEstimates = true) }
        assertEquals(listOf(28, 28), repo.view().first().lengths)
        suspend fun assertPaused() = repo.view().first().let {
            assertNull(it.cycleDay); assertNull(it.nextPeriod); assertNull(it.fertile)
            assertEquals("logged runs still show", 3, it.periods.size)
            assertEquals(emptySet<GpPrompt>(), repo.prompts().first())
        }
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        assertFalse("not stored", settings().paused)
        assertPaused()
        repo.startPregnancy(PregnancyInfo(due, true))
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false) // the dates still count
        assertPaused()

        repo.endPregnancy()
        assertNull(repo.view().first().nextPeriod)
        today = today.plusDays(30)
        assertTrue(repo.resumeEstimates(today.minusDays(4)))
        assertEquals(5, repo.view().first().cycleDay)
    }

    // ---- protection ----

    @Test fun turningTheSwitchOnAlwaysUsesProtecting() = runBlocking {
        var calls = 0
        val counted = RoomModeStore(db, clock, { ZoneOffset.UTC }, body = { 30 to 23.0 }, protecting = { calls++; gate.protecting(it) })
        counted.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        assertEquals("nothing to protect", 0, calls)
        counted.saveEligibility(pregnant = true, eatingDisorderHistory = true)
        counted.saveEligibility(pregnant = true, eatingDisorderHistory = false) // already on, but that read may be old
        counted.saveEligibility(pregnant = false, eatingDisorderHistory = false)
        assertEquals(3, calls)
    }

    @Test fun `switch off keeps protection`() = runBlocking {
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        assertEquals(true, pregnantAnswer())
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false)
        assertEquals(false, pregnantAnswer())
        assertTrue(gate.current().careMode)
        assertTrue(settings().care.careMode)

        repo.startPregnancy(PregnancyInfo(due, true))
        repo.endPregnancy()
        repo.update { it.copy(enabled = false) }
        assertTrue(gate.current().careMode)
        repo.returnToUsualPlans()
        assertFalse(gate.current().careMode)
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        assertFalse("false never turns it on either", gate.current().careMode)
    }

    @Test fun `reset of settings keeps protection`() = runBlocking {
        val settings = Settings(ctx)
        val fromSettings = repository(settings.values.map { it.birthDate })
        settings.setBirthDate(LocalDate.of(1994, 5, 6), today)
        assertEquals(AgeCheck.ADULT, fromSettings.ageCheck())
        fromSettings.startPregnancy(PregnancyInfo(due, true))
        settings.clearAll()
        assertEquals(AgeCheck.UNKNOWN, fromSettings.ageCheck())
        assertTrue(gate.current().careMode)
        assertTrue(RoomCareGate({ db.cycleDao() }, scope).current().careMode) // after a restart
        fromSettings.endPregnancy() // works without a birthday
        assertTrue(gate.current().careMode)

        db.clearAllTables() // only clearing all app data ends it
        assertFalse(gate.current().careMode)
    }

    @Test fun returnToUsualPlansOnlyEndsProtectionAndIsRefusedWhileAPregnancyIsRecorded() = runBlocking {
        suspend fun refusedNow() {
            val before = state()
            assertTrue(runCatching { repo.returnToUsualPlans() }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, state())
            assertTrue(gate.current().careMode)
        }
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        refusedNow()
        repo.startPregnancy(PregnancyInfo(due, true))
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = false)
        refusedNow()
        repo.endPregnancy()
        repo.setExerciseCleared(true)
        val before = settings()
        repo.returnToUsualPlans()
        assertEquals(before.copy(care = CareState(careMode = false, exerciseCleared = false)), settings())
    }

    @Test fun exerciseCanBeConfirmedAndWithdrawnOnlyDuringProtection() = runBlocking {
        repo.setExerciseCleared(true)
        assertEquals(CareState(careMode = false, exerciseCleared = false), settings().care)
        repo.startPregnancy(null)
        val before = settings()
        repo.setExerciseCleared(true)
        assertEquals(before.copy(care = CareState(careMode = true, exerciseCleared = true)), settings())
        repo.setExerciseCleared(false)
        assertEquals(before, settings())
        assertEquals(before.care, gate.current())
    }

    @Test fun savingTheModeAtTheSameTimeNeverLosesTheAnswer() = runBlocking {
        modes.save(changeMode(null, CoachMode.PARTNER, today))
        repeat(20) {
            repo.endPregnancy()
            val saves = List(10) { i -> async(Dispatchers.Default) { if (i % 2 == 0) modes.save(modes.current()) else modes.markEvaluated(today) } }
            repo.startPregnancy(null)
            saves.awaitAll()
            assertEquals(true, pregnantAnswer())
        }
    }

    // ---- everything or nothing ----

    /** Runs [action] with each write in [failures] failing in turn, and checks that nothing at all changed. */
    private suspend fun rollsBack(vararg failures: String, action: suspend () -> Unit) {
        for (failure in failures) {
            suspend fun everything() = listOf(state(), db.coachModeDao().rowNow(), shareChoices(), gate.current())
            val before = everything()
            failOn(failure)
            assertTrue(failure, runCatching { action() }.isFailure)
            stopFailing()
            assertEquals(failure, before, everything())
        }
    }

    private val stateWrite = "AFTER UPDATE ON cycle_state"
    private val answerWrite = "AFTER UPDATE ON coach_mode"
    private val linkWrite = "AFTER UPDATE ON partner_links"

    @Test fun aFailurePartwayThroughRollsBackEverything() = runBlocking {
        addShareLink()
        db.cycleDao().saveState(CycleStateEntity(fertileEstimates = true, declaredLastStart = 20_000))
        db.coachModeDao().upsert(CoachModeEntity(stateJson = null, pregnant = false, eatingDisorderHistory = false, updatedAtMs = 1))

        rollsBack(stateWrite, answerWrite, linkWrite) { repo.startPregnancy(PregnancyInfo(due, true)) }
        rollsBack(stateWrite, answerWrite, linkWrite) { modes.saveEligibility(pregnant = true, eatingDisorderHistory = true) }
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.setExerciseCleared(true)
        rollsBack(stateWrite, answerWrite, linkWrite) { repo.endPregnancy() }
        rollsBack(stateWrite) { repo.setExerciseCleared(false) }
        repo.endPregnancy()
        repo.startPregnancy(null)
        rollsBack(stateWrite, answerWrite, linkWrite) { modes.saveEligibility(pregnant = false, eatingDisorderHistory = false) }
        repo.startPregnancy(PregnancyInfo(due, true))
        repo.setExerciseCleared(true)
        db.openHelper.writableDatabase.execSQL("UPDATE partner_links SET shareWeek = 1")
        rollsBack(stateWrite, answerWrite, linkWrite) { repo.removeMistakenPregnancy() }
        repo.endPregnancy()
        rollsBack(stateWrite) { repo.resumeEstimates(today) }
        rollsBack(stateWrite) { repo.returnToUsualPlans() }
        rollsBack(stateWrite) { repo.update { it.copy(enabled = true) } }
        rollsBack(stateWrite) { repo.dismissPrompt(GpPrompt.LONG_CYCLE, today) }
    }

    // ---- GP prompts ----

    @Test fun aDismissedPromptIsHiddenFor30Days() = runBlocking {
        repo.saveDay(CycleDay(today, bleedingBetween = true))
        repo.update { it.copy(declaredLastStart = today.minusDays(100)) }
        val both = setOf(GpPrompt.BLEEDING_BETWEEN, GpPrompt.LONG_CYCLE)
        assertEquals(both, repo.prompts().first())
        val dismissed = today
        repo.dismissPrompt(GpPrompt.LONG_CYCLE, dismissed)
        assertEquals(setOf(GpPrompt.BLEEDING_BETWEEN), repo.prompts().first())
        today = dismissed.plusDays(29)
        repo.dismissPrompt(GpPrompt.BLEEDING_BETWEEN, today)
        assertEquals(emptySet<GpPrompt>(), repo.prompts().first())
        today = dismissed.plusDays(30)
        assertEquals(setOf(GpPrompt.LONG_CYCLE), repo.prompts().first())
        // Dismissed on a wrong, later date: show it.
        today = dismissed.minusDays(1)
        repo.saveDay(CycleDay(today, bleedingBetween = true))
        assertEquals(both, repo.prompts().first())
    }

    @Test fun unreadableDismissalsHideNothing() = runBlocking {
        db.cycleDao().saveState(CycleStateEntity(dismissedPrompts = "LONG_CYCLE=?,=,?=${today.toEpochDay()},LONG_CYCLE"))
        repo.update { it.copy(declaredLastStart = today.minusDays(100)) }
        assertEquals(setOf(GpPrompt.LONG_CYCLE), repo.prompts().first())
    }

    @Test fun dismissingWithoutADateUsesTheSameClockAsThePrompts() = runBlocking {
        repo.update { it.copy(declaredLastStart = today.minusDays(100)) }
        assertEquals(setOf(GpPrompt.LONG_CYCLE), repo.prompts().first())
        val dismissed = today
        repo.dismissPrompt(GpPrompt.LONG_CYCLE)
        assertEquals(emptySet<GpPrompt>(), repo.prompts().first())
        today = dismissed.plusDays(29)
        assertEquals(emptySet<GpPrompt>(), repo.prompts().first())
        today = dismissed.plusDays(30)
        assertEquals(setOf(GpPrompt.LONG_CYCLE), repo.prompts().first())
    }

    // ---- Task 7: the day a pregnancy ended, and the period reminder ----

    @Test fun theEndDateIsReadButUpdateNeverChangesIt() = runBlocking {
        repo.update { it.copy(pregnancyEndedOn = today.minusDays(3)) }
        assertNull(settings().pregnancyEndedOn)
        recordAndEnd()
        assertEquals(today, settings().pregnancyEndedOn)
        repo.update { it.copy(pregnancyEndedOn = today.minusDays(40), enabled = true) }
        assertEquals(today, settings().pregnancyEndedOn)
        assertTrue(settings().enabled)
        repo.update { it.copy(pregnancyEndedOn = null) }
        assertEquals(today, settings().pregnancyEndedOn)
        // Resuming and correcting the first day back never moves it either.
        today = today.plusDays(30)
        assertTrue(repo.resumeEstimates(today.minusDays(2)))
        assertTrue(repo.resumeEstimates(today.minusDays(29)))
        assertEquals(today.minusDays(30), settings().pregnancyEndedOn)
    }

    @Test fun theReminderIsClaimedOncePerPeriod() = runBlocking {
        val start = today.plusDays(2)
        assertTrue(repo.claimReminder(start))
        assertFalse(repo.claimReminder(start))
        // The estimate moved a little: still the same period.
        assertFalse(repo.claimReminder(start.plusDays(3)))
        assertFalse(repo.claimReminder(start.minusDays(10)))
        // The next period gets its own.
        assertTrue(repo.claimReminder(start.plusDays(21)))
        assertEquals(start.plusDays(21).toEpochDay(), state()?.reminderSentFor)
    }

    @Test fun aReminderThatWasntSentIsntClaimed() = runBlocking {
        val start = today.plusDays(2)
        assertFalse(repo.claimReminder(start) { false })
        assertNull(state()?.reminderSentFor)
        assertTrue(runCatching { repo.claimReminder(start) { throw IllegalStateException("not posted") } }.isFailure)
        assertNull(state()?.reminderSentFor)
        var sent = 0
        assertTrue(repo.claimReminder(start) { sent++; true })
        assertFalse(repo.claimReminder(start) { sent++; true })
        assertEquals(1, sent)
        assertEquals(start.toEpochDay(), state()?.reminderSentFor)
    }

    // ---- ring battery ----

    @Test fun cycleChangesNeverTouchRingBatteryButClearAllEmptiesIt() = runBlocking {
        val reading = RingBatteryEntity(1_000, 20)
        db.ringBatteryDao().insert(reading)
        repo.saveDay(CycleDay(today, flow = Flow.LIGHT))
        repo.clearDay(today)
        repo.startPregnancy(null)
        repo.endPregnancy()
        repo.returnToUsualPlans()
        assertEquals(reading, db.ringBatteryDao().latest())
        db.clearAllTables()
        assertNull(db.ringBatteryDao().latest())
    }
}
