package dev.avijit.orbithealth.ui.treadmill

import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.treadmill.FoundTreadmill
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TreadmillPairViewModelTest {
    private class Deps : TreadmillPairDeps {
        val adverts = MutableSharedFlow<FoundTreadmill>(extraBufferCapacity = 8)
        val paired = mutableListOf<FoundTreadmill>()
        val added = mutableListOf<String>()
        override fun scan(): Flow<FoundTreadmill> = adverts
        override suspend fun pair(found: FoundTreadmill) { paired += found }
        override val places = MutableStateFlow(
            listOf(Place("home", "Home", PlaceKind.HOME, setOf("mat")), Place("gym", "Gym", PlaceKind.GYM, setOf("treadmill", "barbell"))),
        )
        override suspend fun addToPlace(placeId: String) { added += placeId }
    }

    private val pad = FoundTreadmill("Sam's walking pad", "treadmill-1", -55)
    private val far = FoundTreadmill("Gym treadmill", "treadmill-2", -85)

    @Test fun scanListsMachinesByNameStrongestFirst() = runTest {
        val d = Deps()
        val vm = TreadmillPairViewModel(d, backgroundScope)
        vm.scan(); runCurrent()
        d.adverts.tryEmit(far); d.adverts.tryEmit(pad); d.adverts.tryEmit(pad.copy(rssi = -50)); runCurrent()
        val s = vm.state.value
        assertTrue(s.scanning && s.open)
        assertEquals(listOf("Sam's walking pad", "Gym treadmill"), s.found.map { it.name })
        advanceTimeBy(TreadmillPairViewModel.SCAN_MS + 1); runCurrent()
        assertFalse(vm.state.value.scanning)
        assertFalse(vm.state.value.nothingFound)
    }

    @Test fun nothingFound() = runTest {
        val vm = TreadmillPairViewModel(Deps(), backgroundScope)
        vm.scan(); runCurrent()
        advanceTimeBy(TreadmillPairViewModel.SCAN_MS + 1); runCurrent()
        assertTrue(vm.state.value.nothingFound)
    }

    @Test fun pairingRemembersItThenOffersOnlyPlacesWithoutATreadmill() = runTest {
        val d = Deps()
        val vm = TreadmillPairViewModel(d, backgroundScope)
        vm.scan(); runCurrent()
        d.adverts.tryEmit(pad); runCurrent()
        vm.pair(pad); runCurrent()
        assertEquals(listOf(pad), d.paired)
        val s = vm.state.value
        assertFalse(s.open)
        assertEquals(listOf("home"), s.offerPlaces.map { it.id })
        vm.addToPlace(s.offerPlaces.single()); runCurrent()
        assertEquals(listOf("home"), d.added)
        assertTrue(vm.state.value.offerPlaces.isEmpty())
        assertEquals("Added the treadmill to Home.", vm.state.value.message)
    }

    @Test fun notNowAddsNothing() = runTest {
        val d = Deps()
        val vm = TreadmillPairViewModel(d, backgroundScope)
        vm.pair(pad); runCurrent()
        vm.skipPlace()
        assertTrue(vm.state.value.offerPlaces.isEmpty())
        assertTrue(d.added.isEmpty())
    }
}
