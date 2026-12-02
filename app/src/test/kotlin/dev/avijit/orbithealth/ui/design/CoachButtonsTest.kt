package dev.avijit.orbithealth.ui.design

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The coach buttons keep the older buttons' contract (busy text, disabled while busy) for the restyled screens. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class CoachButtonsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun primaryShowsBusyTextAndIgnoresTapsWhileBusy() {
        var taps = 0
        val busy = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                CoachPrimary("Continue", { taps++ }, busy = busy.value, busyText = "Saving…")
                CoachSecondary("Change", { taps += 10 })
                CoachTintCard(CoachColors.Mint) { Text("Saved") }
            }
        }
        rule.onNodeWithText("Continue").performClick()
        rule.onNodeWithText("Change").performClick()
        assertEquals(11, taps)
        busy.value = true
        rule.waitForIdle()
        rule.onNode(hasClickAction() and hasText("Saving…", substring = true), useUnmergedTree = false).assertIsNotEnabled()
        rule.onNodeWithText("Saved").assertExists()
    }
}
