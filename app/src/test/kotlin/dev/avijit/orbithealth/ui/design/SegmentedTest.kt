package dev.avijit.orbithealth.ui.design

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The selected pill fills its segment (less the inset), not just the label. */
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class SegmentedTest {
    @get:Rule val rule = createComposeRule()

    private fun near(expected: Dp, actual: Dp, what: String) =
        assertTrue("$what: expected $expected, was $actual", kotlin.math.abs(expected.value - actual.value) <= 0.5f)

    @Test fun indicatorFillsTheSelectedSegmentAndSlides() {
        rule.setContent {
            var tab by remember { mutableIntStateOf(0) }
            Segmented(listOf("Workouts", "Meals"), tab, { tab = it }, Modifier.fillMaxWidth())
        }
        val seg0 = rule.onNodeWithTag("segmented-segment-0", useUnmergedTree = true).getBoundsInRoot()
        val seg1 = rule.onNodeWithTag("segmented-segment-1", useUnmergedTree = true).getBoundsInRoot()
        val segmentWidth = (seg0.right - seg0.left) + SegmentedInset * 2 // segment boxes carry the inset as padding
        near(segmentWidth, (seg1.right - seg1.left) + SegmentedInset * 2, "equal segments")
        near(390.dp / 2, segmentWidth, "half the track")

        var ind = rule.onNodeWithTag("segmented-indicator", useUnmergedTree = true).getBoundsInRoot()
        near(segmentWidth - SegmentedInset * 2, ind.right - ind.left, "indicator width")
        near(44.dp - SegmentedInset * 2, ind.bottom - ind.top, "indicator height")
        near(seg0.left, ind.left, "indicator under segment 0")

        rule.onNodeWithText("Meals").performClick()
        rule.waitForIdle()
        ind = rule.onNodeWithTag("segmented-indicator", useUnmergedTree = true).getBoundsInRoot()
        near(seg1.left, ind.left, "indicator slid under segment 1")
        near(segmentWidth - SegmentedInset * 2, ind.right - ind.left, "indicator width after slide")
    }

    @Test fun threeOrMoreOptionsShareTheWidth() {
        rule.setContent { Segmented(listOf("20 min", "30 min", "45 min", "60 min"), 2, {}, Modifier.fillMaxWidth()) }
        val ind = rule.onNodeWithTag("segmented-indicator", useUnmergedTree = true).getBoundsInRoot()
        val seg = rule.onNodeWithTag("segmented-segment-2", useUnmergedTree = true).getBoundsInRoot()
        near(390.dp / 4 - SegmentedInset * 2, ind.right - ind.left, "quarter-width indicator")
        near(seg.left, ind.left, "indicator under segment 2")
        assertEquals(seg.top, ind.top)
    }
}
