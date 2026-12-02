package dev.avijit.orbithealth.ui.design

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The fixed safety note and the Not feeling right? sheet (Task A2). */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class SafetyNoteTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theNoteReadsTheFixedWords() {
        rule.setContent { SuggestionNote() }
        rule.onNodeWithText("Suggestion only · not medical advice").assertExists()
        rule.onNodeWithText("Not feeling right?").assertExists()
    }

    @Test fun eachChoiceDoesItsThing() {
        val calls = mutableListOf<String>()
        rule.setContent {
            NotFeelingRightContent("999", onStop = { calls += "stop" }, onTell = { calls += "tell" }, onDial = { calls += "dial:$it" })
        }
        rule.onNodeWithText("Stop for today").performClick()
        rule.onNodeWithText("Tell your coach").performClick()
        rule.onNodeWithText("See a professional").performClick()
        rule.onNodeWithText(SafetyCopy.professional("999")).assertExists()
        rule.onNodeWithText("Call 999").performClick()
        assertEquals(listOf("stop", "tell", "dial:999"), calls)
    }

    @Test fun theEmergencyNumberFollowsTheCountry() {
        assertEquals("999", SafetyCopy.emergencyNumber("GB"))
        assertEquals("911", SafetyCopy.emergencyNumber("us"))
        assertEquals("911", SafetyCopy.emergencyNumber("CA"))
        assertEquals("112", SafetyCopy.emergencyNumber("DE"))
        assertEquals("112", SafetyCopy.emergencyNumber(null))
    }
}
