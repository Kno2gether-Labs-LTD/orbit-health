package dev.avijit.orbithealth.ui.cycle

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.OvulationTest
import dev.avijit.orbithealth.cycle.Symptom
import dev.avijit.orbithealth.ui.coach.CoachField
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType

/** One day's log, in a private dialog. Nothing is saved until she taps Save; Clear asks, then removes the whole day. */
@Composable
fun CycleLogSheet(draft: LogDraft, vm: CycleViewModel) = SecureDialog("Log ${CycleCopy.DAY.format(draft.date)}", vm::closeLog) {
    PageHeading(CycleCopy.FLOW)
    Column(Modifier.selectableGroup()) {
        Choice(CycleCopy.NO_FLOW, draft.flow == null) { vm.editLog { it.copy(flow = null) } }
        Bleeding.entries.forEach { f -> Choice(CycleCopy.flowName(f), draft.flow == f) { vm.editLog { it.copy(flow = f) } } }
    }
    PageHeading(CycleCopy.SYMPTOMS)
    Column {
        Symptom.entries.forEach { sym ->
            Tick(CycleCopy.symptomName(sym), sym in draft.symptoms) { on ->
                vm.editLog { it.copy(symptoms = if (on) it.symptoms + sym else it.symptoms - sym) }
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = draft.between, role = Role.Switch) { on -> vm.editLog { it.copy(between = on) } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(CycleCopy.BETWEEN, style = CoachType.BodyStrong, modifier = Modifier.weight(1f).padding(end = 12.dp))
        OrbitToggle(draft.between, null)
    }
    PageHeading(CycleCopy.TEST)
    Column(Modifier.selectableGroup()) {
        Choice(CycleCopy.NO_TEST, draft.test == null) { vm.editLog { it.copy(test = null) } }
        OvulationTest.entries.forEach { t -> Choice(CycleCopy.testName(t), draft.test == t) { vm.editLog { it.copy(test = t) } } }
    }
    Text(CycleCopy.TEMPERATURE, style = CoachType.Body)
    CoachField(draft.temperature, { text -> vm.editLog { it.copy(temperature = text) } }, "36.5", CycleCopy.TEMPERATURE, numeric = true)
    Text(CycleCopy.NOTE, style = CoachType.Body)
    NoteField(draft.note) { text -> vm.editLog { it.copy(note = text) } }
    draft.error?.let { Problem(it) }
    if (draft.confirmClear) {
        Text(CycleCopy.CLEAR_CONFIRM, style = CoachType.BodyStrong)
        PageButton(CycleCopy.CLEAR_YES, vm::clearLog)
        PageButton(CycleCopy.KEEP_DAY, vm::keepDay, strong = true)
    } else {
        PageButton(CycleCopy.SAVE_DAY, vm::saveLog, strong = true)
        if (draft.exists) PageButton(CycleCopy.CLEAR_DAY, vm::askClear)
        QuietButton(CycleCopy.CANCEL, vm::closeLog)
    }
}

@Composable
private fun Tick(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(CoachColors.Violet, CoachColors.Soft))
        Text(text, style = CoachType.Body, modifier = Modifier.padding(start = 12.dp))
    }
}

/**
 * Up to 500 characters, on several lines. The keyboard is asked not to learn from it or correct it (R112), because what
 * she types could later show up as a suggestion anywhere.
 */
@Composable
private fun NoteField(value: String, onValue: (String) -> Unit) = NoPersonalisedLearning {
    val shape = RoundedCornerShape(16.dp)
    BasicTextField(
        value = value,
        onValueChange = onValue,
        textStyle = CoachType.Body,
        cursorBrush = SolidColor(CoachColors.Violet),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false, imeAction = ImeAction.Default,
        ),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = CycleCopy.NOTE },
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().clip(shape).background(CoachColors.Ink.copy(alpha = 0.05f)).border(1.dp, CoachColors.BorderStrong, shape)
                    .heightIn(min = 96.dp).padding(horizontal = 14.dp, vertical = 13.dp),
            ) { field() }
        },
    )
}

/** Sets IME_FLAG_NO_PERSONALIZED_LEARNING on every text field inside [content]. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NoPersonalisedLearning(content: @Composable () -> Unit) {
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(
                PlatformTextInputMethodRequest { info ->
                    request.createInputConnection(info).also {
                        info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
                },
            )
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}
