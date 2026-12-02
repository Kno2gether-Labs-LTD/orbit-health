package dev.avijit.orbithealth.sync

import android.content.Intent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootReceiverTest {
    private val boot = Intent.ACTION_BOOT_COMPLETED
    private val replaced = Intent.ACTION_MY_PACKAGE_REPLACED

    @Test fun startsAfterBootWhenPairedAndGranted() {
        assertTrue(BootReceiver.shouldStartSync(boot, paired = true, bluetoothGranted = true))
        assertTrue(BootReceiver.shouldStartSync(replaced, paired = true, bluetoothGranted = true))
    }

    @Test fun doesNotStartWithoutPairedRing() {
        assertFalse(BootReceiver.shouldStartSync(boot, paired = false, bluetoothGranted = true))
    }

    @Test fun doesNotStartWithoutBluetoothConnect() {
        assertFalse(BootReceiver.shouldStartSync(boot, paired = true, bluetoothGranted = false))
    }

    @Test fun ignoresOtherActions() {
        assertFalse(BootReceiver.shouldStartSync(Intent.ACTION_SCREEN_ON, paired = true, bluetoothGranted = true))
        assertFalse(BootReceiver.shouldStartSync(null, paired = true, bluetoothGranted = true))
    }

    @Test fun batteryAlarmsAreReArmedAfterARebootAnUpdateOrAClockChange() {
        for (a in listOf(boot, replaced, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) assertTrue(a, BootReceiver.shouldRearmBattery(a))
        assertFalse(BootReceiver.shouldRearmBattery(Intent.ACTION_SCREEN_ON))
        assertFalse(BootReceiver.shouldRearmBattery(null))
    }

    /** Minor 1: the 0.9 work (coach reminders, mode alarms, sync) runs first, then each 0.10 re-arm on its own. */
    @Test fun theOldWorkRunsFirstThenEachReArm() = runBlocking {
        val ran = mutableListOf<String>()
        val logs = mutableListOf<String>()
        BootReceiver.restart(
            old = { ran += "0.9" },
            rearms = listOf({ ran += "cycle" }, { ran += "partner" }, { ran += "battery" }),
            log = { logs += it },
        )
        assertEquals(listOf("0.9", "cycle", "partner", "battery"), ran)
        assertEquals(emptyList<String>(), logs)
    }

    @Test fun aFailedReArmLogsOnlyItsClassNameAndTheOthersStillRun() = runBlocking {
        val ran = mutableListOf<String>()
        val logs = mutableListOf<String>()
        BootReceiver.restart(
            old = { ran += "0.9" },
            rearms = listOf({ throw IllegalStateException("made-up private detail") }, { ran += "partner" }, { error("another detail") }),
            log = { logs += it },
        )
        assertEquals(listOf("0.9", "partner"), ran)
        assertEquals(2, logs.size)
        assertTrue(logs.all { it.endsWith("IllegalStateException") && "detail" !in it })
    }

    @Test fun theReArmsStillRunIfTheOldWorkFails() = runBlocking {
        val ran = mutableListOf<String>()
        BootReceiver.restart(old = { error("no settings") }, rearms = listOf({ ran += "cycle" }, { ran += "partner" }, { ran += "battery" }), log = {})
        assertEquals(listOf("cycle", "partner", "battery"), ran)
    }
}
