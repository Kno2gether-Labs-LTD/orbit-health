package dev.avijit.orbithealth.ui.cycle

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.Flow.MEDIUM
import dev.avijit.orbithealth.cycle.GpPrompt
import dev.avijit.orbithealth.cycle.PregnancyInfo
import dev.avijit.orbithealth.cycle.RoomCareGate
import dev.avijit.orbithealth.coach.platform.RoomModeStore
import dev.avijit.orbithealth.data.OrbitDatabase
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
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

/** Made-up settings for tests, and a record of every change asked for. */
class FakePregnancy(initial: CycleSettings = NONE) {
    val settings = MutableStateFlow(initial)
    val date = MutableStateFlow(LocalDate.of(2026, 12, 1))
    var age = AgeCheck.ADULT
    val calls = mutableListOf<String>()
    var failure: Throwable? = null

    private fun call(name: String) { failure?.let { throw it }; calls += name }

    fun deps(read: suspend () -> Flow<CycleSettings> = { settings }) = PregnancyDeps(
        read, { age }, date,
        start = { call("start"); settings.value = settings.value.copy(pregnancy = it, pregnancyRecorded = true, pregnantSwitch = true, care = CareState(true, false)) },
        end = { call("end"); settings.value = settings.value.copy(pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false, paused = true, care = CareState(true, false)) },
        removeMistaken = { call("mistake"); settings.value = settings.value.copy(pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false) },
        returnToUsual = { call("return"); settings.value = settings.value.copy(care = CareState(false, false)) },
        setExerciseCleared = { call("exercise $it"); settings.value = settings.value.copy(care = settings.value.care.copy(exerciseCleared = it)) },
        saveBirthday = { call("birthday"); age = AgeCheck.ADULT },
    )

    companion object {
        val NONE = CycleSettings(
            enabled = false, goal = CycleGoal.TRACK, tryingSince = null, usualLength = null, declaredLastStart = null,
            fertileEstimates = false, ignoreBefore = null, paused = false, periodReminder = false, coachConsent = false,
            suggestionDismissed = false, pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false, care = CareState(false, false),
        )
        val SWITCH_ONLY = NONE.copy(pregnancyRecorded = true, pregnantSwitch = true, care = CareState(true, false))
        fun dates(due: LocalDate, scan: Boolean = true) = SWITCH_ONLY.copy(pregnancy = PregnancyInfo(due, scan))
        val ENDED = NONE.copy(paused = true, ignoreBefore = LocalDate.of(2026, 12, 1), care = CareState(true, false))
        val REMOVED = NONE.copy(care = CareState(true, false))
    }
}

/** Easy to find in the logs, by message or by class name. */
private class MarkedRefusal : IllegalArgumentException("marked")
private class MarkedFailure : IOException("marked")

@RunWith(RobolectricTestRunner::class)
class PregnancyViewModelTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OrbitDatabase::class.java)
        .allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dates = MutableStateFlow(LocalDate.of(2026, 12, 1))
    private val today get() = dates.value
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
        override fun instant(): Instant = Instant.parse("${today}T12:00:00Z")
    }
    private val birthday = MutableStateFlow<LocalDate?>(LocalDate.of(1994, 5, 6))
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private var stepDowns = 0
    private val repo = CycleRepository(db, gate, birthday, clock, onProtected = { stepDowns++ }, dateChanges = dates) { ZoneOffset.UTC }
    private val modes = RoomModeStore(db, clock, { ZoneOffset.UTC }, body = { 30 to 23.0 }, protecting = { gate.protecting(it) })

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun vm() = watched(PregnancyViewModel(PregnancyDeps.of(dates, { birthday.value = it }) { repo }, scope))
    private fun watched(vm: PregnancyViewModel) = vm.also { it.state.launchIn(scope) } // as the screen does

    private suspend fun <T> StateFlow<T>.until(check: (T) -> Boolean): T = withTimeout(5_000) { first(check) }
    private suspend fun PregnancyViewModel.ready(check: (PregnancyUi) -> Boolean = { true }) = state.until { it.status == PageStatus.READY && check(it) }
    /** Always lets the save finish. Saves can't be cancelled, so otherwise a failed check would hang close(). */
    private suspend fun finishing(save: CompletableDeferred<Unit>, check: suspend () -> Unit) = try { check() } finally { save.complete(Unit) }
    private suspend fun recorded() = repo.settings.first()

    private suspend fun PregnancyViewModel.review(text: String, scan: Boolean = true, length: String = "28"): PregnancyAsk.Dates {
        edit { it.copy(scan = scan, date = text, length = length) }
        reviewDates()
        return ask.until { it is PregnancyAsk.Dates } as PregnancyAsk.Dates
    }

    // ---- dates ----

    @Test fun datesCanBeTypedInSeveralWays() {
        val date = LocalDate.of(2027, 3, 9)
        for (text in listOf("09.03.2027", "9/3/2027", "09 03 2027", "9-3-2027", "09032027", " 09/03/2027 ")) assertEquals(text, date, parseDate(text))
        for (text in listOf("", "31.02.2027", "0.1.2027", "1.13.2027", "9.3.27", "09.03.20277", "soon", "090320271", "9.3.2027.1")) assertNull(text, parseDate(text))
    }

    private fun wrong(draft: DateDraft) = assertTrue("$draft", (checkDates(draft, today) as? DateCheck.Wrong)?.message.orEmpty().isNotBlank())
    private fun text(d: LocalDate) = "%02d.%02d.%d".format(d.dayOfMonth, d.monthValue, d.year)

    @Test fun scanDatesAreCheckedAtTheLimits() {
        for (days in listOf(-21L, 0L, 280L)) {
            val due = today.plusDays(days)
            assertEquals(DateCheck.Ok(PregnancyInfo(due, fromScan = true)), checkDates(DateDraft(date = text(due)), today))
        }
        for (days in listOf(-22L, 281L)) wrong(DateDraft(date = text(today.plusDays(days))))
        wrong(DateDraft(date = ""))
    }

    @Test fun periodDatesAreAnEstimateAndNeverInTheFuture() {
        val lmp = LocalDate.of(2026, 9, 1)
        fun lmpDraft(date: LocalDate, length: String = "28") = DateDraft(scan = false, date = text(date), length = length)
        assertEquals(DateCheck.Ok(PregnancyInfo(lmp.plusDays(280), fromScan = false)), checkDates(lmpDraft(lmp), today))
        assertEquals(DateCheck.Ok(PregnancyInfo(lmp.plusDays(273), false)), checkDates(lmpDraft(lmp, "21"), today))
        assertEquals(DateCheck.Ok(PregnancyInfo(lmp.plusDays(287), false)), checkDates(lmpDraft(lmp, "35"), today))
        for (length in listOf("20", "36", "", "x", "99999999999")) wrong(lmpDraft(lmp, length))
        // With a short cycle the due date would be in range, but the period hasn't happened.
        wrong(lmpDraft(today.plusDays(1), "21"))
        wrong(lmpDraft(today, "35")) // due more than 280 days away
        wrong(lmpDraft(today.minusDays(302)))
    }

    @Test fun nothingIsSavedUntilTheDateIsConfirmed() = runBlocking {
        val vm = vm()
        vm.ready()
        for (scan in listOf(true, false)) {
            vm.review("01.09.2026".takeIf { !scan } ?: "01.05.2027", scan)
            assertFalse(recorded().pregnancyRecorded || recorded().care.careMode)
            vm.cancel()
            assertNull(vm.ask.value)
            assertFalse(recorded().pregnancyRecorded || recorded().care.careMode)
        }
        assertEquals(0, stepDowns)
        vm.confirm(vm.review("01.05.2027"))
        assertTrue(vm.ready { it.recorded }.careMode)
        assertEquals(PregnancyInfo(LocalDate.of(2027, 5, 1), true), recorded().pregnancy)
        vm.draft.until { it == DateDraft() } // it isn't kept in memory once saved
        withTimeout(5_000) { while (stepDowns == 0) kotlinx.coroutines.delay(5) }
        assertNull(vm.notice.value)
    }

    @Test fun onlyTheConfirmationShowingCanBeConfirmed() = runBlocking {
        val fake = FakePregnancy(FakePregnancy.SWITCH_ONLY)
        val vm = watched(PregnancyViewModel(fake.deps(), CoroutineScope(scope.coroutineContext + Dispatchers.Unconfined)))
        vm.ready { it.recorded }
        vm.confirm(PregnancyAsk.End) // nothing is showing
        vm.askEnd()
        vm.confirm(PregnancyAsk.Mistake)
        vm.confirm(PregnancyAsk.ReturnToUsual)
        assertEquals(emptyList<String>(), fake.calls)
        vm.confirm(PregnancyAsk.End)
        vm.confirm(PregnancyAsk.End) // a second tap
        assertEquals(listOf("end"), fake.calls)
    }

    @Test fun anInvalidDateExplainsWhyAndAsksNothing() = runBlocking {
        val vm = vm()
        vm.ready()
        vm.edit { it.copy(date = "31.02.2027") }
        vm.reviewDates()
        assertTrue(vm.draft.until { it.error != null }.error!!.isNotBlank())
        assertNull(vm.ask.value)
        vm.edit { it.copy(date = "01.05.2027") }
        assertNull("typing clears it", vm.draft.value.error)
    }

    @Test fun datesNeedAnAdultBirthday() = runBlocking {
        for ((date, age) in listOf(null to AgeCheck.UNKNOWN, today.minusYears(18).plusDays(1) to AgeCheck.UNDER_18)) {
            birthday.value = date
            val vm = vm()
            vm.ready { it.age == age }
            vm.edit { it.copy(date = "01.05.2027") }
            vm.reviewDates()
            vm.notice.until { it == PregnancyNotice.REFUSED }
            assertNull(vm.ask.value)
        }
        assertFalse(recorded().pregnancyRecorded)
    }

    @Test fun addingABirthdayAllowsDatesAndDoesntStartProtection() = runBlocking {
        birthday.value = null
        val vm = vm()
        vm.ready { it.age == AgeCheck.UNKNOWN }
        for (bad in listOf("31.02.1990", text(today.plusDays(1)), "01.01.1850")) {
            vm.editBirthday(bad)
            vm.saveBirthday()
            vm.birthday.until { it.error != null }
            assertNull(birthday.value)
        }
        vm.editBirthday("06.05.1994")
        vm.saveBirthday()
        vm.ready { it.age == AgeCheck.ADULT }
        assertEquals(LocalDate.of(1994, 5, 6), birthday.value)
        assertFalse(recorded().care.careMode)
    }

    @Test fun movingTheDueDateOver42DaysTellsHerWhatWasReset() = runBlocking {
        val vm = vm()
        vm.confirm(vm.review("01.05.2027"))
        vm.ready { it.recorded }
        assertNull(vm.notice.value)
        for ((move, reset) in listOf(42L to false, 43L to true, -43L to true)) {
            repo.setExerciseCleared(true)
            vm.ready { it.exerciseCleared }
            val due = recorded().pregnancy!!.due.plusDays(move)
            vm.confirm(vm.review(text(due)))
            if (reset) vm.notice.until { it == PregnancyNotice.RESET } else vm.ready { (it.week as? WeekLine.Week)?.due == due }
            assertEquals(!reset, recorded().care.exerciseCleared)
            if (!reset) assertNull(vm.notice.value)
            vm.dismissNotice()
            assertNull(vm.notice.value)
        }
    }

    @Test fun aNewPregnancyAlsoTellsHerIfItClearedHerConfirmation() = runBlocking {
        repo.startPregnancy(null)
        repo.endPregnancy()
        repo.setExerciseCleared(true)
        val vm = vm()
        vm.confirm(vm.review("01.05.2027"))
        vm.notice.until { it == PregnancyNotice.RESET }
        assertFalse(recorded().care.exerciseCleared)
    }

    // ---- week ----

    @Test fun theWeekStopsAtTheDueDateAndNeverCountsUp() {
        val due = LocalDate.of(2027, 5, 1)
        fun line(day: LocalDate, scan: Boolean = true) = weekLine(PregnancyInfo(due, scan), day)
        assertNull(weekLine(null, today))
        assertEquals(WeekLine.Week(12, 3, due, estimate = true), line(due.minusDays(193), scan = false))
        assertEquals(WeekLine.Week(40, 0, due, estimate = false), line(due))
        for (late in listOf(1L, 21L, 22L, 400L)) assertEquals(WeekLine.PastDue, line(due.plusDays(late)))
        assertEquals(WeekLine.CheckDate, line(due.minusDays(281)))
    }

    @Test fun midnightMovesTheWeekAndTheAgeOn() = runBlocking {
        repo.startPregnancy(PregnancyInfo(today.plusDays(1), true))
        birthday.value = today.minusYears(18).plusDays(1)
        val vm = vm()
        assertEquals(AgeCheck.UNDER_18, vm.ready { (it.week as? WeekLine.Week)?.day == 6 }.age)
        dates.value = today.plusDays(1)
        assertEquals(AgeCheck.ADULT, vm.ready { (it.week as? WeekLine.Week)?.week == 40 }.age)
        dates.value = today.plusDays(1)
        vm.ready { it.week == WeekLine.PastDue }
        Unit
    }

    /** Task 7's screens collect these once, and they mustn't show yesterday's answers. */
    @Test fun viewAndPromptsAreWorkedOutAgainWhenTheDateChanges() = runBlocking {
        val start = today.minusDays(88)
        for (day in 0L..3L) repo.saveDay(CycleDay(start.plusDays(day), flow = MEDIUM))
        repo.saveDay(CycleDay(start.minusDays(28), flow = MEDIUM))
        val days = java.util.concurrent.CopyOnWriteArrayList<Int?>()
        val prompts = java.util.concurrent.CopyOnWriteArrayList<Set<GpPrompt>>()
        val jobs = listOf(
            scope.launchCollect(repo.view()) { days += it.cycleDay },
            scope.launchCollect(repo.prompts()) { prompts += it },
        )
        withTimeout(5_000) { while (days.isEmpty() || prompts.isEmpty()) kotlinx.coroutines.delay(5) }
        val before = days.last()!!
        val fewer = prompts.last()
        dates.value = today.plusDays(1)
        withTimeout(5_000) { while (days.last() != before + 1) kotlinx.coroutines.delay(5) }
        dates.value = today.plusDays(5)
        withTimeout(5_000) { while (prompts.last() == fewer) kotlinx.coroutines.delay(5) }
        jobs.forEach { it.cancelAndJoin() }
    }

    private fun <T> CoroutineScope.launchCollect(flow: Flow<T>, each: (T) -> Unit) = launch { flow.collect { each(it) } }

    // ---- ending, removing and going back ----

    @Test fun endingNeedsOneConfirmationAndClearsTheWeekAtOnce() = runBlocking {
        repo.startPregnancy(PregnancyInfo(today.plusDays(100), true))
        val vm = vm()
        vm.ready { it.week != null }
        vm.askEnd()
        assertTrue(recorded().pregnancyRecorded)
        vm.confirm(PregnancyAsk.End)
        val after = vm.ready { !it.recorded }
        assertNull(after.week)
        assertTrue(after.paused && after.careMode)
        assertNull(recorded().pregnancy)
        assertTrue(recorded().paused)
        assertNull("after a restart", vm().ready { !it.recorded }.week)
    }

    @Test fun theWeekIsHiddenWhileEndingIsSavedAndComesBackOnlyIfItFails() = runBlocking {
        val fake = FakePregnancy(FakePregnancy.dates(LocalDate.of(2027, 5, 1)))
        for (ask in listOf(PregnancyAsk.End, PregnancyAsk.Mistake)) {
            val saving = CompletableDeferred<Unit>()
            val real = fake.deps()
            val slow: suspend () -> Unit = { saving.await(); throw IOException("test") }
            val vm = watched(PregnancyViewModel(PregnancyDeps(real.settings, real.ageCheck, real.today, real.start, slow, slow, real.returnToUsual, real.setExerciseCleared, real.saveBirthday), scope))
            vm.ready { it.week != null }
            if (ask == PregnancyAsk.End) vm.askEnd() else vm.askMistake()
            vm.confirm(ask)
            finishing(saving) { vm.ready { it.week == null } }
            vm.notice.until { it == PregnancyNotice.NOT_SAVED }
            assertTrue(vm.ready { it.week != null }.recorded)
        }
    }

    @Test fun aNewWeekShowsEvenIfTheEndWasReadBeforeItFinishedSaving() = runBlocking {
        val fake = FakePregnancy(FakePregnancy.dates(LocalDate.of(2027, 5, 1)))
        val real = fake.deps()
        val finish = CompletableDeferred<Unit>()
        // The change is read, then the save finishes.
        val vm = watched(PregnancyViewModel(PregnancyDeps(real.settings, real.ageCheck, real.today, real.start, { real.end(); finish.await() }, real.removeMistaken, real.returnToUsual, real.setExerciseCleared, real.saveBirthday), scope))
        vm.ready { it.week != null }
        vm.askEnd()
        vm.confirm(PregnancyAsk.End)
        finishing(finish) { vm.ready { !it.recorded } }
        vm.ready { !it.clearing }
        fake.settings.value = FakePregnancy.dates(LocalDate.of(2027, 6, 1))
        vm.ready { it.week != null }
        Unit
    }

    @Test fun endingFinishesEvenIfTheScreenCloses() = runBlocking {
        val fake = FakePregnancy(FakePregnancy.SWITCH_ONLY)
        val saving = CompletableDeferred<Unit>()
        val real = fake.deps()
        val screen = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = PregnancyViewModel(PregnancyDeps(real.settings, real.ageCheck, real.today, real.start, { saving.await(); real.end() }, real.removeMistaken, real.returnToUsual, real.setExerciseCleared, real.saveBirthday), screen)
        vm.askEnd()
        vm.confirm(PregnancyAsk.End)
        screen.coroutineContext.job.cancel()
        saving.complete(Unit)
        screen.coroutineContext.job.join()
        assertEquals(listOf("end"), fake.calls)
    }

    @Test fun removingAMistakeNeverPausesEstimates() = runBlocking {
        repo.startPregnancy(PregnancyInfo(today.plusDays(100), true))
        val vm = vm()
        vm.ready { it.recorded }
        vm.askMistake()
        vm.confirm(PregnancyAsk.Mistake)
        val after = vm.ready { !it.recorded }
        assertTrue(after.careMode)
        assertFalse(after.paused || recorded().paused)
        assertNull(recorded().ignoreBefore)
    }

    @Test fun returningIsRefusedWhileRecordedAndWorksAfterwards() = runBlocking {
        for (start in listOf<suspend () -> Unit>({ repo.startPregnancy(PregnancyInfo(today.plusDays(9), true)) }, { modes.saveEligibility(true, false) })) {
            start()
            val vm = vm()
            vm.ready { it.recorded }
            vm.askReturn()
            assertEquals(PregnancyNotice.RETURN_BLOCKED, vm.notice.value)
            assertNull(vm.ask.value)
            assertTrue(recorded().care.careMode)

            repo.endPregnancy()
            vm.ready { !it.recorded }
            vm.dismissNotice()
            vm.askReturn()
            assertEquals(PregnancyAsk.ReturnToUsual, vm.ask.value)
            repo.startPregnancy(null) // recorded again while the confirmation was open
            vm.confirm(PregnancyAsk.ReturnToUsual)
            vm.notice.until { it == PregnancyNotice.RETURN_BLOCKED }
            assertTrue(recorded().care.careMode)

            repo.endPregnancy()
            vm.ready { !it.recorded }
            vm.dismissNotice()
            vm.askReturn()
            assertTrue("not until she confirms", recorded().care.careMode)
            vm.confirm(PregnancyAsk.ReturnToUsual)
            vm.ready { !it.careMode }
            assertFalse(recorded().care.careMode)
        }
    }

    @Test fun exerciseIsConfirmedThenWithdrawn() = runBlocking {
        repo.startPregnancy(null)
        val vm = vm()
        vm.ready { it.recorded }
        vm.setExercise(true)
        assertEquals(PregnancyAsk.ClearExercise, vm.ask.value)
        assertFalse(recorded().care.exerciseCleared)
        vm.confirm(PregnancyAsk.ClearExercise)
        vm.ready { it.exerciseCleared }
        vm.setExercise(false) // pausing again needs no confirmation
        vm.ready { !it.exerciseCleared }
        assertNull(vm.ask.value)
        assertEquals(CareState(careMode = true, exerciseCleared = false), recorded().care)
    }

    // ---- failures ----

    @Test fun refusedAndFailedChangesShowFixedTextAndNothingLooksDone() = runBlocking {
        for ((error, shown) in listOf(
            MarkedRefusal() to PregnancyNotice.REFUSED,
            MarkedFailure() to PregnancyNotice.NOT_SAVED,
            UnsatisfiedLinkError("marked") to PregnancyNotice.NOT_SAVED,
        )) {
            val fake = FakePregnancy(FakePregnancy.dates(LocalDate.of(2027, 5, 1)))
            val vm = watched(PregnancyViewModel(fake.deps(), scope))
            vm.ready { it.recorded }
            val dates = vm.review("02.05.2027")
            fake.failure = error
            suspend fun fails(expected: PregnancyNotice, act: () -> Unit) {
                act()
                vm.notice.until { it == expected }
                vm.dismissNotice()
                val now = vm.ready { it.week != null }
                assertTrue(now.recorded && now.careMode && !now.exerciseCleared)
                assertEquals(emptyList<String>(), fake.calls)
            }
            fails(shown) { vm.confirm(dates) }
            assertEquals("what she typed is kept", "02.05.2027", vm.draft.value.date)
            fails(shown) { vm.askEnd(); vm.confirm(PregnancyAsk.End) }
            fails(shown) { vm.askMistake(); vm.confirm(PregnancyAsk.Mistake) }
            fails(shown) { vm.setExercise(true); vm.confirm(PregnancyAsk.ClearExercise) }
            fails(shown) { vm.setExercise(false) }
        }
        val logged = org.robolectric.shadows.ShadowLog.getLogs().map { "${it.tag}: ${it.msg} ${it.throwable}" }
        assertEquals(emptyList<String>(), logged.filter { line -> "marked" in line.lowercase() })
    }

    @Test fun anUnreadableStateIsProtectedThenRecovers() = runBlocking {
        var broken = true
        val fake = FakePregnancy()
        val vm = watched(PregnancyViewModel(fake.deps { if (broken) throw IOException("x") else fake.settings }, scope, pause = { kotlinx.coroutines.delay(20) }))
        val shown = vm.state.until { it.status == PageStatus.UNREADABLE }
        assertTrue(shown.careMode)
        assertNull(shown.week)
        broken = false
        assertFalse(vm.ready().careMode)
    }

    // ---- Get help now ----

    @Test fun eachStateShowsItsHelpList() {
        val f = FakePregnancy
        val due = today.plusDays(100)
        assertEquals(HelpList.BOTH, helpListFor(null, today))
        assertEquals("the date can't be read", HelpList.BOTH, helpListFor(f.NONE, null))
        assertEquals(HelpList.PREGNANCY, helpListFor(f.NONE, today))
        assertEquals(HelpList.PREGNANCY, helpListFor(f.SWITCH_ONLY, today))
        assertEquals(HelpList.PREGNANCY, helpListFor(f.dates(due), today))
        assertEquals("on the due date", HelpList.PREGNANCY, helpListFor(f.dates(today), today))
        assertEquals("the day after", HelpList.BOTH, helpListFor(f.dates(today.minusDays(1)), today))
        assertEquals("60 days past due", HelpList.BOTH, helpListFor(f.dates(today.minusDays(60)), today))
        assertEquals("dates with the switch off", HelpList.BOTH, helpListFor(f.dates(due).copy(pregnantSwitch = false), today))
        assertEquals("the switch can't be read", HelpList.BOTH, helpListFor(f.SWITCH_ONLY.copy(pregnantSwitch = null), today))
        assertEquals("unreadable, with dates", HelpList.BOTH, helpListFor(f.dates(due).copy(pregnantSwitch = null), today))
        assertEquals("unreadable, nothing else", HelpList.BOTH, helpListFor(f.NONE.copy(pregnantSwitch = null), today))
        assertEquals("pregnant again while paused", HelpList.BOTH, helpListFor(f.SWITCH_ONLY.copy(paused = true, ignoreBefore = today), today))
        assertEquals("pregnant again while paused, with dates", HelpList.BOTH, helpListFor(f.dates(due).copy(paused = true, ignoreBefore = today), today))
        assertEquals(HelpList.AFTER, helpListFor(f.ENDED, today))
        assertEquals(HelpList.AFTER, helpListFor(f.ENDED.copy(care = CareState(false, false)), today))
        assertEquals("estimates are back on", HelpList.BOTH_AFTER_FIRST, helpListFor(f.ENDED.copy(paused = false), today))
        assertEquals("back on, protection off", HelpList.BOTH_AFTER_FIRST, helpListFor(f.ENDED.copy(paused = false, care = CareState(false, false)), today))
        assertEquals("removed by mistake", HelpList.BOTH, helpListFor(f.REMOVED, today))
        assertEquals("removed, then returned to usual plans", HelpList.PREGNANCY, helpListFor(f.NONE, today))
    }

    /** The real store: dates kept with the switch off, and a due date passing at midnight. */
    @Test fun helpIsWorkedOutAgainWhenTheDateChanges() = runBlocking {
        val start = today
        val due = start.plusDays(1)
        repo.startPregnancy(PregnancyInfo(due, true))
        val lists = MutableStateFlow<HelpList?>(null)
        val seen = mutableListOf<HelpList>()
        val job = scope.launchCollect(helpLists(today = { dates }) { repo.settings }) { seen += it; lists.value = it }
        lists.until { it == HelpList.PREGNANCY }
        dates.value = due
        withTimeout(5_000) { while (seen.size < 2) kotlinx.coroutines.delay(10) } // worked out again for the new date
        assertEquals("on the due date", HelpList.PREGNANCY, lists.value)
        dates.value = due.plusDays(1)
        lists.until { it == HelpList.BOTH }
        dates.value = due
        lists.until { it == HelpList.PREGNANCY }
        modes.savePregnant(false)
        lists.until { it == HelpList.BOTH }
        job.cancelAndJoin()
    }

    @Test fun helpFallsBackToEverythingWhenItCantBeRead() = runBlocking {
        val ok = flowOf(FakePregnancy.ENDED)
        var tries = 0
        val lists = helpLists(pause = {}, today = { flowOf(today) }) {
            when (tries++) {
                0 -> throw UnsatisfiedLinkError("x")
                1 -> flow { emit(FakePregnancy.SWITCH_ONLY); throw IOException("x") }
                else -> ok
            }
        }.take(4).toList()
        assertEquals(listOf(HelpList.BOTH, HelpList.PREGNANCY, HelpList.BOTH, HelpList.AFTER), lists)
        var days = 0
        val badDates = helpLists(pause = {}, today = { if (days++ == 0) flow { throw IOException("x") } else flowOf(today) }) { ok }.take(2).toList()
        assertEquals("a failure in the date gives both too", listOf(HelpList.BOTH, HelpList.AFTER), badDates)
        val job = scope.launchCollect(helpLists(today = { flowOf(today) }) { awaitCancellation() }) { error("nothing to show") }
        job.cancelAndJoin()
    }

    /** Like CareGate: 5 seconds, doubling to 60, and back to 5 after a read works. */
    @Test fun helpWaitsLongerEachTimeAReadFails() = runBlocking {
        val waits = mutableListOf<Long>()
        var tries = 0
        helpLists(pause = { waits += it }, today = { flowOf(today) }) {
            tries++
            when (tries) {
                in 1..6 -> throw IOException("x")
                7 -> flow { emit(FakePregnancy.NONE); throw IOException("x") }
                8 -> throw IOException("x")
                else -> flowOf(FakePregnancy.NONE)
            }
        }.take(10).toList()
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L, 5_000L, 10_000L), waits)
    }

    // ---- the switch, from the save to the pregnancy page ----

    private fun modeVm(recorded: Flow<Boolean> = repo.settings.map { it.pregnancyRecorded }) = dev.avijit.orbithealth.ui.coach.ModeViewModel(
        modes, dev.avijit.orbithealth.ui.coachfirst.TestCoach.platform().checkIns, dev.avijit.orbithealth.coach.platform.WellbeingTest.FakeInsights(),
        clock, gate, scope, removeMistaken = { repo.removeMistakenPregnancy() }, pregnancyRecorded = recorded,
    )

    /** Dates recorded, switch off, follow the button, press Return: each step names the right action. */
    @Test fun turningTheSwitchOffWithDatesPointsToEndingNotReturning() = runBlocking {
        repo.startPregnancy(PregnancyInfo(today.plusDays(100), true))
        // The screen hasn't caught up: it still thinks nothing is recorded. The notice must come from the save.
        val mode = modeVm(recorded = flowOf(false))
        mode.askPregnant(false)
        mode.confirmAnswer(dev.avijit.orbithealth.ui.coach.AnswerAsk.TURN_OFF)
        assertEquals(dev.avijit.orbithealth.ui.coach.AnswerNotice.TURNED_OFF_RECORDED, mode.answers.until { it.notice != null }.notice)
        assertTrue(recorded().pregnancyRecorded)
        assertEquals(false, recorded().pregnantSwitch)
        assertTrue("\"Pregnancy has ended\"" in PregnancyCopy.SWITCH_OFF_KEPT)
        assertFalse(PregnancyCopy.RETURN in PregnancyCopy.SWITCH_OFF_KEPT)
        // The settings screen keeps the link, and stays secure.
        val settings = modeVm()
        assertEquals(true, settings.state.until { it.pregnancyRecorded != null }.pregnancyRecorded)
        // The button opens the pregnancy page, where Return is refused and names the two options instead.
        val page = vm()
        page.ready { it.recorded }
        page.askReturn()
        assertEquals(PregnancyNotice.RETURN_BLOCKED, page.notice.until { it != null })
        for (option in listOf(PregnancyCopy.END, PregnancyCopy.MISTAKE)) assertTrue(option, "\"$option\"" in PregnancyCopy.RETURN_BLOCKED)
        assertFalse(PregnancyCopy.RETURN in PregnancyCopy.RETURN_BLOCKED)
        page.dismissNotice()
        page.askEnd()
        page.confirm(PregnancyAsk.End)
        page.ready { !it.recorded }
        page.askReturn()
        assertEquals(PregnancyAsk.ReturnToUsual, page.ask.until { it != null })
        page.confirm(PregnancyAsk.ReturnToUsual)
        assertFalse(gate.state.until { !it.careMode }.careMode)
    }

    @Test fun turningTheSwitchOffWithoutDatesLinksToReturning() = runBlocking {
        modes.savePregnant(true)
        // The screen is out of date the other way: it still thinks a pregnancy is recorded.
        val mode = modeVm(recorded = flowOf(true))
        mode.askPregnant(false)
        mode.confirmAnswer(dev.avijit.orbithealth.ui.coach.AnswerAsk.TURN_OFF)
        assertEquals(dev.avijit.orbithealth.ui.coach.AnswerNotice.TURNED_OFF, mode.answers.until { it.notice != null }.notice)
        assertFalse(recorded().pregnancyRecorded)
    }

    @Test fun whenTheSaveCantTellTheNoticeIsRightEitherWay() = runBlocking {
        val unsure = object : dev.avijit.orbithealth.coach.platform.ModeStore by modes {
            override suspend fun savePregnant(pregnant: Boolean): Boolean? { modes.savePregnant(pregnant); return null }
        }
        val mode = dev.avijit.orbithealth.ui.coach.ModeViewModel(
            unsure, dev.avijit.orbithealth.ui.coachfirst.TestCoach.platform().checkIns, dev.avijit.orbithealth.coach.platform.WellbeingTest.FakeInsights(),
            clock, gate, scope, removeMistaken = {}, pregnancyRecorded = flowOf(false),
        )
        mode.askPregnant(false)
        mode.confirmAnswer(dev.avijit.orbithealth.ui.coach.AnswerAsk.TURN_OFF)
        assertEquals(dev.avijit.orbithealth.ui.coach.AnswerNotice.TURNED_OFF_UNKNOWN, mode.answers.until { it.notice != null }.notice)
        // Never sends her to an action that could be refused.
        assertFalse(PregnancyCopy.RETURN in PregnancyCopy.SWITCH_OFF_UNKNOWN)
        assertTrue("\"Pregnancy has ended\"" in PregnancyCopy.SWITCH_OFF_UNKNOWN)
    }

    /** The screen's read of the other answer can be out of date by the time the switch is saved. */
    @Test fun theSwitchKeepsTheOtherAnswerSavedMeanwhile() = runBlocking {
        modes.saveEatingDisorder(false)
        var armed = false
        val racing = object : dev.avijit.orbithealth.coach.platform.ModeStore by modes {
            // The other answer changes just after the screen reads it, and before the switch is saved.
            override val eligibility = modes.eligibility.onEach { if (armed) { armed = false; modes.saveEatingDisorder(true) } }
        }
        val mode = dev.avijit.orbithealth.ui.coach.ModeViewModel(
            racing, dev.avijit.orbithealth.ui.coachfirst.TestCoach.platform().checkIns, dev.avijit.orbithealth.coach.platform.WellbeingTest.FakeInsights(),
            clock, gate, scope, removeMistaken = {}, pregnancyRecorded = flowOf(false),
        )
        mode.state.until { it.loaded }
        mode.askPregnant(true)
        armed = true
        mode.confirmAnswer(dev.avijit.orbithealth.ui.coach.AnswerAsk.TURN_ON)
        withTimeout(5_000) { while (db.coachModeDao().rowNow()?.pregnant != true || armed) kotlinx.coroutines.delay(10) }
        kotlinx.coroutines.delay(100)
        assertEquals(true to true, db.coachModeDao().rowNow()!!.let { it.pregnant to it.eatingDisorderHistory })
    }

    // ---- Minor 7: a typed date doesn't survive an ending ----

    @Test fun aTypedDateIsClearedOnlyWhenTheEndOrRemovalIsSaved() = runBlocking {
        for (ask in listOf(PregnancyAsk.End, PregnancyAsk.Mistake)) {
            val fake = FakePregnancy(FakePregnancy.dates(LocalDate.of(2027, 5, 1)))
            val vm = watched(PregnancyViewModel(fake.deps(), scope))
            vm.ready { it.recorded }
            vm.edit { it.copy(date = "02.05.2027") }
            fake.failure = IOException("x")
            if (ask == PregnancyAsk.End) vm.askEnd() else vm.askMistake()
            vm.confirm(ask)
            assertEquals(PregnancyNotice.NOT_SAVED, vm.notice.until { it != null })
            assertEquals("kept when it fails", "02.05.2027", vm.draft.value.date)
            vm.dismissNotice()
            fake.failure = null
            if (ask == PregnancyAsk.End) vm.askEnd() else vm.askMistake()
            vm.confirm(ask)
            vm.ready { !it.recorded }
            vm.draft.until { it.date.isEmpty() }
            assertEquals(DateDraft(), vm.draft.value)
        }
    }

    @Test fun aBirthdayThatDoesntSaveIsNotAboutProtection() = runBlocking {
        val fake = FakePregnancy(FakePregnancy.SWITCH_ONLY).also { it.age = AgeCheck.UNKNOWN }
        val vm = watched(PregnancyViewModel(fake.deps(), scope))
        vm.ready()
        fake.failure = IOException("x")
        vm.editBirthday("06.05.1994")
        vm.saveBirthday()
        assertEquals(PregnancyNotice.BIRTHDAY_NOT_SAVED, vm.notice.until { it != null })
    }
}
