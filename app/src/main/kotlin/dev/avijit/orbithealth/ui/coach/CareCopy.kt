package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.allowedInCare
import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.LinkRow

/**
 * Protection, for screens that show before it's been read. Until then ([LOADING]) they work as PAUSED, but show no badge
 * or message, because everyone sees this at start-up.
 */
data class CareScreen(val status: CareStatus, val read: Boolean = true) {
    companion object {
        val LOADING = CareScreen(CareStatus.PAUSED, read = false)
    }
}

/**
 * Fixed words for training during protection. They also show after a pregnancy ends, and other people may see them, so
 * none mention pregnancy. [CareStatus.PAUSED] also covers protection that can't be read, so its text has to make sense
 * to anyone.
 */
object CareCopy {
    const val PAUSED_TITLE = "Training isn't available right now"
    const val PAUSED = "Your sessions will show here when training is available. Nothing has changed in your saved plan."
    const val REST_DAY = "Rest day: there are no exercises to do in this session."
    const val NOT_AVAILABLE = "Not available right now"
    const val NO_PLAN_CHANGES = "Changes to your plan aren't available right now."

    const val OPTIONS = "See your options"

    /** Shown with every session while protection is on. */
    val ADVICE: String = Guidance.exercise.joinToString(" ")

    /** The library's badge for an exercise, or null for none. */
    fun badge(exerciseId: String, care: CareScreen): String? =
        NOT_AVAILABLE.takeIf { care.read && care.status != CareStatus.OFF && !allowedInCare(exerciseId) }
}

/** The fixed exercise advice. Shows nothing unless protection is on and exercise is confirmed. */
@Composable
fun CareAdvice(care: CareStatus?, modifier: Modifier = Modifier) {
    if (care == CareStatus.ON) CoachCard(modifier, radius = 18.dp, padding = 14.dp, color = CoachColors.Row) { Text(CareCopy.ADVICE, style = CoachType.Small) }
}

/** Opens the page with the exercise confirmation. Null unless protection is known to be on and exercise isn't confirmed. */
val LocalCareLink = androidx.compose.runtime.compositionLocalOf<(() -> Unit)?> { null }

fun careLink(known: dev.avijit.orbithealth.cycle.CareState?, open: () -> Unit): (() -> Unit)? =
    open.takeIf { known != null && known.careMode && !known.exerciseCleared }

/** Shown instead of a plan while training is paused. */
@Composable
fun CarePausedCard(modifier: Modifier = Modifier) {
    CoachCard(modifier) {
        Text(CareCopy.PAUSED_TITLE, style = CoachType.H2, modifier = Modifier.semantics { heading() })
        Text(CareCopy.PAUSED, style = CoachType.Small, modifier = Modifier.padding(top = 6.dp))
        LocalCareLink.current?.let { open -> LinkRow(CareCopy.OPTIONS, null, open) }
    }
}
