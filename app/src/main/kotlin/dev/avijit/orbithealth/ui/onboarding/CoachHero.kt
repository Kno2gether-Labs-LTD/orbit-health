package dev.avijit.orbithealth.ui.onboarding

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.avijit.orbithealth.R
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.components.rememberMotionEnabled
import kotlin.math.cos
import kotlin.math.sin

/** The hero's choices, testable without drawing. */
object CoachHeroSpec {
    /** One loop of the planet around the ring. */
    const val LOOP_MS = 12_000
    /** Where the planet rests with motion off: front right, in front of the figure. */
    const val STATIC_DEG = 25f
    /** The ring's centre, as a fraction of the figure's height from the top: the hips. */
    const val RING_Y = 0.46f
    /** The ic_logo gradient. */
    val RING = listOf(Color(0xFFB9A6FF), Color(0xFF8B6BFF), Color(0xFFFF7EB6))
    const val DESCRIPTION = "Your Orbit coach"

    /** Female unless the user has already chosen the male athlete. */
    fun figure(chosen: Gender?): Gender = if (chosen == Gender.MALE) Gender.MALE else Gender.FEMALE

    fun drawable(g: Gender): Int = if (g == Gender.MALE) R.drawable.coach_figure_male else R.drawable.coach_figure_female

    /** Whether the planet at [deg] (0 = right, 90 = nearest the viewer) is on the near half of the ring. */
    fun inFront(deg: Float): Boolean = Math.floorMod(deg.toInt(), 360) in 0..179

    /** Half the body's width at the hips, as a fraction of the ring's half-width: the far ring is hidden there. */
    const val BODY_HALF = 0.30f

    /** Whether the planet at [deg] is on the far half and behind her body (not drawn). */
    fun behindBody(deg: Float): Boolean = !inFront(deg) && kotlin.math.abs(cos(Math.toRadians(deg.toDouble()))) < BODY_HALF
}

/**
 * "Meet your coach" hero: the coach figure centred over a soft violet glow, its navy studio plate faded into the
 * screen (an elliptical mask, so there is no rectangle edge), inside the Orbit mark as a planet ring: the far half of
 * the ring passes behind the body, the near half in front at the hips, and the planet dot travels round it once every
 * 12 s (still when the system animator scale is 0). The head is never cropped. [chosen] is the athlete the user
 * already picked, if any.
 */
@Composable
fun CoachHero(chosen: Gender?, modifier: Modifier = Modifier) {
    val g = CoachHeroSpec.figure(chosen)
    val motion = rememberMotionEnabled()
    val angle: State<Float> = if (motion) {
        rememberInfiniteTransition(label = "planet").animateFloat(
            0f, 360f, infiniteRepeatable(tween(CoachHeroSpec.LOOP_MS, easing = LinearEasing), RepeatMode.Restart), label = "planet",
        )
    } else remember { mutableFloatStateOf(CoachHeroSpec.STATIC_DEG) }

    Box(modifier.testTag("coach_hero_${g.name.lowercase()}"), contentAlignment = Alignment.Center) {
        // Glow and the far half of the ring (behind her).
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFF8B6BFF).copy(alpha = 0.42f), Color(0xFF8B6BFF).copy(alpha = 0.12f), Color.Transparent),
                    center = Offset(size.width / 2, size.height * 0.42f), radius = size.height * 0.48f,
                ),
                radius = size.height * 0.48f, center = Offset(size.width / 2, size.height * 0.42f),
            )
        }
        Image(
            painterResource(CoachHeroSpec.drawable(g)), contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxHeight().aspectRatio(FIGURE_ASPECT)
                .semantics { contentDescription = CoachHeroSpec.DESCRIPTION }
                .drawWithContent {
                    // An ellipse fitted to the image, in its own layer: solid over the figure, fading to nothing at
                    // the navy plate's edges, so no rectangle shows.
                    val bounds = androidx.compose.ui.geometry.Rect(Offset.Zero, size)
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(bounds, Paint())
                        drawContent()
                        val c = Offset(size.width / 2, size.height * 0.5f)
                        scale(scaleX = size.width / size.height, scaleY = 1f, pivot = c) {
                            drawRect(
                                Brush.radialGradient(0f to Color.Black, 0.80f to Color.Black, 1f to Color.Transparent, center = c, radius = size.height * 0.56f),
                                topLeft = Offset(c.x - size.height, 0f), size = Size(size.height * 2, size.height), blendMode = BlendMode.DstIn,
                            )
                        }
                        canvas.restore()
                    }
                },
        )
        // The ring over her: the far half only either side of her body (so it passes behind it), the near half whole.
        Canvas(Modifier.fillMaxSize()) { ring(angle.value) }
    }
}

/** The figure images are 728 × 1000 px. */
private const val FIGURE_ASPECT = 0.728f

/**
 * The Orbit ring round the figure's hips: the near half whole, the far half only where it clears the body
 * ([CoachHeroSpec.BODY_HALF] of the ring's half-width either side of centre), and the planet unless it is behind her.
 */
private fun DrawScope.ring(deg: Float) {
    val w = minOf(size.width * 0.92f, size.height * 0.78f)
    val h = w * 0.26f
    val cx = size.width / 2
    val cy = size.height * CoachHeroSpec.RING_Y
    val stroke = w * 0.032f
    val topLeft = Offset(cx - w / 2, cy - h / 2)
    val brush = Brush.linearGradient(CoachHeroSpec.RING, start = topLeft, end = Offset(cx + w / 2, cy + h / 2))
    val style = Stroke(stroke, cap = StrokeCap.Round)
    val arcSize = Size(w, h)
    // Screen angles: 0° right, 90° bottom (near), 180° left, 270° top (far).
    val clear = Math.toDegrees(kotlin.math.acos(CoachHeroSpec.BODY_HALF.toDouble())).toFloat()
    drawArc(brush, 180f, clear, false, topLeft, arcSize, style = style)
    drawArc(brush, 360f - clear, clear, false, topLeft, arcSize, style = style)
    drawArc(brush, 0f, 180f, false, topLeft, arcSize, style = style)
    if (!CoachHeroSpec.behindBody(deg)) {
        val r = Math.toRadians(deg.toDouble())
        val p = Offset(cx + (w / 2) * cos(r).toFloat(), cy + (h / 2) * sin(r).toFloat())
        val pr = stroke * 1.25f
        drawCircle(Color(0xFFFF7EB6).copy(alpha = 0.2f), radius = pr * 2.2f, center = p)
        drawCircle(Color(0xFF1A1250), radius = pr * 1.3f, center = p)
        drawCircle(
            Brush.radialGradient(listOf(Color.White, Color(0xFFFFD1EA), Color(0xFFFF7EB6)), center = Offset(p.x - pr * 0.35f, p.y - pr * 0.35f), radius = pr * 1.2f),
            radius = pr, center = p,
        )
    }
}
