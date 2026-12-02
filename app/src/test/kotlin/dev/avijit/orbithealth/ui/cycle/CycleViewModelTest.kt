package dev.avijit.orbithealth.ui.cycle

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.Confidence
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.CycleView
import dev.avijit.orbithealth.cycle.DayRange
import dev.avijit.orbithealth.cycle.FertileBasis
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.GpPrompt
import dev.avijit.orbithealth.cycle.OvulationTest
import dev.avijit.orbithealth.cycle.PregnancyInfo
import dev.avijit.orbithealth.cycle.RoomCareGate
import dev.avijit.orbithealth.cycle.Symptom
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.ring.Sex
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.job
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

/** Made-up cycle data for tests, and a record of every change asked for. */
class FakeCycle(initial: CycleSettings = ON) {
    val settings = MutableStateFlow(initial)
    val view = MutableStateFlow(LEARNING)
    val prompts = MutableStateFlow(emptySet<GpPrompt>())
    val days = MutableStateFlow(emptyList<CycleDay>())
    val date = MutableStateFlow(TODAY)
    var age = AgeCheck.ADULT
    val saved = mutableListOf<CycleDay>()
    val cleared = mutableListOf<LocalDate>()
    val dismissed = mutableListOf<GpPrompt>()
    val resumed = mutableListOf<LocalDate>()
    var resumeWorks = true
    var updates = 0
    var failure: Throwable? = null

    private fun check() { failure?.let { throw it } }

    fun deps() = CycleDeps(
        settings = { settings }, view = { view }, prompts = { prompts }, days = { days }, ageCheck = { age }, today = date,
        update = { change -> check(); settings.value = change(settings.value); updates++ }, // counted once it's visible
        saveDay = { check(); saved += it; days.value = days.value.filterNot { d -> d.date == it.date } + it },
        clearDay = { check(); cleared += it; days.value = days.value.filterNot { d -> d.date == it } },
        dismissPrompt = { check(); dismissed += it },
        resume = { check(); resumed += it; resumeWorks },
        saveBirthday = { check(); age = AgeCheck.ADULT },
    )

    companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 12, 2)
        val OFF = CycleSettings(
            enabled = false, goal = CycleGoal.TRACK, tryingSince = null, usualLength = null, declaredLastStart = null,
            fertileEstimates = false, ignoreBefore = null, paused = false, periodReminder = false, coachConsent = false,
            suggestionDismissed = false, pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false, care = CareState(false, false),
        )
        val ON = OFF.copy(enabled = true)
        val TRYING = ON.copy(goal = CycleGoal.TRYING, fertileEstimates = true, tryingSince = TODAY.minusDays(40))
        val CARE = ON.copy(care = CareState(true, false))
        val PAUSED = ON.copy(paused = true, ignoreBefore = TODAY.minusDays(20), pregnancyEndedOn = TODAY.minusDays(20), care = CareState(true, false))
        val PREGNANT = ON.copy(pregnancy = PregnancyInfo(TODAY.plusDays(100), true), pregnancyRecorded = true, pregnantSwitch = true, care = CareState(true, false))

        val NEXT = DayRange(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 8))
        val LEARNING = view(Confidence.LEARNING, null)
        val EARLY = view(Confidence.EARLY, DayRange(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 11)))
        val ESTIMATE = view(Confidence.ESTIMATE, NEXT)
        val LATE = view(Confidence.ESTIMATE, null, late = true, day = 33)
        val TEST = view(Confidence.ESTIMATE, NEXT, fertile = DayRange(TODAY, TODAY.plusDays(2)), basis = FertileBasis.TEST, day = 14)
        val DATES = view(Confidence.ESTIMATE, NEXT, fertile = DayRange(TODAY.minusDays(3), TODAY.plusDays(2)), basis = FertileBasis.DATES, day = 12)

        fun view(
            confidence: Confidence, next: DayRange?, late: Boolean = false, fertile: DayRange? = null, basis: FertileBasis? = null,
            day: Int? = 20, check: Boolean = false, periods: List<dev.avijit.orbithealth.cycle.Period> = emptyList(),
        ) = CycleView(day, periods, listOf(27, 29), confidence, next, late, fertile, basis, setOf(Symptom.CRAMPS), check)
    }
}

private class CycleRefusal : IllegalArgumentException("marked")
private class CycleFailure : IOException("marked")

@RunWith(RobolectricTestRunner::class)
class CycleViewModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fake = FakeCycle()
    private val today = FakeCycle.TODAY

    @After fun close() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    private fun vm(deps: CycleDeps = fake.deps()) = CycleViewModel(deps, scope).also { it.state.launchIn(scope) }

    private suspend fun <T> StateFlow<T>.until(check: (T) -> Boolean): T = withTimeout(5_000) { first(check) }
    private suspend fun CycleViewModel.ready(check: (CycleUi) -> Boolean = { true }) = state.until { it.status == PageStatus.READY && check(it) }
    private suspend fun until(check: () -> Boolean) = withTimeout(5_000) { while (!check()) kotlinx.coroutines.delay(5) }

    // ---- setup ----

    @Test fun everyCycleChangeExceptNoneTurnsFertileEstimatesOff() = runBlocking {
        for (change in CycleChange.entries + listOf(null)) {
            fake.settings.value = FakeCycle.OFF.copy(fertileEstimates = true)
            val before = fake.updates
            val vm = vm()
            vm.ready()
            vm.editSetup { it.copy(change = change) }
            vm.saveSetup()
            until { fake.updates > before }
            val s = fake.settings.value
            assertTrue(s.enabled)
            assertEquals("$change", change == CycleChange.NONE, s.fertileEstimates)
            assertFalse("the coach permission stays off", s.coachConsent)
        }
    }

    @Test fun setupNeverTurnsOnTheCoachPermission() = runBlocking {
        fake.settings.value = FakeCycle.OFF
        val vm = vm()
        vm.ready()
        vm.editSetup { it.copy(goal = CycleGoal.TRYING, change = CycleChange.NONE, length = "29", lastStart = "20.11.2026") }
        vm.saveSetup()
        until { fake.updates == 1 }
        val s = fake.settings.value
        assertFalse(s.coachConsent)
        assertEquals(CycleGoal.TRYING, s.goal)
        assertEquals(29, s.usualLength)
        assertEquals(LocalDate.of(2026, 11, 20), s.declaredLastStart)
        assertEquals(today, s.tryingSince)
        assertNull(vm.setup.value)
    }

    @Test fun tryingAndFertileEstimatesNeedAnAdultBirthday() = runBlocking {
        for (age in listOf(AgeCheck.UNDER_18, AgeCheck.UNKNOWN)) {
            fake.age = age
            fake.settings.value = FakeCycle.OFF
            val vm = vm()
            vm.ready()
            vm.editSetup { it.copy(goal = CycleGoal.TRYING, change = CycleChange.NONE) }
            vm.saveSetup()
            vm.setup.until { it?.error != null }
            assertEquals(CycleCopy.ADULT_ONLY, vm.setup.value?.error)
            assertEquals(0, fake.updates)
            // Period tracking still works, without fertile estimates.
            vm.editSetup { it.copy(goal = CycleGoal.TRACK) }
            vm.saveSetup()
            until { fake.updates == 1 }
            assertTrue(fake.settings.value.enabled)
            assertFalse(fake.settings.value.fertileEstimates)
            fake.updates = 0
        }
    }

    @Test fun theBirthdayUsesTheSameRuleAsThePregnancyPage() = runBlocking {
        fake.age = AgeCheck.UNKNOWN
        val vm = vm()
        vm.ready { it.age == AgeCheck.UNKNOWN }
        vm.editBirthday("31.02.1990")
        vm.saveBirthday()
        vm.birthday.until { it.error != null }
        assertEquals(PregnancyCopy.NOT_A_BIRTHDAY, vm.birthday.value.error)
        vm.editBirthday("03.12.2026") // tomorrow
        vm.saveBirthday()
        vm.birthday.until { it.error != null }
        vm.editBirthday("06.05.1994")
        vm.saveBirthday()
        vm.ready { it.age == AgeCheck.ADULT }
        assertEquals(birthdayFrom("06.05.1994", today), LocalDate.of(1994, 5, 6))
        assertNull(birthdayFrom("01.01.1900", today))
    }

    @Test fun tryingKeepsItsStartDateAndTrackClearsIt() = runBlocking {
        fake.settings.value = FakeCycle.TRYING
        val vm = vm()
        vm.ready()
        vm.openSetup()
        vm.saveSetup()
        until { fake.updates == 1 }
        assertEquals(today.minusDays(40), fake.settings.value.tryingSince)
        vm.openSetup()
        vm.editSetup { it.copy(goal = CycleGoal.TRACK) }
        vm.saveSetup()
        until { fake.updates == 2 }
        assertNull(fake.settings.value.tryingSince)
    }

    @Test fun setupChecksItsDates() = runBlocking {
        val vm = vm()
        vm.ready()
        vm.openSetup()
        vm.editSetup { it.copy(lastStart = "03.12.2026") }
        vm.saveSetup()
        assertEquals(CycleCopy.NO_FUTURE, vm.setup.until { it?.error != null }?.error)
        vm.editSetup { it.copy(lastStart = "", length = "40") }
        vm.saveSetup()
        assertEquals(CycleCopy.LENGTH_RANGE, vm.setup.until { it?.error != null }?.error)
        vm.editSetup { it.copy(length = "abc") }
        vm.saveSetup()
        assertEquals(CycleCopy.LENGTH_RANGE, vm.setup.until { it?.error != null }?.error)
        assertEquals(0, fake.updates)
    }

    @Test fun afterAPregnancySetupKeepsTheFirstDayBack() = runBlocking {
        val chosen = today.minusDays(10)
        fake.settings.value = FakeCycle.ON.copy(ignoreBefore = chosen, declaredLastStart = chosen, pregnancyEndedOn = today.minusDays(30))
        val vm = vm()
        vm.ready()
        vm.openSetup()
        assertEquals("", vm.setup.value?.lastStart)
        vm.editSetup { it.copy(lastStart = "01.11.2026") }
        vm.saveSetup()
        until { fake.updates == 1 }
        assertEquals(chosen, fake.settings.value.declaredLastStart)
    }

    // ---- logging ----

    @Test fun aDayCanBeEditedAndCleared() = runBlocking {
        val day = CycleDay(today.minusDays(1), Bleeding.LIGHT, setOf(Symptom.CRAMPS), test = OvulationTest.NEGATIVE, temperatureC = 36.65, note = "Made up")
        fake.days.value = listOf(day)
        val vm = vm()
        vm.ready { it.days.isNotEmpty() }
        vm.openLog(day.date)
        val draft = vm.log.value!!
        assertTrue(draft.exists)
        assertEquals("36.65", draft.temperature)
        vm.editLog { it.copy(flow = Bleeding.HEAVY, symptoms = it.symptoms + Symptom.TIRED, temperature = "36,7", between = true) }
        vm.saveLog()
        until { fake.saved.isNotEmpty() }
        assertEquals(day.copy(flow = Bleeding.HEAVY, symptoms = setOf(Symptom.CRAMPS, Symptom.TIRED), temperatureC = 36.7, bleedingBetween = true), fake.saved.single())
        vm.log.until { it == null }
        vm.ready { it.days[day.date]?.flow == Bleeding.HEAVY }
        vm.openLog(day.date)
        vm.clearLog()
        kotlinx.coroutines.delay(100)
        assertTrue("it asks first", fake.cleared.isEmpty())
        vm.askClear()
        assertTrue(vm.log.value!!.confirmClear)
        vm.keepDay()
        assertFalse(vm.log.value!!.confirmClear)
        vm.askClear()
        vm.clearLog()
        until { fake.cleared.isNotEmpty() }
        assertEquals(listOf(day.date), fake.cleared)
    }

    @Test fun futureDaysCantBeOpened() = runBlocking {
        val vm = vm()
        vm.ready()
        vm.openLog(today.plusDays(1))
        assertNull(vm.log.value)
        vm.openLog(today)
        assertEquals(today, vm.log.value?.date)
    }

    @Test fun limitsOnALog() = runBlocking {
        val vm = vm()
        vm.ready()
        vm.openLog(today)
        for (bad in listOf("33.9", "42.1", "warm")) {
            vm.editLog { it.copy(temperature = bad) }
            vm.saveLog()
            assertEquals(CycleCopy.TEMPERATURE_RANGE, vm.log.until { it?.error != null }?.error)
        }
        vm.editLog { it.copy(temperature = "", note = "x".repeat(600)) }
        assertEquals(500, vm.log.value!!.note.length)
        assertTrue(fake.saved.isEmpty())
    }

    @Test fun quickLogKeepsTheRestOfToday() = runBlocking {
        fake.days.value = listOf(CycleDay(today, symptoms = setOf(Symptom.HEADACHE)))
        val vm = vm()
        vm.ready { it.days.isNotEmpty() }
        vm.quickLog(Bleeding.MEDIUM)
        until { fake.saved.isNotEmpty() }
        assertEquals(CycleDay(today, Bleeding.MEDIUM, setOf(Symptom.HEADACHE)), fake.saved.single())
    }

    @Test fun quickLogReadsTodayFreshNotFromTheScreen() = runBlocking {
        // The screen hasn't caught up with a save yet (its state isn't even collected here).
        val vm = CycleViewModel(fake.deps(), scope)
        fake.days.value = listOf(CycleDay(today, symptoms = setOf(Symptom.HEADACHE), note = "Made up"))
        vm.quickLog(Bleeding.LIGHT)
        until { fake.saved.isNotEmpty() }
        assertEquals(CycleDay(today, Bleeding.LIGHT, setOf(Symptom.HEADACHE), note = "Made up"), fake.saved.single())
        // The date is the clock's, now.
        fake.date.value = today.plusDays(1)
        vm.quickLog(Bleeding.MEDIUM)
        until { fake.saved.size == 2 }
        assertEquals(today.plusDays(1), fake.saved.last().date)
    }

    @Test fun refusedAndFailedSavesShowAFixedMessage() = runBlocking {
        val vm = vm()
        vm.ready()
        fake.failure = CycleRefusal()
        vm.quickLog(Bleeding.LIGHT)
        assertEquals(CycleNotice.REFUSED, vm.notice.until { it != null })
        vm.dismissNotice()
        fake.failure = CycleFailure()
        vm.setReminder(true)
        assertEquals(CycleNotice.NOT_SAVED, vm.notice.until { it != null })
        vm.dismissNotice()
        vm.dismiss(GpPrompt.LONG_CYCLE)
        assertEquals(CycleNotice.NOT_SAVED, vm.notice.until { it != null })
    }

    @Test fun anUnreadableCycleSaysSoAndTriesAgain() = runBlocking {
        var reads = 0
        val deps = fake.deps()
        val failing = CycleDeps(
            settings = { reads++; if (reads == 1) flow<CycleSettings> { throw CycleFailure() } else fake.settings }, view = deps.view, prompts = deps.prompts,
            days = deps.days, ageCheck = deps.ageCheck, today = deps.today, update = deps.update, saveDay = deps.saveDay,
            clearDay = deps.clearDay, dismissPrompt = deps.dismissPrompt, resume = deps.resume, saveBirthday = deps.saveBirthday,
        )
        val vm = CycleViewModel(failing, scope, pause = {}).also { it.state.launchIn(scope) }
        vm.ready()
        assertTrue(reads >= 2)
    }

    // ---- after a pregnancy ----

    @Test fun resumeTakesAnyDayFromTheEndUpToToday() = runBlocking {
        fake.settings.value = FakeCycle.PAUSED
        val ended = today.minusDays(20)
        val vm = vm()
        vm.ready()
        vm.openResume()
        vm.editResume("${ended.minusDays(1).dayOfMonth}.${ended.monthValue}.${ended.year}")
        vm.saveResume()
        assertEquals(CycleCopy.resumeRange(ended), vm.resume.until { it?.error != null }?.error)
        vm.editResume("03.12.2026")
        vm.saveResume()
        assertEquals(CycleCopy.NO_FUTURE, vm.resume.until { it?.error != null }?.error)
        assertTrue(fake.resumed.isEmpty())
        vm.editResume("${ended.dayOfMonth}.${ended.monthValue}.${ended.year}")
        vm.saveResume()
        until { fake.resumed.isNotEmpty() }
        assertEquals(listOf(ended), fake.resumed)
        vm.resume.until { it == null }
        // Refused by the repository: a fixed message.
        fake.resumeWorks = false
        vm.openResume()
        vm.editResume("02.12.2026")
        vm.saveResume()
        assertEquals(CycleNotice.REFUSED, vm.notice.until { it != null })
    }

    // ---- what the screen says ----

    @Test fun headlines() {
        val on = FakeCycle.ON
        assertEquals(Headline(HeadlineKind.LEARNING, "Still learning your cycle", CycleCopy.LEARNING_BODY), cycleHeadline(on, FakeCycle.LEARNING))
        assertEquals("Early estimate: your period may start 3–11 Dec", cycleHeadline(on, FakeCycle.EARLY).text)
        assertEquals("Your period may start 3–8 Dec", cycleHeadline(on, FakeCycle.ESTIMATE).text)
        assertEquals(HeadlineKind.ESTIMATE, cycleHeadline(on, FakeCycle.ESTIMATE).kind)
        assertEquals("Your period is later than expected", cycleHeadline(on, FakeCycle.LATE).text)
        assertEquals("Good days to try: 2–4 Dec", cycleHeadline(on, FakeCycle.TEST).text)
        assertEquals(CycleCopy.TEST_BODY, cycleHeadline(on, FakeCycle.TEST).body)
        assertEquals(CycleCopy.PREGNANCY, cycleHeadline(FakeCycle.PREGNANT, FakeCycle.ESTIMATE).text)
        assertEquals(CycleCopy.PAUSED, cycleHeadline(FakeCycle.PAUSED, FakeCycle.ESTIMATE).text)
        assertEquals(CycleCopy.CARE, cycleHeadline(FakeCycle.CARE, FakeCycle.ESTIMATE).text)
        // R107: protection's headline says how estimates come back, and isn't about contraception.
        assertEquals("Cycle estimates stay off until you choose Return to usual plans.", CycleCopy.CARE)
        assertEquals("Open the pregnancy page", CycleCopy.OPEN_PREGNANCY)
        assertEquals("Estimates will stay off until you choose Return to usual plans on the pregnancy page.", CycleCopy.RESUME_PROTECTED)
        // The pregnancy headline says where to change it.
        assertTrue(cycleHeadline(FakeCycle.PREGNANT, FakeCycle.ESTIMATE).body.contains("pregnancy page"))
        assertEquals(CycleCopy.PREGNANCY_BODY, cycleHeadline(FakeCycle.PREGNANT, FakeCycle.ESTIMATE).body)
        // Across months, and a range from dates.
        assertEquals("28 Dec–3 Jan", CycleCopy.range(DayRange(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 3))))
        assertEquals(listOf("Likely fertile days: 29 Nov–4 Dec", CycleCopy.NOT_CONTRACEPTION), cycleDetailLines(on, FakeCycle.DATES))
        assertEquals(listOf("Your period may start 3–8 Dec", CycleCopy.NOT_CONTRACEPTION), cycleDetailLines(on, FakeCycle.TEST))
        assertTrue("may" in CycleCopy.PAUSED_BODY && "may not be a period" in CycleCopy.PAUSED_BODY)
    }

    /**
     * R116 (2): a pregnancy is recorded and tracking isn't set up (plain, or again while paused). There's no calendar
     * and nothing to log in yet, so it says how to start. With tracking on, it's unchanged.
     */
    @Test fun thePregnancyHeadlineBeforeSetup() {
        val again = FakeCycle.PAUSED.copy(pregnancyRecorded = true, pregnancy = FakeCycle.PREGNANT.pregnancy, pregnantSwitch = true)
        for (s in listOf(FakeCycle.PREGNANT, again)) {
            for (v in listOf(FakeCycle.LEARNING, FakeCycle.ESTIMATE, FakeCycle.LATE)) {
                val off = cycleHeadline(s.copy(enabled = false), v)
                assertEquals(HeadlineKind.PREGNANCY, off.kind)
                assertEquals("Cycle estimates stay off while a pregnancy is recorded", off.text)
                assertEquals("You can change this on the pregnancy page. To log days, set up cycle tracking below.", off.body)
                // Protection off too: the same.
                assertEquals(off, cycleHeadline(s.copy(enabled = false, care = CareState(false, false)), v))
                val on = cycleHeadline(s, v)
                assertEquals(Headline(HeadlineKind.PREGNANCY, CycleCopy.PREGNANCY, CycleCopy.PREGNANCY_BODY), on)
            }
        }
        // Without tracking set up, the headline shows only when paused or pregnant (the screen test checks the rest), and
        // then never says "You can still log days".
        for (s in listOf(FakeCycle.PAUSED, FakeCycle.PREGNANT, again)) for (v in listOf(FakeCycle.LEARNING, FakeCycle.ESTIMATE, FakeCycle.LATE, FakeCycle.TEST)) {
            val h = cycleHeadline(s.copy(enabled = false), v)
            assertFalse("${h.text} / ${h.body}", "still log" in h.text + h.body)
        }
    }

    @Test fun duringProtectionThereAreNoEstimates() {
        for (s in listOf(FakeCycle.CARE, FakeCycle.PAUSED, FakeCycle.PREGNANT, FakeCycle.ON.copy(care = CareState.UNKNOWN))) {
            for (v in listOf(FakeCycle.ESTIMATE, FakeCycle.TEST, FakeCycle.DATES, FakeCycle.LATE, FakeCycle.view(Confidence.LEARNING, null, check = true, day = 40))) {
                val head = cycleHeadline(s, v)
                assertTrue(head.kind in setOf(HeadlineKind.CARE, HeadlineKind.PAUSED, HeadlineKind.PREGNANCY))
                assertEquals(emptyList<String>(), cycleDetailLines(s, v))
                assertNull(pregnancyTestLine(s.copy(goal = CycleGoal.TRYING), v, AgeCheck.ADULT))
                assertEquals(CalendarMarks(null, null), calendarMarks(s, v))
                assertFalse(showCheckDates(s, v))
                assertNull(todayLine(s, v, CareState(false, false), today))
            }
        }
    }

    @Test fun thePregnancyTestSuggestion() {
        val trying = FakeCycle.TRYING
        fun day(n: Int) = FakeCycle.view(Confidence.LEARNING, null, day = n)
        assertNull(pregnancyTestLine(trying, day(35), AgeCheck.ADULT))
        assertEquals(CycleCopy.PREGNANCY_TEST, pregnancyTestLine(trying, day(36), AgeCheck.ADULT))
        assertEquals(CycleCopy.LATE_TEST, pregnancyTestLine(trying, FakeCycle.LATE, AgeCheck.ADULT))
        assertTrue(CycleCopy.LATE_TEST.startsWith(CycleCopy.PREGNANCY_TEST))
        assertNull(pregnancyTestLine(trying.copy(paused = true), day(36), AgeCheck.ADULT))
        assertNull(pregnancyTestLine(trying.copy(paused = true), FakeCycle.LATE, AgeCheck.ADULT))
        // Not trying: only when later than expected. R110: the test line is for adults only.
        assertNull(pregnancyTestLine(FakeCycle.ON, day(36), AgeCheck.ADULT))
        assertEquals(
            "You could take a pregnancy test. An early test can be negative, so if your period still doesn't come, test again " +
                "or talk to your GP.",
            pregnancyTestLine(FakeCycle.ON, FakeCycle.LATE, AgeCheck.ADULT),
        )
        val young = "If your period is late and you're worried, talk to your GP, a school nurse or a trusted adult."
        assertEquals(young, pregnancyTestLine(FakeCycle.ON, FakeCycle.LATE, AgeCheck.UNDER_18))
        assertEquals(young, pregnancyTestLine(FakeCycle.ON, FakeCycle.LATE, AgeCheck.UNKNOWN))
        assertEquals(young, pregnancyTestLine(trying, FakeCycle.LATE, AgeCheck.UNDER_18))
        assertNull(pregnancyTestLine(trying, day(36), AgeCheck.UNDER_18))
        assertNull(pregnancyTestLine(FakeCycle.ON, day(36), AgeCheck.UNDER_18))
        // Later than expected with a test range: the range shows, and so does the suggestion.
        val lateTest = FakeCycle.TEST.copy(late = true, nextPeriod = null)
        assertEquals(HeadlineKind.LATE, cycleHeadline(FakeCycle.ON, lateTest).kind)
        assertTrue("Good days to try: 2–4 Dec" in cycleDetailLines(FakeCycle.ON, lateTest))
        assertTrue(pregnancyTestLine(FakeCycle.ON, lateTest, AgeCheck.ADULT)!!.startsWith(CycleCopy.PREGNANCY_TEST))
        assertEquals(CycleCopy.LATE_TEST, pregnancyTestLine(trying, lateTest, AgeCheck.ADULT))
    }

    @Test fun checkDatesTalksAboutTheGpAndBothDates() {
        assertTrue(showCheckDates(FakeCycle.ON, FakeCycle.view(Confidence.LEARNING, null, check = true)))
        assertFalse(showCheckDates(FakeCycle.ON, FakeCycle.LEARNING))
        assertEquals("If these dates are right, talk to your GP.", CycleCopy.DATES_RIGHT)
        assertTrue("logged days" in CycleCopy.CHECK_DATES && "setup" in CycleCopy.CHECK_DATES)
    }

    @Test fun gpPromptsHaveGentleText() {
        assertEquals(GpPrompt.entries.toSet(), CycleCopy.GP.keys)
        assertTrue(CycleCopy.DATES_RIGHT in CycleCopy.GP.getValue(GpPrompt.LONG_CYCLE))
        for (p in listOf(GpPrompt.IRREGULAR_TRYING, GpPrompt.TRYING_12_MONTHS)) {
            assertTrue("known condition or any concern" in CycleCopy.GP.getValue(p))
        }
        for (text in CycleCopy.GP.values) assertTrue(text, "GP" in text)
    }

    @Test fun gpPromptsSayWhatTheLogShows() {
        // Each is true for one or more, and for what actually triggers it.
        assertEquals("Your log shows at least one cycle shorter than 21 days. It's worth talking to your GP about it.", CycleCopy.GP.getValue(GpPrompt.SHORT_CYCLE))
        assertEquals("Your log shows a period that lasted more than 7 days. It's worth talking to your GP about it.", CycleCopy.GP.getValue(GpPrompt.LONG_PERIOD))
        assertEquals(
            "Your log shows bleeding between periods, or bleeds that started close together. It's worth talking to your GP about it.",
            CycleCopy.GP.getValue(GpPrompt.BLEEDING_BETWEEN),
        )
    }

    @Test fun smallWording() {
        // The example date is a real one that isn't in the future.
        val example = Regex("""\d\d\.\d\d\.\d{4}""").find(CycleCopy.NOT_A_DATE)!!.value
        val parsed = LocalDate.parse(example, java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        assertTrue(parsed <= today)
        // A usual length needs a start date too.
        assertTrue(CycleCopy.LEARNING_BODY, "started" in CycleCopy.LEARNING_BODY || "start" in CycleCopy.LEARNING_BODY.substringBefore("estimate"))
        assertFalse("back" in CycleCopy.RESUME_CHANGE)
        // The locked setup field names only the button there is in each state (R114 f; the screen test checks they show).
        assertTrue(CycleCopy.RESUME in CycleCopy.LOCKED_RESUME && CycleCopy.RESUME_CHANGE !in CycleCopy.LOCKED_RESUME)
        assertTrue(CycleCopy.RESUME_CHANGE in CycleCopy.LOCKED_CHANGE)
        assertFalse(CycleCopy.RESUME in CycleCopy.LOCKED_RECORDED || CycleCopy.RESUME_CHANGE in CycleCopy.LOCKED_RECORDED)
        for (t in listOf(CycleCopy.LOCKED_RESUME, CycleCopy.LOCKED_CHANGE, CycleCopy.LOCKED_RECORDED)) assertFalse("main screen" in t)
        assertEquals(
            "Since a pregnancy ended, the first day of your first period is set on this screen. It can't be set while a " +
                "pregnancy is recorded.",
            CycleCopy.LOCKED_RECORDED,
        )
    }

    /** R114 d: the reminder can come when quiet hours end, so the card says so. */
    @Test fun theReminderCardText() {
        assertEquals(
            "2 days before your period may start, at 9am, or when your quiet hours end. The notification only says " +
                "\"You have an Orbit reminder\", and it opens Orbit behind your app lock if you use one.",
            CycleCopy.REMINDER_INFO,
        )
    }

    /** Every fixed string, found by reflection so new text is checked too, and the text built for every state. */
    @Test fun noBannedWordsInAnyState() {
        fun textOf(owner: Any) = owner.javaClass.declaredFields.filter { it.type == String::class.java }
            .map { it.isAccessible = true; it.get(owner) as String }
        val built = mutableListOf<String>()
        val settings = listOf(FakeCycle.ON, FakeCycle.TRYING, FakeCycle.CARE, FakeCycle.PAUSED, FakeCycle.PREGNANT, FakeCycle.PREGNANT.copy(enabled = false))
        val views = listOf(FakeCycle.LEARNING, FakeCycle.EARLY, FakeCycle.ESTIMATE, FakeCycle.LATE, FakeCycle.TEST, FakeCycle.DATES, FakeCycle.TEST.copy(late = true))
        for (s in settings) for (v in views) {
            cycleHeadline(s, v).let { built += it.text; built += it.body }
            built += cycleDetailLines(s, v)
            listOfNotNull(pregnancyTestLine(s, v, AgeCheck.ADULT), pregnancyTestLine(s, v, AgeCheck.UNDER_18), todayLine(s, v, CareState(false, false), today)).let { built += it }
        }
        val all = textOf(CycleCopy) + CycleCopy.GP.values + built + CycleChange.entries.map { it.label } +
            DayMark.entries.map { it.shape } + EstimateMark.entries.flatMap { listOf(it.shape, it.meaning) }
        assertTrue(CycleCopy.PREVIEW_DATA in all && CycleCopy.LATE in all)
        val banned = Regex("safe|infertile|normal|ovulation confirmed|coach|clear (the )?app|app('s)? data|deletes? (all|everything)", RegexOption.IGNORE_CASE)
        for (text in all) assertNull(text, banned.find(text.replace("can't delete everything", "")))
    }

    @Test fun thePreviewText() {
        assertEquals(
            "Your entries are kept on this phone. This preview can't delete everything at once, but you can clear days one by one.",
            CycleCopy.PREVIEW_DATA,
        )
    }

    // ---- Today ----

    @Test fun theSuggestionIsOnlyForAFemaleProfileOnceAndNotDuringProtection() {
        val off = FakeCycle.OFF
        val known = CareState(false, false)
        assertTrue(showSuggestion(Sex.FEMALE, off, known))
        assertFalse(showSuggestion(Sex.MALE, off, known))
        assertFalse(showSuggestion(Sex.UNSPECIFIED, off, known))
        assertFalse(showSuggestion(null, off, known))
        assertFalse(showSuggestion(Sex.FEMALE, off.copy(suggestionDismissed = true), known))
        assertFalse(showSuggestion(Sex.FEMALE, off.copy(enabled = true), known))
        assertFalse(showSuggestion(Sex.FEMALE, off, null))
        assertFalse(showSuggestion(Sex.FEMALE, off, CareState(true, false)))
        assertFalse(showSuggestion(Sex.FEMALE, off.copy(care = CareState(true, false)), known))
        assertFalse(showSuggestion(Sex.FEMALE, off.copy(paused = true), known))
        assertFalse(showSuggestion(Sex.FEMALE, off.copy(pregnancyRecorded = true), known))
    }

    @Test fun theTodayLine() {
        val known = CareState(false, false)
        val v = FakeCycle.view(Confidence.ESTIMATE, DayRange(today.plusDays(3), today.plusDays(7)))
        assertEquals(CycleCopy.TODAY_LINE, todayLine(FakeCycle.ON, v, known, today))
        assertEquals("Period may start in the next few days: plan an easier day if you want one.", CycleCopy.TODAY_LINE)
        assertNull(todayLine(FakeCycle.ON, v, known, today.minusDays(1)))
        assertEquals(CycleCopy.TODAY_LINE, todayLine(FakeCycle.ON, v, known, today.plusDays(7)))
        assertNull(todayLine(FakeCycle.ON, v, known, today.plusDays(8)))
        assertNull(todayLine(FakeCycle.OFF, v, known, today))
        assertNull(todayLine(FakeCycle.ON, v, null, today))
        assertNull(todayLine(FakeCycle.ON, v, CareState(true, false), today))
        assertNull(todayLine(FakeCycle.ON, v.copy(late = true), known, today))
    }

    @Test fun todayCardsFollowTheirSources() = runBlocking {
        val settings = MutableStateFlow(FakeCycle.OFF)
        val care = MutableStateFlow<CareState?>(null)
        val cards = cycleToday(flowOf(Sex.FEMALE), { settings }, { flowOf(FakeCycle.view(Confidence.ESTIMATE, DayRange(today.plusDays(1), today.plusDays(4)))) }, care, flowOf(today))
        assertEquals(CycleToday(), cards.first())
        care.value = CareState(false, false)
        assertEquals(CycleToday(suggest = true), cards.first())
        settings.value = FakeCycle.ON
        assertEquals(CycleToday(line = CycleCopy.TODAY_LINE), cards.first())
        val broken = cycleToday(flowOf(Sex.FEMALE), { flow<CycleSettings> { throw CycleFailure() } }, { flowOf(FakeCycle.LEARNING) }, care, flowOf(today))
        assertEquals(CycleToday(), broken.first())
    }

    @Test fun theReminderIsOffDuringProtectionOrWhenTurnedOff() {
        val on = FakeCycle.ON.copy(periodReminder = true)
        val known = CareState(false, false)
        assertTrue(reminderOn(on, known))
        assertFalse(reminderOn(on.copy(periodReminder = false), known))
        assertFalse(reminderOn(on.copy(enabled = false), known))
        assertFalse(reminderOn(on, CareState.UNKNOWN))
        assertFalse(reminderOn(on, CareState(true, true)))
        assertFalse(reminderOn(on.copy(care = CareState(true, false)), known))
        assertFalse(reminderOn(on.copy(paused = true), known))
        assertFalse(reminderOn(on.copy(pregnancyRecorded = true), known))
    }
}

/** The cycle screen on a real (in-memory) database, so dates and the clock are the repository's own. */
@RunWith(RobolectricTestRunner::class)
class CycleViewModelRoomTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OrbitDatabase::class.java)
        .allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dates = MutableStateFlow(LocalDate.of(2026, 12, 2))
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
        override fun instant(): Instant = Instant.parse("${dates.value}T12:00:00Z")
    }
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private val repo = CycleRepository(db, gate, MutableStateFlow<LocalDate?>(LocalDate.of(1994, 5, 6)), clock, dateChanges = dates) { ZoneOffset.UTC }

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun vm() = CycleViewModel(CycleDeps.of(dates, {}) { repo }, scope).also { it.state.launchIn(scope) }
    private suspend fun CycleViewModel.ready(check: (CycleUi) -> Boolean) = withTimeout(5_000) { state.first { it.status == PageStatus.READY && check(it) } }

    @Test fun theViewAndPromptsReloadWhenTheDateChanges(): Unit = runBlocking {
        val start = dates.value.minusDays(85)
        repo.update { it.copy(enabled = true, declaredLastStart = start, usualLength = 28) }
        gate.awaitFirstRead()
        val vm = vm()
        vm.ready { it.view?.cycleDay == 86 && GpPrompt.LONG_CYCLE !in it.prompts }
        dates.value = dates.value.plusDays(6) // midnight, or a time-zone change
        val ui = vm.ready { it.view?.cycleDay == 92 }
        assertTrue(GpPrompt.LONG_CYCLE in ui.prompts)
        assertEquals(dates.value, ui.today)
    }

    @Test fun dismissingUsesTheSameClockAsThePrompts(): Unit = runBlocking {
        repo.update { it.copy(enabled = true, declaredLastStart = dates.value.minusDays(100)) }
        val vm = vm()
        vm.ready { GpPrompt.LONG_CYCLE in it.prompts }
        val dismissed = dates.value
        vm.dismiss(GpPrompt.LONG_CYCLE)
        vm.ready { GpPrompt.LONG_CYCLE !in it.prompts }
        dates.value = dismissed.plusDays(29)
        vm.ready { it.today == dismissed.plusDays(29) && GpPrompt.LONG_CYCLE !in it.prompts }
        dates.value = dismissed.plusDays(30)
        vm.ready { it.today == dismissed.plusDays(30) && GpPrompt.LONG_CYCLE in it.prompts }
    }

    @Test fun afterAPregnancyEstimatesStayPausedUntilResume(): Unit = runBlocking {
        repo.update { it.copy(enabled = true, usualLength = 28) }
        repo.startPregnancy(null)
        repo.endPregnancy()
        val ended = dates.value
        dates.value = ended.plusDays(10)
        // Bleeding straight after is logged, but never treated as a period.
        for (i in 0L..4L) repo.saveDay(CycleDay(ended.plusDays(i), flow = Bleeding.MEDIUM))
        val vm = vm()
        var ui = vm.ready { it.today == ended.plusDays(10) }
        assertTrue(ui.settings!!.paused)
        assertEquals(HeadlineKind.PAUSED, cycleHeadline(ui.settings!!, ui.view!!).kind)
        assertNull(ui.view!!.nextPeriod)
        assertEquals(5, ui.days.size)
        vm.openResume()
        vm.editResume("${ended.plusDays(2).dayOfMonth}.${ended.monthValue}.${ended.year}")
        vm.saveResume()
        // Settings and the view are read separately, so wait for both.
        ui = vm.ready { !it.settings!!.paused && it.view!!.confidence == Confidence.EARLY }
        assertEquals(ended, ui.settings!!.pregnancyEndedOn)
        assertEquals(ended.plusDays(2), ui.settings!!.declaredLastStart)
        assertEquals(ended.plusDays(2), ui.view!!.periods.first().from)
        // She can correct it later, to any day from the end.
        vm.openResume()
        vm.editResume("${ended.dayOfMonth}.${ended.monthValue}.${ended.year}")
        vm.saveResume()
        vm.ready { it.settings!!.declaredLastStart == ended }
    }
}
