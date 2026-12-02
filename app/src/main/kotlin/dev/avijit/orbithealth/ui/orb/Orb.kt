package dev.avijit.orbithealth.ui.orb

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.ui.design.CoachColors

/** The everyday coach's states (Orb.dc.html): no face, alive through motion alone. */
enum class OrbState(val label: String) {
    IDLE("Idle"), LISTENING("Listening"), THINKING("Thinking"), SPEAKING("Speaking"), CELEBRATING("Celebrating"), RESTING("Resting"),
}

/**
 * The Orbit ring and its planet drawn in code (a 120-unit viewBox: ring r 36, stroke 13, planet r 8 at 86,34).
 * Idle breathes (4.2 s) while the planet drifts (14 s a turn); Listening sends two ripples out (1.8 s, staggered);
 * Thinking dims the ring and spins the planet fast (1.3 s); Speaking moves the stroke with the voice (0.9 s);
 * Celebrating breathes with three sparks; Resting is dim and slow (6 s).
 */
@Composable
fun Orb(state: OrbState, modifier: Modifier = Modifier, size: Dp = 120.dp) {
    // Reduced motion (system animator scale 0): a still orb with each state's colours.
    val still = dev.avijit.orbithealth.ui.design.animatorScale() == 0f
    val breathe: Float; val slow: Float; val fast: Float; val ripple: Float; val voice: Float; val pop: Float; val dim: Float
    if (still) {
        breathe = 1f; slow = 0f; fast = 0f; ripple = 0f; voice = 13f; pop = 0f; dim = 0.7f
    } else {
        val t = rememberInfiniteTransition(label = "orb")
        val breatheA by t.animateFloat(1f, 1.045f, infiniteRepeatable(tween(2100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
        val slowA by t.animateFloat(0f, 360f, infiniteRepeatable(tween(14_000, easing = LinearEasing)), label = "slow")
        val fastA by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1300, easing = CubicBezierEasing(0.5f, 0.1f, 0.5f, 0.9f))), label = "fast")
        val rippleA by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "ripple")
        val voiceA by t.animateFloat(
            13f, 13f,
            infiniteRepeatable(keyframes { durationMillis = 900; 13f at 0; 18f at 225; 11f at 450; 16f at 675; 13f at 900 }),
            label = "voice",
        )
        val popA by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "pop")
        val dimA by t.animateFloat(0.55f, 0.8f, infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "dim")
        breathe = breatheA; slow = slowA; fast = fastA; ripple = rippleA; voice = voiceA; pop = popA; dim = dimA
    }

    Canvas(modifier.size(size).semantics { contentDescription = "Orbit, your coach: ${state.label.lowercase()}" }) {
        val k = this.size.minDimension / 120f
        val c = Offset(60f * k, 60f * k)
        val grad = when (state) {
            OrbState.THINKING -> listOf(Color(0xFF8C7BD9), Color(0xFFC46A99))
            OrbState.RESTING -> listOf(Color(0xFF5C5394), Color(0xFF5C5394))
            else -> listOf(CoachColors.Violet, CoachColors.Pink)
        }
        val brush = Brush.linearGradient(grad, Offset(24f * k, 24f * k), Offset(96f * k, 96f * k))
        val planetColor = when (state) {
            OrbState.LISTENING, OrbState.CELEBRATING -> Color.White
            OrbState.RESTING -> CoachColors.Violet
            else -> CoachColors.Planet
        }
        val alpha = if (state == OrbState.RESTING) dim else 1f
        if (state == OrbState.LISTENING) {
            rippleRing(c, 36f * k, ripple, CoachColors.Violet, k)
            rippleRing(c, 36f * k, (ripple + 0.5f) % 1f, Color(0xFFFF9CC6), k)
        }
        val s = if (state == OrbState.IDLE || state == OrbState.CELEBRATING) breathe else 1f
        val stroke = if (state == OrbState.SPEAKING) voice else 13f
        scale(s, pivot = c) {
            drawCircle(brush, radius = 36f * k, center = c, style = Stroke(stroke * k), alpha = alpha)
            val angle = when (state) {
                OrbState.IDLE -> slow
                OrbState.THINKING -> fast
                else -> 0f
            }
            rotate(angle, pivot = c) { drawCircle(planetColor, 8f * k, Offset(86f * k, 34f * k), alpha = alpha) }
        }
        if (state == OrbState.CELEBRATING) {
            spark(Offset(22f * k, 24f * k), 4f * k, pop, CoachColors.PinkText)
            spark(Offset(100f * k, 30f * k), 3f * k, (pop + 0.75f) % 1f, CoachColors.Lilac)
            spark(Offset(96f * k, 100f * k), 4f * k, (pop + 0.5f) % 1f, CoachColors.Mint)
        }
    }
}

private fun DrawScope.rippleRing(c: Offset, r: Float, p: Float, color: Color, k: Float) {
    drawCircle(color, radius = r * (0.7f + 0.8f * p), center = c, style = Stroke(2f * k), alpha = 0.7f * (1f - p))
}

/** orb-pop: 0 → full at 40 %, fading by 70 %, gone at 100 %. */
private fun DrawScope.spark(at: Offset, r: Float, p: Float, color: Color) {
    val scale = when {
        p < 0.4f -> p / 0.4f
        else -> 1f - (p - 0.4f) / 0.6f
    }
    val alpha = when {
        p < 0.4f -> p / 0.4f
        p < 0.7f -> 1f - 0.4f * (p - 0.4f) / 0.3f
        else -> 0.6f * (1f - (p - 0.7f) / 0.3f)
    }
    if (scale > 0f) drawCircle(color, r * scale, at, alpha = alpha.coerceIn(0f, 1f))
}
