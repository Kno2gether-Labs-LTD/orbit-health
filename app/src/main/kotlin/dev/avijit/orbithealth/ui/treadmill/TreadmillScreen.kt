package dev.avijit.orbithealth.ui.treadmill

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.PREGNANCY_MAX_KMH
import dev.avijit.orbithealth.coach.engine.careWalks
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.treadmill.Phase
import dev.avijit.orbithealth.treadmill.TreadmillMode
import dev.avijit.orbithealth.treadmill.TreadmillPrefs
import dev.avijit.orbithealth.treadmill.TreadmillSession
import dev.avijit.orbithealth.treadmill.TreadmillState
import dev.avijit.orbithealth.treadmill.TreadmillText
import dev.avijit.orbithealth.ui.coach.CareAdvice
import dev.avijit.orbithealth.ui.coach.CareScreen
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachLine
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.InsetStat
import dev.avijit.orbithealth.ui.design.OptionButton
import dev.avijit.orbithealth.ui.design.ScreenHeader

/** Every tap the treadmill screen can make. Speed only ever changes through these. */
class TreadmillActions(
    val connect: () -> Unit = {},
    val startDesk: (Double) -> Unit = {},
    val startGuided: (CardioProgramme) -> Unit = {},
    val deskSpeed: (Double) -> Unit = {},
    val topSpeed: (Double?) -> Unit = {},
    val stretchEvery: (Int) -> Unit = {},
    val faster: () -> Unit = {},
    val slower: () -> Unit = {},
    val accept: () -> Unit = {},
    val stay: () -> Unit = {},
    val pause: () -> Unit = {},
    val resume: () -> Unit = {},
    val stop: () -> Unit = {},
    val keepWalking: () -> Unit = {},
    val dismissAlert: () -> Unit = {},
    val dismissStretch: () -> Unit = {},
    val clearStuck: () -> Unit = {},
)

private val StopRed = Color(0xFFE5484D)
private val AlertGround = Color(0xF20B0A1F)

/**
 * The treadmill: before a session, desk walk, the programmes and the top speed; during one, time, distance, steps,
 * energy, heart rate, the speed with −/+, the programme's cards and a big Stop that is always on screen. A safety
 * alert covers everything; a lost link shows a banner.
 */
@Composable
fun TreadmillContent(
    s: TreadmillState,
    prefs: TreadmillPrefs,
    programmes: List<CardioProgramme>,
    heartRate: Int?,
    go: TreadmillActions,
    onBack: () -> Unit,
    /** Today's walk (planned with the coach, or the engine's suggestion); null shows nothing. */
    today: dev.avijit.orbithealth.treadmill.TodayWalk? = null,
    care: CareScreen,
) {
    val range = s.machine?.speed ?: TreadmillSession.FALLBACK_RANGE
    // Until protection is known, or while it's paused, no walk is offered. TreadmillSession checks again before starting one.
    fun offered(p: CardioProgramme) = careWalks(listOf(p), care.status != CareStatus.OFF, care.status == CareStatus.ON).isNotEmpty()
    val walks = programmes.filter(::offered)
    val todaysWalk = today?.takeIf { offered(it.programme) }
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                ScreenHeader(prefs.paired?.name ?: "Treadmill", onBack, Modifier.padding(top = 18.dp))
                // The warning stays after the app gave up reconnecting (linkLost is then cleared so Forget shows).
                if (s.linkLost || (!s.linkUp && s.endReason == dev.avijit.orbithealth.treadmill.EndReason.LINK_LOST)) LinkBanner(s, Modifier.padding(top = 12.dp))
                if (s.canClearStuck) {
                    if (!s.linkLost) Text(TreadmillText.UNREACHABLE, style = CoachType.BodyStrong, modifier = Modifier.padding(top = 12.dp))
                    ClearStuckButton(go.clearStuck, Modifier.padding(top = 8.dp))
                }
                s.message?.let { CoachLine(it, Modifier.padding(top = 12.dp)) }
                CareAdvice(care.status, Modifier.padding(top = 12.dp))
                if (s.active) {
                    SessionPanel(s, range, heartRate, go, care.status)
                } else {
                    if (!s.beltStill) BeltMovingCard(s, Modifier.padding(top = 16.dp))
                    if (s.phase == Phase.ENDED) EndedCard(s, Modifier.padding(top = 16.dp))
                    when (s.phase) {
                        Phase.ENDED -> if (!s.linkUp) NotConnected(prefs, go) else {
                            todaysWalk?.let { TodayWalkCard(it, range, capOf(prefs), s.beltStill && !s.minAboveCap, go) }
                            StartOptions(s, prefs, range, walks, go, care)
                        }
                        Phase.READY -> {
                            todaysWalk?.let { TodayWalkCard(it, range, capOf(prefs), s.beltStill && !s.minAboveCap, go) }
                            StartOptions(s, prefs, range, walks, go, care)
                        }
                        Phase.CONNECTING -> Text("Connecting to the treadmill…", style = CoachType.Body, modifier = Modifier.padding(top = 20.dp))
                        else -> NotConnected(prefs, go)
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
            // Stop whenever the belt may be moving: a session, a moving belt, a lost link or a Stop still to send.
            if (s.showStop) StopBar(s, go.stop)
        }
        s.alert?.let { a ->
            val (title, body) = TreadmillText.alert(a)
            Column(
                Modifier.fillMaxSize().background(AlertGround).clickable(enabled = true, onClick = {}).padding(24.dp).semantics { liveRegion = LiveRegionMode.Assertive },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(title, style = CoachType.H1.copy(color = Color.White), modifier = Modifier.semantics { heading() })
                Text(body, style = CoachType.Lead, modifier = Modifier.padding(top = 12.dp))
                if (s.showStop) StopBar(s, go.stop)
                GradientButton("OK", go.dismissAlert, Modifier.fillMaxWidth().padding(top = 28.dp))
            }
        }
    }
}

@Composable
private fun LinkBanner(s: TreadmillState, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(Color(0xFF3A1E2E)).border(1.dp, StopRed.copy(alpha = 0.6f), shape).padding(14.dp).semantics { liveRegion = LiveRegionMode.Assertive }) {
        Text(TreadmillText.LINK_LOST, style = CoachType.BodyStrong.copy(color = Color.White))
        Text(
            when {
                s.reconnectAttempt > TreadmillSession.RECONNECT_ATTEMPTS -> "Trying to reconnect… The app never restarts the belt by itself."
                s.reconnectAttempt > 0 -> "Reconnecting (${s.reconnectAttempt} of ${TreadmillSession.RECONNECT_ATTEMPTS})… The app never restarts the belt by itself."
                s.stopLatched -> "Stop will be sent the moment it reconnects."
                else -> "Your session so far is saved. Tap Stop to try to reach it again."
            },
            style = CoachType.Small.copy(color = CoachColors.PinkText), modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun capOf(prefs: TreadmillPrefs): Double = (prefs.topSpeedKmh ?: TreadmillSession.DEFAULT_TOP_KMH).coerceAtMost(TreadmillSession.HARD_MAX_KMH)

@Composable
private fun BeltMovingCard(s: TreadmillState, modifier: Modifier = Modifier) {
    CoachCard(modifier) {
        Text(if (s.stopping) "Stopping the belt…" else "The belt is moving (${TreadmillText.kmh(s.beltKmh)})", style = CoachType.BodyStrong, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Text("Start and Resume wait until it has stopped. Use Stop below, or the treadmill's own stop button or safety key.", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun TodayWalkCard(w: dev.avijit.orbithealth.treadmill.TodayWalk, range: SpeedRange, cap: Double, canStart: Boolean, go: TreadmillActions) {
    GroupLabel(if (w.planned) "Planned for today" else "Suggested for today")
    CoachCard {
        Text(w.programme.name, style = CoachType.BodyStrong, modifier = Modifier.semantics { heading() })
        Text(w.why, style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
        GradientButton(
            "Start belt · ${TreadmillText.kmh(range.clamp(w.programme.segments.first().speedKmh, cap).coerceAtMost(cap))}", { go.startGuided(w.programme) },
            Modifier.fillMaxWidth().padding(top = 12.dp), enabled = canStart,
        )
    }
}

@Composable
private fun NotConnected(prefs: TreadmillPrefs, go: TreadmillActions) {
    CoachCard(Modifier.padding(top = 16.dp)) {
        Text("Not connected", style = CoachType.BodyStrong)
        Text("Switch the treadmill on and keep the phone close. Close its own app first.", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
        if (prefs.paired != null) GradientButton("Connect", go.connect, Modifier.fillMaxWidth().padding(top = 14.dp))
    }
}

@Composable
private fun EndedCard(s: TreadmillState, modifier: Modifier = Modifier) {
    CoachCard(modifier) {
        Text("${TreadmillText.title(s)} saved", style = CoachType.BodyStrong, modifier = Modifier.semantics { heading() })
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsetStat("Time", TreadmillText.clock(s.totals.elapsedSec), Modifier.weight(1f))
            InsetStat("Distance", TreadmillText.km(s.totals.distanceM), Modifier.weight(1f))
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsetStat("Steps", TreadmillText.steps(s), Modifier.weight(1f))
            InsetStat("Energy", TreadmillText.kcal(s) ?: "—", Modifier.weight(1f))
        }
    }
}

/** −, the value, + (a tap each; never repeats on its own). */
@Composable
private fun Stepper(value: String, label: String, onMinus: () -> Unit, onPlus: () -> Unit, modifier: Modifier = Modifier, big: Boolean = false) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StepButton("−", "Slower", onMinus)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = (if (big) CoachType.Display.copy(fontSize = 44.sp) else CoachType.Number))
            Text(label, style = CoachType.Tiny)
        }
        StepButton("+", "Faster", onPlus)
    }
}

@Composable
private fun StepButton(text: String, description: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier.width(72.dp).height(64.dp).clip(shape).background(CoachColors.Raised).border(1.dp, CoachColors.Hairline, shape)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { Text(text, style = CoachType.Title.copy(fontSize = 28.sp)) }
}

@Composable
private fun StartOptions(s: TreadmillState, prefs: TreadmillPrefs, range: SpeedRange, programmes: List<CardioProgramme>, go: TreadmillActions, screen: CareScreen) {
    val care = screen.status
    val cap = capOf(prefs)
    val canStart = s.beltStill && !s.minAboveCap
    val desk = range.clamp(prefs.deskSpeedKmh, cap).coerceAtMost(cap)
    val deskOk = care == CareStatus.OFF || (care == CareStatus.ON && desk <= PREGNANCY_MAX_KMH)
    if (care == CareStatus.PAUSED && screen.read) CoachLine(TreadmillText.WALK_NOT_NOW, Modifier.padding(top = 12.dp))
    if (s.minAboveCap) CoachLine(TreadmillSession.MIN_ABOVE_CAP, Modifier.padding(top = 12.dp))
    GroupLabel("Desk walk")
    CoachCard {
        Text("Walk slowly while you work. It keeps going with the screen off.", style = CoachType.Small)
        Stepper(
            TreadmillText.kmh(desk), "desk speed",
            onMinus = { go.deskSpeed(range.clamp(desk - TreadmillSession.STEP_KMH, cap)) },
            onPlus = { go.deskSpeed(range.clamp(desk + TreadmillSession.STEP_KMH, cap)) },
            modifier = Modifier.padding(top = 12.dp),
        )
        GradientButton("Start belt · ${TreadmillText.kmh(desk)}", { go.startDesk(desk) }, Modifier.fillMaxWidth().padding(top = 14.dp), enabled = canStart && deskOk)
        if (care == CareStatus.ON && !deskOk) Text(TreadmillText.WALK_TOO_FAST, style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
    }
    GroupLabel("Guided walks")
    var chosen by remember { mutableStateOf<String?>(null) }
    CoachCard(padding = 8.dp) {
        if (programmes.isEmpty() && screen.read) Text(if (care == CareStatus.OFF) "No programmes in your content pack yet." else "No guided walks to show right now.", style = CoachType.Small, modifier = Modifier.padding(10.dp))
        programmes.forEach { p ->
            val selected = chosen == p.id
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (selected) CoachColors.Selected else Color.Transparent)
                    .clickable(role = Role.RadioButton) { chosen = if (selected) null else p.id }.padding(12.dp),
            ) {
                Text(p.name, style = CoachType.Body)
                val speeds = p.segments.map { range.clamp(it.speedKmh, cap) }
                Text("${p.minutes} min · ${TreadmillText.kmh(speeds.min()).removeSuffix(" km/h")}–${TreadmillText.kmh(speeds.max())} · ${p.segments.size} parts", style = CoachType.Tiny)
                if (selected) {
                    Text("Each change of speed waits for your Accept.", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
                    GradientButton(
                        "Start belt · ${TreadmillText.kmh(range.clamp(p.segments.first().speedKmh, cap).coerceAtMost(cap))}", { go.startGuided(p) },
                        Modifier.fillMaxWidth().padding(top = 10.dp), enabled = canStart,
                    )
                }
            }
        }
    }
    GroupLabel("Top speed")
    CoachCard {
        val top = cap
        val most = range.maxKmh.coerceAtMost(TreadmillSession.HARD_MAX_KMH)
        Stepper(
            TreadmillText.kmh(top),
            if (prefs.topSpeedKmh == null) "the starting limit · raise it when you're ready" else "your limit (treadmill up to ${TreadmillText.kmh(most)})",
            onMinus = { go.topSpeed((top - TreadmillSession.STEP_KMH).coerceAtLeast(range.minKmh)) },
            onPlus = { go.topSpeed((top + TreadmillSession.STEP_KMH).coerceAtMost(most)) },
        )
        Text("The app never asks the belt to go faster than this. It starts at ${TreadmillText.kmh(TreadmillSession.DEFAULT_TOP_KMH)}.", style = CoachType.Small, modifier = Modifier.padding(top = 10.dp))
    }
    GroupLabel("Stretch nudge")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0 to "Off", 30 to "30 min", 60 to "60 min", 90 to "90 min").forEach { (m, label) ->
            OptionButton(label, prefs.stretchEveryMin == m, { go.stretchEvery(m) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SessionPanel(s: TreadmillState, range: SpeedRange, heartRate: Int?, go: TreadmillActions, care: CareStatus) {
    val starting = s.phase == Phase.STARTING || s.phase == Phase.COUNTDOWN
    val paused = s.phase == Phase.PAUSED || s.phase == Phase.PAUSING
    Text(TreadmillText.title(s), style = CoachType.H2, modifier = Modifier.padding(top = 16.dp).semantics { heading() })
    Text(
        when {
            s.phase == Phase.STARTING -> "Starting…"
            s.phase == Phase.COUNTDOWN -> "Get ready. The treadmill is counting down."
            paused -> "Paused"
            else -> "Belt ${TreadmillText.kmh(s.beltKmh)}"
        },
        style = CoachType.Small.copy(color = CoachColors.MintText), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Text(TreadmillText.clock(s.totals.elapsedSec), style = CoachType.Display, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InsetStat("Distance", TreadmillText.km(s.totals.distanceM), Modifier.weight(1f))
        InsetStat("Steps", TreadmillText.steps(s), Modifier.weight(1.3f))
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InsetStat("Energy", TreadmillText.kcal(s) ?: "—", Modifier.weight(1f))
        InsetStat("Heart rate", heartRate?.let { "$it bpm" } ?: "—", Modifier.weight(1f))
    }
    s.guided?.let { g ->
        CoachCard(Modifier.padding(top = 12.dp), padding = 14.dp) {
            Text(
                if (g.done) "Programme done · free walk" else "Part ${g.segmentIndex + 1} of ${g.segmentCount} · ${g.label} · ${TreadmillText.clock(g.segmentRemainingSec)} left",
                style = CoachType.Small,
            )
            val total = (s.mode as? TreadmillMode.Guided)?.programme?.totalSec ?: 1
            val frac = if (g.done) 1f else (1f - g.totalRemainingSec.toFloat() / total).coerceIn(0f, 1f)
            Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(CoachColors.Track)) {
                Box(Modifier.fillMaxWidth(frac).height(6.dp).background(CoachColors.Violet))
            }
        }
    }
    // A faster part is kept, in case protection only couldn't be read for a moment, but it isn't offered.
    s.suggestion?.takeIf { care == CareStatus.OFF || it.speedKmh <= PREGNANCY_MAX_KMH }?.let { sug ->
        CoachCard(Modifier.padding(top = 12.dp), color = CoachColors.Selected) {
            Text(TreadmillText.suggestion(sug), style = CoachType.H2, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("Accept", go.accept, Modifier.weight(1f), height = 52.dp)
                OptionButton("Stay", false, go.stay, Modifier.weight(1f), height = 52.dp)
            }
        }
    }
    if (s.askStop) {
        CoachCard(Modifier.padding(top = 12.dp), color = CoachColors.Selected) {
            Text("Stop the belt?", style = CoachType.H2, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text("That's the programme done.", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("Stop", go.stop, Modifier.weight(1f), height = 52.dp)
                OptionButton("Keep walking", false, go.keepWalking, Modifier.weight(1f), height = 52.dp)
            }
        }
    }
    if (s.stretchDue) {
        CoachCard(Modifier.padding(top = 12.dp)) {
            Text(TreadmillText.STRETCH, style = CoachType.BodyStrong)
            Text("Slow down or stop for a minute and stretch your legs and back.", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
            OptionButton("OK", false, go.dismissStretch, Modifier.fillMaxWidth().padding(top = 10.dp))
        }
    }
    if (!starting) {
        CoachCard(Modifier.padding(top = 12.dp)) {
            Stepper(TreadmillText.kmh(s.targetKmh ?: s.beltKmh), "speed · up to ${TreadmillText.kmh(s.capKmh.coerceAtMost(range.maxKmh))}", go.slower, go.faster, big = true)
            when {
                paused && !s.beltStill -> Text("Wait for the belt to stop, then Resume.", style = CoachType.Small, modifier = Modifier.padding(top = 12.dp))
                paused -> OptionButton("Resume · ${TreadmillText.kmh(s.resumeKmh ?: range.minKmh)}", false, go.resume, Modifier.fillMaxWidth().padding(top = 12.dp), height = 48.dp)
                else -> OptionButton("Pause", false, go.pause, Modifier.fillMaxWidth().padding(top = 12.dp), height = 48.dp)
            }
        }
    }
}

/** The big Stop, pinned under the session (never scrolled away). */
@Composable
private fun StopBar(s: TreadmillState, onStop: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        Modifier.padding(16.dp).fillMaxWidth().heightIn(min = 72.dp).clip(shape).background(StopRed)
            .clickable(role = Role.Button, onClick = onStop).semantics { contentDescription = "Stop the belt" },
        contentAlignment = Alignment.Center,
    ) { Text(if (s.linkLost) "Stop (use the treadmill's button too)" else "Stop", style = CoachType.Button.copy(fontSize = 22.sp, fontWeight = FontWeight(700))) }
}
