package dev.avijit.orbithealth.ui.healthconnect

import dev.avijit.orbithealth.healthconnect.HcAvailability
import dev.avijit.orbithealth.healthconnect.HcPrefs
import dev.avijit.orbithealth.healthconnect.HcType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HealthConnectViewModelTest {
    private inner class Fake(var availability: HcAvailability = HcAvailability.AVAILABLE) {
        val prefs = MutableStateFlow(HcPrefs())
        var granted = setOf<String>()
        var exports = 0
        fun deps() = HealthConnectDeps(
            availability = { availability }, granted = { granted }, prefs = prefs,
            setEnabled = { t -> prefs.update { it.copy(enabled = t) } }, exportNow = { exports++ },
            permissionOf = { "perm.${it.key}" },
        )
    }

    private fun TestScope.vm(f: Fake) = HealthConnectViewModel(f.deps(), backgroundScope).also { runCurrent() }

    @Test fun turningOnAsksForJustThatPermission() = runTest {
        val f = Fake()
        val vm = vm(f)
        assertEquals(setOf("perm.weight"), vm.toggle(HcType.WEIGHT, true))
        runCurrent()
        assertTrue("nothing on until Health Connect answers", vm.state.value.on.isEmpty())
        vm.onPermissionResult(setOf(HcType.WEIGHT), setOf("perm.weight")); runCurrent()
        assertEquals(setOf(HcType.WEIGHT), vm.state.value.on)
        // Already granted: on at once, no request.
        f.granted = setOf("perm.weight", "perm.sleep")
        vm.refresh(); runCurrent()
        assertTrue(vm.toggle(HcType.SLEEP, true).isEmpty()); runCurrent()
        assertEquals(setOf(HcType.WEIGHT, HcType.SLEEP), vm.state.value.on)
        vm.toggle(HcType.WEIGHT, false); runCurrent()
        assertEquals(setOf(HcType.SLEEP), vm.state.value.on)
    }

    @Test fun aDeniedPermissionLeavesTheSwitchOff() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.toggle(HcType.NUTRITION, true)
        vm.onPermissionResult(setOf(HcType.NUTRITION), emptySet()); runCurrent()
        assertTrue(vm.state.value.on.isEmpty())
        assertTrue(f.prefs.value.enabled.isEmpty())
    }

    @Test fun setupAsksForSeveralAndRevokedOnesAreShown() = runTest {
        val f = Fake()
        f.granted = setOf("perm.weight")
        val vm = vm(f)
        assertEquals(setOf("perm.body_fat", "perm.nutrition"), vm.missing(HcType.RECOMMENDED))
        vm.onPermissionResult(HcType.RECOMMENDED, setOf("perm.body_fat")); runCurrent()
        assertEquals(setOf(HcType.WEIGHT, HcType.BODY_FAT), vm.state.value.on)
        // The user removes weight in Health Connect's own settings.
        f.granted = setOf("perm.body_fat")
        vm.refresh(); runCurrent()
        assertEquals(setOf(HcType.WEIGHT), vm.state.value.revoked)
    }

    @Test fun missingHealthConnectIsReportedNotCrashed() = runTest {
        val f = Fake(HcAvailability.NEEDS_INSTALL)
        f.granted = setOf("perm.weight")
        val vm = vm(f)
        assertEquals(HcAvailability.NEEDS_INSTALL, vm.state.value.availability)
        assertTrue(vm.state.value.on.isEmpty())
        vm.exportNow(); runCurrent()
        assertEquals(1, f.exports)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HealthConnectReadSwitchesTest {
    @Test fun readSwitchesAskForTheReadPermissionJustInTimeAndReadAtOnce() = runTest {
        val readPrefs = MutableStateFlow(dev.avijit.orbithealth.healthconnect.HcReadPrefs())
        var granted = setOf<String>()
        var reads = 0
        val deps = HealthConnectDeps(
            availability = { HcAvailability.AVAILABLE }, granted = { granted }, prefs = MutableStateFlow(HcPrefs()),
            setEnabled = {}, exportNow = {}, permissionOf = { "perm.${it.key}" },
            readPrefs = readPrefs, setReadEnabled = { t -> readPrefs.update { it.copy(enabled = t) } }, readNow = { reads++ },
            readPermissionOf = { "read.${it.key}" },
        )
        val vm = HealthConnectViewModel(deps, backgroundScope).also { runCurrent() }
        val steps = dev.avijit.orbithealth.healthconnect.HcReadType.STEPS
        assertEquals(setOf("read.steps"), vm.toggleRead(steps, true))
        runCurrent()
        assertTrue(vm.state.value.readOn.isEmpty())
        vm.onReadPermissionResult(setOf(steps), setOf("read.steps")); runCurrent()
        assertEquals(setOf(steps), vm.state.value.readOn)
        assertEquals(1, reads)
        // Denied: stays off.
        val hr = dev.avijit.orbithealth.healthconnect.HcReadType.HEART_RATE
        vm.toggleRead(hr, true)
        vm.onReadPermissionResult(setOf(hr), emptySet()); runCurrent()
        assertEquals(setOf(steps), vm.state.value.readOn)
        // Off again.
        vm.toggleRead(steps, false); runCurrent()
        assertTrue(vm.state.value.readOn.isEmpty())
        granted = emptySet()
    }
}
