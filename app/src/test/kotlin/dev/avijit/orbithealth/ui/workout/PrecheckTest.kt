package dev.avijit.orbithealth.ui.workout

import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.platform.PrecheckAnswer
import dev.avijit.orbithealth.coach.platform.WellbeingTest
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pre-session check's state machine (Task A4). Synthetic ("Sam"). */
class PrecheckTest {
    private val gym = Place("gym", "City Gym", PlaceKind.GYM, Kit.FULL_GYM.gym, usualHour = 18, usualMinutes = 45)
    private val home = Place("home", "Home", PlaceKind.HOME, emptySet(), usualHour = 7, usualMinutes = 30)
    private val places = FakePlaceStore(listOf(gym, home))
    private val insights = WellbeingTest.FakeInsights()
    private val holder = PrecheckHolder()
    private val platform = TestCoach.platform()

    private fun withScope(block: suspend (CoroutineScope) -> Unit): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try { block(scope) } finally { scope.cancel() }
    }

    private suspend fun check(scope: CoroutineScope): PrecheckViewModel {
        val id = platform.training.today(TestCoach.monday).first()!!.session!!.id
        val deps = CoachUiDeps(platform, flowOf(TestCoach.pack), TestCoach.clock, places = places, insights = insights, precheck = holder)
        val vm = PrecheckViewModel(deps, places, holder, id, scope)
        withTimeout(10_000) { vm.state.first { it.step == PrecheckStep.ASK } }
        return vm
    }

    @Test fun itAsksSameAsLastTimeAtTheLastPlace() = withScope { scope ->
        places.saveAnswer(PrecheckAnswer("gym", 60, setOf("cable"), busy = false))
        val vm = check(scope)
        val s = vm.state.value
        assertEquals("gym", s.place!!.id)
        assertEquals(60, s.minutes)
        assertEquals("Today at City Gym · 18:00 · 60 min — Same as last time?", PrecheckCopy.line(s.place!!, s.hour, s.minutes))
        assertTrue("cable" !in s.freeKit)
        val r = vm.confirm(same = true)!!
        assertEquals(r, holder.get(r.sessionId))
        val (kind, attrs) = insights.logged.single()
        assertEquals(InsightEventDto.PRECHECK, kind)
        assertEquals(true, attrs["same"])
        assertEquals(60, attrs["minutes"])
    }

    @Test fun changeReshapesForThePlaceTheTimeAndWhatIsFree() = withScope { scope ->
        val vm = check(scope)
        vm.change()
        assertEquals(PrecheckStep.CHANGE, vm.state.value.step)
        // A gym with every machine unticked and 30 minutes still has at least three doable things.
        gym.kit.forEach { vm.toggleKit(it) }
        vm.setMinutes(30)
        val shaped = vm.state.value.shaped!!
        assertTrue(shaped.plan.items.size >= 3)
        assertTrue(shaped.minutes <= 30 || shaped.plan.items.size == 3)
        vm.pickPlace("home")
        withTimeout(5_000) { vm.state.first { it.place?.id == "home" } }
        assertEquals(30, vm.state.value.minutes) // home's usual
        vm.toggleBusy()
        assertTrue(vm.state.value.busy)
        vm.confirm(same = false)
        assertEquals(PrecheckAnswer("home", 30, emptySet(), true), places.answers["home"])
        assertEquals("home", places.lastPlaceId())
    }

    @Test fun whatIsFreeTodayIsLimitedToThePlacesKit() = withScope { scope ->
        places.saveAnswer(PrecheckAnswer("gym", 45, emptySet(), busy = false))
        val vm = check(scope)
        vm.change()
        assertEquals("gym", vm.state.value.place!!.id)
        // Kit the gym doesn't have can't be ticked or unticked.
        vm.toggleKit("treadmill")
        vm.setFree(gym.kit + "treadmill" + "custom:peloton")
        assertTrue(vm.state.value.unavailable.isEmpty())
        assertTrue("treadmill" !in vm.state.value.freeKit)
        // The picker's answer: only dumbbells and a bench free today.
        vm.setFree(setOf("dumbbell", "bench"))
        assertEquals(gym.kit - setOf("dumbbell", "bench"), vm.state.value.unavailable)
        assertEquals(setOf("dumbbell", "bench") + Kit.ALWAYS, vm.state.value.freeKit)
        vm.confirm(same = false)
        assertEquals(gym.kit - setOf("dumbbell", "bench"), places.answers["gym"]!!.unavailable)
    }

    @Test fun moreTimeThanUsualOffersAFinisher() = withScope { scope ->
        val vm = check(scope)
        vm.change()
        vm.setMinutes(90)
        assertTrue(vm.state.value.moreTime)
        val f = vm.state.value.finisher
        assertNotNull(f)
        val before = vm.state.value.shaped!!.plan.items.size
        vm.addFinisher()
        val items = vm.state.value.shaped!!.plan.items
        assertEquals(before + 1, items.size)
        assertEquals(f!!.id, items.last().exerciseId)
    }

    @Test fun swapsSayWhatChanged() = withScope { scope ->
        val vm = check(scope)
        vm.pickPlace("home") // no kit at home: anything needing kit swaps
        withTimeout(5_000) { vm.state.first { it.place?.id == "home" } }
        val s = vm.state.value
        assertEquals(s.shaped!!.swapped.size + s.shaped!!.dropped.size, s.swaps.size)
        assertTrue(s.swaps.all { "→" in it || "skipped" in it })
    }
}

class PrecheckResultDtoTest {
    @Test fun theBrainGetsKindsAndCountsNeverThePlaceName() {
        val place = Place("p1", "Sam's City Gym", PlaceKind.GYM, setOf("bench"), usualHour = 18)
        val r = PrecheckResult("s1", place, dev.avijit.orbithealth.coach.engine.ShapedSession(
            dev.avijit.orbithealth.coach.engine.SessionPlan("s1", "A", 1, dev.avijit.orbithealth.coach.engine.Where.GYM, emptyList()), emptyMap(), emptyList(), 0,
        ), 45, setOf("bench", "none"), hour = 18, busy = true, busyStations = mapOf("machine:rowing_machine" to 2))
        val dto = r.toDto()
        assertEquals("p1", dto.placeId)
        assertEquals("GYM", dto.placeKind)
        assertEquals(mapOf("machine:rowing_machine" to 2), dto.busyStations)
        assertTrue("Sam" !in dto.toString())
    }
}

class DefaultPlaceTest {
    private val gym = Place("gym", "Gym", PlaceKind.GYM, emptySet())
    private val home = Place("home", "Home", PlaceKind.HOME, emptySet())
    private val hotel = Place("h1", "Hotel", PlaceKind.HOTEL, emptySet())

    @Test fun lastUsedThenTheSessionsKindThenTheDefault() {
        val list = listOf(home, gym, hotel)
        val G = dev.avijit.orbithealth.coach.engine.Where.GYM
        val H = dev.avijit.orbithealth.coach.engine.Where.HOME
        val O = dev.avijit.orbithealth.coach.engine.Where.OUTDOOR
        assertEquals("gym", defaultPlace(list, null, G, H).id) // a gym session at a fresh install: Gym first
        assertEquals("h1", defaultPlace(list, "h1", G, G).id)
        assertEquals("gym", defaultPlace(list, "gone", O, G).id)
        assertEquals("home", defaultPlace(list, null, O, O).id)
    }
}
