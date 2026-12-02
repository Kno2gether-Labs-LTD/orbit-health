package dev.avijit.orbithealth.ui.workout

import dev.avijit.orbithealth.coach.engine.BusyEvent
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.ShapedSession
import dev.avijit.orbithealth.coach.platform.PlaceStore
import dev.avijit.orbithealth.coach.platform.PrecheckAnswer
import dev.avijit.orbithealth.coach.platform.WellbeingTest
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A PlaceStore in memory (tests). */
class FakePlaceStore(initial: List<Place>) : PlaceStore {
    val list = MutableStateFlow(initial)
    val settings = MutableStateFlow<Map<Pair<String, String>, String>>(emptyMap())
    val busy = mutableListOf<Pair<BusyEvent, String?>>()
    val answers = mutableMapOf<String, PrecheckAnswer>()
    var last: String? = null
    override val places: Flow<List<Place>> = list
    override suspend fun save(place: Place) { list.value = list.value.filter { it.id != place.id } + place }
    override suspend fun delete(id: String): Boolean { if (list.value.size <= 1) return false; list.value = list.value.filter { it.id != id }; return true }
    override fun machineSetting(placeId: String, exerciseId: String): Flow<String?> = settings.map { it[placeId to exerciseId] }
    override suspend fun saveMachineSetting(placeId: String, exerciseId: String, text: String) {
        settings.value = if (text.isBlank()) settings.value - (placeId to exerciseId) else settings.value + ((placeId to exerciseId) to text.trim())
    }
    override suspend fun recordBusy(event: BusyEvent, choice: String?) { busy += event to choice }
    override suspend fun busyHistory(placeId: String, since: Instant) = busy.map { it.first }.filter { it.placeId == placeId && it.at >= since }
    override suspend fun lastAnswer(placeId: String) = answers[placeId]
    override suspend fun saveAnswer(answer: PrecheckAnswer) { answers[answer.placeId] = answer; last = answer.placeId }
    override suspend fun lastPlaceId() = last
}

/** The real-gym player (Task A4): set-up and machine steps, Machine busy, notes and settings. Synthetic ("Sam"). */
@RunWith(RobolectricTestRunner::class)
class RealGymTest {
    private val gym = Place("gym", "City Gym", PlaceKind.GYM, Kit.FULL_GYM.gym, usualHour = 18, usualMinutes = 45)
    private val places = FakePlaceStore(listOf(gym))
    private val insights = WellbeingTest.FakeInsights()
    private val holder = PrecheckHolder()
    private val platform = TestCoach.platform()

    private fun withScope(block: suspend (CoroutineScope) -> Unit): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { block(scope) } finally { scope.cancel() }
    }

    private fun deps() = CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, places = places, insights = insights, precheck = holder)

    private suspend fun player(scope: CoroutineScope, items: List<String>, now: () -> Long = { 0L }): WorkoutViewModel {
        val session = platform.training.today(TestCoach.monday).first()!!.session!!
        val plan = session.copy(items = items.map { PlannedExercise(it, 2, "10", 60, 12.0) })
        holder.put(PrecheckResult(session.id, gym, ShapedSession(plan, emptyMap(), emptyList(), 30), 45, gym.kit + Kit.ALWAYS))
        val vm = WorkoutViewModel(deps(), session.id, scope, elapsed = now)
        withTimeout(10_000) { vm.state.first { it.phase == WorkoutPhase.SETUP || it.phase == WorkoutPhase.SET } }
        return vm
    }

    @Test fun setUpComesFirstAndNoTimerStartsOnEntry() = withScope { scope ->
        val vm = player(scope, listOf("db_goblet_squat", "leg_press", "lat_pulldown"))
        val s = vm.state.value
        assertEquals(WorkoutPhase.SETUP, s.phase)
        assertEquals(listOf("2 × 12 kg dumbbells"), s.setupList)
        assertEquals(0, s.restLeftSec)
        vm.setDone() // nothing is logged before Ready
        assertTrue(vm.state.value.logged.isEmpty())
        vm.ready()
        assertEquals(WorkoutPhase.SET, vm.state.value.phase)
        assertEquals(InsightEventDto.SESSION_STARTED, insights.logged.first().first)
    }

    @Test fun machinesSayWhereToGoWithTheSavedSettings() = withScope { scope ->
        places.saveMachineSetting("gym", "leg_press", "seat 4, back 2")
        val vm = player(scope, listOf("leg_press", "db_goblet_squat", "lat_pulldown"))
        withTimeout(5_000) { vm.state.first { it.machineSetting != null } }
        val s = vm.state.value
        assertTrue(s.machine)
        assertEquals("leg_press", s.station)
        assertEquals("leg press", WorkoutCopy.stationName(s.station, "Leg press"))
        assertEquals("seat 4, back 2", s.machineSetting)
        vm.ready()
        vm.saveMachineSetting("seat 5")
        withTimeout(5_000) { places.settings.first { it["gym" to "leg_press"] == "seat 5" } }
    }

    @Test fun busyWaitRunsAFillerCountdownAndItsFreeStartsTheSet() = withScope { scope ->
        var now = 0L
        val vm = player(scope, listOf("leg_press", "db_goblet_squat", "lat_pulldown")) { now }
        vm.machineBusy()
        assertTrue(vm.state.value.busySheet)
        vm.busyWait()
        val w = vm.state.value.waiting
        assertNotNull(w)
        assertEquals(WorkoutPhase.SETUP, vm.state.value.phase)
        now += 30_000
        withTimeout(5_000) { vm.state.first { (it.waiting?.leftSec ?: 0) <= 90 } }
        // Still busy: the sheet comes back (swap or later), the wait stays.
        vm.machineBusy()
        assertTrue(vm.state.value.busySheet)
        vm.dismissBusy()
        vm.itsFree()
        assertEquals(WorkoutPhase.SET, vm.state.value.phase)
        assertNull(vm.state.value.waiting)
        withTimeout(5_000) { while (places.busy.isEmpty()) kotlinx.coroutines.delay(10) }
        assertEquals("WAIT", places.busy.single().second)
        assertEquals("leg_press", places.busy.single().first.station)
    }

    @Test fun busySwapReplacesTheItemAndLaterMovesItToTheEnd() = withScope { scope ->
        val vm = player(scope, listOf("leg_press", "db_goblet_squat", "lat_pulldown"))
        vm.busyLater()
        assertEquals(listOf("db_goblet_squat", "lat_pulldown", "leg_press"), vm.state.value.session!!.items.map { it.exerciseId })
        assertEquals(0, vm.state.value.exercise)
        vm.ready() // the goblet squat's set-up
        vm.setDone()
        vm.skipRest()
        vm.setDone()
        vm.skipRest()
        // Now the lat pulldown: swap it.
        assertEquals("lat_pulldown", vm.state.value.item!!.exerciseId)
        vm.busySwap()
        val swapped = vm.state.value.session!!.items[1].exerciseId
        assertTrue(swapped != "lat_pulldown")
        assertEquals("pull", TestCoach.pack.exercise(swapped)!!.pattern)
        withTimeout(5_000) { while (places.busy.size < 2) kotlinx.coroutines.delay(10) }
        assertEquals(listOf("LATER", "SWAP"), places.busy.map { it.second })
        assertTrue(insights.logged.count { it.first == InsightEventDto.MACHINE_BUSY } >= 2)
    }

    @Test fun theLastExerciseCannotBeDoneLater() = withScope { scope ->
        val vm = player(scope, listOf("leg_press"))
        vm.busyLater()
        assertEquals(listOf("leg_press"), vm.state.value.session!!.items.map { it.exerciseId })
        assertNotNull(vm.state.value.busyNote)
    }

    @Test fun aSetNoteStaysWithTheSet() = withScope { scope ->
        val vm = player(scope, listOf("db_goblet_squat", "lat_pulldown", "leg_press"))
        vm.ready()
        vm.setNote("left knee a bit tight")
        vm.setDone()
        assertEquals("left knee a bit tight", vm.state.value.logged.single().note)
        assertEquals("", vm.state.value.note)
    }
}
