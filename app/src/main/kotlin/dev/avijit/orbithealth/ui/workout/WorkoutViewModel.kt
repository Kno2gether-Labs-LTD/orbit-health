package dev.avijit.orbithealth.ui.workout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.engine.CareSession
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.careCatalog
import dev.avijit.orbithealth.coach.engine.repRange
import dev.avijit.orbithealth.coach.platform.TrainingPausedException
import dev.avijit.orbithealth.coach.platform.WorkoutSetRow
import dev.avijit.orbithealth.coach.platform.status
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How a set felt (Workout.dc.html): each writes an RPE with the set. */
enum class Feel(val label: String, val rpe: Int) {
    EASY("Too easy", 6), RIGHT("Just right", 8), HARD("Too hard", 10),
}

/** Equipment that adds no load of its own. */
private val BODYWEIGHT_KIT = setOf("none", "mat", "bench", "box", "pullup_bar", "bar", "ab_wheel", "band", "foam_roller", "jump_rope", "rack")

/** [REST_DAY]: protection left nothing to do. [SETUP]: the real-gym player's "Set up: …" / "Head to the …" step before an exercise; no timer runs in it. */
enum class WorkoutPhase { LOADING, MISSING, REST_DAY, SETUP, SET, REST, COMPLETE }

/** Machine busy › Wait: a 2-minute filler ([fillerId]) with a countdown, ended by "It's free". */
data class BusyWait(val fillerId: String?, val leftSec: Int)

/** How the whole session felt (Complete.dc.html), stored with the session. */
enum class SessionFeeling(val label: String, val wire: String) { EASY("Easy", "easy"), SOLID("Solid", "solid"), BRUTAL("Brutal", "brutal") }

data class WorkoutUiState(
    val phase: WorkoutPhase = WorkoutPhase.LOADING,
    val session: SessionPlan? = null,
    val pack: ContentPack = ContentPack.EMPTY,
    val athlete: Gender = Gender.FEMALE,
    val sessionUid: String? = null,
    /** Index into the session's items, and the 0-based set within it. */
    val exercise: Int = 0,
    val set: Int = 0,
    val loads: Map<String, Double?> = emptyMap(),
    /** Change from the last logged load, by exercise (for the coach's line). */
    val loadChange: Map<String, Double> = emptyMap(),
    val logged: List<WorkoutSetRow> = emptyList(),
    val feel: Feel? = null,
    val restTotalSec: Int = 0,
    val restLeftSec: Int = 0,
    val paused: Boolean = false,
    val startedAt: Instant? = null,
    val endedAt: Instant? = null,
    val heartRate: Int? = null,
    val heartRates: List<Int> = emptyList(),
    val feeling: SessionFeeling? = null,
    val finished: Boolean = false,
    /** A line the coach says aloud (voice), consumed by the screen. */
    val say: String? = null,
    /** What the set card's steppers show for the current set: entered by the user, prefilled from the last set or plan. */
    val repsInput: Int? = null,
    val loadInput: Double? = null,
    // ---- 0.9 real-gym player (on when the places store is wired) ----
    /** The current exercise's set-up step was done (Ready / Start). */
    val ready: Boolean = false,
    /** What to collect ("2 × 12 kg dumbbells", "Bench"); empty for a machine. */
    val setupList: List<String> = emptyList(),
    /** A machine or cable exercise: "Head to the <name>", its settings and Machine busy. */
    val machine: Boolean = false,
    val station: String? = null,
    val machineSetting: String? = null,
    val placeId: String? = null,
    val placeName: String? = null,
    val freeKit: Set<String>? = null,
    val busySheet: Boolean = false,
    val waiting: BusyWait? = null,
    /** A short line after a busy choice that changed nothing ("No swap for today's kit"). */
    val busyNote: String? = null,
    /** Free text on the current set (stays on the phone). */
    val note: String = "",
    /** A timed hold running after Ready: seconds left (null when not running). */
    val holdLeftSec: Int? = null,
    /** PAUSED shows no exercise and ignores everything except ending the workout. The rest of the state is kept. */
    val care: CareStatus = CareStatus.OFF,
) {
    /** The exercise uses an external load (dumbbell, barbell, machine...): only then is a load asked for and logged. */
    val externalLoad: Boolean get() = item?.let { i -> pack.exercise(i.exerciseId)?.equipment?.any { it !in BODYWEIGHT_KIT } } ?: false
    /** A timed hold ("30s"): its duration is logged, no reps stepper. */
    val holdSec: Int? get() = item?.let { Regex("""(\d{1,4})\s*s""").matchEntire(it.reps.trim())?.groupValues?.get(1)?.toIntOrNull() }
    val item: PlannedExercise? get() = session?.items?.getOrNull(exercise)
    val totalSets: Int get() = session?.items?.sumOf { it.sets } ?: 0
    /** Protection can remove exercises that already have logged sets, so those sets don't count. */
    val setsLeft: Int get() = (totalSets - (if (care == CareStatus.ON) logged.count { l -> session?.items.orEmpty().any { it.exerciseId == l.exerciseId } } else logged.size)).coerceAtLeast(0)
    val lastSet: Boolean get() = item?.let { set == it.sets - 1 && exercise == (session?.items?.size ?: 0) - 1 } ?: true
    val next: PlannedExercise? get() = item?.let { if (set < it.sets - 1) it else session?.items?.getOrNull(exercise + 1) }
    fun nameOf(id: String?): String = id?.let { pack.exercise(it)?.name } ?: "Exercise"
    fun loadOf(id: String?): Double? = id?.let { loads[it] }

    /** Minutes, total lifted (kg) and the average heart rate when one was seen. */
    val minutes: Int get() = startedAt?.let { s -> Duration.between(s, endedAt ?: s).toMinutes().toInt().coerceAtLeast(1) } ?: 0
    val liftedKg: Double get() = logged.sumOf { (it.loadKg ?: 0.0) * it.reps }
    val avgBpm: Int? get() = if (heartRates.isEmpty()) null else heartRates.average().toInt()
}

/**
 * The workout flow over [CoachUiDeps]: starts the session, fills loads from `nextLoad`, logs each set (reps from the
 * plan's target, the load, and the chosen feel as RPE), runs the rest timer, and finishes with the session's feeling.
 *
 * Protection is checked before the workout opens and at every change. While it's paused, or a change hasn't been checked
 * yet ([allowed]), only ending the workout works. If it comes back as before, the workout carries on unchanged.
 */
class WorkoutViewModel(
    private val deps: CoachUiDeps,
    private val sessionId: String,
    scope: CoroutineScope? = null,
    /** Survives process death: the open workout's uid, so it resumes at the right set instead of starting again. */
    private val saved: androidx.lifecycle.SavedStateHandle = androidx.lifecycle.SavedStateHandle(),
    /** A monotonic clock (ms) for the rest deadline: keeps counting while the app is in the background. */
    private val elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    /** Outlives the screen (the app scope): a finish started as the screen closes still reaches the store. */
    private val outlive: CoroutineScope? = null,
) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope
    private val training get() = deps.platform.training
    private val _state = MutableStateFlow(WorkoutUiState())
    val state: StateFlow<WorkoutUiState> = _state.asStateFlow()
    private var timer: Job? = null
    /** When the rest ends ([elapsed] ms), or what was left when paused. */
    private var restEndsAt = 0L
    private var pausedLeftMs = 0L

    init {
        this.scope.launch {
            load()
            training.care.gate.state.collectLatest(::onCare)
        }
        this.scope.launch {
            deps.heartRate.collect { hr ->
                _state.update { s -> if (hr == null || s.phase == WorkoutPhase.COMPLETE) s.copy(heartRate = hr) else s.copy(heartRate = hr, heartRates = s.heartRates + hr) }
            }
        }
    }

    /** The protection this workout was last checked against; null while it's being checked. */
    @Volatile private var checkedFor: CareState? = null
    /** Blocked exercises were removed and loads lowered, and it stays that way for this workout. */
    private var filtered = false

    /** Whether the exercise on screen has been checked against protection as it is now. */
    private fun allowed(): Boolean = _state.value.care != CareStatus.PAUSED && training.care.gate.state.value == checkedFor

    /** What swaps and fillers choose from. */
    private fun choices(s: WorkoutUiState) = careCatalog(s.pack.exercises, filtered || s.care != CareStatus.OFF)

    /** Opens the workout once protection allows it. Until then nothing starts, and the saved workout is kept. */
    private suspend fun load() {
        while (true) {
            training.care.states.first { c ->
                _state.update { it.copy(care = c.status) }
                c.status != CareStatus.PAUSED
            }
            val now = training.care.gate.current()
            val opened = try {
                now.status != CareStatus.PAUSED && open(now)
            } catch (e: TrainingPausedException) {
                false
            }
            if (opened) return
            delay(CARE_RETRY_MS) // protection is changing
        }
    }

    /** False if protection changed meanwhile. */
    private suspend fun open(now: CareState): Boolean {
        val pack = deps.pack.first()
        val date = LocalDate.now(deps.clock)
        val today = training.today(date).firstOrNull()
        if (today != null && today.care != now.status) return false
        val pre = deps.precheck?.get(sessionId)
        val planned = (listOfNotNull(today?.session) + today?.extras.orEmpty()).firstOrNull { it.id == sessionId }
            ?: training.activeProgram.firstOrNull()?.session(sessionId)
        // The pre-session check's shaped session (swaps, trims, busy-day order) when there was one. It may be from before
        // protection started, so it's checked too.
        val unchecked = pre?.shaped?.plan?.takeIf { it.items.isNotEmpty() } ?: planned
        if (unchecked == null || unchecked.items.isEmpty()) {
            checkedFor = now // otherwise it's checked again, and the paused card shows for a moment
            _state.update { it.copy(phase = WorkoutPhase.MISSING, pack = pack, care = now.status) }
            return true
        }
        val session = when (val checked = training.care.check(unchecked, now)) {
            is CareSession.Ready -> checked.session
            CareSession.NeedsClearance -> return false
            CareSession.Rest -> {
                checkedFor = now
                _state.update { it.copy(phase = WorkoutPhase.REST_DAY, pack = pack, care = now.status) }
                return true
            }
        }
        val usual = now.status == CareStatus.OFF
        val athlete = deps.platform.setupStore.setup.first().athlete
        // During protection the check has already set the loads, and nextLoad could raise them.
        val loads = session.items.associate {
            it.exerciseId to if (usual) runCatching { training.nextLoad(session.id, it.exerciseId) }.getOrNull() ?: it.loadKg else it.loadKg
        }
        val change = if (!usual) emptyMap() else session.items.mapNotNull { item ->
            val now = loads[item.exerciseId] ?: return@mapNotNull null
            val last = runCatching { training.history(item.exerciseId).first() }.getOrNull()?.lastOrNull { it.loadKg != null }?.loadKg ?: return@mapNotNull null
            (now - last).takeIf { kotlin.math.abs(it) >= 0.5 }?.let { item.exerciseId to it }
        }.toMap()
        // Back after process death: the same workout, at the set after the last one logged.
        val resumed = saved.get<String>(KEY_UID)?.takeIf { saved.get<String>(KEY_SESSION) == session.id }
        val logged = resumed?.let { runCatching { training.setsFor(it).first() }.getOrNull() }.orEmpty().sortedWith(compareBy({ order(session, it.exerciseId) }, { it.setIndex }))
        val uid = resumed ?: training.startSession(session, session.where)
        if (resumed == null) {
            val mode = deps.mode?.invoke() ?: dev.avijit.orbithealth.coach.engine.CoachMode.GUIDE
            val usualHour = pre?.place?.usualHour ?: deps.places?.places?.first()?.firstOrNull()?.usualHour
            val off = dev.avijit.orbithealth.coach.platform.isOffWindow(mode, usualHour, java.time.LocalTime.now(deps.clock))
            deps.insights?.log(
                dev.avijit.orbithealth.sync.InsightEventDto.SESSION_STARTED,
                mapOf("sessionId" to session.id, "items" to session.items.size, "placeKind" to pre?.place?.kind, "minutes" to pre?.minutes, "offWindow" to off),
            )
        }
        limits = deps.platform.setupStore.setup.first().limits
        saved[KEY_UID] = uid
        saved[KEY_SESSION] = session.id
        if (saved.get<Long>(KEY_STARTED) == null) saved[KEY_STARTED] = deps.clock.millis()
        filtered = !usual
        checkedFor = now
        val (exercise, set) = if (usual) positionAfter(session, logged.size) else positionIn(session, logged)
        val done = exercise >= session.items.size
        _state.update {
            prefilled(it.copy(
                phase = if (done) WorkoutPhase.COMPLETE else WorkoutPhase.SET, session = session, pack = pack, athlete = athlete, sessionUid = uid,
                loads = loads, loadChange = change, startedAt = Instant.ofEpochMilli(saved.get<Long>(KEY_STARTED)!!), logged = logged,
                exercise = exercise.coerceAtMost(session.items.size - 1), set = if (done) 0 else set,
                endedAt = if (done) deps.clock.instant() else null,
                placeId = pre?.place?.id, placeName = pre?.place?.name, freeKit = pre?.freeKit,
                ready = set > 0, care = now.status,
            )).let(::gated)
        }
        loadSetting()
        return true
    }

    /** The first exercise with sets left, counting only sets of exercises still in [session]. */
    private fun positionIn(session: SessionPlan, logged: List<WorkoutSetRow>): Pair<Int, Int> {
        session.items.forEachIndexed { i, item ->
            val done = logged.count { it.exerciseId == item.exerciseId }
            if (done < item.sets) return i to done
        }
        return session.items.size to 0
    }

    /** Protection changed, or was read again. */
    private suspend fun onCare(c: CareState) {
        if (c == checkedFor && _state.value.care == c.status) return
        val usual = c.status == CareStatus.OFF
        if (c.status == CareStatus.PAUSED || (!usual && !filtered)) {
            checkedFor = null
            holdJob?.cancel() // a hold mustn't log itself
            _state.update { it.copy(care = CareStatus.PAUSED, holdLeftSec = null) }
        }
        if (c.status == CareStatus.PAUSED) return
        if (!usual && !filtered) filter(c)
        checkedFor = c
        _state.update { it.copy(care = c.status) }
        resync()
    }

    private suspend fun filter(c: CareState) {
        val session = _state.value.session ?: return
        if (_state.value.phase == WorkoutPhase.COMPLETE) return
        val kept = (training.care.check(session, c) as? CareSession.Ready)?.session ?: session.copy(items = emptyList())
        val ids = kept.items.map { it.exerciseId }.toSet()
        filtered = true
        var over = false
        _state.update { s ->
            val here = s.item
            val stays = here != null && here.exerciseId in ids
            val index = session.items.take(s.exercise).count { it.exerciseId in ids } // where it is now, or the next one
            val resting = stays && s.phase == WorkoutPhase.REST
            over = index >= kept.items.size || (resting && index == kept.items.lastIndex && s.set >= here!!.sets - 1)
            val next = s.copy(
                session = kept, loads = kept.items.associate { it.exerciseId to it.loadKg }, loadChange = emptyMap(), busySheet = false, busyNote = null,
                exercise = if (over) 0 else index,
                waiting = s.waiting?.takeIf { stays }?.let { w -> w.copy(fillerId = w.fillerId?.takeIf { dev.avijit.orbithealth.coach.engine.allowedInCare(it) }) },
            )
            when {
                over || resting -> next
                !stays -> gated(prefilled(next.copy(phase = WorkoutPhase.SET, set = 0, ready = false, feel = null, note = "", restLeftSec = 0, paused = false)))
                else -> {
                    val fresh = prefilled(next)
                    // Keeps a load she chose or logged, but not a higher one the plan suggested.
                    val load = if (s.logged.any { it.exerciseId == here!!.exerciseId }) s.loadInput else s.loadInput?.let { mine -> fresh.loadInput?.let { minOf(it, mine) } }
                    val same = next.copy(loadInput = load)
                    if (s.phase == WorkoutPhase.SETUP && s.waiting == null) gated(same.copy(phase = WorkoutPhase.SET)) else same
                }
            }
        }
        if (!over) {
            loadSetting()
            return
        }
        timer?.cancel()
        if (_state.value.logged.isNotEmpty()) complete() else {
            saved.remove<String>(KEY_UID)
            _state.update { it.copy(phase = WorkoutPhase.REST_DAY) }
        }
    }

    private var limits = dev.avijit.orbithealth.coach.engine.Limits.NONE
    private var waitJob: Job? = null
    private val realGym: Boolean get() = deps.places != null

    /**
     * The real-gym step before an exercise: free weights and set-up kit show "Set up: …" then Ready; machines show
     * "Head to the …" with the saved settings, then Start. Nothing times anything until then.
     */
    private fun gated(s: WorkoutUiState): WorkoutUiState {
        if (!realGym || s.phase != WorkoutPhase.SET || s.ready) return s
        val item = s.item ?: return s
        val ex = s.pack.exercise(item.exerciseId) ?: return s
        val machine = dev.avijit.orbithealth.coach.engine.isMachine(ex)
        if (!machine && !dev.avijit.orbithealth.coach.engine.needsSetup(ex)) return s.copy(ready = true, setupList = emptyList(), machine = false, station = null)
        return s.copy(
            phase = WorkoutPhase.SETUP, machine = machine, station = dev.avijit.orbithealth.coach.engine.stationOf(ex),
            setupList = dev.avijit.orbithealth.coach.engine.setupList(item.copy(loadKg = s.loadOf(item.exerciseId)), ex), machineSetting = null, busyNote = null,
        )
    }

    /** The saved machine settings for the current machine exercise at this place. */
    private fun loadSetting() {
        val s = _state.value
        val place = s.placeId ?: return
        if (!s.machine || s.phase != WorkoutPhase.SETUP) return
        val id = s.item?.exerciseId ?: return
        scope.launch {
            val text = deps.places?.machineSetting(place, id)?.first()
            _state.update { st -> if (st.item?.exerciseId == id) st.copy(machineSetting = text) else st }
        }
    }

    /** Ready (set-up kit collected) or Start (at the machine): the set begins; timers run only from Set done. */
    fun ready() = _state.update { if (it.phase == WorkoutPhase.SETUP && allowed()) prefilled(it.copy(phase = WorkoutPhase.SET, ready = true, waiting = null, busySheet = false)) else it }

    fun machineBusy() = _state.update { if (allowed() && (it.phase == WorkoutPhase.SETUP || it.phase == WorkoutPhase.SET)) it.copy(busySheet = true, busyNote = null) else it }
    fun dismissBusy() = _state.update { it.copy(busySheet = false) }

    private fun recordBusy(choice: String) {
        val s = _state.value
        val station = s.station ?: return
        val place = s.placeId
        scope.launch {
            if (place != null) deps.places?.recordBusy(dev.avijit.orbithealth.coach.engine.BusyEvent(place, station, deps.clock.instant()), choice)
            deps.insights?.log(dev.avijit.orbithealth.sync.InsightEventDto.MACHINE_BUSY, mapOf("station" to station, "choice" to choice))
        }
    }

    /** Machine busy › Wait 2 min: a gentle filler with a countdown; "It's free" goes back to the machine. */
    fun busyWait() {
        if (!allowed()) return
        val s = _state.value
        recordBusy(CHOICE_WAIT)
        val filler = dev.avijit.orbithealth.coach.engine.filler(choices(s), limits)
        _state.update { it.copy(busySheet = false, phase = WorkoutPhase.SETUP, waiting = BusyWait(filler?.id, WAIT_SEC)) }
        val ends = elapsed() + WAIT_SEC * 1000L
        waitJob?.cancel()
        waitJob = scope.launch {
            while (true) {
                val w = _state.value.waiting ?: break
                val left = (((ends - elapsed()) + 999) / 1000).toInt().coerceAtLeast(0)
                if (left != w.leftSec) _state.update { it.copy(waiting = it.waiting?.copy(leftSec = left)) }
                if (left == 0) break
                delay(250)
            }
        }
    }

    /** "It's free": the wait ends, the machine set starts. */
    fun itsFree() { waitJob?.cancel(); ready() }

    /** Machine busy › Swap: the engine's equivalent for today's free kit (same pattern, same or easier). */
    fun busySwap() {
        if (!allowed()) return
        val s = _state.value
        val item = s.item ?: return
        val session = s.session ?: return
        val kit = s.freeKit ?: (dev.avijit.orbithealth.coach.engine.Kit.FULL_GYM.gym + dev.avijit.orbithealth.coach.engine.Kit.ALWAYS)
        val busyStation = s.station
        val alt = dev.avijit.orbithealth.coach.engine.equivalent(item.exerciseId, kit, limits, choices(s), session.items.map { it.exerciseId }.toSet())
            ?.takeIf { busyStation == null || dev.avijit.orbithealth.coach.engine.stationOf(it) != busyStation }
        if (alt == null) { _state.update { it.copy(busyNote = "No swap fits today's kit. Wait, or do it later.") }; return }
        recordBusy(CHOICE_SWAP)
        val items = session.items.toMutableList().also { it[s.exercise] = item.copy(exerciseId = alt.id, loadKg = null) }
        _state.update { gated(prefilled(it.copy(session = session.copy(items = items), busySheet = false, waiting = null, ready = false, phase = WorkoutPhase.SET))) }
        loadSetting()
    }

    /** Machine busy › Do it later: the exercise moves to the end of the queue. */
    fun busyLater() {
        if (!allowed()) return
        val s = _state.value
        val item = s.item ?: return
        val session = s.session ?: return
        if (s.exercise >= session.items.lastIndex || s.set > 0) { _state.update { it.copy(busyNote = "This is the last one: wait for it, or swap.") }; return }
        recordBusy(CHOICE_LATER)
        val items = session.items.toMutableList().also { it.removeAt(s.exercise); it.add(item) }
        _state.update { gated(prefilled(it.copy(session = session.copy(items = items), busySheet = false, waiting = null, ready = false, phase = WorkoutPhase.SET))) }
        loadSetting()
    }

    fun setNote(text: String) = _state.update { it.copy(note = text.take(200)) }

    /** "Machine settings…": saved per place and exercise, shown next time at "Head to the …". */
    fun saveMachineSetting(text: String) {
        val s = _state.value
        val place = s.placeId ?: return
        val id = s.item?.exerciseId ?: return
        _state.update { it.copy(machineSetting = text.trim().ifBlank { null }) }
        scope.launch { deps.places?.saveMachineSetting(place, id, text) }
    }

    private fun order(session: SessionPlan, exerciseId: String) = session.items.indexOfFirst { it.exerciseId == exerciseId }.let { if (it < 0) Int.MAX_VALUE else it }

    /** The steppers' starting values for the current set: the last set logged for this exercise, else the plan. */
    private fun prefilled(s: WorkoutUiState): WorkoutUiState {
        val item = s.item ?: return s
        val last = s.logged.lastOrNull { it.exerciseId == item.exerciseId }
        val reps = if (s.holdSec != null) null else last?.reps ?: repRange(item.reps)?.last ?: 10
        val load = if (!s.externalLoad) null else last?.loadKg ?: s.loads[item.exerciseId]
        return s.copy(repsInput = reps, loadInput = load)
    }

    /** Reps stepper (1..100). */
    fun stepReps(delta: Int) = _state.update { it.copy(repsInput = ((it.repsInput ?: 0) + delta).coerceIn(1, 100)) }

    /** Load stepper: 2.5 kg steps from 10 kg up, 0.5 kg below; 0..300 kg. */
    fun stepLoad(direction: Int) = _state.update {
        if (!it.externalLoad) return@update it
        val now = it.loadInput ?: 0.0
        val step = if ((direction > 0 && now >= 10.0) || (direction < 0 && now > 10.0)) 2.5 else 0.5
        it.copy(loadInput = (Math.round((now + direction * step) * 2) / 2.0).coerceIn(0.0, 300.0))
    }

    fun choose(feel: Feel) = _state.update { it.copy(feel = if (it.feel == feel) null else feel) }

    /** "Set N done": logs it, then rests (or completes after the last set). A double tap logs it once. */
    private var holdJob: Job? = null

    /**
     * Ready on a timed hold ("30s"): counts down by [elapsed] (a deadline, so time in the background counts), then
     * marks the set done exactly as the button does.
     */
    fun startHold() {
        if (!allowed()) return
        val s = _state.value
        val hold = s.holdSec ?: return
        if (s.phase != WorkoutPhase.SET || s.holdLeftSec != null) return
        val ends = elapsed() + hold * 1000L
        _state.update { it.copy(holdLeftSec = hold) }
        holdJob?.cancel()
        holdJob = scope.launch {
            while (true) {
                if (_state.value.holdLeftSec == null || _state.value.phase != WorkoutPhase.SET) break
                val leftMs = ends - elapsed()
                if (leftMs <= 0) { setDone(); break }
                val left = ((leftMs + 999) / 1000).toInt()
                // In one step, so it can't bring back a hold that has just been cleared.
                if (left != _state.value.holdLeftSec) _state.update { if (it.holdLeftSec == null) it else it.copy(holdLeftSec = left) }
                delay(minOf(250L, leftMs))
            }
        }
    }

    fun setDone() {
        if (!allowed()) return
        holdJob?.cancel() // a tap during the hold ends it early; from the countdown itself this only stops its loop
        _state.update { if (it.holdLeftSec != null) it.copy(holdLeftSec = null) else it }
        val s = _state.value
        if (s.phase != WorkoutPhase.SET) return
        val item = s.item ?: return
        val uid = s.sessionUid ?: return
        if (s.logged.any { it.exerciseId == item.exerciseId && it.setIndex == s.set }) return
        val range = repRange(item.reps)
        val hold = Regex("""(\d{1,4})\s*s""").matchEntire(item.reps.trim())?.groupValues?.get(1)?.toIntOrNull()
        // What the user entered (prefilled from the last set or the plan), never an invented number.
        val row = WorkoutSetRow(
            uid = UUID.randomUUID().toString(), sessionUid = uid, exerciseId = item.exerciseId, setIndex = s.set,
            reps = if (hold != null) hold else s.repsInput ?: range?.last ?: 1,
            loadKg = if (s.externalLoad) s.loadInput else null, rpe = s.feel?.rpe, durationSec = hold,
            note = s.note.trim().ifBlank { null },
        )
        _state.update { it.copy(logged = it.logged + row, note = "") }
        scope.launch {
            training.logSet(uid, row)
            deps.insights?.log(
                dev.avijit.orbithealth.sync.InsightEventDto.SET_LOGGED,
                mapOf("exerciseId" to row.exerciseId, "setIndex" to row.setIndex, "reps" to row.reps, "rpe" to row.rpe, "loaded" to (row.loadKg != null)),
            )
        }
        if (s.lastSet) complete() else rest(item.restSec)
    }

    private fun rest(seconds: Int) {
        restEndsAt = elapsed() + seconds * 1000L
        _state.update { it.copy(phase = WorkoutPhase.REST, restTotalSec = seconds, restLeftSec = seconds, paused = false) }
        runTimer()
    }

    /** Counts down to [restEndsAt] (a deadline, so time in the background still counts). */
    private fun runTimer() {
        timer?.cancel()
        timer = scope.launch {
            while (true) {
                val s = _state.value
                if (s.phase != WorkoutPhase.REST) break
                if (!s.paused) {
                    val leftMs = restEndsAt - elapsed()
                    if (leftMs <= 0) { advance(); break }
                    val left = ((leftMs + 999) / 1000).toInt()
                    if (left != s.restLeftSec) _state.update { it.copy(restLeftSec = left) }
                    delay(minOf(250L, leftMs))
                } else delay(250)
            }
        }
    }

    /** Called when the screen comes back (or the timer may have been throttled): catches the countdown up. */
    fun resync() { if (_state.value.phase == WorkoutPhase.REST && !_state.value.paused) runTimer() }

    fun addRest(seconds: Int = 30) {
        if (_state.value.phase != WorkoutPhase.REST) return
        if (_state.value.paused) pausedLeftMs += seconds * 1000L else restEndsAt += seconds * 1000L
        _state.update { it.copy(restLeftSec = it.restLeftSec + seconds, restTotalSec = it.restTotalSec + seconds) }
    }

    fun skipRest() {
        if (_state.value.phase == WorkoutPhase.REST && allowed()) { timer?.cancel(); advance() }
    }

    fun togglePause() {
        val s = _state.value
        if (s.phase == WorkoutPhase.REST) {
            if (s.paused) restEndsAt = elapsed() + pausedLeftMs else pausedLeftMs = (restEndsAt - elapsed()).coerceAtLeast(0)
        }
        _state.update { it.copy(paused = !it.paused) }
    }

    /** "Next" by voice: finishes the set, or ends the rest. */
    fun next() = when (_state.value.phase) {
        WorkoutPhase.SET -> setDone()
        WorkoutPhase.REST -> skipRest()
        else -> Unit
    }

    fun say(line: String) = _state.update { it.copy(say = line) }
    fun said() = _state.update { it.copy(say = null) }

    /** If the rest ends while this isn't allowed, [resync] moves on once it is. */
    private fun advance() {
        if (!allowed()) return
        _state.update { s ->
            val item = s.item ?: return@update s
            prefilled(
                if (s.set < item.sets - 1) s.copy(phase = WorkoutPhase.SET, set = s.set + 1, feel = null, restLeftSec = 0)
                else s.copy(phase = WorkoutPhase.SET, exercise = s.exercise + 1, set = 0, feel = null, restLeftSec = 0, ready = false),
            ).let(::gated)
        }
        loadSetting()
    }

    /** Ends early (the X) or after the last set. */
    fun complete() {
        timer?.cancel()
        holdJob?.cancel()
        _state.update { it.copy(phase = WorkoutPhase.COMPLETE, endedAt = deps.clock.instant()) }
        // Ended now, not when the finish screen is left: a workout closed from recents still counts as done.
        val s = _state.value
        val uid = s.sessionUid
        if (uid != null && s.logged.isNotEmpty()) (outlive ?: scope).launch { training.finishSession(uid, null) }
    }

    fun feel(f: SessionFeeling) = _state.update { it.copy(feeling = if (it.feeling == f) null else f) }

    /** "Back to today" (or leaving the finish screen any way): stores the feeling and closes the session, once. */
    fun finish(onDone: () -> Unit = {}) {
        val s = _state.value
        val uid = s.sessionUid
        if (s.finished || finishing) { onDone(); return }
        finishing = true
        saved.remove<String>(KEY_UID)
        (outlive ?: scope).launch {
            if (uid != null) training.finishSession(uid, s.feeling?.wire)
            deps.precheck?.clear(sessionId)
            if (uid != null) deps.insights?.log(
                dev.avijit.orbithealth.sync.InsightEventDto.SESSION_FINISHED,
                mapOf("sessionId" to s.session?.id, "sets" to s.logged.size, "minutes" to s.minutes, "feeling" to s.feeling?.wire),
            )
            _state.update { it.copy(finished = true) }
            onDone()
        }
    }

    /** The finish screen closed without "Back to today" (the task removed, navigation away): still saved. */
    override fun onCleared() {
        if (_state.value.phase == WorkoutPhase.COMPLETE && !_state.value.finished && !finishing) finish()
        super.onCleared()
    }

    private var finishing = false

    /** "End workout? Discard": the sets stay logged but the workout is not finished or resumed. */
    fun discard(onDone: () -> Unit = {}) {
        timer?.cancel()
        saved.remove<String>(KEY_UID)
        _state.update { it.copy(finished = true) }
        onDone()
    }

    companion object {
        private const val KEY_UID = "workout_uid"
        private const val KEY_SESSION = "workout_session"
        private const val KEY_STARTED = "workout_started"
        private const val CARE_RETRY_MS = 250L
        const val WAIT_SEC = 120
        const val CHOICE_WAIT = "WAIT"
        const val CHOICE_SWAP = "SWAP"
        const val CHOICE_LATER = "LATER"

        /** The exercise and set after [loggedCount] sets of [session] (exercise == items.size once all are done). */
        fun positionAfter(session: SessionPlan, loggedCount: Int): Pair<Int, Int> {
            var left = loggedCount
            session.items.forEachIndexed { i, item ->
                if (left < item.sets) return i to left
                left -= item.sets
            }
            return session.items.size to 0
        }
    }

    /** The coach's line on the player: a load change, then the first cue. */
    fun coachLine(s: WorkoutUiState = _state.value): String {
        val item = s.item ?: return ""
        val e = s.pack.exercise(item.exerciseId)
        val change = s.loadChange[item.exerciseId]
        val first = when {
            change != null && change > 0 -> "Last time this went well, so I added ${CoachCopy.load(change)}. "
            change != null && change < 0 -> "I've taken off ${CoachCopy.load(-change)} so you can own every rep. "
            else -> ""
        }
        val cue = e?.cues?.firstOrNull()?.let { "$it " } ?: ""
        return (first + cue + "How was that set?").trim()
    }
}
