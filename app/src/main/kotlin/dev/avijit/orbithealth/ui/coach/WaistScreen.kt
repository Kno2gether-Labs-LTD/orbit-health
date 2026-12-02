package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.scale.OpenBiaModel
import dev.avijit.orbithealth.scale.WaistBand
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.StepperRow
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class WaistDeps(
    val settings: Flow<SettingsSnapshot>,
    /** Stores the waist and records the week's check-in. */
    val save: suspend (Double) -> Unit,
)

object WaistMath {
    /** The ratio and its band (NICE: <0.40 low, 0.40–0.49 healthy, 0.50–0.59 increased, ≥0.60 high). */
    fun band(waistCm: Double, heightCm: Double): Pair<Double, WaistBand>? {
        if (heightCm <= 0 || waistCm !in 40.0..250.0) return null
        val r = waistCm / heightCm
        return r to OpenBiaModel.waistBand(r)
    }

    fun note(b: WaistBand): String = when (b) {
        WaistBand.LOW -> "Below the usual range. Worth a word with your GP if you're also losing weight without trying."
        WaistBand.HEALTHY -> "In the healthy range. Keeping it there is the goal."
        WaistBand.INCREASED -> "Increased: more weight around the middle than is ideal. Small, steady changes move this."
        WaistBand.HIGH -> "High. Worth talking through with your GP, alongside the changes in your plan."
    }
}

/**
 * The weekly waist check-in: one number (tape at the navel, breathing out) with the waist-to-height ratio and its
 * band drawn live on the four-band scale. Saving records this week's check-in for the streak.
 */
@Composable
fun WaistScreen(deps: WaistDeps, onBack: () -> Unit) {
    val s by deps.settings.collectAsStateWithLifecycle(initialValue = null)
    val snap = s ?: return
    val scope = rememberCoroutineScope()
    var cm by remember { mutableStateOf((snap.waistCm ?: 85.0).toInt().toString()) }
    var saved by remember { mutableStateOf(false) }
    val height = snap.profile?.heightCm?.toDouble()
    val value = cm.toIntOrNull()?.toDouble()
    CoachScaffold(
        "Weekly check-in", "Your ", "waist", onBack = onBack,
        bottom = {
            WarmButton(
                if (saved) "Saved · see you next week" else "Save this week's waist",
                {
                    val v = value?.takeIf { it in 40.0..250.0 } ?: return@WarmButton
                    scope.launch { deps.save(v); saved = true; onBack() }
                },
                Modifier.fillMaxWidth(), enabled = value != null && value in 40.0..250.0 && !saved,
            )
        },
    ) {
        Text(
            "Tape round the navel, relaxed, after breathing out. Same time each week, ideally before breakfast.",
            style = OrbitTypography.Lead, modifier = Modifier.padding(top = 10.dp).livingEnter(40),
        )
        snap.waistUpdatedOn?.takeIf { snap.waistCm != null }?.let {
            Text(
                "Last: ${snap.waistCm!!.toInt()} cm on ${it.format(DateTimeFormatter.ofPattern("EEE d MMM"))}",
                style = OrbitTypography.Meta, modifier = Modifier.padding(top = 8.dp),
            )
        }
        ListCard(Modifier.padding(top = 18.dp)) {
            StepperRow(
                "Waist", "cm", cm, if (value != null && value !in 40.0..250.0) "Between 40 and 250 cm" else null, first = true, last = true,
                onValue = { cm = it.filter(Char::isDigit).take(3) }, onStep = { d -> cm = ((cm.toIntOrNull() ?: 85) + d).coerceIn(40, 250).toString() },
            )
        }
        val band = if (height != null && value != null) WaistMath.band(value, height) else null
        if (band == null) {
            Text(
                if (height == null) "Add your height in Me to see your waist-to-height ratio." else "",
                style = OrbitTypography.Meta, modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            val (ratio, b) = band
            TintedCard(bandHue(b), Modifier.padding(top = 16.dp).fillMaxWidth()) {
                Text("Waist-to-height", style = OrbitTypography.Label)
                Row(Modifier.padding(top = 6.dp)) {
                    Text("%.2f".format(java.util.Locale.UK, ratio), style = OrbitTypography.NumMd)
                    Text(" · ${b.label}", style = OrbitTypography.Word.copy(color = bandHue(b)), modifier = Modifier.padding(start = 6.dp, top = 18.dp))
                }
                BandScale(ratio, Modifier.padding(top = 14.dp).fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    listOf("Low", "Healthy", "Increased", "High").forEach {
                        Text(it, style = OrbitTypography.Label, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                    }
                }
                Text(WaistMath.note(b), style = OrbitTypography.Meta, modifier = Modifier.padding(top = 12.dp))
                Text(
                    "A screening guide (NICE) for adults with a BMI under 35, not a diagnosis.",
                    style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

private fun bandHue(b: WaistBand) = when (b) {
    WaistBand.LOW -> OrbitPalette.Spo2A
    WaistBand.HEALTHY -> OrbitPalette.Optimal
    WaistBand.INCREASED -> OrbitPalette.Good
    WaistBand.HIGH -> OrbitPalette.Attention
}

/** Four equal bands (0.30–0.40–0.50–0.60–0.70) with a marker at [ratio]. */
@Composable
private fun BandScale(ratio: Double, modifier: Modifier) {
    val bands = listOf(WaistBand.LOW, WaistBand.HEALTHY, WaistBand.INCREASED, WaistBand.HIGH)
    Canvas(modifier.height(14.dp).clearAndSetSemantics { contentDescription = "Ratio %.2f".format(java.util.Locale.UK, ratio) }) {
        val gap = 3.dp.toPx()
        val w = (size.width - gap * 3) / 4
        val h = 6.dp.toPx()
        val y = (size.height - h) / 2
        bands.forEachIndexed { i, b ->
            drawRoundRect(bandHue(b).copy(alpha = 0.55f), Offset(i * (w + gap), y), Size(w, h), CornerRadius(h / 2))
        }
        val f = ((ratio - 0.30) / 0.40).coerceIn(0.0, 1.0).toFloat()
        val x = f * size.width
        drawCircle(OrbitPalette.Ink, size.height / 2, Offset(x, size.height / 2))
        drawCircle(OrbitPalette.Base0, size.height / 2 - 3.dp.toPx(), Offset(x, size.height / 2))
    }
}

