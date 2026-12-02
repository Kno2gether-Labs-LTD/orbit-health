package dev.avijit.orbithealth.ui.sleep

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.insights.NightBreathing
import dev.avijit.orbithealth.ui.components.EstimateBadge
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.ui.theme.lineBox
import kotlin.math.roundToInt

/**
 * Night breathing (never a diagnosis): the nightly SpO₂ means as dots against the user's usual (a dashed line),
 * nights below it in the attention hue, the usual / lowest / share-under-90 figures, and the non-diagnostic wording
 * with the doctor advice. Before ten nights it only says how many it has.
 */
@Composable
fun BreathingCard(r: NightBreathing.Result, modifier: Modifier = Modifier) {
    TintedCard(OrbitPalette.Spo2A, modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Symbol(OrbitSymbol.Breath, size = 18.dp, strokeWidth = 1.7f, tint = OrbitPalette.Spo2A)
            Text("Night breathing", style = OrbitTypography.BodyStrong, modifier = Modifier.weight(1f).lineBox(OrbitTypography.BodyStrong).semantics { heading() })
            EstimateBadge()
        }
        Text(NightBreathing.headline(r), style = OrbitTypography.InsightSm, modifier = Modifier.padding(top = 10.dp))
        if (r is NightBreathing.Result.Summary) {
            NightDots(r, Modifier.padding(top = 14.dp).fillMaxWidth().height(44.dp))
            Text(
                "Usual ${"%.1f".format(java.util.Locale.UK, r.usualMean)}% · lowest reading ${r.lowest.roundToInt()}% · " +
                    "${"%.1f".format(java.util.Locale.UK, r.shareUnder90 * 100)}% of readings under 90%",
                style = OrbitTypography.Meta.copy(color = OrbitPalette.Ink, fontFeatureSettings = "tnum"), modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(NightBreathing.NOT_A_DIAGNOSIS, style = OrbitTypography.Meta)
            Text(NightBreathing.DOCTOR_ADVICE, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp))
        } else {
            Text(
                "It reads the SpO₂ checks your ring makes overnight and compares each night with your own usual.",
                style = OrbitTypography.Meta, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun NightDots(r: NightBreathing.Result.Summary, modifier: Modifier) {
    val means = r.nights.map { it.mean }
    val lo = minOf(means.min(), r.usualMean) - 1.0
    val hi = maxOf(means.max(), r.usualMean) + 1.0
    Canvas(modifier.clearAndSetSemantics { contentDescription = "${r.lowerNights} of ${r.nights.size} nights below your usual" }) {
        fun y(v: Double) = (size.height * (1 - (v - lo) / (hi - lo))).toFloat()
        val step = if (r.nights.size > 1) size.width / (r.nights.size - 1) else 0f
        val uy = y(r.usualMean)
        drawLine(OrbitPalette.Ink.copy(alpha = 0.35f), Offset(0f, uy), Offset(size.width, uy), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        r.nights.forEachIndexed { i, n ->
            val c = if (n.belowUsual) OrbitPalette.Attention else OrbitPalette.Spo2B
            drawCircle(c, (if (n.belowUsual) 4f else 3f) * density, Offset(i * step, y(n.mean)))
        }
    }
}
