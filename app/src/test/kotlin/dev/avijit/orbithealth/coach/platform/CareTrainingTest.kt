package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.engine.AddRestDay
import dev.avijit.orbithealth.coach.engine.CareSession
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.ChangeLoad
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.DateExtra
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.ReplaceExercise
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.ShapedSession
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.allowedInCare
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.engine.equivalent
import dev.avijit.orbithealth.coach.engine.filler
import dev.avijit.orbithealth.coach.engine.moveSession
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.ProgramDraftDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.ui.coach.CoachSetupViewModel
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import dev.avijit.orbithealth.ui.plan.ProgramViewModel
import dev.avijit.orbithealth.ui.today.CoachTodayViewModel
import dev.avijit.orbithealth.ui.workout.FakePlaceStore
import dev.avijit.orbithealth.ui.workout.PrecheckHolder
import dev.avijit.orbithealth.ui.workout.PrecheckResult
import dev.avijit.orbithealth.ui.workout.PrecheckStep
import dev.avijit.orbithealth.ui.workout.PrecheckViewModel
import dev.avijit.orbithealth.ui.workout.WorkoutPhase
import dev.avijit.orbithealth.ui.workout.WorkoutUiState
import dev.avijit.orbithealth.ui.workout.WorkoutViewModel
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Each way a plan is shown or started, with a blocked exercise already saved. Saved plans and proposals use the real
 * database, and the screens use their real view models. Made-up data only ("Sam", Monday 23 Nov 2026).
 */
@RunWith(RobolectricTestRunner::class)
class CareTrainingTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), OrbitDatabase::class.java)
        .allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val off = FakeCareGate.OFF
    private val on = FakeCareGate.ON
    private val unknown = CareState.UNKNOWN
    private val gate = FakeCareGate()
    private val monday = TestCoach.monday
    private val starter = TestCoach.pack

    private val setup = object : CoachSetupStore {
        val state = kotlinx.coroutines.flow.MutableStateFlow(
            CoachSetupDefaults.of(male = false).copy(kit = Kit.FULL_GYM, defaultWhere = Where.GYM, autoApplySmall = true),
        )
        override val setup = state
        override suspend fun save(setup: CoachSetup) { state.value = setup }
    }
    private var readiness: Int? = null
    private var draft: ProgramDraftDto? = null
    private var drafts = 0
    private var autoBuild = false

    private val platform = RoomCoachPlatform(
        db = db, setupStore = setup, pack = { starter }, goals = { CoachGoals(setOf(GoalKind.MAINTAIN)) }, mayAutoBuild = { autoBuild },
        brain = { drafts++; draft }, scope = scope, clock = TestCoach.clock, zone = { ZoneOffset.UTC }, readiness = { readiness },
        io = Dispatchers.Unconfined, careGate = gate,
    )
    private val training get() = platform.training

    private val gym = Place("gym", "City Gym", PlaceKind.GYM, Kit.FULL_GYM.gym, usualHour = 18, usualMinutes = 45)
    private val places = FakePlaceStore(listOf(gym))
    private val holder = PrecheckHolder()
    private val deps = CoachUiDeps(platform, flowOf(starter), TestCoach.clock, today = flowOf(monday), places = places, precheck = holder)

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private fun item(id: String, kg: Double? = null, sets: Int = 2) = PlannedExercise(id, sets, "10", 60, kg)

    /** Monday mixes blocked and approved exercises. Everything on Wednesday is blocked. */
    private val mixed = SessionPlan(
        "s1", "Full body", 1, Where.GYM,
        listOf(item("pull_up"), item("goblet_squat", 16.0), item("db_bench_press", 20.0), item("db_row", 14.0), item("glute_bridge"), item("face_pull", 10.0)),
    )
    private val blocked = SessionPlan("s2", "Hard day", 3, Where.GYM, listOf(item("pull_up"), item("dead_bug")))
    private val approved = listOf("goblet_squat", "db_row", "face_pull")
    private val program = Program("usual", "gym_strength", "Usual plan", monday, 8, listOf(mixed, blocked), 1)

    /** Saves it with protection off, then sets [care]. */
    private suspend fun save(p: Program = program, care: CareState = on) {
        gate.state.value = off
        training.saveProgram(p)
        gate.state.value = care
    }

    private suspend fun savedJson() = db.trainingDao().activeProgramNow()!!.json

    private var n = 10_000
    private suspend fun log(id: String, kg: Double?) {
        val uid = training.startSession(mixed.copy(items = emptyList()), Where.GYM)
        training.logSet(uid, WorkoutSetRow("log-set-${n++}", uid, id, 0, 10, kg, null, null))
    }

    private fun SessionPlan?.ids() = this?.items?.map { it.exerciseId }
    private suspend fun <T> eventually(block: suspend () -> T?): T = withTimeout(10_000) {
        var v = block()
        while (v == null) { delay(10); v = block() }
        v
    }

    private suspend fun refused(block: suspend () -> Unit) {
        val e = runCatching { block() }.exceptionOrNull()
        assertTrue("$e", e is TrainingPausedException)
        for (word in listOf("pregnan", "care", "protect")) assertFalse(word in e!!.message!!.lowercase())
    }

    // ---- Today ----

    @Test fun todayShowsOnlyApprovedExercises() = runBlocking {
        save()
        val today = training.today(monday).first()!!
        assertEquals(approved, today.session.ids())
        assertEquals(CareStatus.ON, today.care)
        val wednesday = training.today(monday.plusDays(2)).first()!!
        assertNull(wednesday.session)
        assertTrue(wednesday.restDay)
        gate.state.value = unknown
        val paused = training.today(monday).first()!!
        assertEquals(null to CareStatus.PAUSED, paused.session to paused.care)
        assertEquals(emptyList<SessionPlan>(), paused.extras)
        gate.state.value = off
        assertEquals(mixed, training.today(monday).first()!!.session)
    }

    @Test fun withProtectionOffTheCheckReadsNothingElse() = runBlocking {
        val check = CareTraining(gate, { error("exercises") }, { error("limits") }, { error("logs") })
        assertEquals(CareSession.Ready(mixed), check.check(mixed, off))
        assertEquals(program, check.shown(program, off))
        check.requireStart(mixed)
        check.requirePlanChanges()
    }

    @Test fun nothingIsShownUntilTheFirstRead() = runBlocking {
        val loading = FakeCareGate(unknown, read = false)
        val p = RoomCoachPlatform(
            db = db, setupStore = setup, pack = { starter }, goals = { CoachGoals(setOf(GoalKind.MAINTAIN)) }, mayAutoBuild = { false }, brain = null, scope = scope,
            clock = TestCoach.clock, zone = { ZoneOffset.UTC }, io = Dispatchers.Unconfined, careGate = loading,
        )
        save(care = off)
        val d = CoachUiDeps(p, flowOf(starter), TestCoach.clock, today = flowOf(monday), places = places)
        val today = CoachTodayViewModel(d, scope)
        val plan = ProgramViewModel(d, scope)
        val pre = PrecheckViewModel(d, places, PrecheckHolder(), "s1", scope)
        val player = WorkoutViewModel(d, "s1", scope, elapsed = { 0L })
        assertNull(withTimeoutOrNull(300) { p.training.today(monday).first() })
        assertFalse(today.state.value.loaded)
        assertFalse(plan.state.value.loaded)
        assertEquals(PrecheckStep.LOADING to CareStatus.OFF, pre.state.value.step to pre.state.value.care)
        assertEquals(WorkoutPhase.LOADING to CareStatus.OFF, player.state.value.phase to player.state.value.care)
        // The read works and protection is off, so nothing else shows first.
        val seen = java.util.Collections.synchronizedList(mutableListOf<CareStatus>())
        val watcher = scope.launch(Dispatchers.Unconfined) { player.state.collect { seen += it.care } }
        loading.state.value = off
        loading.firstRead.complete(Unit)
        eventually { player.state.value.takeIf { it.phase == WorkoutPhase.SETUP || it.phase == WorkoutPhase.SET } }
        eventually { today.state.value.takeIf { it.plan?.session == mixed } }
        eventually { plan.state.value.takeIf { it.loaded } }
        assertEquals(setOf(CareStatus.OFF), seen.toSet())
        watcher.cancelAndJoin()
    }

    @Test fun aFailedFirstReadShowsTheNeutralState() = runBlocking {
        save(care = unknown)
        val today = CoachTodayViewModel(deps, scope)
        val s = eventually { today.state.value.takeIf { it.loaded } }
        assertEquals(null to CareStatus.PAUSED, s.plan!!.session to s.plan!!.care)
    }

    @Test fun aLowReadinessDayUsesOnlyApprovedExercises() = runBlocking {
        readiness = 10
        save()
        val s = training.today(monday).first()!!
        assertNotNull(s.session)
        assertTrue(s.session!!.items.all { allowedInCare(it.exerciseId) })
        assertNull("no reason that could be about the usual plan", s.reason)
    }

    @Test fun limitsStillApplyToday() = runBlocking {
        setup.state.value = setup.state.value.copy(limits = Limits(knees = true))
        save(program.copy(sessions = listOf(mixed.copy(items = listOf(item("wall_sit"), item("db_row"))))))
        assertEquals(listOf("db_row"), training.today(monday).first()!!.session.ids())
    }

    @Test fun loadsAreNeverAboveTheLastOneLogged() = runBlocking {
        gate.state.value = off
        log("goblet_squat", 20.0); log("goblet_squat", 12.0); log("goblet_squat", null) // the last load logged is 12
        log("db_row", 30.0) // above the plan's 14
        log("band_row", 20.0) // no load planned, so this one isn't used
        val unplanned = item("band_row")
        save(program.copy(sessions = listOf(mixed.copy(items = mixed.items + unplanned))))
        suspend fun loads() = training.today(monday).first()!!.session!!.items.associate { it.exerciseId to it.loadKg }
        assertEquals(mapOf("goblet_squat" to 12.0, "db_row" to 14.0, "face_pull" to null, "band_row" to null), loads())
        val vm = ProgramViewModel(deps, scope)
        eventually { vm.state.value.takeIf { it.loaded } }
        vm.loadsFor("s1").join()
        assertEquals("no progression on top", emptyMap<String, Double?>(), vm.state.value.loads)
        assertEquals(loads(), vm.state.value.session("s1")!!.items.associate { it.exerciseId to it.loadKg })
    }

    // ---- make-ups and moved sessions ----

    @Test fun makeUpsNeverShowOrStart() = runBlocking {
        save(program.copy(extras = listOf(DateExtra(monday, "s1"))))
        assertEquals(emptyList<SessionPlan>(), training.today(monday).first()!!.extras)
        val vm = WorkoutViewModel(deps, "s1_makeup", scope, elapsed = { 0L })
        eventually { vm.state.value.takeIf { it.phase == WorkoutPhase.MISSING } }
        assertTrue(training.recentSessions.first().isEmpty())
        gate.state.value = off
        assertEquals(1, training.today(monday).first()!!.extras.size)
    }

    @Test fun movedSessionsAreChecked() = runBlocking {
        val (moved, to) = moveSession(program, "s1", monday)!!
        save(moved)
        assertEquals(approved, training.today(to).first()!!.session.ids())
        // Moved onto a training day, so it runs as an extra.
        save(program.copy(extras = listOf(DateExtra(monday, "s1", reason = "moved", maxMinutes = 240), DateExtra(monday, "s2", reason = "moved", maxMinutes = 240))))
        assertEquals(listOf(approved), training.today(monday).first()!!.extras.map { it.ids() })
        val vm = WorkoutViewModel(deps, "s1_moved", scope, elapsed = { 0L })
        assertEquals(approved, eventually { vm.state.value.session }.ids())
    }

    @Test fun theModeCheckMakesNoMakeUpsOrMoves() = runBlocking {
        for (mode in listOf(CoachMode.COMMANDER, CoachMode.PARTNER)) {
            for (care in listOf(on, unknown)) {
                save(care = care)
                val before = savedJson()
                val modes = ModeEnforcerTest.FakeModes(changeMode(null, mode, monday.minusDays(7)))
                modes.elig.value = modes.elig.value.copy(careMode = true)
                val r = ModeEnforcer(
                    modes, training, platform.checkIns, WellbeingTest.FakeInsights(), meals = { emptyMap() }, screenMinutes = { null },
                    clock = TestCoach.clock, marks = { DayMarks() },
                ).run(monday.plusDays(1))
                assertEquals("$mode $care", 0 to 0, r.makeups to r.rescheduled)
                assertEquals(before, savedJson())
            }
        }
    }

    // ---- the plan and preview ----

    @Test fun thePlanAndPreviewShowOnlyApprovedExercises() = runBlocking {
        save()
        val vm = ProgramViewModel(deps, scope)
        val s = eventually { vm.state.value.takeIf { it.loaded && it.care == CareStatus.ON } }
        assertEquals("a day with nothing left isn't shown", listOf(approved), s.thisWeek.map { it.second.ids() })
        assertEquals(approved, s.session("s1").ids())
        assertNull(s.session("s2"))
        gate.state.value = unknown
        val paused = eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
        assertTrue(paused.thisWeek.isEmpty())
        assertNull(paused.session("s1"))
        gate.state.value = off
        val usual = eventually { vm.state.value.takeIf { it.care == CareStatus.OFF } }
        assertEquals(listOf(mixed, blocked), usual.thisWeek.map { it.second })
    }

    // ---- the pre-session check ----

    private suspend fun precheck(id: String = "s1", d: CoachUiDeps = deps): PrecheckViewModel {
        val vm = PrecheckViewModel(d, places, holder, id, scope)
        eventually { vm.state.value.takeIf { it.step != PrecheckStep.LOADING || it.care == CareStatus.PAUSED } }
        return vm
    }

    @Test fun precheckRemovesBlockedItemsWithNoSwap() = runBlocking {
        save()
        val vm = precheck()
        vm.setFree(emptySet()) // no kit, so blocked items have no swap
        val s = vm.state.value
        assertTrue(s.shaped!!.plan.items.all { allowedInCare(it.exerciseId) })
        assertTrue(s.shaped!!.swapped.all { allowedInCare(it.key) && allowedInCare(it.value) })
        assertEquals(approved, s.session.ids())
        val r = vm.confirm(same = false)!!
        assertTrue(r.shaped.plan.items.all { allowedInCare(it.exerciseId) })
        assertTrue(holder.get("s1")!!.shaped.plan.items.all { allowedInCare(it.exerciseId) })
    }

    @Test fun precheckFillersAndFinishersAreApproved() = runBlocking {
        save(program.copy(sessions = listOf(mixed.copy(items = listOf(item("pull_up"), item("db_row", 10.0))))))
        val vm = precheck()
        assertTrue("topped up", vm.state.value.shaped!!.plan.items.size >= 3)
        vm.setMinutes(90)
        val finisher = vm.state.value.finisher!!
        assertTrue(finisher.id, allowedInCare(finisher.id))
        vm.addFinisher()
        val ids = vm.state.value.shaped!!.plan.ids()!!
        assertTrue(finisher.id in ids && ids.all(::allowedInCare))
    }

    @Test fun precheckCantStartWhilePausedOrWithNothingLeft() = runBlocking {
        save(care = unknown)
        val paused = precheck()
        assertEquals(CareStatus.PAUSED, paused.state.value.care)
        assertNull(paused.state.value.session)
        assertNull(paused.state.value.shaped)
        assertNull(paused.confirm(same = true))
        gate.state.value = on
        assertEquals(approved, eventually { paused.state.value.takeIf { it.step == PrecheckStep.ASK }?.session }.ids())
        val rest = precheck("s2")
        assertEquals(PrecheckStep.REST_DAY, rest.state.value.step)
        assertNull(rest.confirm(same = true))
        assertNull(holder.get("s1"))
        assertNull(holder.get("s2"))
    }

    @Test fun precheckIsCheckedAgainWhenSheStarts() = runBlocking {
        save(care = off)
        val vm = precheck()
        assertTrue("pull_up" in vm.state.value.shaped!!.plan.ids()!!)
        gate.now = unknown // a fresh read, before the state changes
        assertNull(vm.confirm(same = true))
        gate.now = on
        val r = vm.confirm(same = true)!!
        assertTrue(r.shaped.plan.items.all { allowedInCare(it.exerciseId) })
    }

    @Test fun aShortUnknownKeepsHerPrecheckAnswers() = runBlocking {
        save(care = off)
        val vm = precheck()
        vm.change(); vm.setMinutes(30); vm.toggleBusy()
        val before = vm.state.value
        gate.state.value = unknown
        eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
        gate.state.value = off
        eventually { vm.state.value.takeIf { it.care == CareStatus.OFF } }
        assertEquals(before, vm.state.value)
    }

    // ---- the player ----

    private suspend fun player(id: String = "s1", saved: SavedStateHandle = SavedStateHandle(), now: () -> Long = { 0L }): WorkoutViewModel {
        val vm = WorkoutViewModel(deps, id, scope, saved = saved, elapsed = now)
        eventually { vm.state.value.takeIf { it.phase != WorkoutPhase.LOADING || it.care == CareStatus.PAUSED } }
        return vm
    }

    private fun assertOnlyApproved(s: WorkoutUiState) {
        assertTrue("${s.session.ids()}", s.session!!.items.all { allowedInCare(it.exerciseId) })
        assertTrue(s.item?.exerciseId?.let(::allowedInCare) ?: true)
        assertTrue(s.waiting?.fillerId?.let(::allowedInCare) ?: true)
    }

    @Test fun thePlayerWithoutAPrecheckPlaysOnlyApprovedExercises() = runBlocking {
        save()
        assertNull(holder.get("s1"))
        val s = player().state.value
        assertEquals(approved, s.session.ids())
        assertEquals(CareStatus.ON, s.care)
        assertTrue("no load increases", s.loadChange.isEmpty())
        assertEquals(1, training.recentSessions.first().size)
        assertEquals(WorkoutPhase.REST_DAY, player("s2").state.value.phase)
        assertEquals("a rest day starts nothing", 1, training.recentSessions.first().size)
    }

    @Test fun thePlayerUsesLoweredLoadsAndNotNextLoad() = runBlocking {
        gate.state.value = off
        // Two top sets, so nextLoad would add weight.
        val uid = training.startSession(mixed.copy(items = emptyList()), Where.GYM)
        for (i in 0..1) training.logSet(uid, WorkoutSetRow("goblet-set-$i", uid, "goblet_squat", i, 10, 16.0, 6, null))
        save()
        assertEquals(18.5, training.nextLoad("s1", "goblet_squat")!!, 0.0)
        val vm = player()
        assertEquals(16.0, vm.state.value.loads["goblet_squat"]!!, 0.0)
        assertNull(vm.state.value.loads["db_row"])
        assertFalse("added" in vm.coachLine())
    }

    @Test fun withNoPlannedLoadThePlayerStartsWithNoneAndKeepsOnlyHerOwn() = runBlocking {
        gate.state.value = off
        log("goblet_squat", 20.0)
        save(program.copy(sessions = listOf(mixed.copy(items = listOf(item("goblet_squat"), item("db_row"))))))
        val saved = SavedStateHandle()
        val vm = player(saved = saved)
        assertNull("not the earlier log", vm.state.value.loads["goblet_squat"])
        vm.ready()
        assertNull(vm.state.value.loadInput)
        repeat(8) { vm.stepLoad(1) }
        vm.setDone()
        assertEquals("she can enter one", 4.0, vm.state.value.logged.single().loadKg!!, 0.0)
        val uid = vm.state.value.sessionUid!!
        eventually { training.setsFor(uid).first().takeIf { it.isNotEmpty() } }
        val again = player(saved = saved)
        assertEquals(uid, again.state.value.sessionUid)
        assertNull(again.state.value.loads["goblet_squat"])
        assertEquals("hers from this workout stays", 4.0, again.state.value.loadInput!!, 0.0)
    }

    @Test fun openingWithNothingToDoNeverShowsThePausedCard() = runBlocking {
        for (id in listOf("s2", "gone")) {
            save()
            val seen = java.util.Collections.synchronizedList(mutableListOf<CareStatus>())
            // The watcher is attached before the player opens, and sees each state as it's set.
            val slow = CompletableDeferred<Unit>()
            gate.slow = slow
            val vm = WorkoutViewModel(deps, id, scope, elapsed = { 0L })
            val watcher = scope.launch(Dispatchers.Unconfined) { vm.state.collect { seen += it.care } }
            gate.slow = null
            slow.complete(Unit)
            eventually { vm.state.value.takeIf { it.phase == WorkoutPhase.REST_DAY || it.phase == WorkoutPhase.MISSING } }
            delay(200)
            assertFalse("$id: $seen", CareStatus.PAUSED in seen)
            assertEquals(CareStatus.ON, vm.state.value.care)
            watcher.cancelAndJoin()
        }
    }

    @Test fun aPrecheckResultFromBeforeProtectionIsCheckedAgain() = runBlocking {
        save()
        holder.put(PrecheckResult("s1", gym, ShapedSession(mixed, emptyMap(), emptyList(), 30), 45, gym.kit + Kit.ALWAYS))
        assertEquals(approved, player().state.value.session.ids())
    }

    @Test fun undoneChangesAreCheckedToo() = runBlocking {
        save(care = off)
        val swap = platform.proposals.suggest(ReplaceExercise("swap-1", "Swap the pull-up", "s1", "pull_up", "lat_pulldown")).getOrThrow()
        platform.proposals.accept(swap.id).getOrThrow()
        assertFalse("pull_up" in training.activeProgram.first()!!.session("s1").ids()!!)
        platform.proposals.undo(swap.id).getOrThrow()
        assertTrue("pull_up" in training.activeProgram.first()!!.session("s1").ids()!!)
        gate.state.value = on
        assertEquals(approved, training.today(monday).first()!!.session.ids())
        assertEquals(approved, player().state.value.session.ids())
    }

    @Test fun swapsAndWaitingFillersAreApproved() = runBlocking {
        save(program.copy(sessions = listOf(mixed.copy(items = listOf(item("band_chest_press"), item("pull_up"), item("db_row"))))))
        val kit = setOf("band", "bench", "dumbbell") + Kit.ALWAYS
        val plan = mixed.copy(items = listOf(item("band_chest_press"), item("db_row")))
        holder.put(PrecheckResult("s1", gym, ShapedSession(plan, emptyMap(), emptyList(), 30), 45, kit))
        // The usual choices here are blocked ones.
        val usualSwap = equivalent("band_chest_press", kit, Limits.NONE, starter.exercises, setOf("band_chest_press", "db_row"))!!.id
        val pack = starter.copy(exercises = starter.exercises.filter { it.id != "arm_circles" })
        val usualFiller = filler(pack.exercises, Limits.NONE)!!.id
        assertFalse(usualSwap, allowedInCare(usualSwap))
        assertFalse(usualFiller, allowedInCare(usualFiller))
        val d = CoachUiDeps(platform, flowOf(pack), TestCoach.clock, today = flowOf(monday), places = places, precheck = holder)
        val vm = WorkoutViewModel(d, "s1", scope, elapsed = { 0L })
        eventually { vm.state.value.session }
        vm.machineBusy(); vm.busyWait()
        assertTrue(vm.state.value.waiting!!.fillerId!!.let(::allowedInCare))
        vm.itsFree()
        vm.busySwap()
        assertEquals("incline_push_up", vm.state.value.item!!.exerciseId)
        assertOnlyApproved(vm.state.value)
    }

    @Test fun `protection starting mid workout filters the next screen`() = runBlocking {
        save(care = off)
        val saved = SavedStateHandle()
        val vm = player(saved = saved)
        assertEquals("pull_up", vm.state.value.item!!.exerciseId)
        vm.ready(); vm.setDone()
        assertEquals(1, vm.state.value.logged.size)
        gate.state.value = unknown
        val paused = eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
        assertEquals("the logged set is kept", 1, paused.logged.size)
        // Nothing but ending the workout does anything.
        vm.skipRest(); vm.ready(); vm.setDone(); vm.next(); vm.startHold(); vm.machineBusy(); vm.busyWait(); vm.busySwap(); vm.busyLater(); vm.resync()
        delay(100)
        assertEquals(paused, vm.state.value)
        gate.state.value = on
        val s = eventually { vm.state.value.takeIf { it.care == CareStatus.ON } }
        assertOnlyApproved(s)
        assertEquals(approved, s.session.ids())
        assertEquals("on to the next approved exercise", "goblet_squat" to 0, s.item!!.exerciseId to s.set)
        assertTrue(s.phase == WorkoutPhase.SETUP || s.phase == WorkoutPhase.SET)
        assertEquals(1, s.logged.size)
        assertEquals("the same workout", 1, training.recentSessions.first().size)
        assertEquals(s.sessionUid, saved.get<String>("workout_uid"))
    }

    @Test fun protectionWithoutAnUnknownStateFirstIsFilteredToo() = runBlocking {
        save(care = off)
        val vm = player()
        gate.state.value = on
        vm.ready(); vm.setDone(); vm.next() // before the player has handled it
        assertTrue(vm.state.value.logged.none { !allowedInCare(it.exerciseId) })
        assertOnlyApproved(eventually { vm.state.value.takeIf { it.care == CareStatus.ON } })
    }

    @Test fun anApprovedExerciseStaysWhereItWas() = runBlocking {
        save(care = off)
        val vm = player()
        repeat(2) { vm.ready(); vm.setDone(); vm.skipRest() } // pull-ups done
        vm.ready(); vm.setDone(); vm.skipRest()
        assertEquals("goblet_squat" to 1, vm.state.value.item!!.exerciseId to vm.state.value.set)
        gate.state.value = on
        val s = eventually { vm.state.value.takeIf { it.care == CareStatus.ON } }
        assertEquals("goblet_squat" to 1, s.item!!.exerciseId to s.set)
        assertEquals(0, s.exercise)
        assertEquals(5, s.setsLeft)
    }

    @Test fun aRestBeforeABlockedExerciseMovesToTheNextApprovedOne() = runBlocking {
        save(care = off)
        val vm = player()
        repeat(2) { vm.ready(); vm.setDone(); vm.skipRest() }
        vm.ready(); vm.setDone(); vm.skipRest(); vm.setDone() // resting after the last goblet squat; a bench press is next
        assertEquals(WorkoutPhase.REST to "db_bench_press", vm.state.value.let { it.phase to it.next!!.exerciseId })
        gate.state.value = on
        val s = eventually { vm.state.value.takeIf { it.care == CareStatus.ON } }
        assertEquals("db_row", s.next!!.exerciseId)
        vm.skipRest()
        assertEquals("db_row" to 0, vm.state.value.item!!.exerciseId to vm.state.value.set)
    }

    @Test fun ifNothingIsLeftTheWorkoutEndsAndKeepsItsSets() = runBlocking {
        save(care = off)
        val vm = player("s2")
        vm.ready(); vm.setDone()
        val uid = vm.state.value.sessionUid!!
        gate.state.value = on
        eventually { vm.state.value.takeIf { it.phase == WorkoutPhase.COMPLETE } }
        eventually { training.recentSessions.first().single().endedAt }
        assertEquals(1, training.setsFor(uid).first().size)
        // With nothing logged it's a rest day.
        gate.state.value = off
        val empty = player("s2")
        gate.state.value = on
        eventually { empty.state.value.takeIf { it.phase == WorkoutPhase.REST_DAY } }
        Unit
    }

    @Test fun aShortUnknownLosesNothingInTheWorkout() = runBlocking {
        for (care in listOf(off, on)) {
            save(care = care)
            var now = 0L
            val vm = player(now = { now })
            vm.ready(); vm.stepReps(1); vm.setNote("Felt fine")
            val before = vm.state.value
            gate.state.value = unknown
            eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
            gate.state.value = care
            eventually { vm.state.value.takeIf { it.care == care.status } }
            assertEquals(before, vm.state.value)
            vm.setDone()
            assertEquals("Felt fine", vm.state.value.logged.single().note)
            // The rest still ends on time.
            gate.state.value = unknown
            eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
            now += 120_000
            delay(600)
            assertEquals(WorkoutPhase.REST, vm.state.value.phase)
            gate.state.value = care
            eventually { vm.state.value.takeIf { it.phase != WorkoutPhase.REST } }
            assertEquals(1, vm.state.value.set)
        }
    }

    @Test fun aHoldNeverLogsItselfWhilePaused() = runBlocking {
        save(program.copy(sessions = listOf(mixed.copy(items = listOf(PlannedExercise("wall_sit", 2, "30s", 30, null), item("db_row"))))))
        var now = 0L
        val vm = player(now = { now })
        vm.ready(); vm.startHold()
        gate.state.value = unknown
        eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
        now += 60_000
        delay(600)
        assertTrue(vm.state.value.logged.isEmpty())
        assertNull(vm.state.value.holdLeftSec)
        gate.state.value = on
        eventually { vm.state.value.takeIf { it.care == CareStatus.ON } }
        delay(400)
        assertTrue(vm.state.value.logged.isEmpty())
    }

    @Test fun aHoldClearedByAPauseStaysClearedEvenPartwayThroughItsUpdate() = runBlocking {
        save(program.copy(sessions = listOf(mixed.copy(items = listOf(PlannedExercise("wall_sit", 2, "30s", 30, null), item("db_row"))))))
        // The countdown reads the time between checking the hold and updating it. It's paused at exactly that point.
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val paused = java.util.concurrent.CountDownLatch(1)
        val vm = player(now = {
            if (calls.incrementAndGet() == 2) {
                gate.state.value = unknown
                paused.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            0L
        })
        vm.ready()
        calls.set(0) // the next call is startHold's, and the one after is the countdown's
        vm.startHold()
        eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
        paused.countDown()
        delay(200)
        assertNull("the countdown isn't put back", vm.state.value.holdLeftSec)
        gate.state.value = on
        eventually { vm.state.value.takeIf { it.care == CareStatus.ON } }
        vm.startHold()
        assertEquals("and it can be started again", 30, vm.state.value.holdLeftSec)
    }

    @Test fun sheCanAlwaysEndAPausedWorkout() = runBlocking {
        save()
        val vm = player()
        vm.ready(); vm.setDone()
        gate.state.value = unknown
        eventually { vm.state.value.takeIf { it.care == CareStatus.PAUSED } }
        vm.complete()
        assertEquals(WorkoutPhase.COMPLETE, vm.state.value.phase)
        eventually { training.recentSessions.first().single().endedAt }
        gate.state.value = on
        delay(200)
        assertEquals(WorkoutPhase.COMPLETE, vm.state.value.phase)
    }

    @Test fun `restored workout waits for the gate`() = runBlocking {
        save(care = off)
        val saved = SavedStateHandle()
        val first = player(saved = saved)
        repeat(2) { first.ready(); first.setDone(); first.skipRest() } // both pull-up sets
        first.ready(); first.setDone()
        val uid = first.state.value.sessionUid!!
        eventually { training.setsFor(uid).first().takeIf { it.size == 3 } }
        // Killed, then restored while protection can't be read.
        gate.state.value = unknown
        val again = player(saved = saved)
        delay(200)
        assertEquals(CareStatus.PAUSED to null, again.state.value.care to again.state.value.session)
        assertEquals(uid, saved.get<String>("workout_uid"))
        assertEquals(1, training.recentSessions.first().size)
        gate.state.value = on
        val s = eventually { again.state.value.takeIf { it.session != null } }
        assertEquals(CareStatus.ON, s.care)
        assertEquals(uid, s.sessionUid)
        assertEquals(approved, s.session.ids())
        assertEquals("only sets of exercises still in the session count", "goblet_squat" to 1, s.item!!.exerciseId to s.set)
        assertEquals(3, s.logged.size)
        assertEquals(1, training.recentSessions.first().size)
    }

    @Test fun thePlayerUsesAFreshReadToStart() = runBlocking {
        save(care = off)
        val slow = CompletableDeferred<Unit>()
        gate.slow = slow
        val vm = WorkoutViewModel(deps, "s1", scope, elapsed = { 0L })
        delay(200)
        assertTrue(training.recentSessions.first().isEmpty())
        gate.state.value = on // protection starts during the read
        slow.complete(Unit)
        assertEquals(approved, eventually { vm.state.value.session }.ids())
    }

    // ---- starting in the store ----

    @Test fun startingIsCheckedAgainInTheStore() = runBlocking {
        save()
        refused { training.startSession(mixed, Where.GYM) }
        refused { training.startSession(blocked, Where.GYM) }
        refused { training.startSession(mixed.copy(items = listOf(item("db_row", 14.0))), Where.GYM) } // nothing's been logged
        val ok = (training.care.check(mixed, on) as CareSession.Ready).session
        gate.now = unknown
        refused { training.startSession(ok, Where.GYM) }
        gate.now = null
        assertTrue(training.recentSessions.first().isEmpty())
        training.startSession(ok, Where.GYM)
        gate.state.value = unknown
        training.startSession(mixed.copy(items = emptyList()), Where.HOME) // only a record, such as a treadmill walk
        gate.state.value = off
        training.startSession(mixed, Where.GYM)
        assertEquals(3, training.recentSessions.first().size)
    }

    // ---- nothing changes the saved plan ----

    private fun restDay(id: String, date: LocalDate) =
        ProposalDto(id, ProposalDto.ADD_REST_DAY, "Rest", false, buildJsonObject { put("date", JsonPrimitive(date.toString())) }, TestCoach.clock.millis())

    @Test fun nothingChangesTheSavedPlan() = runBlocking {
        save(care = off)
        val applied = platform.proposals.propose(AddRestDay("rest-1", "Rest on Wednesday", monday.plusDays(2))).getOrThrow()
        assertEquals(ProposalStatus.APPLIED, applied.status)
        val waiting = platform.proposals.suggest(ReplaceExercise("swap-1", "Swap", "s1", "pull_up", "lat_pulldown")).getOrThrow()
        val before = savedJson()
        for (care in listOf(on, unknown)) {
            gate.state.value = care
            assertEquals("hidden", emptyList<StoredProposal>(), platform.proposals.pending.first())
            assertFalse(applied.id in platform.proposals.undoable.first())
            assertTrue(platform.proposals.accept(waiting.id).isFailure)
            assertTrue(platform.proposals.undo(applied.id).isFailure)
            val n = care.status.name.lowercase()
            assertTrue(platform.proposals.propose(AddRestDay("rest-2$n", "Rest", monday.plusDays(7))).isFailure)
            assertTrue(platform.proposals.suggest(ChangeLoad("load-1$n", "Lighter", "goblet_squat", 15.0)).isFailure)
            platform.receiveProposals(listOf(restDay("remote-$n", monday.plusDays(9))))
            assertEquals("kept, but not applied", ProposalStatus.PENDING.name, db.proposalDao().byId("remote-$n")!!.status)
            assertTrue(platform.proposals.accept("remote-$n").isFailure)
            refused { training.saveProgram(program.copy(name = "Changed")) }
            refused { training.buildProgram() }
            assertEquals("no AI draft is asked for", 0, drafts)
            CoachSetupViewModel(deps, scope).saveAndRebuild(setup.state.value).join()
            platform.finishSetup()
            // A finished workout doesn't change the plan's loads.
            gate.state.value = on
            log("goblet_squat", 8.0)
            val ok = (training.care.check(mixed, on) as CareSession.Ready).session
            val uid = training.startSession(ok, Where.GYM)
            training.logSet(uid, WorkoutSetRow("care-set-$n-1", uid, "goblet_squat", 0, 10, 5.0, null, null))
            training.finishSession(uid, "easy")
            assertNotNull(db.trainingDao().session(uid)!!.endedAtMs)
            gate.state.value = care
            assertEquals(before, savedJson())
        }
        gate.state.value = off
        assertEquals("exactly as it was", before, savedJson())
        assertEquals(mixed, training.today(monday).first()!!.session)
        assertTrue(waiting.id in platform.proposals.pending.first().map { it.id })
        platform.proposals.undo(applied.id).getOrThrow()
        Unit
    }

    @Test fun protectionDuringAChangeStillStopsIt() = runBlocking {
        save(care = off)
        val waiting = platform.proposals.suggest(ReplaceExercise("swap-1", "Swap", "s1", "pull_up", "lat_pulldown")).getOrThrow()
        val before = savedJson()
        // The first check sees off, and the one in the same transaction as the save sees protection.
        var reads = 0
        val late = object : dev.avijit.orbithealth.cycle.CareGate by gate {
            override suspend fun current() = if (reads++ == 0) off else on
        }
        val p = RoomCoachPlatform(
            db = db, setupStore = setup, pack = { starter }, goals = { CoachGoals(setOf(GoalKind.MAINTAIN)) }, mayAutoBuild = { false }, brain = null, scope = scope,
            clock = TestCoach.clock, zone = { ZoneOffset.UTC }, io = Dispatchers.Unconfined, careGate = late,
        )
        assertTrue(p.proposals.accept(waiting.id).isFailure)
        assertEquals(before, savedJson())
        assertEquals(ProposalStatus.PENDING.name, db.proposalDao().byId(waiting.id)!!.status)
    }

    @Test fun aDraftThatArrivesAfterProtectionStartsIsDropped() = runBlocking {
        with(CoachWire) { draft = ProgramDraftDto(program.copy(id = "ai").toDto(), ProgramDraftDto.SOURCE_AI, "test-model") }
        val late = object : dev.avijit.orbithealth.cycle.CareGate by gate {
            override suspend fun current() = if (drafts == 0) off else on
        }
        val p = RoomCoachPlatform(
            db = db, setupStore = setup, pack = { starter }, goals = { CoachGoals(setOf(GoalKind.MAINTAIN)) }, mayAutoBuild = { false }, brain = { drafts++; draft },
            scope = scope, clock = TestCoach.clock, zone = { ZoneOffset.UTC }, io = Dispatchers.Unconfined, careGate = late,
        )
        p.training.buildProgram()
        eventually { drafts.takeIf { it > 0 } }
        delay(300)
        assertTrue(db.proposalDao().pending().first().isEmpty())
    }

    @Test fun noFirstProgrammeIsBuiltUntilProtectionEnds() = runBlocking {
        autoBuild = true
        for (care in listOf(on, unknown)) {
            gate.state.value = care
            training.today(monday).first()
            assertNull(training.activeProgram.first())
        }
        assertEquals(0, db.trainingDao().programCount())
        gate.state.value = off
        assertNotNull(training.activeProgram.first())
        assertNotNull(training.today(monday).first())
    }

    // ---- the library ----

    @Test fun addingFromTheLibraryDoesNothing() = runBlocking {
        save()
        val before = savedJson()
        val vm = CoachSetupViewModel(deps, scope)
        eventually { vm.catalog.value.takeIf { it.isNotEmpty() } }
        for ((care, status) in listOf(on to CareStatus.ON, unknown to CareStatus.PAUSED)) {
            gate.state.value = care
            eventually { vm.care.value.takeIf { it.status == status } }
            for (id in listOf("pull_up", "band_row")) {
                vm.addToWorkout(starter.exercise(id)!!).join()
                assertEquals(dev.avijit.orbithealth.ui.coach.CareCopy.NO_PLAN_CHANGES, vm.addResult.value)
            }
        }
        assertEquals(before, savedJson())
        assertTrue(db.proposalDao().pending().first().isEmpty())
    }
}
