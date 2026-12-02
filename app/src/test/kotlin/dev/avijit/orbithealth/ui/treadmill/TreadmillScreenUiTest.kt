package dev.avijit.orbithealth.ui.treadmill

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.CardioSegment
import dev.avijit.orbithealth.ftms.SessionTotals
import dev.avijit.orbithealth.ftms.Source
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.treadmill.MachineInfo
import dev.avijit.orbithealth.treadmill.PairedTreadmill
import dev.avijit.orbithealth.treadmill.Phase
import dev.avijit.orbithealth.treadmill.SafetyAlert
import dev.avijit.orbithealth.treadmill.Suggestion
import dev.avijit.orbithealth.treadmill.TreadmillMode
import dev.avijit.orbithealth.treadmill.TreadmillPrefs
import dev.avijit.orbithealth.treadmill.TreadmillSession
import dev.avijit.orbithealth.treadmill.TreadmillState
import dev.avijit.orbithealth.treadmill.TreadmillText
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.ui.coach.CareScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class TreadmillScreenUiTest {
    @get:Rule val rule = createComposeRule()

    private val machine = MachineInfo(SpeedRange(1.0, 6.0, 0.5))
    private val prefs = TreadmillPrefs(paired = PairedTreadmill("treadmill-1", "Sam's walking pad"))
    private val steady = CardioProgramme(
        "steady_walk_20", "Steady walk", "treadmill",
        listOf(CardioSegment(180, 2.5, "Warm-up"), CardioSegment(840, 4.0, "Steady"), CardioSegment(180, 2.5, "Cool-down")), 20,
    )
    private val walking = SessionTotals(600, Source.INTEGRATED, 410.0, Source.INTEGRATED, 620, Source.ESTIMATED, 30.0, Source.ESTIMATED, 20.0, 2.5, 2.5)

    private val calls = mutableListOf<String>()
    private val go = TreadmillActions(
        startDesk = { calls += "desk $it" }, startGuided = { calls += "guided ${it.id}" }, deskSpeed = { calls += "deskSpeed $it" },
        topSpeed = { calls += "top $it" }, faster = { calls += "faster" }, slower = { calls += "slower" },
        accept = { calls += "accept" }, stay = { calls += "stay" }, stop = { calls += "stop" }, keepWalking = { calls += "keep" },
        dismissAlert = { calls += "ok" }, pause = { calls += "pause" }, resume = { calls += "resume" },
    )

    private fun show(s: TreadmillState, hr: Int? = null) = rule.setContent { TreadmillContent(s, prefs, listOf(steady), hr, go, onBack = {}, care = CareScreen(CareStatus.OFF)) }

    @Test fun beforeASessionTheBeltStartsOnlyFromStartBelt() {
        show(TreadmillState(phase = Phase.READY, machine = machine))
        rule.onNodeWithText("Start belt · 2.0 km/h").performScrollTo().assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
        rule.onNodeWithText("Start belt · 2.0 km/h").performClick()
        assertEquals(listOf("desk 2.0"), calls)
        // A programme needs choosing, then its own Start belt with its first speed.
        rule.onNodeWithText("Steady walk").performScrollTo().performClick()
        rule.onNodeWithText("Start belt · 2.5 km/h").performScrollTo().performClick()
        assertEquals(listOf("desk 2.0", "guided steady_walk_20"), calls)
        assertEquals(0, rule.onAllNodesWithContentDescriptionCount("Stop the belt"))
    }

    @Test fun aRunningSessionShowsLabelledEstimatesHeartRateAndAStop() {
        show(TreadmillState(phase = Phase.RUNNING, mode = TreadmillMode.Desk(2.5), machine = machine, beltKmh = 2.5, targetKmh = 2.5, totals = walking), hr = 96)
        rule.onNodeWithText("10:00").assertIsDisplayed()
        rule.onNodeWithText("620 steps (est.)").assertIsDisplayed()
        rule.onNodeWithText("30 kcal (est.)").assertIsDisplayed()
        rule.onNodeWithText("96 bpm").assertIsDisplayed()
        rule.onNodeWithContentDescription("Stop the belt").assertIsDisplayed().performClick()
        rule.onNodeWithContentDescription("Faster").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Slower").performScrollTo().performClick()
        assertEquals(listOf("stop", "faster", "slower"), calls)
    }

    @Test fun aProgrammeCardWaitsForAcceptOrStay() {
        val s = TreadmillState(
            phase = Phase.RUNNING, mode = TreadmillMode.Guided(steady), machine = machine, beltKmh = 2.5, targetKmh = 2.5, totals = walking.copy(elapsedSec = 181),
            guided = TreadmillSession.progress(steady, 181, false), suggestion = Suggestion(1, 4.0, "Steady"),
        )
        show(s)
        rule.onNodeWithText("Next: 4.0 km/h · Steady").assertIsDisplayed()
        rule.onNodeWithText("Accept").performScrollTo().performClick()
        rule.onNodeWithText("Stay").performScrollTo().performClick()
        assertEquals(listOf("accept", "stay"), calls)
        rule.onNodeWithText("Part 2 of 3 · Steady · 13:59 left").assertIsDisplayed()
    }

    @Test fun theEndOfAProgrammeAsksStopTheBelt() {
        show(
            TreadmillState(
                phase = Phase.RUNNING, mode = TreadmillMode.Guided(steady), machine = machine, totals = walking.copy(elapsedSec = 1200),
                guided = TreadmillSession.progress(steady, 1200, true), askStop = true,
            ),
        )
        rule.onNodeWithText("Stop the belt?").assertIsDisplayed()
        rule.onNodeWithText("Keep walking").performScrollTo().performClick()
        // The card's Stop, beside the big Stop that is always pinned below.
        assertEquals(2, rule.onAllNodesWithText("Stop").fetchSemanticsNodes().size)
        rule.onAllNodesWithText("Stop")[0].performScrollTo().performClick()
        assertEquals(listOf("keep", "stop"), calls)
    }

    @Test fun theSafetyKeyCoversTheScreen() {
        show(TreadmillState(phase = Phase.ENDED, mode = TreadmillMode.Desk(2.0), machine = machine, alert = SafetyAlert.SafetyKey, totals = walking))
        rule.onNodeWithText("Safety key pulled").assertIsDisplayed()
        rule.onNodeWithText("OK").performClick()
        assertEquals(listOf("ok"), calls)
    }

    @Test fun aLostLinkShowsTheBanner() {
        show(TreadmillState(phase = Phase.RUNNING, mode = TreadmillMode.Desk(2.0), machine = machine, linkLost = true, reconnectAttempt = 2, totals = walking))
        rule.onNodeWithText(TreadmillText.LINK_LOST).assertIsDisplayed()
        rule.onNodeWithText("Reconnecting (2 of 3)… The app never restarts the belt by itself.").assertIsDisplayed()
    }

    @Test fun pausedOffersResumeAtTheChosenSpeed() {
        show(TreadmillState(phase = Phase.PAUSED, mode = TreadmillMode.Desk(2.0), machine = machine, resumeKmh = 2.0, totals = walking))
        rule.onNodeWithText("Resume · 2.0 km/h").performScrollTo().performClick()
        assertEquals(listOf("resume"), calls)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithContentDescriptionCount(d: String) =
        onAllNodes(androidx.compose.ui.test.hasContentDescription(d)).fetchSemanticsNodes().size

    @Test fun aMovingBeltWithoutASessionShowsStopAndNoStart() {
        show(TreadmillState(phase = Phase.READY, machine = machine, linkUp = true, beltKmh = 2.0))
        rule.onNodeWithText("The belt is moving (2.0 km/h)").assertIsDisplayed()
        rule.onNodeWithContentDescription("Stop the belt").assertIsDisplayed().performClick()
        rule.onNodeWithText("Start belt · 2.0 km/h").performScrollTo().performClick()
        assertEquals("Start is disabled while the belt moves", listOf("stop"), calls)
    }

    @Test fun theSafetyAlertKeepsStopWhileTheBeltRunsDown() {
        show(TreadmillState(phase = Phase.ENDED, machine = machine, linkUp = true, beltKmh = 1.5, alert = SafetyAlert.MachineError(15), totals = walking))
        rule.onNodeWithText("Treadmill is too hot").assertIsDisplayed()
        rule.onAllNodesWithContentDescriptionCount("Stop the belt").let { assertTrue(it >= 1) }
    }

    @Test fun resumeWaitsForTheBeltToStop() {
        show(TreadmillState(phase = Phase.PAUSED, mode = TreadmillMode.Desk(2.0), machine = machine, linkUp = true, beltKmh = 1.0, resumeKmh = 2.0, totals = walking))
        rule.onNodeWithText("Wait for the belt to stop, then Resume.").performScrollTo().assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Resume · 2.0 km/h").fetchSemanticsNodes().size)
    }

    @Test fun theTopSpeedStartsAtSixAndRaisesInSteps() {
        show(TreadmillState(phase = Phase.READY, machine = MachineInfo(SpeedRange(1.0, 12.0, 0.5))))
        rule.onNodeWithText("the starting limit · raise it when you're ready").performScrollTo().assertIsDisplayed()
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Faster"))[1].performScrollTo().performClick()
        assertEquals(listOf("top 6.5"), calls)
    }

    @Test fun theHubCardHidesForgetWhileTheBeltMayMove() {
        val state = androidx.compose.runtime.mutableStateOf(TreadmillState(phase = Phase.ENDED, mayBeMoving = true))
        rule.setContent {
            TreadmillHubCard(PairedTreadmill("treadmill-1", "Sam's walking pad"), state.value, onOpen = {}, onForget = { calls += "forget" }, onStop = { calls += "stop" })
        }
        assertEquals(0, rule.onAllNodesWithText("Forget").fetchSemanticsNodes().size)
        rule.onNodeWithText("Stop").performClick()
        assertEquals(listOf("stop"), calls)
        state.value = TreadmillState(phase = Phase.DISCONNECTED, stopLatched = true)
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithText("Forget").fetchSemanticsNodes().size)
        state.value = TreadmillState(phase = Phase.READY, linkUp = true)
        rule.waitForIdle()
        rule.onNodeWithText("Forget").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Stop").fetchSemanticsNodes().size)
    }

    @Test fun anUnreachableTreadmillSaysSoAndOffersTheConsoleClearWithAConfirmation() {
        var cleared = 0
        rule.setContent {
            TreadmillHubCard(PairedTreadmill("treadmill-1", "Sam's walking pad"), TreadmillState(phase = Phase.ENDED, mayBeMoving = true), onOpen = {}, onForget = {}, onClearStuck = { cleared++ })
        }
        rule.onNodeWithText("Treadmill not reachable — belt state unknown").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Connected", substring = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("I've stopped it at the console").performClick()
        rule.onNodeWithText("Only if the belt has stopped. Clear?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals("nothing without the confirmation", 0, cleared)
        rule.onNodeWithText("I've stopped it at the console").performClick()
        rule.onNodeWithText("Clear").performClick()
        assertEquals(1, cleared)
    }

    @Test fun theScreenOffersTheConsoleClearAndCountsHonestly() {
        val cleared = mutableListOf<Unit>()
        rule.setContent {
            TreadmillContent(
                TreadmillState(phase = Phase.ENDED, machine = machine, mayBeMoving = true, linkLost = true, reconnectAttempt = 5), prefs, emptyList(), null,
                TreadmillActions(clearStuck = { cleared += Unit }), onBack = {}, care = CareScreen(CareStatus.OFF),
            )
        }
        rule.onNodeWithText("Trying to reconnect… The app never restarts the belt by itself.").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("5 of 3", substring = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("I've stopped it at the console").performScrollTo().performClick()
        rule.onNodeWithText("Clear").performClick()
        assertEquals(1, cleared.size)
    }
}
