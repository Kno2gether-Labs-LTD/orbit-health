package dev.avijit.orbithealth.ui.design

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.theme.Inter
import dev.avijit.orbithealth.ui.theme.Unbounded

/**
 * The coach canvas (0.9 "Orbit Coach — app design"): deep indigo grounds, #15133A cards, violet → pink accents,
 * Unbounded headings and Inter body, 44–58 dp targets and one gradient primary within thumb reach.
 */
object CoachColors {
    val Ground = Color(0xFF0B0A1F)
    val GroundGlow = Color(0xFF2A1E6E)
    val Card = Color(0xFF15133A)
    val CardDeep = Color(0xFF121032)
    val Bubble = Color(0xFF17153C)
    val Raised = Color(0xFF1C1948)
    val Row = Color(0xFF1A1745)
    val UserBubble = Color(0xFF3A2F8F)
    val Selected = Color(0xFF241E62)
    val SelectedMood = Color(0xFF2B2470)
    val PinkSelected = Color(0xFF3A1E4E)
    val Ink = Color(0xFFF4F1FF)
    val Ink2 = Color(0xFFE7E3FF)
    val Soft = Color(0xFFC9C3EA)
    val Muted = Color(0xFFA8A3C7)
    val Faint = Color(0xFF8F8AB3)
    val Lilac = Color(0xFFD6CBFF)
    val Violet = Color(0xFFB9A6FF)
    val VioletDeep = Color(0xFF8B6BFF)
    val Pink = Color(0xFFFF7EB6)
    val PinkSoft = Color(0xFFFF9CC6)
    val PinkText = Color(0xFFFFB3D4)
    val Planet = Color(0xFFFFE3F0)
    val Mint = Color(0xFF7DF5C8)
    val MintText = Color(0xFFBFF8E2)
    val MintDeep = Color(0xFF1F3D45)
    val Done = Color(0xFF2B6B5A)
    val Track = Color(0xFF2C2858)
    val Ring = Color(0xFF4A4578)
    val Hairline = Violet.copy(alpha = 0.14f)
    val Border = Violet.copy(alpha = 0.20f)
    val BorderStrong = Violet.copy(alpha = 0.25f)

    val Primary: Brush = Brush.horizontalGradient(listOf(VioletDeep, Pink))
    val Accent: Brush = Brush.linearGradient(listOf(Violet, Pink))

}

object CoachType {
    val Display = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight(600), fontSize = 56.sp, letterSpacing = (-0.02).em, color = CoachColors.Ink)
    val H1 = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight(600), fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.01).em, color = CoachColors.Ink)
    val Title = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight(600), fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.01).em, color = CoachColors.Ink)
    val H2 = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight(600), fontSize = 17.sp, lineHeight = 22.sp, color = CoachColors.Ink)
    val Section = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight(500), fontSize = 15.sp, lineHeight = 20.sp, color = CoachColors.Ink)
    val Number = TextStyle(fontFamily = Unbounded, fontWeight = FontWeight(600), fontSize = 24.sp, lineHeight = 28.sp, color = CoachColors.Ink)
    val Lead = TextStyle(fontFamily = Inter, fontWeight = FontWeight(400), fontSize = 17.sp, lineHeight = 24.sp, color = CoachColors.Ink)
    val Body = TextStyle(fontFamily = Inter, fontWeight = FontWeight(400), fontSize = 15.sp, lineHeight = 21.sp, color = CoachColors.Ink)
    val BodyStrong = Body.copy(fontWeight = FontWeight(600))
    val Small = TextStyle(fontFamily = Inter, fontWeight = FontWeight(400), fontSize = 13.sp, lineHeight = 18.sp, color = CoachColors.Muted)
    val Tiny = TextStyle(fontFamily = Inter, fontWeight = FontWeight(400), fontSize = 12.sp, lineHeight = 16.sp, color = CoachColors.Muted)
    val Eyebrow = TextStyle(fontFamily = Inter, fontWeight = FontWeight(500), fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.05.em, color = CoachColors.Muted)
    val Button = TextStyle(fontFamily = Inter, fontWeight = FontWeight(600), fontSize = 17.sp, color = Color.White)
}

/** The indigo ground every coach screen sits on; [glow] adds the violet light from the top right (Today, Rest). */
@Composable
fun CoachGround(modifier: Modifier = Modifier, glow: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier.fillMaxSize().background(CoachColors.Ground).then(
            if (glow) Modifier.drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(CoachColors.GroundGlow, CoachColors.Ground.copy(alpha = 0f)),
                        center = Offset(size.width * 0.8f, -size.height * 0.1f), radius = size.width * 1.25f,
                    ),
                )
            } else Modifier,
        ),
        content = content,
    )
}

/** The one gradient primary (56–58 dp, radius 18). */
@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 56.dp,
    play: Boolean = false,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier.heightIn(min = height).clip(shape)
            .background(if (enabled) CoachColors.Primary else Brush.horizontalGradient(listOf(CoachColors.Track, CoachColors.Track)))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (play) {
            Symbol(OrbitSymbol.Play, size = 16.dp, tint = if (enabled) CoachColors.Ground else CoachColors.Muted)
            Spacer(Modifier.width(10.dp))
        }
        // The dark label keeps 4.5:1 or better on every stop of the gradient (white fell to about 3:1 on the violet).
        Text(text, style = CoachType.Button.copy(fontSize = if (height >= 58.dp) 17.sp else 16.sp, color = if (enabled) CoachColors.Ground else CoachColors.Muted), maxLines = 1)
    }
}

/** A square companion to the primary (talk, change): raised indigo with a hairline. */
@Composable
fun SquareButton(
    symbol: OrbitSymbol,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    circle: Boolean = false,
    gradient: Boolean = false,
    tint: Color = CoachColors.Lilac,
) {
    val shape: Shape = if (circle) CircleShape else RoundedCornerShape(18.dp)
    Box(
        modifier.size(size).clip(shape)
            .then(if (gradient) Modifier.background(Brush.linearGradient(listOf(CoachColors.VioletDeep, CoachColors.Pink))) else Modifier.background(CoachColors.Raised).border(1.dp, CoachColors.BorderStrong, shape))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, size = 20.dp, strokeWidth = 1.8f, tint = if (gradient) Color.White else tint) }
}

/** The 44 dp back (or close) button of every pushed screen. */
@Composable
fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier, symbol: OrbitSymbol = OrbitSymbol.Back, label: String = "Back", translucent: Boolean = false) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.size(44.dp).clip(shape).background(if (translucent) CoachColors.Ground.copy(alpha = 0.6f) else CoachColors.Bubble)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Symbol(symbol, size = 18.dp, strokeWidth = 1.8f, tint = CoachColors.Ink2) }
}

/** A selectable pill: violet when on, pink for "go easy on" choices. */
@Composable
fun ChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    pink: Boolean = false,
    height: Dp = 42.dp,
) {
    val shape = RoundedCornerShape(height / 2)
    val edge = if (pink) CoachColors.PinkSoft else CoachColors.Violet
    Box(
        modifier.heightIn(min = height).clip(shape)
            .background(if (selected) (if (pink) CoachColors.PinkSelected else CoachColors.Selected) else CoachColors.Card)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) edge else CoachColors.Border, shape)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = if (height < 40.dp) 12.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = CoachType.Body.copy(fontSize = if (height < 40.dp) 13.sp else 14.sp, color = if (selected) Color.White else CoachColors.Soft), maxLines = 1)
    }
}

/** A grid option (moods, set feel): 44 dp, radius 14, violet edge when chosen. */
@Composable
fun OptionButton(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = height).clip(shape)
            .background(if (selected) CoachColors.SelectedMood else CoachColors.Raised)
            .border(1.dp, if (selected) CoachColors.Violet else CoachColors.Violet.copy(alpha = 0.18f), shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, maxLines = 1, textAlign = TextAlign.Center,
            style = CoachType.Small.copy(color = if (selected) Color.White else CoachColors.Soft, fontWeight = if (selected) FontWeight(600) else FontWeight(400)),
        )
    }
}

/** A 36–38 dp outline pill (suggestions, +30 s, Skip rest). */
@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp, filled: Boolean = false) {
    val shape = RoundedCornerShape(height / 2)
    Box(
        modifier.heightIn(min = height).clip(shape)
            .background(if (filled) CoachColors.Card else Color.Transparent)
            .border(1.dp, CoachColors.Violet.copy(alpha = if (filled) 0.2f else 0.3f), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = CoachType.Small.copy(color = if (filled) CoachColors.Lilac else CoachColors.Ink2, fontSize = if (filled) 13.sp else 14.sp), maxLines = 1) }
}

/** The coach card (#15133A, radius 26, hairline). */
@Composable
fun CoachCard(modifier: Modifier = Modifier, radius: Dp = 26.dp, padding: Dp = 18.dp, color: Color = CoachColors.Card, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier.fillMaxWidth().clip(shape).background(color).border(1.dp, CoachColors.Hairline, shape).padding(padding),
        content = content,
    )
}

/** A small stat tile (Readiness, Weight, Streak; workout totals). */
@Composable
fun StatTile(label: String, value: String, caption: String?, captionColor: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.clip(shape).background(CoachColors.CardDeep).border(1.dp, CoachColors.Violet.copy(alpha = 0.10f), shape)
            .padding(horizontal = 12.dp, vertical = 14.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = CoachType.Tiny)
        Text(value, style = CoachType.Number, maxLines = 1)
        if (caption != null) Text(caption, style = CoachType.Tiny.copy(color = captionColor), maxLines = 1)
    }
}

/** Uppercase group label ("AT THE GYM"). */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = CoachType.Eyebrow, modifier = modifier.padding(start = 4.dp, top = 20.dp, bottom = 10.dp))
}

/** The setup progress: [count] bars, the done ones violet, the current one pink. */
@Composable
fun StepBar(step: Int, count: Int, modifier: Modifier = Modifier) {
    Row(modifier.semantics { contentDescription = "Step $step of $count" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 1..count) {
            Box(
                Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (i < step) CoachColors.Violet else if (i == step) CoachColors.Pink else CoachColors.Track),
            )
        }
    }
}

/** The small coach mark (ring and planet) beside coach lines. */
@Composable
fun CoachMark(modifier: Modifier = Modifier, size: Dp = 30.dp, planet: Boolean = true) {
    androidx.compose.foundation.Canvas(modifier.size(size)) {
        val k = this.size.minDimension / 30f
        drawCircle(
            Brush.linearGradient(listOf(CoachColors.Violet, CoachColors.Pink), Offset.Zero, Offset(this.size.width, this.size.height)),
            radius = 10f * k, center = Offset(15f * k, 15f * k),
            style = androidx.compose.ui.graphics.drawscope.Stroke(4.5f * k),
        )
        if (planet) drawCircle(CoachColors.Planet, 3f * k, Offset(23f * k, 7f * k))
    }
}

/** A coach speech bubble (top-left corner tight), with the mark beside it. */
@Composable
fun CoachLine(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        CoachMark(size = 30.dp)
        Text(
            text, style = CoachType.Body.copy(fontSize = 16.sp, lineHeight = 23.sp),
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).background(CoachColors.Bubble).padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

/** A header row for pushed screens: Back, then a title in Unbounded. */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            BackButton(onBack)
            Spacer(Modifier.width(12.dp))
        }
        Text(title, style = CoachType.Title.copy(fontSize = 20.sp), modifier = Modifier.weight(1f).semantics { heading() })
        trailing()
    }
}

/** Inset between the [Segmented] track edge and its selected indicator, on every side. */
val SegmentedInset: Dp = 4.dp

/**
 * Two or more options in a pill track (Workouts | Meals; Female | Male). Segments share the width equally and
 * the selected indicator fills its whole segment less [SegmentedInset] on each side, sliding between segments.
 */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp) {
    val shape = RoundedCornerShape(height / 2)
    val inner = RoundedCornerShape((height - SegmentedInset * 2) / 2)
    val density = LocalDensity.current
    var trackWidthPx by remember { mutableIntStateOf(0) }
    val count = options.size.coerceAtLeast(1)
    val segmentWidth = with(density) { (trackWidthPx / count).toDp() }
    val target = segmentWidth * selected.coerceIn(0, count - 1)
    val offsetX by animateDpAsState(target, animationSpec = spring(dampingRatio = 0.85f, stiffness = 500f), label = "segmented-indicator")
    Box(
        modifier.heightIn(min = height).clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, shape)
            .onSizeChanged { trackWidthPx = it.width },
    ) {
        if (trackWidthPx > 0 && selected in options.indices) {
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier.offset(x = offsetX).width(segmentWidth).fillMaxHeight().padding(SegmentedInset)
                        .testTag("segmented-indicator")
                        .clip(inner).background(CoachColors.Selected).border(1.dp, CoachColors.Violet.copy(alpha = 0.6f), inner),
                )
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = height), verticalAlignment = Alignment.CenterVertically) {
            options.forEachIndexed { i, label ->
                val on = i == selected
                Box(
                    Modifier.weight(1f).heightIn(min = height).padding(SegmentedInset).clip(inner)
                        .clickable(role = Role.Tab) { onSelect(i) }
                        .semantics { this.selected = on }
                        .testTag("segmented-segment-$i"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = CoachType.Small.copy(color = if (on) Color.White else CoachColors.Soft, fontWeight = if (on) FontWeight(600) else FontWeight(400)),
                        textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

/** A row in a settings-like list (You): title, detail, chevron. */
@Composable
fun LinkRow(title: String, detail: String?, onClick: () -> Unit, modifier: Modifier = Modifier, symbol: OrbitSymbol? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(CoachColors.Raised), contentAlignment = Alignment.Center) {
                Symbol(symbol, size = 18.dp, strokeWidth = 1.7f, tint = CoachColors.Lilac)
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = CoachType.Body)
            if (detail != null) Text(detail, style = CoachType.Small, maxLines = 1)
        }
        Symbol(OrbitSymbol.Chev, size = 16.dp, strokeWidth = 1.8f, tint = CoachColors.Faint)
    }
}

/** A group of [LinkRow]s in one card. */
@Composable
fun LinkGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, shape), content = content)
}

/** The subtle "video coming" chip on a still. */
@Composable
fun SoftChip(text: String, modifier: Modifier = Modifier, color: Color = CoachColors.Lilac) {
    Text(
        text, style = CoachType.Tiny.copy(color = color),
        modifier = modifier.clip(RoundedCornerShape(12.dp)).background(CoachColors.Ground.copy(alpha = 0.6f))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** An inline status chip in the chat: mint for an applied change, violet for something remembered. */
@Composable
fun StatusChip(
    text: String,
    mint: Boolean,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val tone = if (mint) CoachColors.Mint else CoachColors.Violet
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.clip(shape).background(tone.copy(alpha = 0.08f)).border(1.dp, tone.copy(alpha = 0.25f), shape).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Symbol(if (mint) OrbitSymbol.Check else OrbitSymbol.Sparkle, size = 14.dp, strokeWidth = 2f, tint = tone)
        Text(text, style = CoachType.Small.copy(color = if (mint) CoachColors.MintText else CoachColors.Lilac), modifier = Modifier.weight(1f, fill = false))
        actions()
    }
}

/** A text action inside a chip ("Undo", "See", "Accept"). */
@Composable
fun ChipAction(text: String, onClick: () -> Unit, color: Color = CoachColors.Mint, underline: Boolean = true) {
    Box(Modifier.heightIn(min = 40.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = CoachType.Small.copy(
                color = color, fontWeight = FontWeight(600),
                textDecoration = if (underline) androidx.compose.ui.text.style.TextDecoration.Underline else null,
            ),
        )
    }
}

/** The mockups' hero card: a soft gradient from [top] into the night card colour, with a tinted hairline. */
@Composable
fun HeroCard(
    top: Color,
    modifier: Modifier = Modifier,
    border: Color = CoachColors.Mint.copy(alpha = 0.25f),
    radius: Dp = 26.dp,
    padding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(0f to top, 0.6f to Color(0xFF14123A), start = Offset.Zero, end = Offset(400f, 1100f)))
            .border(1.dp, border, shape).padding(padding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

/** A small label-over-value tile set into a hero card (rgba(11,10,31,0.45), radius 16). */
@Composable
fun InsetStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(Color(0x730B0A1F)).padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = CoachType.Tiny.copy(fontSize = 11.sp))
        Text(value, style = CoachType.BodyStrong.copy(fontSize = 16.sp), maxLines = 1)
    }
}

/** The mockups' light pill (#F4F1FF on ink): a card's one primary action ("Weigh in", "Add"). */
@Composable
fun LightPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp) {
    val shape = RoundedCornerShape(height / 2)
    Box(
        modifier.heightIn(min = height).clip(shape).background(CoachColors.Ink).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = CoachType.Small.copy(color = CoachColors.Ground, fontWeight = FontWeight(600)), maxLines = 1) }
}

/** A translucent button on a hero card (rgba(244,241,255,0.12), radius 14). */
@Composable
fun GlassButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = height).clip(shape).background(CoachColors.Ink.copy(alpha = 0.12f)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = CoachType.Small.copy(color = CoachColors.Ink, fontSize = 14.sp), maxLines = 1) }
}

/** The system animator duration scale (Settings › Developer options, or Remove animations = 0): 1 by default. */
@Composable
fun animatorScale(): Float {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember(ctx) {
        runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
    }
}
