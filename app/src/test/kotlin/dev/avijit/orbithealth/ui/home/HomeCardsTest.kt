package dev.avijit.orbithealth.ui.home

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.ui.theme.OrbitTheme
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class HomeCardsTest {
    @get:Rule val rule = createComposeRule()
    private val today = LocalDate.of(2026, 11, 20)

    @Test fun checkInIsOneTapAndThenSettles() {
        val picked = mutableListOf<Mood>()
        rule.setContent { OrbitTheme { CheckInCard("Sam", null, 0, today, onMood = { picked += it }) } }
        rule.onNodeWithText("How do you feel, ", substring = true).assertExists()
        rule.onNodeWithContentDescription("Feeling good").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(Mood.GOOD), picked)
    }

    @Test fun anAnsweredCheckInOffersChange() {
        rule.setContent { OrbitTheme { CheckInCard("Sam", Mood.BRIGHT, 3, today, onMood = {}) } }
        rule.onNodeWithText(CheckInCopy.response(Mood.BRIGHT, today)).assertExists()
        rule.onNodeWithText(CheckInCopy.milestone(3)!!).assertExists()
        rule.onNodeWithText("Change").assertExists()
    }

    @Test fun scaleCardShowsTheLatestWeightOrInvites() {
        var opened = 0
        val now = Instant.parse("2026-11-20T09:00:00Z")
        rule.setContent {
            OrbitTheme {
                ScaleCard(
                    HomeUiState(loaded = true, latestKg = 72.4, latestWeighAt = now.minusSeconds(2 * 86_400), scalePaired = true),
                    onWeight = { opened++ }, onWeighIn = {}, now = now,
                )
            }
        }
        rule.onNodeWithText("72.4", substring = true).assertExists()
        rule.onNodeWithText("Weighed 2 days ago").assertExists()
    }

    @Test fun ringInviteLeadsToPairing() {
        var added = 0
        rule.mainClock.autoAdvance = false // the night sky animates for ever
        rule.setContent { OrbitTheme { RingInviteCard(onAddRing = { added++ }) } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("Connect a ring").performClick()
        assertEquals(1, added)
    }

    @Test fun askOrbIsANamed48dpButton() {
        var asked = 0
        rule.setContent { OrbitTheme { AskOrbButton(onClick = { asked++ }) } }
        rule.onNodeWithContentDescription("Ask Orbit").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, asked)
    }
}
