package dev.avijit.orbithealth.ui.scale

import androidx.compose.foundation.background
import dev.avijit.orbithealth.ui.theme.OrbitAccent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.data.BodyMeasurement
import dev.avijit.orbithealth.scale.Estimate
import dev.avijit.orbithealth.ui.charts.TrendLine
import dev.avijit.orbithealth.ui.components.DangerButton
import dev.avijit.orbithealth.ui.components.EstimateBadge
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListGroupLabel
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitIconButton
import dev.avijit.orbithealth.ui.components.OrbitIconButtonDefaults
import dev.avijit.orbithealth.ui.components.OrbitSheet
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.SegmentedPill
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.design.CoachPrimary
import dev.avijit.orbithealth.ui.design.CoachSecondary
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.ui.theme.lineBox
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val Gutter = 24.dp
private val DayTime = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm")

/**
 * Weight & body: "Weigh in", the latest weigh-in with its estimates, then the 7-day-median weight and body-fat
 * trends (changes inside the noise floor are called steady), and the history (tap one to delete it).
 */
@Composable
fun WeightScreen(vm: WeightViewModel, onBack: () -> Unit, onWeighIn: () -> Unit) {
    val st by vm.state.collectAsStateWithLifecycle()
    var source by remember { mutableStateOf<Pair<String, Estimate>?>(null) }
    var deleting by remember { mutableStateOf<BodyMeasurement?>(null) }
    var checking by remember { mutableStateOf<dev.avijit.orbithealth.data.UnassignedWeighIn?>(null) }
    val zone = remember { ZoneId.systemDefault() }
    // Body.dc.html ("Weight and body"): the coach's night ground and back square.
    dev.avijit.orbithealth.ui.design.CoachGround {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(bottom = 24.dp)) {
            dev.avijit.orbithealth.ui.design.BackButton(
                onBack,
                modifier = Modifier.padding(start = 16.dp, top = 18.dp),
            )
            Column(Modifier.padding(start = Gutter, end = Gutter, top = 10.dp).livingEnter(0)) {
                Text("Body", style = OrbitTypography.Eyebrow, modifier = Modifier.lineBox(OrbitTypography.Eyebrow))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildAnnotatedString { append("Weight "); withStyle(OrbitAccent) { append("& body") } },
                        style = OrbitTypography.Title, maxLines = 1,
                        modifier = Modifier.weight(1f).padding(top = 2.dp).lineBox(OrbitTypography.Title).semantics { heading() },
                    )
                    SegmentedPill(WeightRange.entries.map { it.label }, st.range.ordinal, { vm.selectRange(WeightRange.entries[it]) })
                }
            }
            Column(Modifier.padding(horizontal = Gutter)) {
                CoachPrimary(if (st.pairedScale == null) "Weigh in · pair your scale" else "Weigh in", onWeighIn, Modifier.padding(top = 18.dp).fillMaxWidth().livingEnter(60))
                st.batteryWarning?.let { w ->
                    dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Attention, Modifier.padding(top = 14.dp).fillMaxWidth()) {
                        Text("Scale batteries", style = OrbitTypography.BodyStrong)
                        Text(w, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (!st.loaded) return@Column
                if (st.unassigned.isNotEmpty()) {
                    ListGroupLabel("Unassigned weigh-ins", gutter = 0.dp)
                    Text(UnassignedCopy.INTRO, style = OrbitTypography.Meta, modifier = Modifier.padding(bottom = 8.dp))
                    ListCard {
                        st.unassigned.take(20).forEachIndexed { i, u ->
                            ListRow(
                                u.at.atZone(zone).format(DayTime), first = i == 0, value = "%.1f kg".format(u.kg), chevron = true,
                                caption = "Stored on the scale",
                            ) { checking = u }
                        }
                    }
                }
                val latest = st.latest
                if (latest == null) {
                    Text(
                        "No weigh-ins yet. Open Weigh in and step on your scale barefoot: Orbit Health finds it, pairs it and keeps the readings on this phone.",
                        style = OrbitTypography.Insight, modifier = Modifier.padding(top = 20.dp).livingEnter(120),
                    )
                    return@Column
                }
                dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.ReadinessA, Modifier.padding(top = 16.dp).fillMaxWidth().livingEnter(120), contentPadding = PaddingValues(20.dp)) {
                    Text(latest.at.atZone(zone).format(DayTime), style = OrbitTypography.Label, modifier = Modifier.lineBox(OrbitTypography.Label))
                    Text(
                        buildAnnotatedString { append("%.1f".format(latest.kg)); withStyle(OrbitTypography.Unit.toSpanStyle()) { append(" kg") } },
                        style = OrbitTypography.NumMd, modifier = Modifier.padding(top = 6.dp),
                    )
                    st.trend.weightChange?.let {
                        Text("${WeightMath.signed(it)} kg on last week (7-day median)", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                st.latestComposition?.let { c ->
                    Row(Modifier.padding(top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Latest estimates", style = OrbitTypography.Eyebrow, modifier = Modifier.weight(1f).lineBox(OrbitTypography.Eyebrow))
                        EstimateBadge()
                    }
                    ListCard {
                        estimateRows(c).forEachIndexed { i, (label, e) ->
                            ListRow(label, first = i == 0, value = BodyCopy.value(e), chevron = true) { source = label to e }
                        }
                    }
                }
                if (st.needsProfile) {
                    Text("Add your height and birthday (Weigh in asks) to see body-fat estimates.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp))
                }
                val pts = st.trend.points.filter { !it.outlier }
                if (pts.size >= 2) {
                    val t0 = pts.first().at.toEpochMilli().toFloat()
                    val span = (pts.last().at.toEpochMilli() - pts.first().at.toEpochMilli()).coerceAtLeast(1).toFloat()
                    val xs = pts.map { (it.at.toEpochMilli() - t0) / span }
                    TrendCard("Weight", "%.1f kg".format(pts.last().kg), st.trend.weightChange?.let { "${WeightMath.signed(it)} kg / wk" }, OrbitPalette.ReadinessA) {
                        TrendLine(pts.map { it.kg.toFloat() }, OrbitPalette.ReadinessA, xs = xs, minSpan = 2f, stroke = OrbitPalette.Optimal, height = 62.dp)
                    }
                    val fats = pts.mapNotNull { p -> p.fatPct?.let { p to it } }
                    if (fats.size >= 2) {
                        val note = st.trend.fatChange?.let { d ->
                            if (st.trend.fatChangeMeaningful) "${WeightMath.signed(d)} pts / wk" else "steady"
                        }
                        TrendCard("Body fat", "%.1f %%".format(fats.last().second), note, OrbitPalette.ActivityA) {
                            TrendLine(
                                fats.map { it.second.toFloat() }, OrbitPalette.ActivityA, xs = fats.map { (it.first.at.toEpochMilli() - t0) / span },
                                minSpan = 3f, stroke = OrbitPalette.ActivityB, height = 62.dp,
                            )
                        }
                    }
                    Text(
                        "Lines follow the 7-day median of your weight and impedance; readings far off it are left out. Body-fat changes under half a point a week are within the scale's noise.",
                        style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp),
                    )
                }
                BodySettings(st, vm)
                ListGroupLabel("History", gutter = 0.dp)
                ListCard {
                    st.history.take(60).forEachIndexed { i, m ->
                        ListRow(
                            m.at.atZone(zone).format(DayTime), first = i == 0, value = "%.1f kg".format(m.kg),
                            caption = when {
                                m.isOffline -> "Stored on the scale"
                                m.impedanceOhm == null -> "No impedance"
                                else -> null
                            },
                        ) { deleting = m }
                    }
                }
            }
        }
    }
    source?.let { (label, e) ->
        OrbitSheet(title = label, kicker = "Where this comes from", onDismiss = { source = null }) {
            Text(BodyCopy.value(e), style = OrbitTypography.Value)
            e.accuracy?.let { Text("Typical error: $it.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp)) }
            Text(e.source, style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp))
            Spacer(Modifier.height(22.dp))
            CoachPrimary("Close", { source = null }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
        }
    }
    checking?.let { u ->
        OrbitSheet(title = "Was this you?", kicker = u.at.atZone(zone).format(DayTime), onDismiss = { checking = null }) {
            Text(UnassignedCopy.sheet(u.kg), style = OrbitTypography.Lead)
            Spacer(Modifier.height(22.dp))
            CoachPrimary("This was me", { vm.claim(u.id); checking = null }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            dev.avijit.orbithealth.ui.design.CoachSecondary("Not me", { vm.reject(u.id); checking = null }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
        }
    }
    deleting?.let { m ->
        OrbitSheet(title = "Delete this weigh-in?", kicker = m.at.atZone(zone).format(DayTime), onDismiss = { deleting = null }) {
            Text("%.1f kg. It is removed from this phone and from your trend.".format(m.kg), style = OrbitTypography.Lead)
            Spacer(Modifier.height(22.dp))
            CoachPrimary("Keep it", { deleting = null }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            DangerButton("Delete", { vm.delete(m.id); deleting = null }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Waist, calibration and model choices: minimal inputs (the coach lane brings a full check-in later). */
@Composable
private fun BodySettings(st: WeightUiState, vm: WeightViewModel) {
    var editing by remember { mutableStateOf<String?>(null) }
    ListGroupLabel("Your estimates", gutter = 0.dp)
    ListCard {
        ListRow(
            "Waist", first = true, chevron = true, value = st.waistCm?.let { "%.0f cm".format(it) } ?: "Add",
            caption = "For waist-to-height, the visceral-fat stand-in",
        ) { editing = "waist" }
        ListRow(
            "Body-fat calibration", first = false, chevron = true,
            value = if (st.fatOffsetPct == 0.0) "None" else WeightMath.signed(st.fatOffsetPct) + " pts",
            caption = st.fatOffsetNote ?: "Align with a DXA scan from the same morning",
        ) { editing = "offset" }
        ListRow(
            "East Asian equation", first = false, caption = "Wu 2015, built on Taiwanese adults",
            onClick = { vm.setEastAsian(!st.eastAsian) },
            trailing = { dev.avijit.orbithealth.ui.components.OrbitToggle(st.eastAsian, onCheckedChange = vm::setEastAsian) },
        )
        ListRow(
            "Athletic BMR", first = false, caption = "Cunningham, from fat-free mass",
            onClick = { vm.setAthletic(!st.athletic) },
            trailing = { dev.avijit.orbithealth.ui.components.OrbitToggle(st.athletic, onCheckedChange = vm::setAthletic) },
        )
    }
    when (editing) {
        "waist" -> {
            var v by remember { mutableStateOf((st.waistCm ?: 85.0).toInt().toString()) }
            OrbitSheet(title = "Waist", kicker = "Measure at the navel, breathing out", onDismiss = { editing = null }) {
                ListCard {
                    dev.avijit.orbithealth.ui.components.StepperRow(
                        "Waist", "cm", v, null, first = true, last = true,
                        onValue = { v = it.filter(Char::isDigit).take(3) },
                        onStep = { v = ((v.toIntOrNull() ?: 85) + it).coerceIn(40, 250).toString() },
                    )
                }
                Spacer(Modifier.height(22.dp))
                CoachPrimary("Save", { v.toIntOrNull()?.takeIf { it in 40..250 }?.let { vm.setWaist(it.toDouble()) }; editing = null }, Modifier.fillMaxWidth())
                if (st.waistCm != null) {
                    Spacer(Modifier.height(10.dp))
                    dev.avijit.orbithealth.ui.design.CoachSecondary("Remove", { vm.setWaist(null); editing = null }, Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        "offset" -> {
            var tenths by remember { mutableStateOf(Math.round(st.fatOffsetPct * 10).toInt()) }
            OrbitSheet(title = "Body-fat calibration", kicker = "Added to every body-fat estimate", onDismiss = { editing = null }) {
                Text(
                    "If a DXA scan on the same morning read differently, add the difference here. Re-check after about a 10% change in weight.",
                    style = OrbitTypography.Lead,
                )
                Spacer(Modifier.height(14.dp))
                ListCard {
                    dev.avijit.orbithealth.ui.components.StepperRow(
                        "Offset", "pts", WeightMath.signed(tenths / 10.0), null, first = true, last = true, readOnly = true,
                        onValue = {}, onStep = { tenths = (tenths + it * 5).coerceIn(-150, 150) },
                    )
                }
                Spacer(Modifier.height(22.dp))
                CoachPrimary("Save", { vm.setFatOffset(tenths / 10.0, "DXA"); editing = null }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                dev.avijit.orbithealth.ui.design.CoachSecondary("Clear", { vm.setFatOffset(0.0, "DXA"); editing = null }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun TrendCard(title: String, value: String, note: String?, hue: androidx.compose.ui.graphics.Color, chart: @Composable () -> Unit) {
    dev.avijit.orbithealth.ui.design.CoachTintCard(hue, Modifier.padding(top = 12.dp).fillMaxWidth(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = OrbitTypography.BodyStrong, modifier = Modifier.weight(1f))
            note?.let { Text(it, style = OrbitTypography.Caption) }
        }
        Text(value, style = OrbitTypography.Value, modifier = Modifier.padding(top = 4.dp))
        Box(Modifier.padding(top = 12.dp)) { chart() }
    }
}

/** The unassigned weigh-ins' words (tests read them from here). */
object UnassignedCopy {
    const val INTRO = "Your scale kept these while the phone was away, but they're more than 3 kg off your recent weight. " +
        "Someone else may have stepped on."
    fun sheet(kg: Double) = "%.1f kg. \"This was me\" adds it to your trend. \"Not me\" discards it, and it won't come back next time the scale syncs.".format(kg)
}
