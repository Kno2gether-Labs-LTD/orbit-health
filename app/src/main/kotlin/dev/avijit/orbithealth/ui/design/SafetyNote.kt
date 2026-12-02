package dev.avijit.orbithealth.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * The fixed safety note on every AI suggestion (spec goal 4). It is built into the components (proposal cards, meal
 * ideas, chat answers, plan-change banners, the Plan screen), never into prompts.
 */
object SafetyCopy {
    const val NOTE = "Suggestion only · not medical advice"
    const val LINK = "Not feeling right?"
    const val SHEET_TITLE = "Not feeling right?"
    const val SHEET_LEAD = "Listen to your body. Nothing in your plan is worth pushing through pain, dizziness or feeling ill."
    const val STOP = "Stop for today"
    const val STOP_DETAIL = "Today's plan is paused and nothing counts as missed."
    const val TELL = "Tell your coach"
    const val TELL_DETAIL = "Say what's going on and your coach will adjust."
    const val PRO = "See a professional"
    const val PRO_DETAIL = "Talk to a doctor or pharmacist."
    const val TELL_LINE = "I'm not feeling right today."
    const val STOPPED = "Rest today. Nothing counts as missed."
    /** GP and urgent-care guidance: never a diagnosis. */
    fun professional(number: String) =
        "For something that isn't going away, book your GP or doctor, or ask a pharmacist. For chest pain, trouble breathing, " +
            "fainting or a severe injury, call $number now."

    /** The local emergency number: 999 in the UK, 911 in North America, 112 elsewhere (it works across Europe and on most mobiles). */
    fun emergencyNumber(country: String?): String = when (country?.uppercase(Locale.ROOT)) {
        "GB", "UK" -> "999"
        "US", "CA", "MX" -> "911"
        else -> "112"
    }
}

/** What the sheet's choices do, provided once at the app root (defaults: nothing, the advice still shows). */
class SafetyActions(
    val stopForToday: () -> Unit = {},
    val tellCoach: (String) -> Unit = {},
    val dial: (String) -> Unit = {},
    val country: String? = Locale.getDefault().country,
)

val LocalSafetyActions = staticCompositionLocalOf { SafetyActions() }

/** "Suggestion only · not medical advice" and **Not feeling right?**, which opens [NotFeelingRightSheet]. */
@Composable
fun SuggestionNote(modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(SafetyCopy.NOTE, style = CoachType.Tiny.copy(color = CoachColors.Faint), modifier = Modifier.weight(1f, fill = false))
        ChipAction(SafetyCopy.LINK, { open = true }, color = CoachColors.Lilac)
    }
    if (open) NotFeelingRightSheet(onDismiss = { open = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotFeelingRightSheet(onDismiss: () -> Unit, startOnProfessional: Boolean = false) {
    val actions = LocalSafetyActions.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoachColors.Ground) {
        NotFeelingRightContent(
            number = SafetyCopy.emergencyNumber(actions.country),
            onStop = { actions.stopForToday(); onDismiss() },
            onTell = { actions.tellCoach(SafetyCopy.TELL_LINE); onDismiss() },
            onDial = actions.dial,
            startOnProfessional = startOnProfessional,
            modifier = Modifier.navigationBarsPadding(),
        )
    }
}

/** The sheet's body: three choices; "See a professional" opens the GP and urgent-care guidance with a dial button. */
@Composable
fun NotFeelingRightContent(
    number: String,
    onStop: () -> Unit,
    onTell: () -> Unit,
    onDial: (String) -> Unit,
    modifier: Modifier = Modifier,
    startOnProfessional: Boolean = false,
) {
    var pro by remember { mutableStateOf(startOnProfessional) }
    Column(modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(SafetyCopy.SHEET_TITLE, style = CoachType.H2, modifier = Modifier.semantics { heading() })
        Text(SafetyCopy.SHEET_LEAD, style = CoachType.Body.copy(color = CoachColors.Soft))
        LinkGroup {
            LinkRow(SafetyCopy.STOP, SafetyCopy.STOP_DETAIL, onStop)
            LinkRow(SafetyCopy.TELL, SafetyCopy.TELL_DETAIL, onTell)
            LinkRow(SafetyCopy.PRO, SafetyCopy.PRO_DETAIL, { pro = true })
        }
        if (pro) ProfessionalAdvice(number, onDial)
    }
}

/** GP and urgent-care guidance with a button that opens the dialler on the local emergency number. */
@Composable
fun ProfessionalAdvice(number: String, onDial: (String) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(CoachColors.PinkSelected).border(1.dp, CoachColors.Pink.copy(alpha = 0.3f), shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(SafetyCopy.professional(number), style = CoachType.Body)
        PillButton("Call $number", { onDial(number) }, filled = true)
    }
}
