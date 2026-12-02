package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.coach.engine.PREGNANCY_MAX_KMH
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.ftms.BeltPhase
import dev.avijit.orbithealth.ftms.BodyStats
import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.SessionAccumulator
import dev.avijit.orbithealth.ftms.SessionTotals
import dev.avijit.orbithealth.ftms.SpeedRange
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the session is doing. */
enum class Phase { DISCONNECTED, CONNECTING, READY, STARTING, COUNTDOWN, RUNNING, PAUSING, PAUSED, ENDED }

/** Desk walk at a speed, or a guided programme. */
sealed interface TreadmillMode {
    data class Desk(val speedKmh: Double) : TreadmillMode
    data class Guided(val programme: CardioProgramme) : TreadmillMode
}

/** [INTERRUPTED]: the app stopped mid-walk; the walk was closed from its last checkpoint at the next launch. */
enum class EndReason { USER_STOP, MACHINE_STOP, SAFETY_KEY, MACHINE_ERROR, LINK_LOST, INTERRUPTED }

/** A full-screen alert: shown at once, the session ended and what was recorded kept. */
sealed interface SafetyAlert {
    data object SafetyKey : SafetyAlert
    data class MachineError(val code: Int) : SafetyAlert
}

/** "Next: 4.5 km/h · Brisk", Accept or Stay. [speedKmh] is already within the machine and the top speed. */
data class Suggestion(val segmentIndex: Int, val speedKmh: Double, val label: String)

data class GuidedProgress(
    val segmentIndex: Int,
    val segmentCount: Int,
    val label: String,
    val segmentRemainingSec: Int,
    val totalRemainingSec: Int,
    /** The programme's time is up (Stop the belt? was asked, or Keep walking chosen). */
    val done: Boolean,
)

/** A sound-and-vibration moment for the screen and the notification. */
enum class Cue { SUGGESTION, END, STRETCH, ALERT }

data class TreadmillState(
    val phase: Phase = Phase.DISCONNECTED,
    val mode: TreadmillMode? = null,
    val machine: MachineInfo? = null,
    /** The link to the treadmill is up. */
    val linkUp: Boolean = false,
    /** The belt's speed from the last data frame. */
    val beltKmh: Double = 0.0,
    /** A data frame with the belt's speed has arrived on this link (after a reconnect the speed is unknown until then). */
    val beltKnown: Boolean = false,
    /** The machine's target speed (Machine Status 05, or the last speed it accepted); null when not known. */
    val targetKmh: Double? = null,
    /** The speed chosen before a pause: what Resume comes back at. */
    val resumeKmh: Double? = null,
    val totals: SessionTotals = SessionTotals.ZERO,
    val guided: GuidedProgress? = null,
    val suggestion: Suggestion? = null,
    /** "Stop the belt?" at the end of a programme. */
    val askStop: Boolean = false,
    val alert: SafetyAlert? = null,
    /** "Treadmill disconnected — use its stop button or safety key". */
    val linkLost: Boolean = false,
    val reconnectAttempt: Int = 0,
    val message: String? = null,
    val stretchDue: Boolean = false,
    /** The user's top speed (null: [TreadmillSession.DEFAULT_TOP_KMH] until they raise it). */
    val topSpeedKmh: Double? = null,
    val endReason: EndReason? = null,
    /** Stop was sent; the belt hasn't reported stopped (02 01 or speed 0) yet. */
    val stopping: Boolean = false,
    /** Stop was tapped while the link was down: it is sent the moment the link is back. */
    val stopLatched: Boolean = false,
    /**
     * The link dropped while the belt might have been moving, and nothing since has shown it still (a frame at 0
     * on a live link, or Training Status idle / post-workout / Machine Status stopped). Stop stays on screen.
     */
    val mayBeMoving: Boolean = false,
    /** The machine last reported that it's paused ([BeltRecord.paused]), whatever [phase] is. */
    val machinePaused: Boolean = false,
) {
    /** A session is on the phone: the only time start and speed commands are sent (Stop is always allowed). */
    val active: Boolean get() = phase in ACTIVE

    /**
     * Stop is on screen whenever the belt may be moving (a session, a moving belt, a lost link or a Stop pending), or the
     * machine says it's paused.
     */
    val showStop: Boolean get() = active || stopping || stopLatched || linkLost || mayBeMoving || (linkUp && (beltKmh > 0.0 || machinePaused))

    /** Start (and Resume) only on a still belt: never while it ramps down or a Stop is pending. */
    val beltStill: Boolean get() = beltKmh <= 0.0 && !stopping

    /** The speed nothing is ever sent above: the user's top speed, else the default, never over the hard cap. */
    val capKmh: Double get() = (topSpeedKmh ?: TreadmillSession.DEFAULT_TOP_KMH).coerceAtMost(TreadmillSession.HARD_MAX_KMH)

    /** The machine can't go as slowly as the user's top speed: no speed (and no start) is ever sent. */
    val minAboveCap: Boolean get() = (machine?.speed?.minKmh ?: 0.0) > capKmh + 1e-6

    /** The foreground service is needed: a session, or a belt that may still be moving. */
    val needsForeground: Boolean get() = active || stopping || stopLatched || mayBeMoving || (linkUp && beltKmh > 0.0)

    /** Forget (unpair) only when nothing may be moving: it would take away the last way to Stop. */
    val canForget: Boolean get() = !needsForeground

    /** The treadmill can't be reached and the belt's state is unknown (unplugged or out of range mid-walk). */
    val unreachable: Boolean get() = !linkUp && (mayBeMoving || stopLatched || active || stopping)

    /** "I've stopped it at the console": offered only while unreachable (a live link reports the belt itself). */
    val canClearStuck: Boolean get() = unreachable

    companion object {
        val ACTIVE = setOf(Phase.STARTING, Phase.COUNTDOWN, Phase.RUNNING, Phase.PAUSING, Phase.PAUSED)
    }
}

/** Saves sessions (TrainingStore and the insight record in the app; a fake in tests). */
interface SessionRecorder {
    /** The belt is running: a stored session begins. Returns its uid. */
    suspend fun started(mode: TreadmillMode): String
    /** The totals so far (about once a minute), so a crash loses at most a minute. */
    suspend fun checkpoint(uid: String, mode: TreadmillMode, totals: SessionTotals) {}
    suspend fun finished(uid: String, mode: TreadmillMode, totals: SessionTotals, reason: EndReason)
}

/**
 * The treadmill session engine. Safety rules (design §3 and the safety review), all enforced here:
 * - the belt starts only from [startDesk] / [startGuided] / [resume] (a tap) on a still belt, after the console's own
 *   countdown;
 * - no automatic speed changes: speed is sent only for [faster], [slower], [setSpeed], [accept], and the speed named
 *   on the Start or Resume button once the belt runs. "Slower" never sends a speed above the belt's. Nothing is ever
 *   sent above [TreadmillState.capKmh];
 * - Stop works in every phase and is shown whenever the belt may be moving; a Stop tapped offline is sent on
 *   reconnect. A session ends on the machine's own report (02 01, Training Status idle/post-workout, or speed 0),
 *   never on the acknowledgement alone;
 * - the safety key (vendor error 7, Machine Status 03) or any machine error shows an alert at once and ends the
 *   session, keeping what was recorded;
 * - on link loss a banner shows and up to [RECONNECT_ATTEMPTS] reconnects are tried; nothing is ever resumed, and a
 *   speed waiting for the belt to run is dropped;
 * - at the end of a programme the app only asks "Stop the belt?".
 *
 * While protection ([care]) is on or can't be read (R77 to R79), Orbit refuses some requests, but a change in protection
 * never sends anything. Each check runs again just before the write, and a refused request sends nothing:
 * - starting or resuming a walk needs exercise to be confirmed, and every speed to be at most [PREGNANCY_MAX_KMH];
 * - a resume is refused if the belt or its target may have been above that since it last started from a full stop, and
 *   a new walk is refused while the machine says it's paused. Some machines go back to their old speed. Both read the
 *   link's [BeltRecord] directly, because session events can be late;
 * - speeds above it are only sent for a tapped Slower, and only if they're below a fresh belt reading. A slower speed
 *   from Slower isn't sent if a fresh reading shows the belt is already below it. If there's no fresh reading, it's sent,
 *   so it could speed up a belt that has slowed down without telling us.
 *   [TreadmillState.capKmh] doesn't change: lowering it would turn 5.5 into 5.0, a speed she didn't ask for, and could
 *   block Slower;
 * - Slower, Pause and Stop never need confirmation. None of these checks apply to Pause or Stop.
 */
class TreadmillSession(
    private val connector: TreadmillConnector,
    private val recorder: SessionRecorder,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val body: suspend () -> BodyStats,
    private val stretchEveryMin: suspend () -> Int,
    private val care: CareGate,
) {
    private val _state = MutableStateFlow(TreadmillState())
    val state: StateFlow<TreadmillState> = _state.asStateFlow()

    private val _cues = MutableSharedFlow<Cue>(extraBufferCapacity = 8)
    val cues: SharedFlow<Cue> = _cues.asSharedFlow()

    private var address: String? = null
    private var link: TreadmillLink? = null
    private var linkJobs: List<Job> = emptyList()
    private var reconnectJob: Job? = null
    private var startTimeout: Job? = null
    private var stopWatch: Job? = null
    private var latchExpiry: Job? = null
    /** The Stop in hand was confirmed (80 08 01): speed 0 may finish it even while the console was still starting. */
    private var stopConfirmed = false

    private var accumulator: SessionAccumulator? = null
    private var stored: Deferred<String?>? = null
    /** The speed to send once the belt runs after a Start or Resume tap; null after it was sent (or the link dropped). */
    private var speedOnRun: Double? = null
    /** This machine sends Training Status (so the belt moving is never taken for "running"). */
    private var trainingStatusSeen = false
    private var announced = 0
    private var stretches = 0
    private var stretchMin = 0
    private var lastCheckpointMs: Long? = null

    /** Stop taps, from any thread. A Start or Resume still waiting for its protection check is dropped if this changes. */
    private val stopTaps = AtomicInteger()

    // ---- connection ----

    /** Connects to [address] (opening the treadmill screen); sends nothing unless a Stop is latched. */
    fun connect(address: String) {
        scope.launch {
            val s = _state.value
            if (link?.connected?.value == true && this@TreadmillSession.address == address) return@launch
            if (s.active || s.phase == Phase.CONNECTING || reconnectJob?.isActive == true) return@launch
            this@TreadmillSession.address = address
            _state.update { it.copy(phase = Phase.CONNECTING, message = null) }
            try {
                attach(connector.connect(address))
                _state.update { it.copy(phase = Phase.READY, linkLost = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(phase = Phase.DISCONNECTED, message = "Couldn't reach the treadmill. Switch it on and keep the phone close.") }
            }
        }
    }

    /** Disconnects (leaving the screen) unless a session runs or the belt may still be moving. */
    fun disconnect() {
        scope.launch {
            val s = _state.value
            if (s.active || s.stopping || s.stopLatched || s.beltKmh > 0.0) return@launch
            detach()
            _state.update { it.copy(phase = Phase.DISCONNECTED, linkUp = false) }
        }
    }

    private fun attach(l: TreadmillLink) {
        detach()
        link = l
        trainingStatusSeen = l.info.hasTrainingStatus
        // A fresh link: the belt speed and the target are unknown until the machine says (Machine Status 05).
        _state.update { it.copy(machine = l.info, linkUp = true, beltKnown = false, targetKmh = null, machinePaused = l.belt.paused.value) }
        linkJobs = listOf(
            scope.launch { l.events.collect { onEvent(it) } },
            scope.launch { l.belt.paused.collect { p -> _state.update { it.copy(machinePaused = p) } } },
            scope.launch {
                l.connected.first { !it }
                if (link === l) onLinkLost()
            },
        )
        // A Stop tapped while offline (or one that failed as the link died) goes out first.
        if (_state.value.stopLatched) scope.launch { sendStop(l) }
        // Then the phase is refreshed from the Training Status read as the link opened (idle: the belt stopped).
        l.info.initialTraining?.let { t -> scope.launch { if (link === l) onEvent(TreadmillEvent.Training(t)) } }
    }

    private fun detach() {
        linkJobs.forEach { it.cancel() }
        linkJobs = emptyList()
        link?.close()
        link = null
    }

    private fun onLinkLost() {
        val lost = link
        linkJobs.forEach { it.cancel() }
        linkJobs = emptyList()
        link = null
        lost?.close()
        // A speed waiting for the belt to run never goes out on a new link without a new tap.
        speedOnRun = null
        val s = _state.value
        _state.update { it.copy(linkUp = false) }
        if (!s.active && !s.stopping && !s.stopLatched && s.beltKmh <= 0.0) {
            _state.update { it.copy(phase = Phase.DISCONNECTED) }
            return
        }
        // A session, or a belt that may still be moving: the banner, and a few tries to get Stop back.
        _state.update { it.copy(linkLost = true, reconnectAttempt = 0, mayBeMoving = true) }
        reconnect()
    }

    private fun reconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val a = address ?: return@launch
            for (attempt in 1..RECONNECT_ATTEMPTS) {
                _state.update { it.copy(reconnectAttempt = attempt) }
                delay(RECONNECT_DELAY_MS * attempt)
                try {
                    val l = connector.connect(a)
                    // Back: keep reading. Nothing is sent but a latched Stop; the belt is whatever the user left it as.
                    _state.update { it.copy(linkLost = false, reconnectAttempt = 0) }
                    attach(l)
                    if (!_state.value.active) _state.update { if (it.phase == Phase.DISCONNECTED) it.copy(phase = Phase.READY) else it }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // try again
                }
            }
            if (_state.value.active) finish(EndReason.LINK_LOST, cancelReconnect = false)
            // A latched Stop keeps trying (with backoff) until it is sent or the latch lapses at LATCH_MS.
            var wait = LATCH_RETRY_MS
            while (_state.value.stopLatched) {
                delay(wait)
                wait = (wait * 2).coerceAtMost(LATCH_RETRY_MAX_MS)
                if (!_state.value.stopLatched) break
                _state.update { it.copy(reconnectAttempt = it.reconnectAttempt + 1) }
                try {
                    val l = connector.connect(a)
                    _state.update { it.copy(linkLost = false, reconnectAttempt = 0) }
                    attach(l) // sends the latched Stop first
                    if (!_state.value.active) _state.update { if (it.phase == Phase.DISCONNECTED) it.copy(phase = Phase.READY) else it }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // keep trying while latched
                }
            }
            // Given up: the record is kept and the banner flag goes; Stop stays while the belt state is unknown
            // (mayBeMoving), and tapping it tries to reconnect and send it.
            _state.update { it.copy(reconnectAttempt = 0, linkLost = false, phase = if (it.phase == Phase.ENDED) Phase.ENDED else Phase.DISCONNECTED) }
        }
    }

    // ---- user actions ----

    fun setTopSpeed(kmh: Double?) { scope.launch { _state.update { it.copy(topSpeedKmh = kmh?.coerceAtMost(HARD_MAX_KMH)) } } }

    /** Desk walk: the belt starts (the console counts down), then runs at [speedKmh]. */
    fun startDesk(speedKmh: Double) = begin(TreadmillMode.Desk(speedKmh), listOf(speedKmh))

    /** A guided programme from its first segment's speed. */
    fun startGuided(programme: CardioProgramme) = begin(TreadmillMode.Guided(programme), programme.segments.map { it.speedKmh })

    /** Protection, read now. If that takes too long it's unknown, so the belt can't start long after the tap. */
    private suspend fun careNow(): CareState = withTimeoutOrNull(CARE_READ_MS) { care.current() } ?: CareState.UNKNOWN

    /** Why a walk with these speeds can't start or resume under [c], or null if it can. */
    private fun walkRefusal(c: CareState, speeds: List<Double>): String? = when {
        !c.careMode -> null
        !c.exerciseCleared -> TreadmillText.WALK_NOT_NOW
        speeds.all { it <= PREGNANCY_MAX_KMH && sentFor(it) <= PREGNANCY_MAX_KMH } -> null
        else -> TreadmillText.WALK_TOO_FAST
    }

    /** What the machine would be sent for [kmh]. Its steps and slowest speed can make this higher. */
    private fun sentFor(kmh: Double): Double = (link?.info?.speed ?: FtmsTreadmillLink.DEFAULT_SPEED).clamp(clamp(kmh))

    private fun resumeSpeed(s: TreadmillState): Double = s.resumeKmh ?: s.machine?.speed?.minKmh ?: 1.0

    /** [l] is the link the command would be sent on. */
    private fun startRefusal(c: CareState, speeds: List<Double>, l: TreadmillLink): String? =
        walkRefusal(c, speeds) ?: TreadmillText.START_PAUSED.takeIf { c.careMode && l.belt.paused.value }

    private fun resumeRefusal(c: CareState, kmh: Double, l: TreadmillLink): String? {
        val refusal = walkRefusal(c, listOf(kmh))
        return if (c.careMode && c.exerciseCleared && (l.belt.mayHaveBeenFast || refusal != null)) TreadmillText.RESUME_TOO_FAST else refusal
    }

    /**
     * Our own check dropped a Start or Resume, so no `07` was written. Everything goes back to [before], with what the
     * machine has said since. If the console started the belt meanwhile, the walk is still recorded, and only our
     * waiting speed is dropped.
     */
    private fun undoStart(before: TreadmillState, refusal: String) {
        speedOnRun = null
        _state.update { it.copy(message = refusal) }
        if (_state.value.phase != Phase.STARTING) return
        startTimeout?.cancel()
        if (before.phase != Phase.PAUSED) accumulator = null // this was a new walk, not a resume
        _state.update {
            before.copy(
                linkUp = it.linkUp, beltKmh = if (it.beltKnown) it.beltKmh else before.beltKmh, beltKnown = it.beltKnown || before.beltKnown,
                targetKmh = it.targetKmh ?: before.targetKmh, topSpeedKmh = it.topSpeedKmh, alert = it.alert ?: before.alert,
                linkLost = it.linkLost, stopping = it.stopping, stopLatched = it.stopLatched, mayBeMoving = it.mayBeMoving,
                machinePaused = it.machinePaused, message = refusal,
            )
        }
    }

    private fun begin(mode: TreadmillMode, speeds: List<Double>) {
        val taps = stopTaps.get()
        scope.launch {
            val l = link ?: return@launch
            val now = careNow()
            // A Stop or a new connection since the tap: this Start is too old.
            if (taps != stopTaps.get() || link !== l) return@launch
            val s = _state.value
            if (s.phase != Phase.READY && s.phase != Phase.ENDED) return@launch
            if (!s.beltStill) {
                _state.update { it.copy(message = "Wait for the belt to stop, then start again.") }
                return@launch
            }
            if (s.copy(machine = l.info).minAboveCap) {
                _state.update { it.copy(message = MIN_ABOVE_CAP) }
                return@launch
            }
            startRefusal(now, speeds, l)?.let { refusal ->
                _state.update { it.copy(message = refusal) }
                return@launch
            }
            // STARTING before anything suspends: a second tap finds a session already starting. A new walk starts
            // with no Stop pending: the latch and its expiry go together.
            latchExpiry?.cancel()
            stopConfirmed = false
            _state.update {
                TreadmillState(
                    phase = Phase.STARTING, mode = mode, machine = l.info, linkUp = true, topSpeedKmh = it.topSpeedKmh,
                    machinePaused = l.belt.paused.value,
                    guided = (mode as? TreadmillMode.Guided)?.let { g -> progress(g.programme, 0, false) },
                )
            }
            stored = null
            announced = 0
            stretches = 0
            lastCheckpointMs = null
            speedOnRun = clamp(speeds.first())
            armStartTimeout()
            stretchMin = if (mode is TreadmillMode.Desk) runCatching { stretchEveryMin() }.getOrDefault(0) else 0
            accumulator = SessionAccumulator(runCatching { body() }.getOrDefault(BodyStats(null, null, null)))
            // One command: a Stop between the 00 and the 07 drops the 07 inside the link's write lock.
            var refusal: String? = null
            val ok = l.startWithControl {
                // First, so our waiting speed is dropped even if the console has just changed the phase.
                startRefusal(care.state.value, speeds, l).also { refusal = it } == null && _state.value.phase == Phase.STARTING && !_state.value.stopping
            }
            refusal?.let { if (!ok) undoStart(s, it) }
            if (!ok && _state.value.phase == Phase.STARTING) {
                startTimeout?.cancel()
                speedOnRun = null
                _state.update { it.copy(phase = Phase.READY, mode = null, message = "The treadmill didn't start. Check the safety key is in and try again.") }
            }
        }
    }

    private fun armStartTimeout() {
        startTimeout?.cancel()
        startTimeout = scope.launch {
            delay(START_TIMEOUT_MS)
            val p = _state.value.phase
            if (p == Phase.STARTING || p == Phase.COUNTDOWN) {
                speedOnRun = null
                val resumed = stored != null
                _state.update {
                    if (resumed) it.copy(phase = Phase.PAUSED, message = "The treadmill didn't resume. Tap Resume to try again.")
                    else it.copy(phase = Phase.READY, mode = null, message = "The treadmill didn't start. Check the safety key is in and try again.")
                }
            }
        }
    }

    fun faster() = nudge(+STEP_KMH)

    fun slower() = nudge(-STEP_KMH)

    private fun nudge(delta: Double) {
        scope.launch {
            val s = _state.value
            if (s.phase != Phase.RUNNING || s.stopping) return@launch
            val belt = s.beltKmh
            // A still belt, or one not heard from since a reconnect: nothing is sent.
            if (!s.beltKnown || belt <= 0.0) {
                _state.update { it.copy(message = BELT_STOPPED) }
                return@launch
            }
            if (delta < 0) {
                // From what the belt is doing now (never a stale target): slower is never faster than the belt.
                val from = if (belt > 0.0) minOf(s.targetKmh ?: belt, belt) else s.targetKmh ?: return@launch
                val next = lowerStep(from, clamp(from + delta))
                if (belt > 0.0 && next > belt + 0.001) return@launch
                sendSpeed(next, slower = true)
            } else {
                sendSpeed((s.targetKmh ?: belt) + delta)
            }
        }
    }

    /**
     * Only for Slower. [rounded], unless the machine's steps would round it back up to [from] or above (6.0 to 5.5 to
     * 6.0, in steps of 1.0). Then it's the next lower step the machine has. At the slowest speed there isn't one.
     */
    private fun lowerStep(from: Double, rounded: Double): Double {
        val range = link?.info?.speed ?: return rounded
        if (sentFor(rounded) < from - EPS || range.stepKmh <= 0.0 || from <= range.minKmh + EPS) return rounded
        val steps = ceil((from - range.minKmh) / range.stepKmh - EPS) - 1
        return Math.round((range.minKmh + steps * range.stepKmh) * 100) / 100.0
    }

    /** A speed the user picked. */
    fun setSpeed(kmh: Double) {
        scope.launch { if (_state.value.phase == Phase.RUNNING && !_state.value.stopping && beltRunning()) sendSpeed(kmh) }
    }

    /** The belt is known to be moving on this link; else nothing speed-related is sent ("Belt stopped — tap Start"). */
    private fun beltRunning(): Boolean {
        val s = _state.value
        if (s.beltKnown && s.beltKmh > 0.0) return true
        _state.update { it.copy(message = BELT_STOPPED) }
        return false
    }

    /** Accept the programme's suggested change. */
    fun accept() {
        scope.launch {
            val sug = _state.value.suggestion ?: return@launch
            _state.update { it.copy(suggestion = null) }
            if (_state.value.phase == Phase.RUNNING && !_state.value.stopping && beltRunning()) sendSpeed(sug.speedKmh)
        }
    }

    /** Stay at the current speed. */
    fun stay() { scope.launch { _state.update { it.copy(suggestion = null) } } }

    /** "Keep walking" at the end of a programme: carry on as a free walk. */
    fun keepWalking() { scope.launch { _state.update { it.copy(askStop = false) } } }

    fun pause() {
        scope.launch {
            val l = link ?: return@launch
            val s = _state.value
            if (s.phase != Phase.RUNNING || s.stopping) return@launch
            // Remember what to come back at; the target is the machine's again from here (it ramps to 0).
            _state.update { it.copy(phase = Phase.PAUSING, suggestion = null, resumeKmh = s.targetKmh ?: s.beltKmh.takeIf { k -> k > 0.0 }, targetKmh = null) }
            if (!l.pause()) _state.update { if (it.phase == Phase.PAUSING) it.copy(phase = Phase.RUNNING, message = "The treadmill didn't pause.") else it }
        }
    }

    /** Resume after a pause, once the belt is still: the console counts down, then the belt runs at the speed before. */
    fun resume() {
        val taps = stopTaps.get()
        scope.launch {
            val l = link ?: return@launch
            val now = careNow()
            if (taps != stopTaps.get() || link !== l) return@launch
            val s = _state.value
            if (s.phase != Phase.PAUSED) return@launch
            if (!s.beltStill) {
                _state.update { it.copy(message = "Wait for the belt to stop, then tap Resume.") }
                return@launch
            }
            if (s.minAboveCap) {
                _state.update { it.copy(message = MIN_ABOVE_CAP) }
                return@launch
            }
            val kmh = resumeSpeed(s)
            resumeRefusal(now, kmh, l)?.let { refusal ->
                _state.update { it.copy(message = refusal) }
                return@launch
            }
            speedOnRun = clamp(kmh)
            _state.update { it.copy(phase = Phase.STARTING, message = null) }
            armStartTimeout()
            var refusal: String? = null
            val ok = l.start {
                resumeRefusal(care.state.value, kmh, l).also { refusal = it } == null && _state.value.phase == Phase.STARTING && !_state.value.stopping
            }
            val refused = refusal
            if (!ok && refused != null) {
                undoStart(s, refused)
            } else if (!ok) {
                startTimeout?.cancel()
                speedOnRun = null
                _state.update { if (it.phase == Phase.STARTING) it.copy(phase = Phase.PAUSED, message = "The treadmill didn't resume.") else it }
            }
        }
    }

    /**
     * The big Stop, in any phase: `08 01` now (it jumps any queued command), or, with the link down, as soon as it is
     * back. The session ends when the machine reports the belt stopped, not on the acknowledgement.
     */
    fun stop() {
        stopTaps.incrementAndGet()
        scope.launch {
            val l = link
            if (l == null || !l.connected.value) {
                latchStop()
                if (address != null) {
                    _state.update { it.copy(linkLost = true) }
                    reconnect()
                }
                return@launch
            }
            sendStop(l)
        }
    }

    /** Holds a Stop to send when the link is back, for at most [LATCH_MS] (or until the machine reports stopped). */
    private fun latchStop() {
        _state.update { it.copy(stopLatched = true, message = "Stop will be sent as soon as the treadmill is back. Use its stop button or safety key now.") }
        latchExpiry?.cancel()
        latchExpiry = scope.launch {
            delay(LATCH_MS)
            // Never silently: the belt's state is unknown, so say so and keep Stop tappable (it latches again).
            _state.update { it.copy(stopLatched = false, mayBeMoving = it.mayBeMoving || !it.linkUp, message = LATCH_EXPIRED) }
        }
    }

    private suspend fun sendStop(l: TreadmillLink) {
        speedOnRun = null
        startTimeout?.cancel()
        stopConfirmed = false
        _state.update { it.copy(stopping = true, suggestion = null, askStop = false) }
        val sent = try { l.stop() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        stopConfirmed = sent
        if (sent) {
            latchExpiry?.cancel()
            _state.update { it.copy(stopLatched = false) }
        } else {
            // Any failed Stop (the link may be dying with it) stays latched and goes out again on reconnect.
            latchStop()
            _state.update { it.copy(message = "The treadmill didn't confirm Stop. Use its stop button or safety key.") }
        }
        // Only a confirmed Stop may end things here: the belt is still (stopped during the countdown, or a frame at
        // 0 came first). An unconfirmed one leaves the session and the latch exactly as they are.
        if (sent && _state.value.beltKmh <= 0.0 && _state.value.phase in setOf(Phase.STARTING, Phase.COUNTDOWN, Phase.READY, Phase.ENDED)) stopped(EndReason.USER_STOP)
        stopWatch?.cancel()
        stopWatch = scope.launch {
            delay(STOP_CONFIRM_MS)
            if (_state.value.stopping && _state.value.beltKmh > 0.0) {
                _state.update { it.copy(message = "The belt is still moving. Tap Stop again or use the treadmill's stop button or safety key.") }
            }
        }
    }

    /** The machine says the belt stopped (or is still): a Stop is done and an active session ends. */
    private suspend fun stopped(reason: EndReason) {
        stopWatch?.cancel()
        latchExpiry?.cancel()
        val wasStopping = _state.value.stopping
        stopConfirmed = false
        _state.update { it.copy(stopping = false, stopLatched = false, mayBeMoving = false) }
        if (_state.value.active) finish(if (wasStopping) EndReason.USER_STOP else reason)
    }

    /**
     * The user confirmed they stopped the belt at the console while the treadmill can't be reached: forget the
     * unknown belt state, the latched Stop and its expiry, stop trying to reconnect, and end the walk with what was
     * recorded. Refused while the link is up (the machine then says what the belt is doing).
     */
    fun clearStuck() {
        scope.launch {
            if (!_state.value.canClearStuck) return@launch
            latchExpiry?.cancel()
            stopWatch?.cancel()
            reconnectJob?.cancel()
            speedOnRun = null
            stopConfirmed = false
            _state.update { it.copy(mayBeMoving = false, stopLatched = false, stopping = false, linkLost = false, reconnectAttempt = 0, message = null) }
            if (_state.value.active) finish(EndReason.LINK_LOST, cancelReconnect = false)
            _state.update { if (it.phase != Phase.ENDED) it.copy(phase = Phase.DISCONNECTED) else it }
        }
    }

    fun dismissAlert() { scope.launch { _state.update { it.copy(alert = null) } } }

    fun dismissStretch() { scope.launch { _state.update { it.copy(stretchDue = false) } } }

    fun clearMessage() { scope.launch { _state.update { it.copy(message = null) } } }

    // ---- the machine's side ----

    private suspend fun onEvent(e: TreadmillEvent) {
        when (e) {
            is TreadmillEvent.Data -> onData(e)
            is TreadmillEvent.Training -> {
                trainingStatusSeen = true
                when (e.status.phase) {
                    BeltPhase.COUNTDOWN -> _state.update { if (it.phase == Phase.STARTING) it.copy(phase = Phase.COUNTDOWN) else it }
                    BeltPhase.RUNNING -> when (_state.value.phase) {
                        Phase.STARTING, Phase.COUNTDOWN -> if (!_state.value.stopping) onRunning()
                        // Resumed on the console: carry on reading, nothing sent; the old target no longer holds.
                        Phase.PAUSED, Phase.PAUSING -> {
                            _state.update { it.copy(phase = Phase.RUNNING, targetKmh = null) }
                        }
                        else -> Unit
                    }
                    BeltPhase.PAUSING, BeltPhase.PAUSED -> _state.update {
                        if (it.phase == Phase.RUNNING || it.phase == Phase.PAUSING) it.copy(phase = Phase.PAUSED, targetKmh = null) else it
                    }
                    BeltPhase.IDLE, BeltPhase.POST_WORKOUT -> {
                        val s = _state.value
                        if (s.stopping || s.stopLatched || s.mayBeMoving || s.phase in setOf(Phase.RUNNING, Phase.PAUSED, Phase.PAUSING)) stopped(EndReason.MACHINE_STOP)
                    }
                    BeltPhase.OTHER -> Unit
                }
            }
            is TreadmillEvent.Machine -> when (val m = e.status) {
                MachineStatus.SafetyKey -> alert(SafetyAlert.SafetyKey, EndReason.SAFETY_KEY)
                MachineStatus.Stopped -> {
                    val s = _state.value
                    if (s.stopping || s.stopLatched || s.mayBeMoving || s.phase in setOf(Phase.RUNNING, Phase.PAUSED, Phase.PAUSING, Phase.COUNTDOWN)) stopped(EndReason.MACHINE_STOP)
                }
                MachineStatus.Paused -> _state.update {
                    if (it.phase == Phase.RUNNING || it.phase == Phase.PAUSING) it.copy(phase = Phase.PAUSED, targetKmh = null) else it
                }
                is MachineStatus.TargetSpeed -> _state.update { it.copy(targetKmh = m.kmh.takeIf { k -> k > 0.0 }) }
                MachineStatus.ControlLost -> _state.update { it.copy(message = "Another app took control of the treadmill.") }
                else -> Unit
            }
            is TreadmillEvent.Error -> if (e.error.isError) {
                if (e.error.safetyKey) alert(SafetyAlert.SafetyKey, EndReason.SAFETY_KEY)
                else alert(SafetyAlert.MachineError(e.error.code), EndReason.MACHINE_ERROR)
            }
        }
    }

    private suspend fun alert(a: SafetyAlert, reason: EndReason) {
        speedOnRun = null
        _state.update { it.copy(alert = a) }
        _cues.tryEmit(Cue.ALERT)
        // The session ends and is saved; Stop stays on screen while the belt still moves.
        if (_state.value.active) finish(reason)
    }

    private suspend fun onRunning() {
        startTimeout?.cancel()
        _state.update { it.copy(phase = Phase.RUNNING) }
        val mode = _state.value.mode ?: return
        if (stored == null) stored = scope.async { runCatching { recorder.started(mode) }.getOrNull() }
        // The speed named on the Start / Resume button (the belt comes back at its minimum after a resume).
        speedOnRun?.let { kmh ->
            speedOnRun = null
            sendSpeed(kmh, force = true, refusal = TreadmillText.START_SPEED_NOT_SENT)
        }
    }

    private suspend fun onData(e: TreadmillEvent.Data) {
        val kmh = e.data.speedKmh
        if (kmh != null) _state.update { it.copy(beltKmh = kmh, beltKnown = true) }
        val s0 = _state.value
        if (kmh != null && kmh <= 0.0) {
            // A still belt on a live link: whatever happened during the drop, it isn't moving now.
            if (s0.mayBeMoving && !s0.stopLatched && s0.phase !in PRE_RUN) _state.update { it.copy(mayBeMoving = false) }
            // Speed 0 ends a Stop of a running belt. It never clears a latch, and while the console is starting or
            // counting down (the belt is at 0 then and may still start) only a confirmed Stop counts.
            if (s0.stopping && !s0.stopLatched && (s0.phase !in PRE_RUN || stopConfirmed)) {
                stopped(EndReason.USER_STOP)
                return
            }
        }
        // Only a machine without Training Status is taken as running once the belt moves after the tap.
        if (!trainingStatusSeen && !s0.stopping && (s0.phase == Phase.STARTING || s0.phase == Phase.COUNTDOWN) && (kmh ?: 0.0) > 0.0) onRunning()
        if (_state.value.phase !in setOf(Phase.RUNNING, Phase.PAUSING, Phase.PAUSED)) return
        val acc = accumulator ?: return
        acc.onData(e.atMs, e.data)
        val totals = acc.totals()
        _state.update { it.copy(totals = totals) }
        guide(totals.elapsedSec)
        stretch(totals.elapsedSec)
        checkpoint(e.atMs, totals)
    }

    private fun checkpoint(atMs: Long, totals: SessionTotals) {
        val last = lastCheckpointMs
        if (last != null && atMs - last < CHECKPOINT_MS) return
        val pending = stored ?: return
        val mode = _state.value.mode ?: return
        lastCheckpointMs = atMs
        scope.launch { pending.await()?.let { uid -> runCatching { recorder.checkpoint(uid, mode, totals) } } }
    }

    /** Segment boundaries from the session's elapsed time: a card, never a speed change. */
    private fun guide(elapsed: Int) {
        val s = _state.value
        val g = (s.mode as? TreadmillMode.Guided)?.programme ?: return
        if (s.stopping) return
        val wasDone = s.guided?.done == true
        val total = g.totalSec
        if (elapsed >= total) {
            if (!wasDone) {
                _state.update { it.copy(askStop = true, suggestion = null, guided = progress(g, elapsed, true)) }
                _cues.tryEmit(Cue.END)
            }
            return
        }
        val index = segmentAt(g, elapsed)
        var next = s.copy(guided = progress(g, elapsed, wasDone))
        if (index > announced) {
            announced = index
            val seg = g.segments[index]
            val speed = clamp(seg.speedKmh)
            val current = s.targetKmh ?: s.beltKmh
            next = if (abs(speed - current) > 0.01) next.copy(suggestion = Suggestion(index, speed, seg.label)) else next.copy(suggestion = null)
            if (next.suggestion != null) _cues.tryEmit(Cue.SUGGESTION)
        }
        _state.value = next
    }

    private fun stretch(elapsed: Int) {
        if (stretchMin <= 0) return
        val due = elapsed / (stretchMin * 60)
        if (due > stretches) {
            stretches = due
            _state.update { it.copy(stretchDue = true) }
            _cues.tryEmit(Cue.STRETCH)
        }
    }

    /**
     * Whether [sent], the exact value about to be written, is allowed now. Above the limit, only a tapped Slower is,
     * and only if it's below a fresh reading. At or below the limit, a Slower that a fresh reading shows would speed the
     * belt up isn't. Equal is fine: it also stops a belt speeding up towards a higher target.
     */
    private fun maySend(sent: Double, slower: Boolean, l: TreadmillLink): Boolean {
        if (!care.state.value.careMode) return true
        val now = l.belt.freshKmh
        return if (sent > PREGNANCY_MAX_KMH) slower && now != null && sent < now else !slower || now == null || sent <= now
    }

    /** [slower] is only for a tapped Slower. */
    private suspend fun sendSpeed(
        kmh: Double, force: Boolean = false, slower: Boolean = false,
        refusal: String = if (slower) TreadmillText.SLOWER_NOT_SENT else TreadmillText.SPEED_NOT_SENT,
    ) {
        val l = link ?: return
        if (_state.value.minAboveCap) {
            _state.update { it.copy(message = MIN_ABOVE_CAP) }
            return
        }
        val target = clamp(kmh)
        if (target > _state.value.capKmh + 1e-6) return
        val s = _state.value
        // A speed above the limit is never rounded down into one she didn't ask for.
        if (!slower && care.state.value.careMode && !(kmh <= PREGNANCY_MAX_KMH)) {
            _state.update { it.copy(message = refusal) }
            return
        }
        if (!force && s.targetKmh != null && abs(s.targetKmh - target) < 0.01) return
        var refused = false
        val ok = l.setSpeed(target) { sent ->
            refused = !maySend(sent, slower, l)
            !refused
        }
        if (ok) _state.update { it.copy(targetKmh = target) }
        else if (refused) _state.update { it.copy(message = refusal) }
        else _state.update { it.copy(message = "The treadmill didn't take that speed.") }
    }

    private fun clamp(kmh: Double): Double {
        val s = _state.value
        val range = s.machine?.speed ?: link?.info?.speed ?: FtmsTreadmillLink.DEFAULT_SPEED
        // The machine's range, then the cap last: never above the user's top speed or the hard cap, whatever the range.
        return range.clamp(kmh, s.capKmh).coerceAtMost(s.capKmh).coerceAtMost(HARD_MAX_KMH)
    }

    private suspend fun finish(reason: EndReason, cancelReconnect: Boolean = true) {
        val s = _state.value
        if (!s.active) return
        startTimeout?.cancel()
        speedOnRun = null
        if (cancelReconnect && s.linkUp) reconnectJob?.cancel()
        val totals = accumulator?.totals() ?: s.totals
        val mode = s.mode
        _state.update { it.copy(phase = Phase.ENDED, endReason = reason, suggestion = null, askStop = false, totals = totals, stretchDue = false) }
        val pending = stored
        stored = null
        accumulator = null
        if (pending != null && mode != null) scope.launch {
            val uid = pending.await() ?: return@launch
            runCatching { recorder.finished(uid, mode, totals, reason) }
        }
    }

    companion object {
        const val STEP_KMH = 0.5
        const val RECONNECT_ATTEMPTS = 3
        const val RECONNECT_DELAY_MS = 2_000L
        const val START_TIMEOUT_MS = 15_000L
        /** The longest a Start or Resume waits for protection to be read. */
        const val CARE_READ_MS = 2_000L
        private const val EPS = 1e-6
        /** After Stop, how long before "the belt is still moving" (the pad ramps 0.1 km/h every ~0.25 s). */
        const val STOP_CONFIRM_MS = 20_000L
        const val CHECKPOINT_MS = 60_000L
        /** A Stop held for a lost link lapses after this (or as soon as the machine reports stopped). */
        const val LATCH_MS = 120_000L
        /** A latched Stop's reconnect tries after the first round: from this, doubling, up to [LATCH_RETRY_MAX_MS]. */
        const val LATCH_RETRY_MS = 4_000L
        const val LATCH_RETRY_MAX_MS = 15_000L
        const val BELT_STOPPED = "Belt stopped — tap Start"
        const val LATCH_EXPIRED = "Couldn't reach the treadmill — use its console Stop"
        /** The console is starting the belt: it reads 0 but may still start. */
        val PRE_RUN = setOf(Phase.STARTING, Phase.COUNTDOWN)
        /** The top speed until the user raises it (a walking pad's maximum). */
        const val DEFAULT_TOP_KMH = 6.0
        /** Never above this, whatever the machine or the setting says. */
        const val HARD_MAX_KMH = 20.0
        const val MIN_ABOVE_CAP = "This treadmill's minimum speed is above your top speed. Raise your top speed to use it."

        fun segmentAt(p: CardioProgramme, elapsed: Int): Int {
            var end = 0
            p.segments.forEachIndexed { i, seg -> end += seg.durationSec; if (elapsed < end) return i }
            return p.segments.lastIndex
        }

        fun progress(p: CardioProgramme, elapsed: Int, done: Boolean): GuidedProgress {
            val i = segmentAt(p, elapsed)
            val segEnd = p.segments.take(i + 1).sumOf { it.durationSec }
            return GuidedProgress(
                segmentIndex = i, segmentCount = p.segments.size, label = p.segments[i].label,
                segmentRemainingSec = (segEnd - elapsed).coerceAtLeast(0), totalRemainingSec = (p.totalSec - elapsed).coerceAtLeast(0), done = done,
            )
        }

        /** A range for screens before a machine is known. */
        val FALLBACK_RANGE: SpeedRange get() = FtmsTreadmillLink.DEFAULT_SPEED
    }
}
