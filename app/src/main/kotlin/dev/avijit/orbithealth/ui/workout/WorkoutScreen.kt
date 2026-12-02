package dev.avijit.orbithealth.ui.workout

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.ui.coach.CareAdvice
import dev.avijit.orbithealth.ui.coach.CareCopy
import dev.avijit.orbithealth.ui.coach.CarePausedCard
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachMark
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.OptionButton
import dev.avijit.orbithealth.ui.design.PillButton
import dev.avijit.orbithealth.ui.design.StatTile
import dev.avijit.orbithealth.ui.orb.Orb
import dev.avijit.orbithealth.ui.orb.OrbState

/** The player's video area (Workout.dc.html: 380 of 844), capped by the window so Set done stays on screen. */
private val HeaderHeight = 380.dp

/** [HeaderHeight], or 46% of [windowHeight] when that is smaller (landscape, split screen, the Fold cover screen). */
fun headerHeightFor(windowHeight: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp = minOf(HeaderHeight, windowHeight * 0.46f)

/** What the rest countdown announces (a polite live region): only at 30 and 10 seconds, not every second. */
fun restAnnouncement(leftSec: Int): String? = when (leftSec) {
    30 -> "30 seconds of rest left"
    10 -> "10 seconds of rest left"
    else -> null
}

/** Whether system animations are off (Settings › Accessibility › Remove animations): the handoff is skipped. */
@Composable
private fun animationsOff(): Boolean = dev.avijit.orbithealth.ui.design.animatorScale() == 0f

/**
 * The workout: the handoff into the player, sets with the athlete's loop, the rest timer and the finish. [mic] is the
 * voice button (null hides it); [orb] mirrors the voice state on the rest and finish screens.
 */
@Composable
fun WorkoutScreen(
    vm: WorkoutViewModel,
    onClose: () -> Unit,
    onLogFood: () -> Unit,
    mic: (@Composable (Modifier) -> Unit)? = null,
    orb: OrbState? = null,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val skip = animationsOff()
    // The handoff follows the system animator scale (reduced motion shortens or skips it).
    val handoffMs = (HandoffTiming.TOTAL_MS * dev.avijit.orbithealth.ui.design.animatorScale()).toInt().coerceAtLeast(1)
    val handoff = remember { Animatable(if (skip) 1f else 0f) }
    var reversed by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }
    var pain by remember { mutableStateOf(false) }
    val view = androidx.compose.ui.platform.LocalView.current
    // The screen stays on for the whole workout.
    androidx.compose.runtime.DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // Back from the background: the rest deadline is caught up at once.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) vm.resync() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    // Back or X during the workout asks first; leaving the finish screen any way saves it.
    androidx.activity.compose.BackHandler(enabled = s.phase == WorkoutPhase.SET || s.phase == WorkoutPhase.REST || s.phase == WorkoutPhase.SETUP) { confirmEnd = true }
    androidx.activity.compose.BackHandler(enabled = s.phase == WorkoutPhase.COMPLETE) { vm.finish(onClose) }
    LaunchedEffect((s.phase == WorkoutPhase.SET || s.phase == WorkoutPhase.SETUP) && s.exercise == 0 && s.set == 0 && s.logged.isEmpty()) {
        if ((s.phase == WorkoutPhase.SET || s.phase == WorkoutPhase.SETUP) && handoff.value == 0f) {
            try {
                handoff.animateTo(1f, tween(handoffMs, easing = LinearEasing))
            } finally {
                // Cancelled half way (left, or the phase moved on): never stay stuck behind the overlay.
                if (handoff.value < 1f) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { handoff.snapTo(1f) }
            }
        }
    }
    LaunchedEffect(s.phase) {
        if (s.phase == WorkoutPhase.COMPLETE && !reversed) {
            reversed = true
            if (!skip) {
                try {
                    handoff.snapTo(0.99f)
                    handoff.animateTo(0f, tween(handoffMs, easing = LinearEasing))
                } finally {
                    if (handoff.value > 0f) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { handoff.snapTo(0f) }
                }
            }
        }
    }
    val header = headerHeightFor(androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp)
    CoachGround(glow = s.phase == WorkoutPhase.REST || s.phase == WorkoutPhase.COMPLETE) {
        // No exercise shows while training is paused, not even in the handoff. Ending the workout still works.
        val paused = s.care == CareStatus.PAUSED && s.phase != WorkoutPhase.COMPLETE
        if (paused) PausedWorkout(onEnd = if (s.sessionUid == null) null else ({ confirmEnd = true }), onClose = onClose)
        else when (s.phase) {
            WorkoutPhase.LOADING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Orb(OrbState.THINKING, size = 96.dp) }
            WorkoutPhase.MISSING -> MissingSession(onClose)
            WorkoutPhase.REST_DAY -> MissingSession(onClose, CareCopy.REST_DAY, null)
            WorkoutPhase.SETUP -> SetupContent(s, vm, onEnd = { confirmEnd = true }, header = header)
            WorkoutPhase.SET -> SetContent(s, vm, onEnd = { confirmEnd = true }, mic = mic, header = header, onPain = { pain = true })
            WorkoutPhase.REST -> RestContent(s, vm)
            WorkoutPhase.COMPLETE -> CompleteContent(s, vm, onDone = { vm.finish(onClose) }, onLogFood = onLogFood, orb = orb)
        }
        val shownItem = if (s.phase == WorkoutPhase.COMPLETE) s.session?.items?.lastOrNull() else s.item
        if (s.care != CareStatus.PAUSED) HandoffOverlay(handoff.value, shownItem?.exerciseId, s.athlete, header)
        // Announced at 30 and 10 seconds (and once the rest ends), never every second.
        var announce by remember { mutableStateOf("") }
        LaunchedEffect(s.phase, s.restLeftSec) {
            restAnnouncement(s.restLeftSec)?.takeIf { s.phase == WorkoutPhase.REST }?.let { announce = it }
        }
        LaunchedEffect(s.phase) { if (s.phase == WorkoutPhase.SET && s.logged.isNotEmpty()) announce = "Rest over: set ${s.set + 1}" }
        Text(announce, Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = androidx.compose.ui.graphics.Color.Transparent)
        if (s.busySheet && !paused) MachineBusySheet(s, vm)
        if (pain) dev.avijit.orbithealth.ui.design.NotFeelingRightSheet(onDismiss = { pain = false })
        if (confirmEnd) EndWorkoutDialog(
            onSave = { confirmEnd = false; vm.complete() },
            onDiscard = { confirmEnd = false; vm.discard(onClose) },
            onKeepGoing = { confirmEnd = false },
        )
    }
}

/** "End workout?": save what was done (the finish screen), discard it, or keep going. */
@Composable
private fun EndWorkoutDialog(onSave: () -> Unit, onDiscard: () -> Unit, onKeepGoing: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onKeepGoing,
        containerColor = CoachColors.Raised,
        title = { Text("End workout?", style = CoachType.H2) },
        text = { Text("Your logged sets are kept if you save. Discard ends it without a summary.", style = CoachType.Small) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                androidx.compose.material3.TextButton(onClick = onSave) { Text("Save what you did", style = CoachType.BodyStrong.copy(color = CoachColors.Lilac)) }
                androidx.compose.material3.TextButton(onClick = onDiscard) { Text("Discard", style = CoachType.Body.copy(color = CoachColors.PinkText)) }
                androidx.compose.material3.TextButton(onClick = onKeepGoing) { Text("Keep going", style = CoachType.Body) }
            }
        },
    )
}

@Composable
private fun PausedWorkout(onEnd: (() -> Unit)?, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { CarePausedCard() }
        if (onEnd != null) GradientButton("End workout", onEnd, Modifier.fillMaxWidth()) else GradientButton("Back", onClose, Modifier.fillMaxWidth())
    }
}

@Composable
private fun MissingSession(
    onClose: () -> Unit,
    title: String = "This session isn't in your plan any more.",
    detail: String? = "Your programme changed since you opened it. Pick today's session from Plan.",
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BackButton(onClose)
        Spacer(Modifier.weight(1f))
        Orb(OrbState.RESTING, Modifier.align(Alignment.CenterHorizontally), size = 110.dp)
        Text(title, style = CoachType.H2, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        if (detail != null) Text(detail, style = CoachType.Small, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.weight(1f))
        GradientButton("Back", onClose, Modifier.fillMaxWidth())
    }
}

@Composable
private fun SetContent(s: WorkoutUiState, vm: WorkoutViewModel, onEnd: () -> Unit, mic: (@Composable (Modifier) -> Unit)?, header: androidx.compose.ui.unit.Dp, onPain: () -> Unit = {}) {
    val item = s.item ?: return
    val e = s.pack.exercise(item.exerciseId)
    val load = s.loadOf(item.exerciseId)
    val count = s.session?.items?.size ?: 0
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(header)) {
            ExerciseMedia(item.exerciseId, s.athlete, Modifier.fillMaxSize(), description = "Your athlete demonstrating the ${e?.name?.lowercase() ?: "exercise"}")
            Box(Modifier.fillMaxSize().statusBarsPadding()) {
                BackButton(onEnd, Modifier.padding(16.dp), symbol = OrbitSymbol.Close, label = "End workout", translucent = true)
                Text(
                    "${s.session?.name} · ${s.exercise + 1} of $count", style = CoachType.Small.copy(color = CoachColors.Lilac),
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 28.dp),
                )
                Text(
                    "LIVE DEMO · LOOPS WHILE YOU TRAIN", style = CoachType.Tiny.copy(fontSize = 11.sp, letterSpacing = 0.04.sp),
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 14.dp),
                )
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(e?.name ?: "Exercise", style = CoachType.H1, modifier = Modifier.semantics { heading() })
                Text(
                    "${item.sets} sets × ${item.reps}" + (if (item.reps.endsWith("s")) "" else " reps") + (CoachCopy.load(load)?.let { " · $it" } ?: ""),
                    style = CoachType.Body.copy(color = CoachColors.Soft),
                )
            }
            CareAdvice(s.care, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
            SetTiles(s, item.sets, Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp))
            SetSteppers(s, vm, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(CoachColors.Card).border(1.dp, CoachColors.Hairline, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CoachMark(size = 22.dp, planet = false)
                    Text(vm.coachLine(s), style = CoachType.Small.copy(fontSize = 14.sp, lineHeight = 20.sp, color = CoachColors.Ink2))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Feel.entries.forEach { f -> OptionButton(f.label, s.feel == f, { vm.choose(f) }, Modifier.weight(1f)) }
                }
                if (s.placeId != null || s.machine) SetNotes(s, vm, onPain)
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val next = s.session?.items?.getOrNull(s.exercise + 1)
                Text(if (s.set < item.sets - 1) "Next: set ${s.set + 2} of ${item.sets}" else next?.let { "Next: ${s.nameOf(it.exerciseId)}" } ?: "Last set", style = CoachType.Small)
                if (!s.lastSet) Text("Rest ${item.restSec} s after this set", style = CoachType.Small)
            }
            // A timed hold: Ready starts the countdown, which marks the set done by itself.
            val hold = s.holdSec
            if (hold != null) {
                val left = s.holdLeftSec
                if (left == null) OptionButton("Ready · $hold s hold", false, vm::startHold, Modifier.fillMaxWidth(), height = 52.dp)
                else Text(clock(left), style = CoachType.Display, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$left seconds left" })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GradientButton(if (s.lastSet) "Finish workout" else "Set ${s.set + 1} done", vm::setDone, Modifier.weight(1f), height = 58.dp)
                mic?.invoke(Modifier.size(58.dp))
            }
        }
    }
}

/** What this set was: reps (not for timed holds) and the load (only for exercises with external load). */
@Composable
private fun SetSteppers(s: WorkoutUiState, vm: WorkoutViewModel, modifier: Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val hold = s.holdSec
        if (hold != null) {
            Stepper("Hold", "$hold s", null, null, Modifier.weight(1f))
        } else {
            Stepper("Reps", "${s.repsInput ?: "—"}", { vm.stepReps(-1) }, { vm.stepReps(1) }, Modifier.weight(1f), what = "reps")
        }
        if (s.externalLoad) {
            Stepper("Load", CoachCopy.load(s.loadInput) ?: "— kg", { vm.stepLoad(-1) }, { vm.stepLoad(1) }, Modifier.weight(1f), what = "load")
        }
    }
}

@Composable
private fun Stepper(label: String, value: String, onMinus: (() -> Unit)?, onPlus: (() -> Unit)?, modifier: Modifier, what: String = label.lowercase()) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier.heightIn(min = 56.dp).clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, shape).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onMinus != null) PillButton("−", onMinus, Modifier.semantics { contentDescription = "Less $what" }, height = 44.dp)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = CoachType.Tiny)
            Text(value, style = CoachType.BodyStrong, modifier = Modifier.semantics { contentDescription = "$label $value" })
        }
        if (onPlus != null) PillButton("+", onPlus, Modifier.semantics { contentDescription = "More $what" }, height = 44.dp)
    }
}

@Composable
private fun SetTiles(s: WorkoutUiState, sets: Int, modifier: Modifier) {
    val item = s.item ?: return
    val load = CoachCopy.load(s.loadOf(item.exerciseId))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (0 until sets).chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { i ->
                    val done = i < s.set
                    val now = i == s.set
                    val shape = RoundedCornerShape(16.dp)
                    val logged = s.logged.lastOrNull { it.exerciseId == item.exerciseId && it.setIndex == i }
                    Column(
                        Modifier.weight(1f).heightIn(min = 54.dp).clip(shape)
                            .background(if (done) CoachColors.MintDeep else if (now) CoachColors.Selected else CoachColors.Card)
                            .then(if (now) Modifier.border(1.5.dp, CoachColors.Violet, shape) else Modifier)
                            .semantics(mergeDescendants = true) {},
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            "Set ${i + 1}" + if (now) " · now" else "",
                            style = CoachType.Tiny.copy(color = if (done) CoachColors.Mint else if (now) CoachColors.Lilac else CoachColors.Faint),
                        )
                        val reps = logged?.reps?.toString() ?: item.reps
                        Text(
                            reps + (load?.let { " × $it" } ?: ""),
                            style = CoachType.Small.copy(fontSize = 14.sp, color = if (done || now) CoachColors.Ink else CoachColors.Muted, fontWeight = if (done || now) FontWeight(600) else FontWeight(400)),
                            maxLines = 1,
                        )
                    }
                }
                repeat(4 - row.size) { if (sets > 4) Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun clock(sec: Int): String = "%d:%02d".format(sec / 60, sec % 60)

@Composable
private fun RestContent(s: WorkoutUiState, vm: WorkoutViewModel) {
    val item = s.item ?: return
    val nextSet = if (s.set < item.sets - 1) s.set + 2 else 1
    val nextItem = if (s.set < item.sets - 1) item else s.session?.items?.getOrNull(s.exercise + 1) ?: item
    val nextSets = nextItem.sets
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("${s.session?.name} · rest", style = CoachType.Small.copy(color = CoachColors.Lilac))
        Box(Modifier.padding(top = 48.dp).size(250.dp), contentAlignment = Alignment.Center) {
            val frac = if (s.restTotalSec > 0) s.restLeftSec.toFloat() / s.restTotalSec else 0f
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 10.dp.toPx()
                drawCircle(CoachColors.Track, radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
                drawArc(
                    Brush.linearGradient(listOf(CoachColors.Violet, CoachColors.Pink), Offset.Zero, Offset(size.width, size.height)),
                    startAngle = -90f, sweepAngle = 360f * frac, useCenter = false,
                    topLeft = Offset(stroke, stroke), size = androidx.compose.ui.geometry.Size(size.width - 2 * stroke, size.height - 2 * stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(clock(s.restLeftSec), style = CoachType.Display, modifier = Modifier.clearAndSetSemantics { contentDescription = "${s.restLeftSec} seconds of rest left" })
                Text(if (s.paused) "Paused" else "of ${clock(s.restTotalSec)}", style = CoachType.Small.copy(fontSize = 14.sp))
            }
        }
        val hr = s.heartRate?.let { "Your heart rate is down to $it. " } ?: ""
        val same = nextItem == item
        Text(
            "Breathe. $hr" + if (same) "Next is set $nextSet, same weight." else "Next up: ${s.nameOf(nextItem.exerciseId)}.",
            style = CoachType.Lead, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 40.dp, start = 10.dp, end = 10.dp),
        )
        Row(Modifier.padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("+30 s", { vm.addRest(30) })
            PillButton(if (s.paused) "Resume" else "Pause", vm::togglePause)
            PillButton("Skip rest", vm::skipRest)
        }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CoachColors.Card).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            ExerciseMedia(nextItem.exerciseId, s.athlete, Modifier.size(48.dp, 60.dp).clip(RoundedCornerShape(12.dp)), loop = false, orbSize = 36.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Up next", style = CoachType.Tiny)
                Text("${s.nameOf(nextItem.exerciseId)} · set $nextSet of $nextSets", style = CoachType.BodyStrong)
            }
            Text(CoachCopy.prescription(1, nextItem.reps, s.loadOf(nextItem.exerciseId)).removePrefix("1 × "), style = CoachType.Small.copy(color = CoachColors.Lilac))
        }
    }
}

@Composable
private fun CompleteContent(s: WorkoutUiState, vm: WorkoutViewModel, onDone: () -> Unit, onLogFood: () -> Unit, orb: OrbState?) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Orb(orb ?: OrbState.CELEBRATING, size = 140.dp, modifier = Modifier.padding(top = 24.dp))
        Text("${s.session?.name ?: "Workout"}, done", style = CoachType.Title, modifier = Modifier.semantics { heading() })
        Text("${s.logged.size} sets logged · I'll use them to set your next loads.", style = CoachType.Small, textAlign = TextAlign.Center)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("Time", "${s.minutes}", "minutes", CoachColors.Soft, Modifier.weight(1f))
            val lifted = s.liftedKg
            StatTile("Lifted", if (lifted >= 1000) "%.1f t".format(lifted / 1000) else "${lifted.toInt()} kg", "total", CoachColors.Soft, Modifier.weight(1f))
            val bpm = s.avgBpm
            if (bpm != null) StatTile("Heart", "$bpm", "avg bpm", CoachColors.PinkText, Modifier.weight(1f))
            else StatTile("Sets", "${s.logged.size}", "of ${s.totalSets}", CoachColors.Soft, Modifier.weight(1f))
        }
        Text("How did that feel overall?", style = CoachType.Section, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SessionFeeling.entries.forEach { f -> OptionButton(f.label, s.feeling == f, { vm.feel(f) }, Modifier.weight(1f)) }
        }
        Text("I'll use this to set next week's weights.", style = CoachType.Small)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, RoundedCornerShape(20.dp)).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Refuel: some protein in the next hour", style = CoachType.Body, modifier = Modifier.weight(1f))
            PillButton("Log it", onLogFood, filled = true)
        }
        Spacer(Modifier.height(8.dp))
        GradientButton("Back to today", onDone, Modifier.fillMaxWidth(), height = 58.dp)
        Spacer(Modifier.width(1.dp))
    }
}

/** After a set: "pain" (the Not feeling right? sheet), machine settings saved per place, and a note kept on this phone. */
@Composable
private fun SetNotes(s: WorkoutUiState, vm: WorkoutViewModel, onPain: () -> Unit) {
    var settings by remember(s.item?.exerciseId) { mutableStateOf(false) }
    var settingText by remember(s.item?.exerciseId) { mutableStateOf(s.machineSetting.orEmpty()) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        dev.avijit.orbithealth.ui.design.ChoiceChip("Pain", false, onPain, pink = true)
        if (s.machine && s.placeId != null) dev.avijit.orbithealth.ui.design.ChoiceChip("Machine settings…", settings, { settings = !settings })
    }
    if (settings) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            NoteField(settingText, { settingText = it }, "e.g. seat 4, back 2", Modifier.weight(1f))
            dev.avijit.orbithealth.ui.design.ChipAction("Save", { vm.saveMachineSetting(settingText); settings = false })
        }
    }
    NoteField(s.note, vm::setNote, "A note on this set (stays on this phone)", Modifier.fillMaxWidth())
}

@Composable
private fun NoteField(value: String, onValue: (String) -> Unit, hint: String, modifier: Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.heightIn(min = 44.dp).clip(shape).background(CoachColors.Row).padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty()) Text(hint, style = CoachType.Small.copy(color = CoachColors.Faint))
        androidx.compose.foundation.text.BasicTextField(
            value, { onValue(it.take(200)) }, textStyle = CoachType.Small.copy(color = CoachColors.Ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(CoachColors.Violet),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
        )
    }
}

/**
 * The real-gym step before an exercise: "Set up: 2 × 12 kg dumbbells · Bench" then Ready, or "Head to the leg press"
 * with the saved settings, then Start and Machine busy. No timer runs here. While waiting on a busy machine: the
 * filler, a countdown and "It's free".
 */
@Composable
private fun SetupContent(s: WorkoutUiState, vm: WorkoutViewModel, onEnd: () -> Unit, header: androidx.compose.ui.unit.Dp) {
    val item = s.item ?: return
    val e = s.pack.exercise(item.exerciseId)
    val count = s.session?.items?.size ?: 0
    val w = s.waiting
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(header)) {
            ExerciseMedia(w?.fillerId ?: item.exerciseId, s.athlete, Modifier.fillMaxSize(), loop = false, description = "Your athlete demonstrating the ${e?.name?.lowercase() ?: "exercise"}")
            Box(Modifier.fillMaxSize().statusBarsPadding()) {
                BackButton(onEnd, Modifier.padding(16.dp), symbol = OrbitSymbol.Close, label = "End workout", translucent = true)
                Text(
                    "${s.session?.name} · ${s.exercise + 1} of $count", style = CoachType.Small.copy(color = CoachColors.Lilac),
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 28.dp),
                )
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (w != null) {
                Text("While you wait: ${s.nameOf(w.fillerId)}", style = CoachType.H2, modifier = Modifier.semantics { heading() })
                Text(clock(w.leftSec), style = CoachType.Display)
                Text("Gentle and easy. Tap It's free when the ${s.nameOf(item.exerciseId).lowercase()} opens up.", style = CoachType.Small)
            } else if (s.machine) {
                Text("Head to the ${WorkoutCopy.stationName(s.station, e?.name)}", style = CoachType.H1, modifier = Modifier.semantics { heading() })
                Text(e?.name ?: "Exercise", style = CoachType.Body.copy(color = CoachColors.Soft))
                Text(s.machineSetting?.let { "Your settings: $it" } ?: "No settings saved yet: add them after your first set.", style = CoachType.Small)
            } else {
                Text("Set up", style = CoachType.H1, modifier = Modifier.semantics { heading() })
                Text(e?.name ?: "Exercise", style = CoachType.Body.copy(color = CoachColors.Soft))
                s.setupList.forEach { Text("· $it", style = CoachType.Body) }
            }
            s.busyNote?.let { Text(it, style = CoachType.Small.copy(color = CoachColors.PinkText)) }
            CareAdvice(s.care)
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                w != null -> {
                    GradientButton("It's free", vm::itsFree, Modifier.fillMaxWidth(), height = 58.dp)
                    OptionButton("Still busy", false, vm::machineBusy, Modifier.fillMaxWidth(), height = 48.dp)
                }
                s.machine -> {
                    GradientButton("Start", vm::ready, Modifier.fillMaxWidth(), height = 58.dp)
                    OptionButton("Machine busy", false, vm::machineBusy, Modifier.fillMaxWidth(), height = 48.dp)
                }
                else -> GradientButton("Ready", vm::ready, Modifier.fillMaxWidth(), height = 58.dp)
            }
        }
    }
}

/** Machine busy: wait with a filler, swap to an equivalent, or do it later. Never a miss. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MachineBusySheet(s: WorkoutUiState, vm: WorkoutViewModel) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = vm::dismissBusy, containerColor = CoachColors.Ground) {
        MachineBusyContent(s.busyNote, onWait = vm::busyWait, onSwap = vm::busySwap, onLater = vm::busyLater, modifier = Modifier.navigationBarsPadding())
    }
}

@Composable
fun MachineBusyContent(note: String?, onWait: () -> Unit, onSwap: () -> Unit, onLater: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Machine busy?", style = CoachType.H2, modifier = Modifier.semantics { heading() })
        Text("No problem: this never counts against you.", style = CoachType.Small)
        dev.avijit.orbithealth.ui.design.LinkGroup {
            dev.avijit.orbithealth.ui.design.LinkRow("Wait 2 minutes", "A gentle filler while it frees up", onWait)
            dev.avijit.orbithealth.ui.design.LinkRow("Swap it", "Something that works the same muscles with what's free", onSwap)
            dev.avijit.orbithealth.ui.design.LinkRow("Do it later", "Move it to the end of today's session", onLater)
        }
        note?.let { Text(it, style = CoachType.Small.copy(color = CoachColors.PinkText)) }
    }
}

object WorkoutCopy {
    /** "leg press", "cable stack", or the machine's exercise name. */
    fun stationName(station: String?, exerciseName: String?): String = when {
        station == null -> exerciseName?.lowercase() ?: "machine"
        station.startsWith("machine:") -> (exerciseName ?: "machine").lowercase()
        else -> station.replace('_', ' ')
    }
}
