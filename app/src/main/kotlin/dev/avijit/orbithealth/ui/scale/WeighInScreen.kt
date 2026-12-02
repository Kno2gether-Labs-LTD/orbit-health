package dev.avijit.orbithealth.ui.scale

import androidx.compose.foundation.layout.heightIn
import android.bluetooth.BluetoothAdapter
import dev.avijit.orbithealth.ui.theme.OrbitAccent
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.Estimate
import dev.avijit.orbithealth.ui.components.EstimateBadge
import dev.avijit.orbithealth.ui.design.CoachSecondary
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListGroupLabel
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitIconButton
import dev.avijit.orbithealth.ui.components.OrbitIconButtonDefaults
import dev.avijit.orbithealth.ui.components.OrbitSheet
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.RollingNumber
import dev.avijit.orbithealth.ui.components.SegmentedPill
import dev.avijit.orbithealth.ui.components.StepperRow
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.design.CoachPrimary
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.onboarding.OnboardingPermissions
import dev.avijit.orbithealth.ui.sky.Sky
import dev.avijit.orbithealth.ui.sky.SkyKind
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.ui.theme.lineBox

private val Gutter = 24.dp
private val SexOptions = listOf(Sex.FEMALE to "Female", Sex.MALE to "Male", Sex.UNSPECIFIED to "Prefer not to say")

/**
 * Weigh in (Living Skies): a Tide sky holding the live weight, which rolls as the scale settles, with a stable
 * indicator; then the result card, every estimate labelled and tappable for where it comes from. Bluetooth access is
 * asked for here if it is missing (the simulator needs none). The scale is held only while this screen is open.
 */
@Composable
fun WeighInScreen(
    vm: WeighInViewModel,
    simulated: Boolean,
    onBack: () -> Unit,
    onOpenWeight: () -> Unit,
    /** The done button (setup says "Continue setup"; it then returns to setup instead of Weight). */
    doneLabel: String = "See your trend",
) {
    val st by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var blocked by remember { mutableStateOf<String?>(null) }

    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (OnboardingPermissions.bluetoothOn(context)) { blocked = null; vm.open() } else blocked = WeighInCopy.BLUETOOTH
    }
    fun begin() {
        when {
            simulated -> { blocked = null; vm.open() }
            !OnboardingPermissions.bluetoothOn(context) ->
                runCatching { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.onFailure { blocked = WeighInCopy.BLUETOOTH }
            else -> { blocked = null; vm.open() }
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (OnboardingPermissions.bluetoothGranted(context)) begin() else blocked = WeighInCopy.BLUETOOTH
    }
    LaunchedEffect(Unit) {
        if (simulated || OnboardingPermissions.bluetoothGranted(context)) begin() else permissions.launch(OnboardingPermissions.bluetooth)
    }
    // No stop on dispose: a rotation, unfold or theme change recomposes this screen, and the session (in the
    // ViewModel) must survive it. Leaving the screen clears the ViewModel, which lets go of the scale.

    WeighInContent(
        st, blocked, simulated, onBack = onBack, onOpenWeight = onOpenWeight, doneLabel = doneLabel,
        onRetry = {
            if (simulated || OnboardingPermissions.bluetoothGranted(context)) { blocked = null; if (st.phase is WeighInPhase.NeedsProfile) vm.open() else vm.start() }
            else permissions.launch(OnboardingPermissions.bluetooth)
        },
        onForm = vm::setForm, onSaveForm = vm::saveAboutYou, onConfirm = vm::confirmPair,
    )
}

@Composable
internal fun WeighInContent(
    st: WeighInUiState,
    blocked: String?,
    simulated: Boolean,
    onBack: () -> Unit,
    onOpenWeight: () -> Unit,
    onRetry: () -> Unit,
    onForm: (AboutYouForm) -> Unit,
    onSaveForm: () -> Unit,
    onConfirm: (Boolean) -> Unit = {},
    doneLabel: String = "See your trend",
) {
    var source by remember { mutableStateOf<Pair<String, Estimate>?>(null) }
    val focus = LocalFocusManager.current
    dev.avijit.orbithealth.ui.design.CoachGround {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(bottom = 24.dp)) {
            Hero(st, blocked, simulated, onBack)
            Column(Modifier.padding(horizontal = Gutter)) {
                Text(st.tip, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 14.dp).livingEnter(120))
                st.vendorNote?.takeIf { !simulated && st.phase !is WeighInPhase.Done }?.let {
                    dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Good, Modifier.padding(top = 12.dp).fillMaxWidth(), amount = 0.08f) {
                        Text(it, style = OrbitTypography.Meta.copy(color = OrbitPalette.Ink))
                    }
                }
                val failure = blocked ?: (st.phase as? WeighInPhase.Failed)?.message
                when {
                    failure != null -> {
                        dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Attention, Modifier.padding(top = 16.dp).fillMaxWidth(), amount = 0.10f) {
                            Text(failure, style = OrbitTypography.Body)
                        }
                        CoachPrimary("Try again", onRetry, Modifier.padding(top = 20.dp).fillMaxWidth())
                    }
                    st.phase is WeighInPhase.NeedsProfile -> AboutYouStep(st.form, onForm, { focus.clearFocus(); onSaveForm() })
                    st.phase is WeighInPhase.Confirm -> {
                        Text(
                            "Make sure it's your scale: nothing is sent to it until you pair. Orbit Health uses its guest slot, so the scale's own users stay as they are.",
                            style = OrbitTypography.Lead, modifier = Modifier.padding(top = 16.dp),
                        )
                        if (st.phase.experimental) {
                            dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Attention, Modifier.padding(top = 16.dp).fillMaxWidth(), amount = 0.10f) {
                                Text(WeighInCopy.EXPERIMENTAL, style = OrbitTypography.Body)
                                Text(WeighInCopy.EXPERIMENTAL_NOTE, style = OrbitTypography.Body, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                        CoachPrimary(WeighInCopy.confirm(st.phase.name), { onConfirm(true) }, Modifier.padding(top = 20.dp).fillMaxWidth())
                        CoachSecondary("Not my scale", { onConfirm(false) }, Modifier.padding(top = 10.dp).fillMaxWidth())
                    }
                    st.phase is WeighInPhase.Done -> {
                        ResultCards(st.phase.result, st.imported, st.toCheck) { label, e -> source = label to e }
                        CoachPrimary(doneLabel, onOpenWeight, Modifier.padding(top = 24.dp).fillMaxWidth())
                        CoachSecondary("Weigh again", onRetry, Modifier.padding(top = 10.dp).fillMaxWidth())
                    }
                    else -> Unit
                }
            }
        }
    }
    source?.let { (label, e) -> SourceSheet(label, e) { source = null } }
}

/** The Tide sky with the header, the weight and the phase line. */
@Composable
private fun Hero(st: WeighInUiState, blocked: String?, simulated: Boolean, onBack: () -> Unit) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // WeighIn.dc.html: the reading on a mint-to-night hero card instead of the old tide sky.
    Box(
        Modifier.fillMaxWidth().heightIn(min = statusTop + 340.dp).clip(RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))
            .background(Brush.linearGradient(0f to androidx.compose.ui.graphics.Color(0xFF1D3A44), 0.7f to androidx.compose.ui.graphics.Color(0xFF14123A), start = androidx.compose.ui.geometry.Offset.Zero, end = androidx.compose.ui.geometry.Offset(400f, 1100f))),
    ) {
        Column(Modifier.fillMaxWidth().padding(top = statusTop, bottom = 24.dp)) {
            dev.avijit.orbithealth.ui.design.BackButton(onBack, Modifier.padding(start = 16.dp, top = 12.dp))
            Column(Modifier.padding(start = Gutter, end = Gutter, top = 6.dp).livingEnter(0)) {
                Text(if (simulated) "Body · simulated scale" else "Body", style = OrbitTypography.Eyebrow.copy(color = OrbitPalette.InkSky2), modifier = Modifier.lineBox(OrbitTypography.Eyebrow))
                Text(
                    buildAnnotatedString { append("Weigh "); withStyle(OrbitAccent) { append("in") } },
                    style = OrbitTypography.Title, modifier = Modifier.padding(top = 2.dp).lineBox(OrbitTypography.Title).semantics { heading() },
                )
            }
            Spacer(Modifier.heightIn(min = 56.dp)) // the hero grows with large fonts instead of clipping
            WeightReadout(st.phase, blocked != null, Modifier.padding(horizontal = Gutter).padding(bottom = 26.dp))
        }
    }
}

@Composable
private fun WeightReadout(phase: WeighInPhase, blocked: Boolean, modifier: Modifier) {
    val kg = when (phase) {
        is WeighInPhase.Weighing -> phase.kg
        is WeighInPhase.Done -> phase.result.kg
        else -> null
    }
    val settled = phase is WeighInPhase.Done || (phase as? WeighInPhase.Weighing)?.stable == true
    Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(verticalAlignment = Alignment.Bottom) {
            if (kg != null) RollingNumber("%.1f".format(kg), OrbitTypography.NumXl)
            else Text("—", style = OrbitTypography.NumXl.copy(color = OrbitPalette.Ink.copy(alpha = 0.5f)))
            Text("kg", style = OrbitTypography.Unit.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(start = 6.dp, bottom = 14.dp))
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(settled = settled, active = !blocked && phase !is WeighInPhase.Failed && phase !is WeighInPhase.NeedsProfile)
            AnimatedContent(phaseLine(phase, blocked), transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "phase") { line ->
                Text(line, style = OrbitTypography.Body.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(start = 10.dp))
            }
        }
    }
}

internal fun phaseLine(phase: WeighInPhase, blocked: Boolean): String = when {
    blocked -> "Bluetooth is needed"
    else -> when (phase) {
        WeighInPhase.NeedsProfile -> "A few details first"
        is WeighInPhase.Searching -> "Step on the scale, barefoot"
        is WeighInPhase.Confirm -> "Found ${phase.name}"
        is WeighInPhase.Connecting -> "Connecting to ${phase.name}…"
        is WeighInPhase.Weighing -> when {
            phase.kg == null -> "Connected. Stand still"
            phase.stable -> "Settled"
            else -> "Hold still…"
        }
        is WeighInPhase.Done -> "Saved"
        is WeighInPhase.Failed -> "Didn't finish"
    }
}

/** A breathing dot while working; it turns optimal green and stops once the number settled. */
@Composable
private fun StatusDot(settled: Boolean, active: Boolean) {
    val pulse = rememberInfiniteTransition(label = "dot")
    val s by pulse.animateFloat(0.7f, 1.15f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "dot-scale")
    val color by animateColorAsState(if (settled) OrbitPalette.Optimal else OrbitPalette.Good, tween(300), label = "dot-color")
    Box(
        Modifier.size(10.dp).scale(if (settled || !active) 1f else s).clip(CircleShape)
            .background(if (active || settled) color else OrbitPalette.Ink2),
    )
}

/** The short "About you" step: what the estimates need and the profile doesn't have yet. */
@Composable
private fun AboutYouStep(f: AboutYouForm, onForm: (AboutYouForm) -> Unit, onSave: () -> Unit) {
    fun step(v: String, by: Int, lo: Int, hi: Int) = ((v.toIntOrNull() ?: lo) + by).coerceIn(lo, hi).toString()
    ListGroupLabel("About you", gutter = 0.dp)
    Text(
        "Body fat, muscle and BMR depend on your height, age and sex. They stay on this phone.",
        style = OrbitTypography.Lead, modifier = Modifier.padding(bottom = 12.dp),
    )
    ListCard {
        StepperRow("Height", "cm", f.height, null, first = true, onValue = { onForm(f.copy(height = it.filter(Char::isDigit).take(3))) }, onStep = { onForm(f.copy(height = step(f.height, it, 100, 250))) })
        StepperRow("Born in", "", f.year, null, first = false, onValue = { onForm(f.copy(year = it.filter(Char::isDigit).take(4))) }, onStep = { onForm(f.copy(year = step(f.year, it, 1900, 2030))) })
        StepperRow("Month", "", f.month, null, first = false, onValue = { onForm(f.copy(month = it.filter(Char::isDigit).take(2))) }, onStep = { onForm(f.copy(month = step(f.month, it, 1, 12))) })
        StepperRow("Day", "", f.day, null, first = false, last = true, onValue = { onForm(f.copy(day = it.filter(Char::isDigit).take(2))) }, onStep = { onForm(f.copy(day = step(f.day, it, 1, 31))) })
    }
    ListGroupLabel("Sex", gutter = 0.dp)
    SegmentedPill(SexOptions.map { it.second }, SexOptions.indexOfFirst { it.first == f.sex }.coerceAtLeast(0), { onForm(f.copy(sex = SexOptions[it].first)) })
    f.error?.let { Text(it, style = OrbitTypography.Meta, color = OrbitPalette.Attention, modifier = Modifier.padding(top = 12.dp)) }
    CoachPrimary("Continue", onSave, Modifier.padding(top = 24.dp).fillMaxWidth())
}

/** The result: every estimate as a tappable row, then the scale's own numbers in a quiet details card. */
@Composable
private fun ResultCards(r: WeighInResult, imported: Int, toCheck: Int, onSource: (String, Estimate) -> Unit) {
    val c = r.composition
    Row(Modifier.padding(top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Estimates", style = OrbitTypography.Eyebrow, modifier = Modifier.weight(1f).lineBox(OrbitTypography.Eyebrow))
        EstimateBadge()
    }
    ListCard {
        estimateRows(c).forEachIndexed { i, (label, e) ->
            ListRow(label, first = i == 0, value = BodyCopy.value(e), chevron = true, caption = if (i == 0) null else e.accuracy) { onSource(label, e) }
        }
        c.waistToHeight?.let { w ->
            ListRow("Waist to height", first = false, value = "%.2f · %s".format(w.ratio, w.band.label), chevron = true) {
                onSource("Waist to height", Estimate(w.ratio, "", w.source))
            }
        }
    }
    Text(
        if (c.usedImpedance) "Tap a number to see how it is worked out. Trends over weeks are more reliable than one reading."
        else "The scale measured no impedance (shoes or socks?), so body fat comes from ${if (c.fatMethod.name == "WAIST") "your waist" else "BMI"} alone.",
        style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp),
    )
    if (r.vendorBmi != null || r.vendorFatPct != null || r.impedanceOhm != null || imported > 0 || toCheck > 0) {
        ListGroupLabel("Details", gutter = 0.dp)
        ListCard {
            var first = true
            r.impedanceOhm?.let { ListRow("Impedance", first = first, value = "$it Ω"); first = false }
            r.vendorFatPct?.let { ListRow("Body fat · scale's own estimate", first = first, value = "%.1f %%".format(it)); first = false }
            r.vendorBmi?.let { ListRow("BMI · scale's own estimate", first = first, value = "%.1f".format(it)); first = false }
            if (imported > 0) { ListRow("Earlier weigh-ins from the scale", first = first, value = "$imported added"); first = false }
            if (toCheck > 0) ListRow("Someone else's? Check on Weight & body", first = first, value = "$toCheck to check")
        }
    }
}

internal fun estimateRows(c: dev.avijit.orbithealth.scale.BodyComposition): List<Pair<String, Estimate>> = listOfNotNull(
    "BMI" to c.bmi,
    "Body fat" to c.fatPct,
    "Fat mass" to c.fatMassKg,
    "Fat-free mass" to c.fatFreeMassKg,
    c.muscleMassKg?.let { "Skeletal muscle" to it },
    "Water" to c.waterPct,
    "BMR" to c.bmrKcal,
)

/** Number formats for estimates. */
object BodyCopy {
    fun value(e: Estimate): String = when (e.unit) {
        "kcal" -> "%,d kcal".format(Math.round(e.value))
        "" -> "%.1f".format(e.value)
        "%" -> "%.1f %%".format(e.value)
        else -> "%.1f %s".format(e.value, e.unit)
    }
}

@Composable
private fun SourceSheet(label: String, e: Estimate, onDismiss: () -> Unit) {
    OrbitSheet(title = label, kicker = "Where this comes from", onDismiss = onDismiss) {
        Text(BodyCopy.value(e), style = OrbitTypography.Value)
        e.accuracy?.let { Text("Typical error: $it.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp)) }
        Text(e.source, style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp))
        Text(
            "An estimate: a home scale measures only weight and the resistance between your feet. Everything else comes from published equations.",
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 14.dp),
        )
        Spacer(Modifier.height(22.dp))
        CoachPrimary("Close", onDismiss, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
    }
}

