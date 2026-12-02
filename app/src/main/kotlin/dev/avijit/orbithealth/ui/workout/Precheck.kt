package dev.avijit.orbithealth.ui.workout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.engine.BUSY_HISTORY_DAYS
import dev.avijit.orbithealth.coach.engine.CareSession
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.SessionContext
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.ShapedSession
import dev.avijit.orbithealth.coach.engine.busyStations
import dev.avijit.orbithealth.coach.engine.careCatalog
import dev.avijit.orbithealth.coach.engine.isDoable
import dev.avijit.orbithealth.coach.engine.shapeSession
import dev.avijit.orbithealth.coach.engine.stationOf
import dev.avijit.orbithealth.coach.engine.where
import dev.avijit.orbithealth.coach.platform.PlaceStore
import dev.avijit.orbithealth.coach.platform.PrecheckAnswer
import dev.avijit.orbithealth.coach.platform.status
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the pre-session check decided, for the player: the place, the shaped session and today's free kit. */
data class PrecheckResult(
    val sessionId: String, val place: Place, val shaped: ShapedSession, val minutes: Int, val freeKit: Set<String>,
    val hour: Int? = null, val busy: Boolean = false, val busyStations: Map<String, Int> = emptyMap(),
) {
    /** What the brain plans and reviews with (ids, kinds and counts only; the place's name never leaves the phone). */
    fun toDto() = dev.avijit.orbithealth.sync.SessionContextDto(place.id, place.kind.name, freeKit, minutes, hour, busy, busyStations)
}

/** Hands the pre-session result to the player (in memory; a process restart plays the plan as written). */
class PrecheckHolder {
    private val results = ConcurrentHashMap<String, PrecheckResult>()
    @Volatile private var last: PrecheckResult? = null
    fun put(r: PrecheckResult) { results[r.sessionId] = r; last = r }
    /** The most recent pre-session answer (kept after the workout, for the brain's session context). */
    fun latest(): PrecheckResult? = last
    fun get(sessionId: String): PrecheckResult? = results[sessionId]
    fun clear(sessionId: String) { results.remove(sessionId) }
}

/** [REST_DAY]: protection left nothing to do. */
enum class PrecheckStep { LOADING, ASK, CHANGE, MISSING, REST_DAY }

data class PrecheckUi(
    val step: PrecheckStep = PrecheckStep.LOADING,
    val session: SessionPlan? = null,
    val places: List<Place> = emptyList(),
    val place: Place? = null,
    val minutes: Int = 45,
    /** Kit unticked for today ("what's free today"). */
    val unavailable: Set<String> = emptySet(),
    val busy: Boolean = false,
    val busyStations: Map<String, Int> = emptyMap(),
    val shaped: ShapedSession? = null,
    /** Lines like "Leg press busy-prone at 18:00 → Goblet squat". */
    val swaps: List<String> = emptyList(),
    val finisher: ExerciseDef? = null,
    val finisherAdded: Boolean = false,
    val hour: Int = 0,
    val pack: ContentPack = ContentPack.EMPTY,
    val limits: Limits = Limits.NONE,
    /** PAUSED shows no session and can't start one. */
    val care: CareStatus = CareStatus.OFF,
) {
    /** The kit at this place today: its own list (plus bodyweight), minus what's unticked. */
    val freeKit: Set<String> get() = (place?.kit.orEmpty() - unavailable) + Kit.ALWAYS
    /** "More time than usual": 15+ minutes over the place's usual. */
    val moreTime: Boolean get() = place != null && minutes >= place.usualMinutes + 15
}

/**
 * Where the pre-session check starts: the place last trained at, else one of the kind the session is planned for,
 * else of the user's default kind, else the first.
 */
fun defaultPlace(places: List<Place>, lastId: String?, sessionWhere: dev.avijit.orbithealth.coach.engine.Where, defaultWhere: dev.avijit.orbithealth.coach.engine.Where): Place {
    places.firstOrNull { it.id == lastId }?.let { return it }
    return places.firstOrNull { it.kind.where() == sessionWhere } ?: places.firstOrNull { it.kind.where() == defaultWhere } ?: places.first()
}

object PrecheckCopy {
    val MINUTES = listOf(30, 45, 60, 90)
    private val HHMM = DateTimeFormatter.ofPattern("HH:mm")

    fun line(place: Place, hour: Int, minutes: Int) = "Today at ${place.name} · ${HHMM.format(LocalTime.of(hour, 0))} · $minutes min — Same as last time?"

    /** One line per swap; a busy-prone station says so. */
    fun swaps(shaped: ShapedSession, pack: ContentPack, busy: Map<String, Int>, hour: Int): List<String> = shaped.swapped.map { (from, to) ->
        val a = pack.exercise(from)
        val b = pack.exercise(to)?.name ?: to
        val prone = a?.let { busy[stationOf(it)] ?: 0 }?.let { it >= 2 } == true
        val name = a?.name ?: from
        if (prone) "$name busy-prone at ${HHMM.format(LocalTime.of(hour, 0))} → $b" else "$name → $b"
    } + shaped.dropped.map { "${pack.exercise(it)?.name ?: it}: skipped to fit the time" }
}

/**
 * The pre-session check before every workout (spec goal 6): "Today at <place> · <time> · <minutes> min — Same as last
 * time?". Yes keeps the last answer at that place; Change picks the place, the minutes (30/45/60/90), "Gym is busy" and
 * what's free today. The engine's [shapeSession] re-shapes the session live; [confirm] remembers the answer per
 * place, logs PRECHECK and hands the result to the player.
 *
 * Protection is checked before anything shows, at every change (her answers are kept) and again in [confirm].
 */
class PrecheckViewModel(
    private val deps: CoachUiDeps,
    private val places: PlaceStore,
    private val holder: PrecheckHolder,
    private val sessionId: String,
    scope: CoroutineScope? = null,
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val clock: Clock = deps.clock
    private val ui = MutableStateFlow(PrecheckUi())
    val state: StateFlow<PrecheckUi> = ui.asStateFlow()
    private var limits: Limits = Limits.NONE
    private var history = emptyList<dev.avijit.orbithealth.coach.engine.BusyEvent>()
    private var catalog = emptyList<ExerciseDef>()

    init { this.scope.launch { load() } }

    private suspend fun load() {
        val pack = deps.pack.first()
        catalog = pack.exercises
        deps.platform.training.care.states.collectLatest { show(pack, it) }
    }

    private suspend fun show(pack: ContentPack, care: CareState) {
        if (care.status == CareStatus.PAUSED) {
            ui.update { it.copy(care = care.status, session = null, shaped = null, swaps = emptyList(), finisher = null) }
            return
        }
        val training = deps.platform.training
        val today = training.today(LocalDate.now(clock)).firstOrNull { it == null || it.care == care.status }
        val planned = today?.let { t -> (listOfNotNull(t.session) + t.extras).firstOrNull { it.id == sessionId } }
            ?: training.activeProgram.firstOrNull()?.session(sessionId)
        val session = planned?.let {
            when (val checked = training.care.check(it, care)) {
                is CareSession.Ready -> checked.session
                CareSession.NeedsClearance -> return
                CareSession.Rest -> {
                    ui.update { s -> s.copy(step = PrecheckStep.REST_DAY, care = care.status, session = null, shaped = null) }
                    return
                }
            }
        }
        if (session != null && ui.value.place != null) {
            ui.update { reshape(it.copy(step = if (it.step == PrecheckStep.REST_DAY) PrecheckStep.ASK else it.step, session = session, care = care.status)) }
            return
        }
        val list = places.places.first()
        if (session == null || list.isEmpty()) { ui.update { it.copy(step = PrecheckStep.MISSING, care = care.status) }; return }
        val setup = deps.platform.setupStore.setup.first()
        limits = setup.limits
        val place = defaultPlace(list, places.lastPlaceId(), session.where, setup.defaultWhere)
        ui.update { it.copy(session = session, places = list, pack = pack, limits = limits, care = care.status) }
        select(place, ask = true)
    }

    private suspend fun select(place: Place, ask: Boolean) {
        val last = places.lastAnswer(place.id)
        val now = clock.instant()
        history = places.busyHistory(place.id, now.minus(BUSY_HISTORY_DAYS, ChronoUnit.DAYS))
        val hour = place.usualHour ?: now.atZone(clock.zone).hour
        ui.update {
            reshape(it.copy(
                step = if (ask) PrecheckStep.ASK else it.step, place = place, hour = hour,
                minutes = last?.minutes ?: place.usualMinutes, unavailable = last?.unavailable.orEmpty() intersect place.kit,
                busy = last?.busy ?: false, busyStations = busyStations(history, place.id, hour, now, clock.zone),
                finisherAdded = false,
            ))
        }
    }

    private fun reshape(s: PrecheckUi): PrecheckUi {
        val session = s.session ?: return s
        val place = s.place ?: return s
        val ctx = SessionContext(place, s.freeKit, s.minutes, s.busy, s.busyStations)
        // The session is already checked. These only choose what's swapped in or added.
        val choices = careCatalog(catalog, s.care != CareStatus.OFF)
        var shaped = shapeSession(session, ctx, limits, choices)
        val finisher = if (s.moreTime) finisherFor(shaped.plan, s.freeKit, choices) else null
        if (s.finisherAdded && finisher != null) {
            shaped = shaped.copy(plan = shaped.plan.copy(items = shaped.plan.items + PlannedExercise(finisher.id, 2, "10", 45, null)))
        }
        return s.copy(shaped = shaped, swaps = PrecheckCopy.swaps(shaped, s.pack, s.busyStations, s.hour), finisher = finisher)
    }

    /** One eligible extra for "Add a finisher?": doable today, not in the session, conditioning or core first. */
    private fun finisherFor(plan: SessionPlan, freeKit: Set<String>, choices: List<ExerciseDef>): ExerciseDef? {
        val used = plan.items.map { it.exerciseId }.toSet()
        return choices.filter { it.id !in used && isDoable(it, freeKit, limits) }
            .sortedWith(compareBy({ if (it.category in FINISHER_CATEGORIES) 0 else 1 }, { it.level }, { it.id }))
            .firstOrNull()
    }

    fun change() = ui.update { it.copy(step = PrecheckStep.CHANGE) }
    fun pickPlace(id: String) { val p = ui.value.places.firstOrNull { it.id == id } ?: return; scope.launch { select(p, ask = false) } }
    fun setMinutes(m: Int) = ui.update { reshape(it.copy(minutes = m.coerceIn(10, 240))) }
    fun toggleBusy() = ui.update { reshape(it.copy(busy = !it.busy)) }
    /** Unticks (or ticks back) [item] for today; only the place's own kit can be unticked. */
    fun toggleKit(item: String) = ui.update { s ->
        if (s.place?.kit?.contains(item) != true) s
        else reshape(s.copy(unavailable = if (item in s.unavailable) s.unavailable - item else s.unavailable + item))
    }

    /** The picker's answer: what is free today out of the place's kit. */
    fun setFree(free: Set<String>) = ui.update { s ->
        val kit = s.place?.kit ?: return@update s
        reshape(s.copy(unavailable = kit - free))
    }
    fun addFinisher() = ui.update { reshape(it.copy(finisherAdded = true)) }

    /**
     * "Yes, let's go" (same = true) or the Change sheet's go. Returns the result handed to the player, or null if
     * protection doesn't allow it now, so don't open the player.
     */
    suspend fun confirm(same: Boolean): PrecheckResult? {
        val care = deps.platform.training.care
        val now = care.gate.current()
        val s = ui.value
        val place = s.place ?: return null
        val shaped = s.shaped?.let { it.copy(plan = (care.check(it.plan, now) as? CareSession.Ready)?.session ?: return null) } ?: return null
        places.saveAnswer(PrecheckAnswer(place.id, s.minutes, s.unavailable, s.busy))
        deps.insights?.log(
            InsightEventDto.PRECHECK,
            mapOf("same" to same, "minutes" to s.minutes, "busy" to s.busy, "freeKitCount" to s.freeKit.size, "placeKind" to place.kind, "swaps" to shaped.swapped.size, "finisher" to s.finisherAdded),
        )
        val r = PrecheckResult(sessionId, place, shaped, s.minutes, s.freeKit, s.hour, s.busy, s.busyStations)
        holder.put(r)
        return r
    }

    private companion object {
        val FINISHER_CATEGORIES = setOf("conditioning", "core", "cardio")
    }
}
