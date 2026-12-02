package dev.avijit.orbithealth.ui.devices

import dev.avijit.orbithealth.bleprofiles.SensorKind
import dev.avijit.orbithealth.sensors.FoundSensor
import dev.avijit.orbithealth.sensors.PairedSensor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Standard strap and cuff pairing in the Devices hub (synthetic devices). */
@OptIn(ExperimentalCoroutinesApi::class)
class SensorsViewModelTest {
    private class Fake : SensorDeps {
        val store = MutableStateFlow<List<PairedSensor>>(emptyList())
        val adverts = MutableSharedFlow<FoundSensor>()
        var cuffResult: () -> Int = { 0 }
        override val paired: Flow<List<PairedSensor>> = store
        override fun kindOf(familyId: String) = when (familyId) { "ble_hrs" -> SensorKind.HEART_RATE; "ble_bps" -> SensorKind.BLOOD_PRESSURE; else -> null }
        override fun scan(): Flow<FoundSensor> = adverts
        override suspend fun pair(found: FoundSensor) {
            store.value = store.value.filterNot { kindOf(it.familyId) == found.kind } + PairedSensor(found.familyId, found.address, found.name)
        }
        override suspend fun unpair(address: String) { store.value = store.value.filterNot { it.address == address } }
        override suspend fun readCuff(): Int = cuffResult()
    }

    private val strap = FoundSensor("Polar H10", "AA:00:00:00:00:01", -60, "ble_hrs", SensorKind.HEART_RATE)
    private val farStrap = FoundSensor("Strap B", "AA:00:00:00:00:02", -85, "ble_hrs", SensorKind.HEART_RATE)
    private val cuff = FoundSensor("BP cuff", "AA:00:00:00:00:03", -55, "ble_bps", SensorKind.BLOOD_PRESSURE)

    private fun TestScope.vm(fake: Fake) = SensorsViewModel(fake, backgroundScope, scanMs = 5_000)

    @Test fun aScanListsOnlyThatKindStrongestFirstThenPairs() = runTest {
        val fake = Fake()
        val vm = vm(fake)
        runCurrent()
        vm.scan(SensorKind.HEART_RATE)
        runCurrent()
        assertEquals(SensorKind.HEART_RATE, vm.state.value.scanning)
        fake.adverts.emit(farStrap)
        fake.adverts.emit(cuff) // another kind: ignored
        fake.adverts.emit(strap)
        fake.adverts.emit(strap) // seen twice: listed once
        runCurrent()
        assertEquals(listOf(strap, farStrap), vm.state.value.found)
        vm.pair(strap)
        runCurrent()
        assertNull(vm.state.value.scanning)
        assertEquals(PairedSensorUi(SensorKind.HEART_RATE, "Polar H10", strap.address), vm.state.value.pairedOf(SensorKind.HEART_RATE))
        assertFalse(vm.state.value.cuffPaired)
        vm.unpair(strap.address)
        runCurrent()
        assertTrue(vm.state.value.paired.isEmpty())
    }

    @Test fun aScanThatFindsNothingEndsAndSaysSo() = runTest {
        val vm = vm(Fake())
        runCurrent()
        vm.scan(SensorKind.BLOOD_PRESSURE)
        advanceTimeBy(5_001)
        runCurrent()
        assertNull(vm.state.value.scanning)
        assertTrue(vm.state.value.nothingFound)
    }

    @Test fun aPairedCuffShowsAndReadingsAreCounted() = runTest {
        val fake = Fake()
        fake.store.value = listOf(PairedSensor("ble_bps", cuff.address, cuff.name))
        val vm = vm(fake)
        runCurrent()
        assertTrue(vm.state.value.cuffPaired)
        fake.cuffResult = { 2 }
        vm.readCuff()
        runCurrent()
        assertFalse(vm.state.value.readingCuff)
        assertEquals("2 readings saved.", vm.state.value.message)
        fake.cuffResult = { error("gatt 133") }
        vm.readCuff()
        runCurrent()
        assertEquals("Couldn't reach the cuff. Keep it close and switched on.", vm.state.value.message)
    }
}
