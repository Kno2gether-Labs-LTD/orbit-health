package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.MealEvidence
import dev.avijit.orbithealth.coach.engine.Miss
import dev.avijit.orbithealth.coach.engine.MissKind
import dev.avijit.orbithealth.coach.engine.ModeChange
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.cycle.RoomCareGate
import dev.avijit.orbithealth.cycle.startProtection
import dev.avijit.orbithealth.data.CoachModeEntity
import dev.avijit.orbithealth.data.CycleStateEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coach.ModeViewModel
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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

/** Commander stops straight away when protection starts, and its rules never apply while it's blocked. Made-up data only. */
@RunWith(RobolectricTestRunner::class)
class CareCommanderTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), OrbitDatabase::class.java)
        .allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val monday = LocalDate.of(2026, 11, 23)
    private val tuesday = monday.plusDays(1)
    private val clock = Clock.fixed(Instant.parse("${tuesday}T09:00:00Z"), ZoneOffset.UTC)
    private val gate = RoomCareGate({ db.cycleDao() }, scope)
    private val body: Pair<Int?, Double?> = 30 to 23.0
    private val platform = TestCoach.platform()

    private var failStepDown = false
    private val modes: RoomModeStore = RoomModeStore(
        db, clock, { ZoneOffset.UTC }, body = { body }, protecting = { gate.protecting(it) }, onProtected = { stepDown() },
    )
    private val insights = RoomInsightLog(db, mode = { modes.current().mode.name }, clock = clock)
    private suspend fun stepDown() {
        if (failStepDown) error("not now")
        stepDownIfIneligible(modes, insights, tuesday, null)
    }
    private val cycle = CycleRepository(db, gate, flowOf(LocalDate.of(1994, 5, 5)), clock, zone = { ZoneOffset.UTC }, onProtected = { stepDown() })

    private val commander = changeMode(null, CoachMode.COMMANDER, monday.minusDays(7))
    private val strikes = commander.copy(misses = (0L..2L).map { Miss(monday, MissKind.MEAL_UNLOGGED, "meal$it") })
    private val unknown = CareState.UNKNOWN

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private suspend fun changes() = db.insightDao().recent(100).first().filter { it.kind == InsightEventDto.MODE_CHANGED }

    private fun enforcer(store: ModeStore = modes, g: CareGate = gate, log: InsightLog = insights) = ModeEnforcer(
        store, TestCoach.platform(gate = g).also { p -> runBlocking { p.training.activeProgram.first() } }.training, platform.checkIns, log,
        meals = { emptyMap<String, MealEvidence>() }, screenMinutes = { 600 }, clock = clock, marks = { DayMarks() },
    )

    @Test fun everyWayProtectionStartsStepsCommanderDownStraightAway() = runBlocking {
        val ways = mapOf<String, suspend () -> Unit>(
            "pregnancy" to { cycle.startPregnancy(null) },
            "switch" to { modes.saveEligibility(pregnant = true, eatingDisorderHistory = false) },
            "app start" to {
                db.cycleDao().saveState(CycleStateEntity(careMode = true)) // such as after an upgrade
                enforcer().run(tuesday)
            },
        )
        for ((way, start) in ways) {
            db.clearAllTables()
            modes.save(strikes)
            start()
            assertEquals(way, CoachMode.PARTNER, modes.current().mode)
            val change = changes().single()
            for (word in listOf("pregnan", "care", "not_eligible")) assertFalse("$way: $word", word in change.toString().lowercase())
        }
    }

    @Test fun theModeScreenLogsOneStepDownAndExplainsIt() = runBlocking {
        modes.save(commander)
        val vm = ModeViewModel(modes, platform.checkIns, insights, clock, gate, scope, removeMistaken = {}, pregnancyRecorded = kotlinx.coroutines.flow.flowOf(false))
        vm.saveEligibility(pregnant = true, eatingDisorderHistory = false).join()
        assertEquals(1, changes().size)
        withTimeout(5_000) { vm.state.first { it.message == STEP_DOWN_NOTE && it.state?.mode == CoachMode.PARTNER } }
        Unit
    }

    @Test fun stepDownsAtTheSameTimeAreLoggedOnce() = runBlocking {
        repeat(10) {
            db.clearAllTables()
            modes.save(commander)
            db.cycleDao().saveState(CycleStateEntity(careMode = true))
            (1..8).map { scope.async { stepDownIfIneligible(modes, insights, tuesday, null) } }.awaitAll()
            assertEquals(1, changes().size)
        }
    }

    @Test fun protectionIsSavedEvenIfTheStepDownFailsOrTheScreenCloses() = runBlocking {
        modes.save(commander)
        failStepDown = true
        cycle.startPregnancy(null)
        assertTrue(db.cycleDao().careNow().on)
        assertEquals(CoachMode.COMMANDER, modes.current().mode)
        assertTrue("its rules still don't apply", commanderBlocked(modes, gate))
        failStepDown = false
        enforcer().run(tuesday)
        assertEquals("the next check does it", CoachMode.PARTNER, modes.current().mode)

        db.clearAllTables()
        modes.save(commander)
        val job = scope.launch(Dispatchers.Unconfined) { cycle.startPregnancy(null) }
        job.cancelAndJoin() // the screen closes as soon as it starts
        if (db.cycleDao().careNow().on) assertEquals(CoachMode.PARTNER, modes.current().mode)
    }

    @Test fun aSaveThatFailsIsReportedAndNothingElseRuns() = runBlocking {
        var after = 0
        val e = runCatching { startProtection(after = { after++ }) { error("not saved") } }.exceptionOrNull()
        assertEquals("not saved", e?.message)
        assertEquals(0, after)
    }

    @Test fun onlyOrdinaryFailuresAfterSavingAreIgnored() = runBlocking {
        var saved = 0
        startProtection(after = { error("ignored") }) { saved++ }
        val e = runCatching { startProtection(after = { throw OutOfMemoryError("test") }) { saved++ } }.exceptionOrNull()
        assertTrue("$e", e is OutOfMemoryError)
        assertEquals("protection is saved first both times", 2, saved)
    }

    // ---- unknown ----

    @Test fun unknownNeverChangesTheModeOrLogsAnything() = runBlocking {
        val fake = FakeCareGate(unknown)
        val store = ModeEnforcerTest.FakeModes(strikes)
        val log = WellbeingTest.FakeInsights()
        val r = enforcer(store, fake, log).run(tuesday)
        assertEquals(strikes, store.stored.value)
        assertEquals(emptyList<Any>(), log.logged)
        assertEquals(emptyList<LocalDate>(), r.days)
        assertNull("the day is checked once protection can be read", store.evaluated)
        val vm = ModeViewModel(store, platform.checkIns, log, clock, fake, scope, removeMistaken = {}, pregnancyRecorded = kotlinx.coroutines.flow.flowOf(false))
        withTimeout(5_000) { vm.state.first { it.loaded } }
        assertEquals(strikes, store.stored.value)
        fake.state.value = FakeCareGate.OFF
        assertEquals(listOf(monday), enforcer(store, fake, log).run(tuesday).days)
        assertTrue("and it's judged as usual", store.stored.value!!.misses.size > strikes.misses.size)
    }

    @Test fun unknownWhileADayIsBeingCheckedAppliesNothing() = runBlocking {
        val fake = FakeCareGate()
        val store = ModeEnforcerTest.FakeModes(strikes)
        val log = WellbeingTest.FakeInsights()
        ModeEnforcer(
            store, TestCoach.platform(gate = fake).training, platform.checkIns, log,
            meals = { fake.state.value = unknown; emptyMap() }, screenMinutes = { null }, clock = clock, marks = { DayMarks() },
        ).run(tuesday)
        assertEquals(strikes, store.stored.value)
        assertEquals(emptyList<Any>(), log.logged)
        assertNull(store.evaluated)
    }

    @Test fun answersThatCantBeReadChangeNothing() = runBlocking {
        val real = ModeEnforcerTest.FakeModes(strikes)
        val broken = object : ModeStore by real { override val eligibility = flow<dev.avijit.orbithealth.coach.engine.Eligibility> { error("can't read") } }
        val log = WellbeingTest.FakeInsights()
        assertTrue(commanderBlocked(broken, FakeCareGate()))
        runCatching { enforcer(broken, FakeCareGate(), log).run(tuesday) }
        assertEquals(strikes, real.stored.value)
        assertEquals(emptyList<Any>(), log.logged)
    }

    // ---- the rules ----

    @Test fun commandersRulesNeverApplyWhileItsBlocked() = runBlocking {
        val ok = ModeEnforcerTest.FakeModes(strikes)
        assertFalse(commanderBlocked(ok, FakeCareGate()))
        assertTrue(commanderBlocked(ok, FakeCareGate(unknown)))
        assertTrue(commanderBlocked(ok, FakeCareGate(FakeCareGate.ON)))
        val e = ok.elig.value
        for (blocked in listOf(e.copy(age = 17), e.copy(bmi = 18.0), e.copy(pregnant = true), e.copy(eatingDisorderHistory = true), e.copy(careMode = true))) {
            ok.elig.value = blocked
            assertTrue("$blocked", commanderBlocked(ok, FakeCareGate()))
        }
        val paused = strikes.copy(paused = true, pausedOn = monday)
        for (state in listOf(strikes, paused)) {
            assertEquals(state, rulesFor(state, blocked = false))
            val rules = rulesFor(state, blocked = true)
            assertEquals(CoachMode.PARTNER to false, rules.mode to rules.paused)
            assertNull("no strike, warning or pause card", modeCard(rules, chosen = true, today = tuesday))
            assertFalse(offWindowToday(listOf(InsightEvent("x", clock.instant(), InsightEventDto.SESSION_STARTED, "COMMANDER", mapOf("offWindow" to "true"))), rules.mode, tuesday, ZoneOffset.UTC))
        }
        for (mode in listOf(CoachMode.GUIDE, CoachMode.PARTNER)) {
            val state: ModeState = changeMode(null, mode, monday)
            assertEquals(state, rulesFor(state, blocked = true))
        }
    }

    @Test fun theModeScreenUsesTheRulesThatApplyNow() = runBlocking {
        val fake = FakeCareGate()
        val store = ModeEnforcerTest.FakeModes(strikes)
        val vm = ModeViewModel(store, platform.checkIns, WellbeingTest.FakeInsights(), clock, fake, scope, removeMistaken = {}, pregnancyRecorded = kotlinx.coroutines.flow.flowOf(false))
        withTimeout(5_000) { vm.state.first { it.loaded && it.strikes == 3 && it.rules?.mode == CoachMode.COMMANDER } }
        fake.state.value = unknown
        val s = withTimeout(5_000) { vm.state.first { it.rules?.mode == CoachMode.PARTNER } }
        assertEquals("the saved mode still shows", CoachMode.COMMANDER, s.state!!.mode)
        assertFalse(s.canRestart)
    }

    @Test fun commanderCantBeChosenWhileUnknown() = runBlocking {
        val partner = changeMode(null, CoachMode.PARTNER, monday)
        val store = ModeEnforcerTest.FakeModes(partner)
        val log = WellbeingTest.FakeInsights()
        val vm = ModeViewModel(store, platform.checkIns, log, clock, FakeCareGate(unknown), scope, removeMistaken = {}, pregnancyRecorded = kotlinx.coroutines.flow.flowOf(false))
        assertTrue(vm.change(CoachMode.COMMANDER) is ModeChange.NotEligible)
        assertEquals(partner, store.stored.value)
        assertEquals(emptyList<Any>(), log.logged)
        assertFalse("pregnan" in vm.state.first { it.message != null }.message!!.lowercase())
    }

    @Test fun protectionKeepsSkippedSessionsOutOfTheModeCheck() = runBlocking {
        db.coachModeDao().upsert(CoachModeEntity(stateJson = null, pregnant = false, eatingDisorderHistory = false, updatedAtMs = 1))
        modes.save(changeMode(null, CoachMode.PARTNER, monday.minusDays(7)))
        db.cycleDao().saveState(CycleStateEntity(careMode = true, exerciseCleared = true))
        val log = WellbeingTest.FakeInsights()
        val r = enforcer(modes, FakeCareGate(FakeCareGate.ON), log).run(tuesday)
        assertEquals(0 to 0, r.makeups to r.rescheduled)
        assertFalse(log.logged.any { it.first == InsightEventDto.SESSION_SKIPPED || it.second["missKind"] == MissKind.SESSION_SKIPPED })
    }
}
