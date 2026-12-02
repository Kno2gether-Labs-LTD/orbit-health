package dev.avijit.orbithealth.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFontFamily
import android.graphics.fonts.FontStyle as PlatformFontStyle
import androidx.annotation.FontRes
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.avijit.orbithealth.R

/*
 * Living Skies type in the Orbit apps brand (orbitapps.space): Unbounded for display, headlines and big numbers,
 * Inter for body text and UI. Both are bundled variable TTFs (SIL OFL 1.1, res/raw/unbounded_ofl.txt and
 * inter_ofl.txt), so every weight the tokens use comes from one file per face, at its exact `wght`.
 */

/**
 * A variable TTF from res/font at fixed axes. Compose's own `Font(resId, weight, FontVariation.Settings(...))` applies
 * axes through a shared thread-local Paint whose `setFontVariationSettings` returns early when the string equals the
 * previous one, so the second file loaded with identical axes (Inter 500 right after Unbounded 500) silently keeps its
 * default instance. This font builds its Typeface directly with `android.graphics.fonts.Font.Builder` instead (API 29+),
 * which applies the `wght` axis per file, so each weight really renders at that weight.
 */
@OptIn(ExperimentalTextApi::class)
private class VariableResourceFont(
    @FontRes val resId: Int,
    override val weight: FontWeight,
    override val style: FontStyle,
    val axes: String,
) : AndroidFont(FontLoadingStrategy.Blocking, VariableFontLoader, FontVariation.Settings(FontVariation.weight(weight.weight))) {
    override fun toString() = "VariableResourceFont(res=$resId, $weight, $style, $axes)"
}

@OptIn(ExperimentalTextApi::class)
private object VariableFontLoader : AndroidFont.TypefaceLoader {
    override fun loadBlocking(context: Context, font: AndroidFont): Typeface {
        val f = font as VariableResourceFont
        val slant = if (f.style == FontStyle.Italic) PlatformFontStyle.FONT_SLANT_ITALIC else PlatformFontStyle.FONT_SLANT_UPRIGHT
        val pf = PlatformFont.Builder(context.resources, f.resId)
            .setFontVariationSettings(f.axes)
            .setWeight(f.weight.weight)
            .setSlant(slant)
            .build()
        return Typeface.CustomFallbackBuilder(PlatformFontFamily.Builder(pf).build())
            .setStyle(PlatformFontStyle(f.weight.weight, slant))
            .build()
    }

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface = loadBlocking(context, font)
}

/** One Font entry per weight, all from the same variable file (Compose matches a family on weight and style). */
private fun variableFamily(@FontRes resId: Int, weights: List<Int>): FontFamily = FontFamily(
    weights.map { w -> VariableResourceFont(resId, FontWeight(w), FontStyle.Normal, "'wght' $w") },
)

/** Inter variable (wght 100–900): body text and UI. */
val Inter: FontFamily = variableFamily(R.font.inter, listOf(300, 400, 500, 600, 700))

/** Unbounded variable (wght 200–900): display, headlines and big numbers. */
val Unbounded: FontFamily = variableFamily(R.font.unbounded, listOf(200, 300, 400, 500, 600, 700, 800))

/**
 * The accent inside a headline, in place of the old serif italic: the brand's light weight in Health violet
 * ("How do you want to **feel**?" sets "feel" at 300 in #B9A6FF). It needs no italic file and never synthesises one.
 */
val OrbitAccent: SpanStyle = SpanStyle(fontWeight = FontWeight(300), color = OrbitPalette.Violet)

/** The Health violet → pink gradient of the Orbit Health wordmark. */
val HealthGradient: Brush = Brush.linearGradient(listOf(OrbitPalette.Violet, OrbitPalette.Pink))

/**
 * The brand wordmark as text: "Orbit" in bold white, then the product word light in the Health gradient
 * (orbitapps.space). Use with an Unbounded style such as [OrbitTypography.TitleBrand].
 */
fun brandWordmark(product: String = "Health"): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight(700), color = Color.White)) { append("Orbit") }
    append(" ")
    withStyle(SpanStyle(brush = HealthGradient, fontWeight = FontWeight(300))) { append(product) }
}

/** CSS-like leading: extra line height split evenly above and below, never trimmed. */
private val CssLeading = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun style(
    family: FontFamily, weight: Int, size: Float, line: Float, tracking: Float, color: Color,
    features: String? = null,
): TextStyle = TextStyle(
    fontFamily = family, fontWeight = FontWeight(weight), fontSize = size.sp,
    lineHeight = if (line > 0f) line.sp else TextUnit.Unspecified,
    letterSpacing = tracking.sp, color = color, fontFeatureSettings = features, lineHeightStyle = CssLeading,
    // Every weight is a real instance; a stray italic span renders upright instead of a faked slant.
    fontSynthesis = FontSynthesis.None,
)

/**
 * Living Skies text roles (sizes in sp). Unbounded is wide, so its roles sit smaller than the old serif's and track
 * tight, which keeps headlines from wrapping on the Fold's cover screen. Colours are the token defaults; pass a colour
 * to Text to override (status words, inkSky2 on skies). Numerals use tabular figures. Use [OrbitAccent] spans for the
 * accent word in a headline.
 */
object OrbitTypography {
    private val ink = OrbitPalette.Ink
    private val ink2 = OrbitPalette.Ink2
    private const val TNUM = "tnum"

    val Greeting = style(Unbounded, 500, 24f, 30f, -0.7f, ink)
    val Title = style(Unbounded, 600, 25f, 31f, -0.8f, ink)
    val TitleBrand = style(Unbounded, 700, 31f, 37f, -1.1f, ink)
    val H2 = style(Unbounded, 500, 18f, 24f, -0.4f, ink)
    val Insight = style(Inter, 500, 18f, 26f, -0.25f, ink)
    val InsightSm = style(Inter, 500, 16f, 23f, -0.15f, ink)
    val InsightLg = style(Inter, 400, 20f, 28f, -0.3f, ink)

    val NumXl = style(Unbounded, 500, 76f, 80f, -3.2f, ink, TNUM)
    val NumLg = style(Unbounded, 500, 60f, 64f, -2.4f, ink, TNUM)
    val NumMd = style(Unbounded, 500, 36f, 42f, -1.3f, ink, TNUM)
    val Value = style(Unbounded, 500, 22f, 28f, -0.6f, ink, TNUM)
    val Unit = style(Inter, 500, 13f, 16f, 0f, ink2)
    val Word = style(Inter, 500, 15f, 20f, 0.1f, OrbitPalette.Good)
    val Lead = style(Inter, 400, 15f, 22f, -0.1f, ink2)
    val Body = style(Inter, 500, 15f, 20f, -0.1f, ink)
    val BodyStrong = style(Inter, 600, 15f, 20f, -0.1f, ink)
    val Meta = style(Inter, 400, 13f, 18f, 0f, ink2)
    val Eyebrow = style(Inter, 600, 13f, 18f, 0.1f, ink2)
    val Label = style(Inter, 600, 12f, 16f, 0.2f, ink2)
    val Caption = style(Inter, 500, 11f, 14f, 0.2f, ink2, TNUM)
    /** Uppercase: pass the text already upper-cased ("READINESS"). */
    val Overline = style(Inter, 600, 11f, 14f, 1.4f, ink)
    val Tab = style(Inter, 600, 14f, 20f, -0.1f, ink)
    val NavLabel = style(Inter, 600, 11f, 14f, 0.1f, ink)
    val Button = style(Inter, 600, 16f, 20f, -0.1f, OrbitPalette.OnInk)
    val ButtonGhost = style(Inter, 600, 15f, 20f, -0.1f, ink)
    val Segment = style(Inter, 600, 13f, 0f, 0f, ink)
    /** Uppercase ESTIMATE badge. */
    val Badge = style(Inter, 700, 10f, 0f, 0.8f, OrbitPalette.Good)
    val RingName = style(Unbounded, 500, 17f, 22f, -0.3f, ink)
}

/**
 * Puts single-line text in its CSS line box of [lineHeight]: the text's natural box (ascent + descent) centred in a
 * box exactly [lineHeight] tall, as CSS half-leading does. Needed whenever the token line height is below the font's
 * natural height (big Unbounded numerals: 76 / 80 against a taller natural box), because Compose never shrinks a line.
 */
fun Modifier.lineBox(lineHeight: TextUnit): Modifier = layout { measurable, constraints ->
    val h = lineHeight.roundToPx()
    val p = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    layout(p.width, h) { p.place(0, (h - p.height) / 2) }
}

/** [lineBox] at [style]'s line height. */
fun Modifier.lineBox(style: TextStyle): Modifier = lineBox(style.lineHeight)
