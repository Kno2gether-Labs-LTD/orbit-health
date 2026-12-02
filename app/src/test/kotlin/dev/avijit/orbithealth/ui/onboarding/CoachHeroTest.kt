package dev.avijit.orbithealth.ui.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.avijit.orbithealth.coach.platform.CoachSetupDefaults
import dev.avijit.orbithealth.content.Gender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Meet your coach": the coach figure in the Orbit ring, female by default. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class CoachHeroTest {
    @get:Rule val rule = createComposeRule()

    @Test fun femaleUnlessMaleWasChosen() {
        assertEquals(Gender.FEMALE, CoachHeroSpec.figure(null))
        assertEquals(Gender.FEMALE, CoachHeroSpec.figure(Gender.FEMALE))
        assertEquals(Gender.MALE, CoachHeroSpec.figure(Gender.MALE))
        assertTrue(CoachHeroSpec.inFront(90f) && !CoachHeroSpec.inFront(270f) && CoachHeroSpec.inFront(CoachHeroSpec.STATIC_DEG))
        assertEquals(12_000, CoachHeroSpec.LOOP_MS)
        assertTrue(CoachHeroSpec.behindBody(270f) && !CoachHeroSpec.behindBody(190f) && !CoachHeroSpec.behindBody(90f))
    }

    @Test fun theIntroShowsTheHeroWithItsCopy() {
        rule.setContent { MeetCoachIntro(CoachSetupDefaults.of(male = true), emptyList(), null, {}, {}) }
        // An unsaved setup's athlete (a guess from the profile) is not a choice: the female coach shows.
        rule.onNodeWithTag("coach_hero_female").assertExists()
        rule.onNodeWithContentDescription("Your Orbit coach").assertIsDisplayed()
        rule.onNodeWithText("Meet your coach").assertIsDisplayed()
        rule.onNodeWithText("Let's go").assertExists()
    }

    @Test fun aChosenMaleAthleteShowsTheMaleCoach() {
        rule.setContent { CoachHero(Gender.MALE) }
        rule.onNodeWithTag("coach_hero_male").assertExists()
        assertFalse(rule.onAllNodesWithTagCount("coach_hero_female"))
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String) =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
}
