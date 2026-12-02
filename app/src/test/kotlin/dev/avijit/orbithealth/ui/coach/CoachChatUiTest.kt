package dev.avijit.orbithealth.ui.coach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.avijit.orbithealth.coach.engine.AddRestDay
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.StoredProposal
import dev.avijit.orbithealth.ui.ask.AskConnection
import dev.avijit.orbithealth.ui.ask.AskUiState
import dev.avijit.orbithealth.ui.orb.OrbState
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class CoachChatUiTest {
    @get:Rule val rule = createComposeRule()

    private fun applied(id: String) = StoredProposal(id, AddRestDay(id, "Rest on $id", LocalDate.of(2026, 11, 25)), false, ProposalStatus.APPLIED, Instant.EPOCH, "engine")

    @Test fun unpairedKeepsTheTextAndOffersServerSetup() {
        val sent = mutableListOf<String>()
        var setup = 0
        rule.setContent {
            CoachChatContent(AskUiState(AskConnection.NOT_PAIRED), CoachSideState(), MicUi(false), OrbState.IDLE, null, { sent += it }, {}, {}, {}, {}, {}, null, { setup++ })
        }
        rule.onNodeWithContentDescription("Message Orbit").performTextInput("How am I doing?")
        assertEquals(0, rule.onAllNodesWithText("Send").fetchSemanticsNodes().size + rule.onAllNodesWithContentDescription("Send").size())
        rule.onNodeWithText("How am I doing?").assertIsDisplayed()
        rule.onNodeWithText("Set up your server").performClick()
        assertEquals(1, setup)
        assertTrue(sent.isEmpty())
    }

    @Test fun undoShowsOnlyWhereTheStoreAllowsIt() {
        val undone = mutableListOf<String>()
        rule.setContent {
            CoachChatContent(
                AskUiState(AskConnection.PAIRED), CoachSideState(recent = listOf(applied("a"), applied("b")), undoable = setOf("b")),
                MicUi(false), OrbState.IDLE, null, {}, {}, {}, {}, { undone += it }, {}, null, {},
            )
        }
        assertEquals(1, rule.onAllNodesWithText("Undo").fetchSemanticsNodes().size)
        rule.onNodeWithText("Undo").performClick()
        assertEquals(listOf("b"), undone)
    }

    @Test fun storeFailuresBecomePlainWords() {
        assertEquals("A later change came after this one, so it can't be undone on its own.", friendlyProblem("undo", IllegalStateException("The programme has changed since: undo the later change first")))
        assertEquals("That change can't be undone now.", friendlyProblem("undo", IllegalStateException("x")))
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.size() = fetchSemanticsNodes().size
private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithContentDescription(d: String) =
    onAllNodes(androidx.compose.ui.test.hasContentDescription(d))
