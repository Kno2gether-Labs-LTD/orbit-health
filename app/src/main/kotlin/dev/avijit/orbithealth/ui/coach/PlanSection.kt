package dev.avijit.orbithealth.ui.coach

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.coach.CoachPlan
import dev.avijit.orbithealth.coach.PlanAction
import dev.avijit.orbithealth.ui.components.GhostButton
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.TintedCardDefaults
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.ui.theme.lineBox
import java.time.format.DateTimeFormatter

private val HHmm = DateTimeFormatter.ofPattern("HH:mm")

/**
 * Today's plan (Living Skies): the Unbounded "Today's plan" with "2 of 5", a varied encouraging line,
 * a milestone chip on the day one is reached, then the actions on one neutral card. Every row is one tap to the
 * screen that does it; done rows tick themselves as the data arrives, keeping their streak.
 */
@Composable
fun TodayPlanSection(state: PlanUiState, onAction: (PlanAction) -> Unit, modifier: Modifier = Modifier) {
    if (!state.loaded || state.actions.isEmpty()) return
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Today's plan", style = OrbitTypography.H2, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.weight(1f))
            Text("${state.doneCount} of ${state.actions.size}", style = OrbitTypography.Meta.copy(fontFeatureSettings = "tnum"), modifier = Modifier.padding(top = 4.dp))
        }
        Text(
            state.line, style = OrbitTypography.InsightSm.copy(color = OrbitPalette.InkSky2),
            modifier = Modifier.padding(top = 6.dp),
        )
        AnimatedVisibility(state.milestone != null, enter = fadeIn(tween(400)) + scaleIn(initialScale = 0.92f)) {
            MilestoneChip(state.milestone.orEmpty(), Modifier.padding(top = 12.dp))
        }
        TintedCard(OrbitPalette.Ink, Modifier.padding(top = 12.dp).fillMaxWidth(), amount = TintedCardDefaults.NeutralAmount) {
            state.actions.forEachIndexed { i, a -> PlanRow(a, first = i == 0, last = i == state.actions.lastIndex) { onAction(a) } }
        }
    }
}

@Composable
private fun MilestoneChip(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier.clip(shape).background(Brush.horizontalGradient(listOf(OrbitPalette.Good.copy(alpha = 0.20f), OrbitPalette.PlanetB.copy(alpha = 0.16f))))
            .border(1.dp, OrbitPalette.Good.copy(alpha = 0.35f), shape).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol(OrbitSymbol.Flame, size = 16.dp, strokeWidth = 1.8f, tint = OrbitPalette.Good)
        Text(text, style = OrbitTypography.BodyStrong.copy(color = OrbitPalette.Good), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlanRow(a: PlanAction, first: Boolean, last: Boolean, onClick: () -> Unit) {
    val hue = a.kind.hue()
    val disc by animateColorAsState(if (a.done) OrbitPalette.Optimal else hue.copy(alpha = 0.16f), tween(300), label = "disc")
    Column(
        Modifier.fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append(a.title); if (a.done) append(", done"); append(". ${a.detail}")
                    if (a.streak > 1) append(". ${a.streak} ${if (a.kind.weekly) "week" else "day"} streak")
                }
            },
    ) {
        if (!first) Spacer(Modifier.fillMaxWidth().height(1.dp).background(OrbitPalette.Hairline))
        Row(
            Modifier.heightIn(min = 56.dp).padding(top = if (first) 4.dp else 12.dp, bottom = if (last) 2.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(disc), contentAlignment = Alignment.Center) {
                if (a.done) Symbol(OrbitSymbol.Check, size = 18.dp, strokeWidth = 2.2f, tint = OrbitPalette.OnInk)
                else Symbol(a.kind.symbol(), size = 18.dp, strokeWidth = 1.7f, tint = hue)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    a.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = OrbitTypography.BodyStrong.copy(color = if (a.done) OrbitPalette.Ink2 else OrbitPalette.Ink),
                    modifier = Modifier.lineBox(OrbitTypography.BodyStrong),
                )
                Text(a.detail, style = OrbitTypography.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            Column(horizontalAlignment = Alignment.End) {
                val trailing = when {
                    a.done -> "Done"
                    a.due != null -> a.due.format(HHmm)
                    a.kind == ActionKind.WAIST -> "This week"
                    else -> "Today"
                }
                Text(trailing, style = OrbitTypography.Meta.copy(fontFeatureSettings = "tnum", color = if (a.done) OrbitPalette.Optimal else OrbitPalette.Ink2))
                if (a.streak > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        Symbol(OrbitSymbol.Flame, size = 12.dp, strokeWidth = 1.8f, tint = OrbitPalette.Good)
                        Spacer(Modifier.width(3.dp))
                        Text("${a.streak}${if (a.kind.weekly) "w" else ""}", style = OrbitTypography.Label.copy(color = OrbitPalette.Good, fontFeatureSettings = "tnum"))
                    }
                }
            }
        }
    }
}

/** Upgraders see "Your goals" once, here, instead of a forced flow. */
@Composable
fun GoalsSetupCard(onSet: () -> Unit, onNotNow: () -> Unit, modifier: Modifier = Modifier) {
    TintedCard(OrbitPalette.SleepB, modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Symbol(OrbitSymbol.Ask, size = 18.dp, strokeWidth = 1.7f, tint = OrbitPalette.PlanetA)
            Text("New: your own daily plan", style = OrbitTypography.BodyStrong, modifier = Modifier.lineBox(OrbitTypography.BodyStrong))
        }
        Text(
            "Tell Orbit what you're working towards and Today turns it into a few small things to do. Takes about 20 seconds.",
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 8.dp, bottom = 14.dp),
        )
        // Ghost buttons: Today keeps one warm button (the next action). Stacked when the column is narrow (Fold cover).
        androidx.compose.foundation.layout.BoxWithConstraints {
            if (maxWidth < 300.dp) {
                androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Set my goals", onSet, Modifier.fillMaxWidth())
                    GhostButton("Not now", onNotNow, Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton("Set my goals", onSet, Modifier.weight(1f), contentPadding = 12.dp)
                    GhostButton("Not now", onNotNow, Modifier.weight(1f), contentPadding = 12.dp)
                }
            }
        }
    }
}

/**
 * The lazy thumb: Today's single most relevant next action as the one big warm button, at the bottom within thumb
 * reach (floating just above the tab bar).
 */
@Composable
fun PrimaryActionButton(a: PlanAction?, onClick: (PlanAction) -> Unit, modifier: Modifier = Modifier) {
    if (a == null) return
    WarmButton(
        CoachPlan.buttonLabel(a), { onClick(a) }, modifier.fillMaxWidth(),
        leading = { Symbol(a.kind.symbol(), size = 18.dp, strokeWidth = 1.9f, tint = OrbitPalette.OnInk) },
    )
}
