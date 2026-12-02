package dev.avijit.orbithealth.ui.workout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachLine
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.OptionButton
import dev.avijit.orbithealth.ui.design.ScreenHeader
import dev.avijit.orbithealth.ui.design.Segmented

/** The pre-session check: the question, or the Change choices with the shaped session's swaps. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrecheckContent(s: PrecheckUi, vm: PrecheckViewModel, onGo: (same: Boolean) -> Unit, onBack: () -> Unit) {
    CoachGround(glow = true) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader(s.session?.name ?: "Today's session", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                val place = s.place
                when {
                    s.care == dev.avijit.orbithealth.coach.engine.CareStatus.PAUSED -> dev.avijit.orbithealth.ui.coach.CarePausedCard(Modifier.padding(top = 16.dp))
                    s.step == PrecheckStep.REST_DAY -> Text(dev.avijit.orbithealth.ui.coach.CareCopy.REST_DAY, style = CoachType.Body, modifier = Modifier.padding(top = 20.dp))
                    s.step == PrecheckStep.MISSING -> Text("This session isn't in your plan any more.", style = CoachType.Body, modifier = Modifier.padding(top = 20.dp))
                    place == null -> Unit
                    else -> {
                        CoachLine(PrecheckCopy.line(place, s.hour, s.minutes), Modifier.padding(top = 16.dp))
                        dev.avijit.orbithealth.ui.coach.CareAdvice(s.care, Modifier.padding(top = 12.dp))
                        s.shaped?.let { sh ->
                            Text("${sh.plan.items.size} exercises · about ${sh.minutes} min", style = CoachType.Small, modifier = Modifier.padding(top = 12.dp, start = 6.dp))
                        }
                        if (s.swaps.isNotEmpty()) CoachCard(Modifier.padding(top = 10.dp)) {
                            Text("Shaped for today", style = CoachType.BodyStrong)
                            s.swaps.forEach { Text(it, style = CoachType.Small, modifier = Modifier.padding(top = 4.dp)) }
                        }
                        if (s.moreTime && s.finisher != null) CoachCard(Modifier.padding(top = 10.dp), color = CoachColors.Row) {
                            Text(if (s.finisherAdded) "Finisher added: ${s.finisher.name}" else "More time than usual. Add a finisher?", style = CoachType.Body)
                            if (!s.finisherAdded) ChipAction("Add ${s.finisher.name.lowercase()}", vm::addFinisher, color = CoachColors.Lilac)
                        }
                        if (s.step == PrecheckStep.CHANGE) {
                            GroupLabel("Where")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                s.places.forEach { p -> ChoiceChip(p.name, p.id == place.id, { vm.pickPlace(p.id) }) }
                            }
                            GroupLabel("Time you have")
                            val idx = PrecheckCopy.MINUTES.indexOf(s.minutes)
                            Segmented(PrecheckCopy.MINUTES.map { "$it min" }, idx, { vm.setMinutes(PrecheckCopy.MINUTES[it]) }, Modifier.fillMaxWidth())
                            GroupLabel("Today")
                            ChoiceChip("Gym is busy", s.busy, vm::toggleBusy)
                            if ((place.kit - dev.avijit.orbithealth.coach.engine.Kit.ALWAYS).isNotEmpty()) {
                                GroupLabel("What's free today")
                                val equipment = androidx.compose.runtime.remember(s.pack) { dev.avijit.orbithealth.content.EquipmentCatalog.of(s.pack) }
                                dev.avijit.orbithealth.ui.coach.EquipmentPicker(
                                    place.kit - s.unavailable, vm::setFree, equipment, place.kind, s.pack.exercises, s.limits,
                                    only = place.kit, key = "precheck-" + place.id,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (s.place != null && s.shaped != null) {
                    if (s.step == PrecheckStep.ASK) {
                        GradientButton("Yes, let's go", { onGo(true) }, Modifier.fillMaxWidth(), height = 58.dp)
                        OptionButton("Change", false, vm::change, Modifier.fillMaxWidth(), height = 48.dp)
                    } else {
                        GradientButton("Let's go", { onGo(false) }, Modifier.fillMaxWidth(), height = 58.dp)
                    }
                }
            }
        }
    }
}
