package dev.avijit.orbithealth.ui.devices

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.avijit.orbithealth.bleprofiles.SensorKind
import dev.avijit.orbithealth.sensors.FoundSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class DevicesHubUiTest {
    @get:Rule val rule = createComposeRule()

    private val links = DevicesLinks({}, {}, {}, {}, {}, {}, {})

    @Test fun strapAndCuffCanBeAddedAndAPairedCuffOffersBloodPressure() {
        val scanned = mutableListOf<SensorKind>()
        var opened = 0
        val state_ = androidx.compose.runtime.mutableStateOf(SensorsUi())
        rule.setContent {
            DevicesHubContent(
                DevicesFacts(), links, onBack = {}, sensors = state_.value,
                sensorGo = SensorLinks({ scanned += it }, {}, {}, {}, {}, { opened++ }),
            )
        }
        rule.onNodeWithText("Heart-rate strap").performScrollTo().performClick()
        rule.onNodeWithText("Blood-pressure cuff").performScrollTo().performClick()
        assertEquals(listOf(SensorKind.HEART_RATE, SensorKind.BLOOD_PRESSURE), scanned)
        assertEquals(0, rule.onAllNodesWithText("Blood pressure").fetchSemanticsNodes().size)

        state_.value = SensorsUi(paired = listOf(PairedSensorUi(SensorKind.BLOOD_PRESSURE, "BP cuff", "AA:00:00:00:00:03")))
        rule.waitForIdle()
        rule.onNodeWithText("BP cuff").assertIsDisplayed()
        rule.onNodeWithText("Take a reading").assertIsDisplayed()
        rule.onNodeWithText("Your cuff's readings over time").performScrollTo().performClick()
        assertEquals(1, opened)
        // A paired cuff is not offered again.
        assertEquals(0, rule.onAllNodesWithText("Blood-pressure cuff").fetchSemanticsNodes().size)
    }

    @Test fun aScanShowsWhatItFoundToPair() {
        val paired = mutableListOf<FoundSensor>()
        val strap = FoundSensor("Polar H10", "AA:00:00:00:00:01", -60, "ble_hrs", SensorKind.HEART_RATE)
        rule.setContent {
            DevicesHubContent(
                DevicesFacts(), links, onBack = {}, sensors = SensorsUi(scanning = SensorKind.HEART_RATE, found = listOf(strap)),
                sensorGo = SensorLinks({}, {}, { paired += it }, {}, {}, {}), scanKind = SensorKind.HEART_RATE,
            )
        }
        rule.onNodeWithText("Polar H10").assertIsDisplayed()
        rule.onNodeWithText("Pair").performClick()
        assertEquals(listOf(strap), paired)
    }

    @Test fun theTreadmillTileScansAndItsCardShowsInTheHub() {
        var scans = 0
        val paired = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            DevicesHubContent(
                DevicesFacts(), links, onBack = {},
                treadmill = if (paired.value) ({ androidx.compose.material3.Text("Sam's walking pad") }) else null,
                addTreadmill = if (paired.value) null else ({ scans++ }),
            )
        }
        rule.onNodeWithText("Walking pads and FTMS treadmills").performScrollTo().performClick()
        assertEquals(1, scans)
        paired.value = true
        rule.waitForIdle()
        rule.onNodeWithText("Sam's walking pad").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Walking pads and FTMS treadmills").fetchSemanticsNodes().size)
    }

    @Test fun anUnlinkedRingShowsWhenItWasLastSeenNotALevel() {
        val now = java.time.Instant.parse("2026-11-30T10:00:00Z")
        val seen = now.minusSeconds(3 * 3600)
        rule.setContent {
            DevicesHubContent(
                DevicesFacts(
                    ringPaired = true, ringName = "TK5 A1B2",
                    ringBattery = dev.avijit.orbithealth.coach.RingBatteryStatus.battery(20, seen, linked = false, now = now),
                    ringStatus = dev.avijit.orbithealth.coach.RingBatteryStatus.connection(
                        dev.avijit.orbithealth.sync.SyncState.Failed("connect: timeout"), false, seen, now,
                    ),
                ),
                links, onBack = {},
            )
        }
        rule.onNodeWithText("Not connected · last synced 3 hr ago").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Connected").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText("20%").fetchSemanticsNodes().size)
        // TalkBack hears the same words the screen shows, after the tile's label.
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Battery, last seen 20% · 3 hr ago")).assertIsDisplayed()
        // The battery line says what the alerts really do (made-up facts default to the ring's own app installed).
        rule.onNodeWithText(DevicesCopy.batteryLine(alertsOn = true, lowAt = 25, mode = dev.avijit.orbithealth.sync.SyncMode.COEXISTENCE)).performScrollTo().assertIsDisplayed()
    }

    @Test fun aLinkedRingWithAFreshReadingShowsItsLevel() {
        val now = java.time.Instant.parse("2026-11-30T10:00:00Z")
        rule.setContent {
            DevicesHubContent(
                DevicesFacts(
                    ringPaired = true,
                    ringBattery = dev.avijit.orbithealth.coach.RingBatteryStatus.battery(64, now.minusSeconds(59 * 60), linked = true, now = now),
                    ringStatus = "Connected · synced just now",
                ),
                links, onBack = {},
            )
        }
        rule.onNodeWithText("Connected · synced just now").assertIsDisplayed()
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Battery 64 percent")).assertIsDisplayed()
    }

    @Test fun theBatteryLineSaysWhatTheBedtimeCheckDoes() {
        val exclusive = dev.avijit.orbithealth.sync.SyncMode.EXCLUSIVE
        val coexistence = dev.avijit.orbithealth.sync.SyncMode.COEXISTENCE
        val on = DevicesCopy.batteryLine(alertsOn = true, lowAt = 25, mode = exclusive)
        assertTrue(on, on.contains("90 minutes before bedtime"))
        assertTrue(on, on.contains("40% or less"))
        assertTrue(on, on.contains("reaches 25%"))
        assertTrue(on, on.contains("stops connecting for half an hour"))
        assertTrue(DevicesCopy.batteryLine(true, 50, exclusive).contains("50% or less"))
        assertTrue(DevicesCopy.batteryLine(alertsOn = false, lowAt = 25, mode = exclusive).startsWith("Battery alerts are off"))
        // With the ring's own app installed the flat-ring alert is off, so it is never promised (Important 3).
        val shared = DevicesCopy.batteryLine(alertsOn = true, lowAt = 25, mode = coexistence)
        assertTrue(shared, shared.contains("90 minutes before bedtime") && shared.contains("reaches 25%"))
        assertFalse(shared, shared.contains("stops connecting"))
        assertTrue(shared, shared.contains("ring's own app"))
    }

    @Test fun notConnectedIsNeverDrawnInTheSuccessColour() {
        assertEquals(dev.avijit.orbithealth.ui.design.CoachColors.MintText, ringStatusColor(linked = true))
        assertNotEquals(dev.avijit.orbithealth.ui.design.CoachColors.MintText, ringStatusColor(linked = false))
    }
}
