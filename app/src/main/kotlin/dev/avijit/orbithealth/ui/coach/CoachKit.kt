package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.background
import dev.avijit.orbithealth.ui.theme.OrbitAccent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.chrisbanes.haze.hazeSource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.ui.components.OrbitIconButton
import dev.avijit.orbithealth.ui.components.OrbitIconButtonDefaults
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.ui.theme.lineBox

internal val CoachGutter = 24.dp

/** Each plan action's hue and glyph, from the existing metric palette. */
internal fun ActionKind.hue(): Color = when (this) {
    ActionKind.WEIGH_IN -> OrbitPalette.ReadinessA
    ActionKind.LOG_FOOD -> OrbitPalette.ActivityB
    ActionKind.WAIST -> OrbitPalette.HeartA
    ActionKind.WIND_DOWN -> OrbitPalette.SleepB
    ActionKind.RING -> OrbitPalette.Attention
    ActionKind.CHARGE_RING -> OrbitPalette.Attention
    ActionKind.STEPS -> OrbitPalette.ActivityA
    ActionKind.WATER -> OrbitPalette.Spo2A
    ActionKind.WORKOUT -> OrbitPalette.ActivityA
}

internal fun ActionKind.symbol(): OrbitSymbol = when (this) {
    ActionKind.WEIGH_IN -> OrbitSymbol.Gauge
    ActionKind.LOG_FOOD -> OrbitSymbol.Bowl
    ActionKind.WAIST -> OrbitSymbol.Tape
    ActionKind.WIND_DOWN -> OrbitSymbol.Sleep
    ActionKind.RING -> OrbitSymbol.Sync
    ActionKind.CHARGE_RING -> OrbitSymbol.Battery
    ActionKind.STEPS -> OrbitSymbol.Steps
    ActionKind.WATER -> OrbitSymbol.Drop
    ActionKind.WORKOUT -> OrbitSymbol.Flame
}

/**
 * A pushed coach screen in the Weight & body pattern: back button, an eyebrow over an Unbounded title whose
 * [italic] tail is set in italic, then [content] on the gutter. Scrolls; keeps clear of the keyboard.
 */
@Composable
internal fun CoachScaffold(
    eyebrow: String,
    title: String,
    italic: String,
    onBack: (() -> Unit)?,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    /** Shown as a main tab: clear the floating bar, and be its blur source. */
    asTab: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val haze = dev.avijit.orbithealth.ui.components.LocalHazeState.current
    // The coach-first look (Food.dc.html, SnapPlate.dc.html): the night ground, a back square, eyebrow and title.
    dev.avijit.orbithealth.ui.design.CoachGround(Modifier.then(if (asTab && haze != null) Modifier.hazeSource(haze) else Modifier)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().then(if (asTab) Modifier else Modifier.navigationBarsPadding()).imePadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .padding(bottom = if (asTab) dev.avijit.orbithealth.ui.components.orbitBottomClearance() else 24.dp),
            ) {
                if (onBack != null) dev.avijit.orbithealth.ui.design.BackButton(onBack, Modifier.padding(start = 16.dp, top = 18.dp))
                Column(Modifier.padding(start = CoachGutter, end = CoachGutter, top = if (onBack != null) 14.dp else 28.dp).livingEnter(0)) {
                    Text(eyebrow, style = dev.avijit.orbithealth.ui.design.CoachType.Eyebrow)
                    Text(
                        buildAnnotatedString {
                            append(title)
                            withStyle(androidx.compose.ui.text.SpanStyle(color = dev.avijit.orbithealth.ui.design.CoachColors.Violet)) { append(italic) }
                        },
                        style = dev.avijit.orbithealth.ui.design.CoachType.H1, modifier = Modifier.padding(top = 4.dp).semantics { heading() },
                    )
                }
                Column(Modifier.padding(horizontal = CoachGutter), content = content)
            }
            if (bottom != null) Column(Modifier.padding(start = CoachGutter, end = CoachGutter, bottom = 16.dp, top = 8.dp), content = bottom)
        }
    }
}

/** A selectable pill (goal choices, meal picker): ink 6% when off, the hue at 22% with a hue rim when on. */
@Composable
internal fun ChoicePill(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, hue: Color = OrbitPalette.SleepB) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(if (selected) dev.avijit.orbithealth.ui.design.CoachColors.Selected else dev.avijit.orbithealth.ui.design.CoachColors.Card)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) dev.avijit.orbithealth.ui.design.CoachColors.Violet else dev.avijit.orbithealth.ui.design.CoachColors.Hairline, shape)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = OrbitTypography.Body, color = if (selected) OrbitPalette.Ink else OrbitPalette.Ink2, maxLines = 1)
    }
}

/** A goal choice row: disc with a tick when chosen, the label and a short why. */
@Composable
internal fun ChoiceRow(label: String, detail: String, selected: Boolean, hue: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) hue.copy(alpha = 0.14f) else OrbitPalette.Ink.copy(alpha = 0.04f))
            .border(1.dp, if (selected) hue.copy(alpha = 0.55f) else OrbitPalette.HairlineWarm, shape)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Checkbox, onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = selected }
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(26.dp).clip(CircleShape)
                .background(if (selected) hue else Color.Transparent)
                .border(1.5.dp, if (selected) hue else OrbitPalette.Ink.copy(alpha = 0.3f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Symbol(OrbitSymbol.Check, size = 16.dp, strokeWidth = 2.4f, tint = OrbitPalette.OnInk)
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = OrbitTypography.BodyStrong)
            Text(detail, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** A single-line field on an ink 5% card, in the given text [style] role. */
@Composable
internal fun CoachField(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    description: String,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
    imeAction: ImeAction = ImeAction.Next,
) {
    val shape = RoundedCornerShape(16.dp)
    BasicTextField(
        value = value,
        onValueChange = { onValue(it.take(80)) },
        singleLine = true,
        textStyle = OrbitTypography.Body,
        cursorBrush = SolidColor(OrbitPalette.SleepB),
        keyboardOptions = KeyboardOptions(
            capitalization = if (numeric) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
            imeAction = imeAction,
        ),
        modifier = modifier.semantics { contentDescription = description },
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().clip(shape).background(OrbitPalette.Ink.copy(alpha = 0.05f)).border(1.dp, OrbitPalette.HairlineWarm, shape)
                    .heightIn(min = 48.dp).padding(PaddingValues(horizontal = 14.dp, vertical = 13.dp)),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(placeholder, style = OrbitTypography.Body.copy(color = OrbitPalette.Ink.copy(alpha = 0.35f)), maxLines = 1)
                field()
            }
        },
    )
}

/** A quiet section label inside a coach screen. */
@Composable
internal fun CoachLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = OrbitTypography.Eyebrow, modifier = modifier.padding(top = 22.dp, bottom = 8.dp).lineBox(OrbitTypography.Eyebrow))
}
