package dev.avijit.orbithealth.ui.nav

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import dev.avijit.orbithealth.ui.components.OrbitBottomBar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(qualifiers = "w390dp-h844dp-xxhdpi")
@RunWith(RobolectricTestRunner::class)
class YouBackStackTest {
    @get:Rule val rule = createComposeRule()

    @Test fun screensUnderYouKeepYouSelectedAndTheActiveTabStillAnswers() {
        assertEquals(Routes.YOU, Routes.barTabOf(Routes.SLEEP))
        assertEquals(Routes.YOU, Routes.barTabOf(Routes.ME))
        val taps = mutableListOf<String>()
        rule.setContent { OrbitBottomBar(Routes.barTabOf(Routes.SLEEP), onSelect = { taps += it }) }
        // On Sleep (under You), tapping You asks the host to pop back to You's root.
        rule.onNode(hasText("You") and isSelectable()).performClick()
        rule.onNode(hasText("Plan") and isSelectable()).performClick()
        assertEquals(listOf(Routes.YOU, Routes.PLAN), taps)
    }
}
