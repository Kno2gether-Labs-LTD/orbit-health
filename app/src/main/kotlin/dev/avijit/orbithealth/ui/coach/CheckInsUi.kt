package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.moments.MomentKinds
import dev.avijit.orbithealth.coach.moments.MomentPrefs
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.ScreenHeader

object CheckInsCopy {
    val QUIET_STARTS = listOf("21:00", "21:30", "22:00", "23:00")
    val QUIET_ENDS = listOf("06:30", "07:00", "07:30", "08:00", "09:00")

    /** Under a kind: its timing, or that "Less of this" halved or turned it off. */
    fun state(kind: String, prefs: MomentPrefs): String = when ((prefs.less[kind] ?: 0)) {
        0 -> MomentKinds.detail(kind)
        MomentPrefs.LESS_HALF -> "Half as often (you asked for less)"
        else -> "Off (you asked for less)"
    }
}

/**
 * You › Coach › Check-ins: a switch per moment kind, the quiet hours, and resetting every "Less of this". Turning a
 * kind back on also clears its "Less of this".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckInsContent(
    prefs: MomentPrefs,
    notificationsOn: Boolean,
    onKind: (String, Boolean) -> Unit,
    onQuiet: (start: String, end: String) -> Unit,
    onResetLess: () -> Unit,
    onNotifications: () -> Unit,
    onBack: () -> Unit,
) {
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader("Check-ins", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Text("When your coach starts a conversation. Each one is a chat message, and a notification when they're on.", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
                if (!notificationsOn) {
                    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Notifications are off, so these show in Coach chat only.", style = CoachType.Small.copy(color = CoachColors.PinkText), modifier = Modifier.weight(1f))
                        ChipAction("Turn on", onNotifications, color = CoachColors.Violet, underline = false)
                    }
                }
                GroupLabel("Moments")
                CoachCard {
                    MomentKinds.ALL.forEachIndexed { i, kind ->
                        Row(Modifier.fillMaxWidth().padding(top = if (i == 0) 0.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(MomentKinds.label(kind), style = CoachType.BodyStrong)
                                Text(CheckInsCopy.state(kind, prefs), style = CoachType.Tiny)
                            }
                            OrbitToggle(prefs.on(kind), { onKind(kind, it) })
                        }
                    }
                }
                GroupLabel("Quiet hours")
                Text("Nothing from your coach between these times.", style = CoachType.Small)
                Text("From", style = CoachType.Tiny, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CheckInsCopy.QUIET_STARTS.forEach { t -> ChoiceChip(t, prefs.quietStart == t, { onQuiet(t, prefs.quietEnd) }) }
                }
                Text("Until", style = CoachType.Tiny, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CheckInsCopy.QUIET_ENDS.forEach { t -> ChoiceChip(t, prefs.quietEnd == t, { onQuiet(prefs.quietStart, t) }) }
                }
                if (prefs.less.isNotEmpty()) {
                    GroupLabel("Less of this")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${prefs.less.size} ${if (prefs.less.size == 1) "kind is" else "kinds are"} quieter because you asked.", style = CoachType.Small, modifier = Modifier.weight(1f))
                        ChipAction("Reset", onResetLess, color = CoachColors.Violet, underline = false)
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
