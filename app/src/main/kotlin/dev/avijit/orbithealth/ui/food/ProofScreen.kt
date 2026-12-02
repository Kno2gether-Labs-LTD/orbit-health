package dev.avijit.orbithealth.ui.food

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.coach.platform.ProofOutcome
import dev.avijit.orbithealth.sync.ProofRequest
import dev.avijit.orbithealth.ui.coach.CoachScaffold
import dev.avijit.orbithealth.ui.design.CoachPrimary
import dev.avijit.orbithealth.ui.design.CoachSecondary
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** "Prove this meal" (MEAL) or "Show the scale" (PORTION, when the plan names [portionGrams]). */
data class ProofUi(
    val meal: Meal,
    val kind: String,
    val portionGrams: Int? = null,
    val checking: Boolean = false,
    val outcome: ProofOutcome? = null,
    val error: String? = null,
)

/** [prove]: ProofCapture.prove (stores the judgement; never throws for a network failure). */
class ProofViewModel(
    meal: Meal,
    kind: String,
    portionGrams: Int?,
    private val prove: suspend (photo: ByteArray, meal: String, kind: String, portionGrams: Int?) -> ProofOutcome,
    scope: CoroutineScope? = null,
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val ui = MutableStateFlow(ProofUi(meal, if (kind == ProofRequest.PORTION) ProofRequest.PORTION else ProofRequest.MEAL, portionGrams))
    val state: StateFlow<ProofUi> = ui.asStateFlow()

    fun onPhoto(jpeg: ByteArray) {
        if (ui.value.checking) return
        ui.update { it.copy(checking = true, outcome = null, error = null) }
        scope.launch {
            val s = ui.value
            val r = prove(jpeg, s.meal.name.lowercase(), s.kind, s.portionGrams)
            ui.update { it.copy(checking = false, outcome = r) }
        }
    }

    fun onPhotoFailed() = ui.update { it.copy(error = "Couldn't read that photo. Try another one.") }

    /** "Try again" after a not-food result. */
    fun again() = ui.update { it.copy(outcome = null, error = null) }
}

object ProofCopy {
    fun title(kind: String) = if (kind == ProofRequest.PORTION) "Show the " to "scale" else "Prove this " to "meal"
    fun lead(s: ProofUi) = if (s.kind == ProofRequest.PORTION) {
        "Photograph the kitchen scale's display with the food on it" + (s.portionGrams?.let { " (the plan says about $it g)." } ?: ".")
    } else {
        "A quick photo of your ${s.meal.label.lowercase()}. Your server checks it's food and keeps only the result, never the photo."
    }
}

@Composable
fun ProofScreen(vm: ProofViewModel, onDone: () -> Unit) {
    val st by vm.state.collectAsStateWithLifecycle()
    val capture = rememberPhotoSources(onPhoto = vm::onPhoto, onFailed = vm::onPhotoFailed)
    val (title, italic) = ProofCopy.title(st.kind)
    CoachScaffold("Food log", title, italic, onBack = onDone) {
        Text(ProofCopy.lead(st), style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp))
        when {
            st.checking -> Text("Checking your photo…", style = OrbitTypography.Lead, modifier = Modifier.padding(top = 18.dp))
            st.outcome == ProofOutcome.NOT_FOOD -> {
                Text(st.outcome!!.message, style = OrbitTypography.Lead.copy(color = OrbitPalette.Attention), modifier = Modifier.padding(top = 18.dp))
                CoachPrimary("Take another photo", capture.camera, Modifier.padding(top = 16.dp).fillMaxWidth())
            }
            st.outcome != null -> {
                Text(st.outcome!!.message, style = OrbitTypography.Lead, modifier = Modifier.padding(top = 18.dp))
                CoachPrimary("Done", onDone, Modifier.padding(top = 16.dp).fillMaxWidth())
            }
            else -> {
                CoachPrimary("Take a photo", capture.camera, Modifier.padding(top = 16.dp).fillMaxWidth())
                CoachSecondary("Choose from gallery", capture.gallery, Modifier.padding(top = 8.dp).fillMaxWidth())
            }
        }
        st.error?.let { Text(it, style = OrbitTypography.Meta.copy(color = OrbitPalette.Attention), modifier = Modifier.padding(top = 12.dp)) }
        Spacer(Modifier.height(8.dp))
    }
}
