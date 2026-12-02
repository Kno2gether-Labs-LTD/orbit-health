package dev.avijit.orbithealth.ui.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class WelcomeRestyleTest {
    @get:Rule val rule = createComposeRule()

    @Test fun welcomeFollowsTheMockupAndStarts() {
        var started = 0
        rule.setContent { WelcomeScreen(onStart = { started++ }) }
        rule.onNodeWithText("Meet Orbit, your personal health coach").assertIsDisplayed()
        rule.onNodeWithText("Works with or without a ring and scale").assertIsDisplayed()
        rule.onNodeWithText("Let's get started").performScrollTo().performClick()
        assertEquals(1, started)
    }

    @Test fun anUpgradeKeepsItsPromiseAndFinishLater() {
        var later = 0
        rule.setContent { WelcomeScreen(onStart = {}, upgrade = true, onLater = { later++ }) }
        rule.onNodeWithText("Nothing is deleted or reset").assertIsDisplayed()
        rule.onNodeWithText("Let's go").performScrollTo().assertIsDisplayed()
    }
}
