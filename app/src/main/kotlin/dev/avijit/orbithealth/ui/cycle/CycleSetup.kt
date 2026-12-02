package dev.avijit.orbithealth.ui.cycle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.ui.coach.CoachField
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType

/**
 * Setup. Anyone can track periods. Trying for a baby and fertile estimates need an adult birthday, with the same rule
 * and birthday entry as the pregnancy page. In this preview there's no coach option, and it says what it keeps.
 */
@Composable
fun CycleSetup(s: CycleSettings, age: AgeCheck, draft: SetupDraft, birthday: BirthdayDraft, vm: CycleViewModel, canCancel: Boolean) = CoachCard {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeading(CycleCopy.SETUP_TITLE)
        Text(CycleCopy.PREVIEW_DATA, style = CoachType.Body.copy(color = CoachColors.Soft))

        PageHeading(CycleCopy.GOAL)
        Column(Modifier.selectableGroup()) {
            Choice(CycleCopy.GOAL_TRACK, draft.goal == CycleGoal.TRACK) { vm.editSetup { it.copy(goal = CycleGoal.TRACK) } }
            if (age == AgeCheck.ADULT) {
                Choice(CycleCopy.GOAL_TRYING, draft.goal == CycleGoal.TRYING) { vm.editSetup { it.copy(goal = CycleGoal.TRYING) } }
            }
        }
        when (age) {
            AgeCheck.ADULT -> Unit
            AgeCheck.UNDER_18 -> Text(CycleCopy.ADULT_ONLY, style = CoachType.Body)
            AgeCheck.UNKNOWN -> {
                Text(CycleCopy.NEEDS_BIRTHDAY, style = CoachType.Body)
                BirthdayEntry(birthday, vm::editBirthday, vm::saveBirthday)
            }
        }

        if (s.ignoreBefore == null) {
            DateField(CycleCopy.LAST_START, draft.lastStart) { text -> vm.editSetup { it.copy(lastStart = text) } }
        } else {
            Text(CycleCopy.lastStartLocked(s), style = CoachType.Body)
            // The change button below the calendar is hidden while this form is open, so it's here too (R114 f).
            if (!s.paused && !s.pregnancyRecorded) QuietButton(CycleCopy.RESUME_CHANGE, vm::openResume)
        }
        Text(CycleCopy.LENGTH, style = CoachType.Body)
        CoachField(draft.length, { text -> vm.editSetup { it.copy(length = text) } }, "28", CycleCopy.LENGTH, numeric = true, imeAction = ImeAction.Done)

        PageHeading(CycleCopy.CHANGES)
        Column(Modifier.selectableGroup()) {
            CycleChange.entries.forEach { c -> Choice(c.label, draft.change == c) { vm.editSetup { it.copy(change = c) } } }
        }
        Text(CycleCopy.CHANGES_INFO, style = CoachType.Body.copy(color = CoachColors.Soft))

        draft.error?.let { Problem(it) }
        PageButton(CycleCopy.SAVE_SETUP, vm::saveSetup, strong = true)
        if (canCancel) QuietButton(CycleCopy.CANCEL, vm::closeSetup)
    }
}
