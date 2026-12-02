package dev.avijit.orbithealth.ui.workout

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.design.CoachColors
import kotlin.math.roundToInt

/** The handoff's three beats (Handoff.dc.html, about 0.9 s): ring grows 0–300 ms, portal opens 300–650, expands 650–900. */
object HandoffTiming {
    const val TOTAL_MS = 900
    const val GROW_END = 300f / 900f
    const val OPEN_END = 650f / 900f

    fun grow(p: Float) = (p / GROW_END).coerceIn(0f, 1f)
    fun open(p: Float) = ((p - GROW_END) / (OPEN_END - GROW_END)).coerceIn(0f, 1f)
    fun expand(p: Float) = ((p - OPEN_END) / (1f - OPEN_END)).coerceIn(0f, 1f)
}

/**
 * Coach → athlete. [progress] 0 is the briefing's small ring at [from]; the ring flies to the centre and swells,
 * thinning, while the screen fades to night; the athlete fades in inside it with a slight zoom; then the circle grows
 * into the player's video area ([headerHeight] at the top). Run it backwards when the workout ends. Draws nothing
 * at 1 (the player is under it) and nothing at 0.
 */
@Composable
fun HandoffOverlay(
    progress: Float,
    exerciseId: String?,
    gender: Gender,
    headerHeight: Dp,
    modifier: Modifier = Modifier,
    from: Offset = Offset(47f, 105f),
) {
    if (progress <= 0f || progress >= 1f) return
    // While it plays the overlay takes every touch, so a second tap can't reach the player underneath.
    BoxWithConstraints(
        modifier.fillMaxSize().clearAndSetSemantics {}.pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
        },
    ) {
        val w = maxWidth.value
        val h = maxHeight.value
        val g = HandoffTiming.grow(progress)
        val o = HandoffTiming.open(progress)
        val e = HandoffTiming.expand(progress)
        val portalR = w * 0.35f
        val cx = lerp(from.x, w / 2f, ease(g))
        val cy = lerp(from.y, h / 2f, ease(g))
        val r = lerp(15f, portalR, ease(g))
        // Night falls over the screen while the ring grows, and lifts while the portal opens out into the player.
        val nightAlpha = if (e > 0f) 1f - e else g
        Canvas(Modifier.fillMaxSize()) {
            if (nightAlpha > 0f) {
                // Outside the expanding portal only: the player shows through it.
                val clip = portalPath(this.size, cx.dp.toPx(), cy.dp.toPx(), r.dp.toPx(), headerHeight.toPx(), e)
                val outside = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, this@Canvas.size))
                    if (o > 0f) addPath(clip)
                }
                drawPath(outside, CoachColors.Ground.copy(alpha = nightAlpha))
            }
            if (e < 1f) {
                if (o <= 0f) drawCircle(Color(0xFF1A1550), radius = r.dp.toPx() * g, center = Offset(cx.dp.toPx(), cy.dp.toPx()), alpha = g * 0.9f)
                val stroke = lerp(4.5f, 3f, g) * (1f - e)
                drawCircle(
                    Brush.linearGradient(listOf(CoachColors.Violet, CoachColors.Pink)), radius = r.dp.toPx(),
                    center = Offset(cx.dp.toPx(), cy.dp.toPx()), style = Stroke(stroke.dp.toPx()), alpha = 1f - e,
                )
                // The planet slides onto the rim like a light.
                val a = Math.toRadians(lerp(-45f, -40f, o).toDouble())
                val pr = lerp(3f, 5f, g)
                drawCircle(
                    CoachColors.Planet, pr.dp.toPx(),
                    Offset((cx + r * kotlin.math.cos(a).toFloat()).dp.toPx(), (cy + r * kotlin.math.sin(a).toFloat()).dp.toPx()),
                    alpha = 1f - e,
                )
            }
        }
        if (o > 0f) {
            val shape = PortalShape(cx, cy, r, headerHeight.value, e)
            Box(
                Modifier.fillMaxSize().clip(shape).graphicsLayer {
                    alpha = if (e > 0f) 1f else o
                    val z = lerp(1.08f, 1f, o)
                    scaleX = z; scaleY = z
                },
            ) {
                val boxW = lerp(portalR * 2f, w, e)
                val boxH = lerp(portalR * 2f, headerHeight.value, e)
                val left = lerp(cx - portalR, 0f, e)
                val top = lerp(cy - portalR, 0f, e)
                ExerciseMedia(
                    exerciseId ?: "", gender, chip = false, orbSize = 72.dp,
                    modifier = Modifier.offset { IntOffset(left.dp.roundToPx(), top.dp.roundToPx()) }.size(boxW.dp, boxH.dp),
                )
            }
        }
    }
}

private fun ease(t: Float): Float = 1f - (1f - t) * (1f - t) * (1f - t)

/** The portal: a circle that becomes the player's video rectangle as [e] goes 0 → 1. Units are dp. */
private class PortalShape(val cx: Float, val cy: Float, val r: Float, val headerH: Float, val e: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(with(density) { portalPath(size, cx.dp.toPx(), cy.dp.toPx(), r.dp.toPx(), headerH.dp.toPx(), e) })
}

private fun portalPath(size: Size, cx: Float, cy: Float, r: Float, headerH: Float, e: Float): Path {
    val left = lerp(cx - r, 0f, e)
    val top = lerp(cy - r, 0f, e)
    val right = lerp(cx + r, size.width, e)
    val bottom = lerp(cy + r, headerH, e)
    val corner = lerp(r, 0f, e)
    return Path().apply { addRoundRect(RoundRect(left, top, right, bottom, CornerRadius(corner, corner))) }
}

@Suppress("unused")
private fun Offset.round() = IntOffset(x.roundToInt(), y.roundToInt())
