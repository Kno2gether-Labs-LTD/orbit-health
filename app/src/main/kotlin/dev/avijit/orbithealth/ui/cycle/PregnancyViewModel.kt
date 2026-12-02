package dev.avijit.orbithealth.ui.cycle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.PregnancyInfo
import dev.avijit.orbithealth.cycle.dueFromLmp
import dev.avijit.orbithealth.cycle.gestation
import dev.avijit.orbithealth.cycle.isValidDue
import dev.avijit.orbithealth.data.samePregnancy
import java.time.DateTimeException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The spec's exact text. Show it in full before protection can start, and on the pregnancy screen while it's on. */
const val PREVIEW_LIMITS = "This preview doesn't change your meals, calorie or weight goals, reminders or AI coach. Don't follow " +
    "their advice on food, weight or exercise for now. Ask your midwife or doctor instead."

/** What the pregnancy screen reads and changes. [cycle] opens the database, so it must not run on the main thread. */
class PregnancyDeps(
    val settings: suspend () -> Flow<CycleSettings>,
    val ageCheck: suspend () -> AgeCheck,
    /** Today's date, again whenever it changes (midnight or a time-zone change). */
    val today: Flow<LocalDate>,
    val start: suspend (PregnancyInfo) -> Unit,
    val end: suspend () -> Unit,
    val removeMistaken: suspend () -> Unit,
    val returnToUsual: suspend () -> Unit,
    val setExerciseCleared: suspend (Boolean) -> Unit,
    val saveBirthday: suspend (LocalDate) -> Unit,
    /** Whether a week she shared may still show on her partner's phone (Task 8). */
    val weekShared: suspend () -> Boolean = { false },
) {
    companion object {
        fun of(
            today: Flow<LocalDate>, saveBirthday: suspend (LocalDate) -> Unit, weekShared: suspend () -> Boolean = { false },
            cycle: suspend () -> CycleRepository,
        ) = PregnancyDeps(
            settings = { cycle().settings }, ageCheck = { cycle().ageCheck() }, today = today,
            start = { cycle().startPregnancy(it) }, end = { cycle().endPregnancy() },
            removeMistaken = { cycle().removeMistakenPregnancy() }, returnToUsual = { cycle().returnToUsualPlans() },
            setExerciseCleared = { cycle().setExerciseCleared(it) }, saveBirthday = saveBirthday, weekShared = weekShared,
        )
    }
}

enum class PageStatus { LOADING, UNREADABLE, READY }

/** What to show for a recorded due date. */
sealed interface WeekLine {
    data class Week(val week: Int, val day: Int, val due: LocalDate, val estimate: Boolean) : WeekLine
    data object PastDue : WeekLine
    /** More than 280 days away, so the date or the phone's clock is wrong. */
    data object CheckDate : WeekLine
}

fun weekLine(info: PregnancyInfo?, today: LocalDate): WeekLine? {
    if (info == null) return null
    if (today > info.due) return WeekLine.PastDue // also when it's too long ago for [gestation]
    val now = gestation(info.due, today) ?: return WeekLine.CheckDate
    return WeekLine.Week(now.week, now.day, info.due, estimate = !info.fromScan)
}

/** [careMode] is true until it's been read. */
data class PregnancyUi(
    val status: PageStatus = PageStatus.LOADING,
    val recorded: Boolean = false,
    val week: WeekLine? = null,
    val careMode: Boolean = true,
    val exerciseCleared: Boolean = false,
    val paused: Boolean = false,
    val age: AgeCheck = AgeCheck.UNKNOWN,
    /** An end or removal is being saved. */
    val clearing: Boolean = false,
)

/** What she's typing. Only in memory, so dates never go into saved state. */
data class DateDraft(val scan: Boolean = true, val date: String = "", val length: String = "28", val error: String? = null)

data class BirthdayDraft(val date: String = "", val error: String? = null)

/** A change waiting for her to confirm. Nothing is saved until then. */
sealed interface PregnancyAsk {
    data class Dates(val info: PregnancyInfo) : PregnancyAsk
    data object End : PregnancyAsk
    data object Mistake : PregnancyAsk
    data object ReturnToUsual : PregnancyAsk
    data object ClearExercise : PregnancyAsk
}

/** BIRTHDAY_NOT_SAVED isn't about a pregnancy or protection, so it never mentions protection. */
enum class PregnancyNotice { NOT_SAVED, REFUSED, RETURN_BLOCKED, RESET, BIRTHDAY_NOT_SAVED }

sealed interface DateCheck {
    data class Ok(val info: PregnancyInfo) : DateCheck
    data class Wrong(val message: String) : DateCheck
}

private val TYPED_DATE = Regex("""(\d{1,2})[./ -](\d{1,2})[./ -](\d{4})|(\d{2})(\d{2})(\d{4})""")

/** Day, month, year: "9.3.2027", "09/03/2027" or "09032027". Null if it isn't a real date. */
fun parseDate(text: String): LocalDate? {
    val parts = TYPED_DATE.matchEntire(text.trim())?.groupValues?.drop(1)?.filter { it.isNotEmpty() } ?: return null
    val (day, month, year) = parts.map { it.toInt() }
    return try {
        LocalDate.of(year, month, day)
    } catch (e: DateTimeException) {
        null
    }
}

/** A typed profile birthday, or null if it isn't a real one. Every screen that asks for a birthday uses this. */
fun birthdayFrom(text: String, today: LocalDate): LocalDate? =
    parseDate(text)?.takeIf { it <= today && it >= today.minusYears(OLDEST_YEARS) }

fun checkDates(draft: DateDraft, today: LocalDate): DateCheck {
    val date = parseDate(draft.date) ?: return DateCheck.Wrong(PregnancyCopy.NOT_A_DATE)
    if (draft.scan) return if (isValidDue(date, today)) DateCheck.Ok(PregnancyInfo(date, fromScan = true)) else DateCheck.Wrong(PregnancyCopy.DUE_RANGE)
    if (date > today) return DateCheck.Wrong(PregnancyCopy.PERIOD_FUTURE)
    val length = draft.length.trim().toIntOrNull()?.takeIf { it in USUAL_LENGTHS } ?: return DateCheck.Wrong(PregnancyCopy.LENGTH_RANGE)
    val due = dueFromLmp(date, length)
    return if (isValidDue(due, today)) DateCheck.Ok(PregnancyInfo(due, fromScan = false)) else DateCheck.Wrong(PregnancyCopy.PERIOD_RANGE)
}

private val USUAL_LENGTHS = 21..35
private const val OLDEST_YEARS = 120L
private const val RETRY_MS = 5_000L

/**
 * The pregnancy page. Every change waits in [ask] for her to confirm it, except withdrawing the exercise confirmation,
 * which only pauses training. Nothing here is logged, and nothing goes into saved state. [pause] is the wait before
 * reading again after a failure.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PregnancyViewModel(
    private val deps: PregnancyDeps,
    scope: CoroutineScope? = null,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val birthdaySaved = MutableStateFlow(0)

    private enum class Clearing { NO, SAVING, SAVED }

    /**
     * Hides the week from when she confirms an end or removal, until a read from after the save replaces the old one,
     * or saving fails.
     */
    private val clearing = MutableStateFlow(Clearing.NO)

    /** The latest read. Set before [clearing] is checked, so whichever of the read and the save is last stops the hiding. */
    @Volatile private var readRecorded = true

    private val read: Flow<PregnancyUi> = combine(deps.today, birthdaySaved) { today, _ -> today }
        .flatMapLatest { today ->
            flow { emitAll(deps.settings()) }.map { s ->
                PregnancyUi(PageStatus.READY, s.pregnancyRecorded, weekLine(s.pregnancy, today), s.care.careMode, s.care.exerciseCleared, s.paused, deps.ageCheck())
            }
        }
        .onStart { clearing.compareAndSet(Clearing.SAVED, Clearing.NO) } // everything read from here is from after the save
        .onEach {
            readRecorded = it.recorded
            if (!it.recorded) clearing.compareAndSet(Clearing.SAVED, Clearing.NO)
        }
        .retryWhen { _, _ -> // including the database library failing to load
            emit(PregnancyUi(PageStatus.UNREADABLE))
            pause(RETRY_MS)
            true
        }

    /** Starts again at LOADING each time it's shown, so an old week never shows first. */
    val state: StateFlow<PregnancyUi> = combine(read, clearing) { ui, hide -> if (hide == Clearing.NO) ui else ui.copy(week = null, clearing = true) }
        .stateIn(this.scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), PregnancyUi())

    private val _draft = MutableStateFlow(DateDraft())
    val draft: StateFlow<DateDraft> = _draft
    private val _birthday = MutableStateFlow(BirthdayDraft())
    val birthday: StateFlow<BirthdayDraft> = _birthday
    private val _ask = MutableStateFlow<PregnancyAsk?>(null)
    val ask: StateFlow<PregnancyAsk?> = _ask
    private val _notice = MutableStateFlow<PregnancyNotice?>(null)
    val notice: StateFlow<PregnancyNotice?> = _notice

    private val _offerUpdate = MutableStateFlow(false)
    /**
     * After she ends a pregnancy whose week her partner may still see: one quiet offer to send them an update. It's
     * easy to ignore, and it never comes back once she taps "Not now". Opening the update doesn't remove it: it stays
     * until the week no longer shows (owner's decision, 2 Dec), checked by [recheckOffer]. Memory only.
     */
    val offerUpdate: StateFlow<Boolean> = _offerUpdate

    fun dismissOffer() { _offerUpdate.value = false }

    /** When the page shows again: the offer goes once nothing she sent can still show the week. A failed read keeps it. */
    fun recheckOffer() {
        if (!_offerUpdate.value) return
        scope.launch {
            val stillShows = runCatching { deps.weekShared() }.getOrDefault(true)
            if (!stillShows) _offerUpdate.value = false
        }
    }

    fun edit(change: (DateDraft) -> DateDraft) = _draft.update { change(it).copy(error = null) }

    fun reviewDates() = act {
        if (deps.ageCheck() != AgeCheck.ADULT) return@act PregnancyNotice.REFUSED
        when (val check = checkDates(_draft.value, deps.today.first())) {
            is DateCheck.Ok -> _ask.value = PregnancyAsk.Dates(check.info)
            is DateCheck.Wrong -> _draft.update { it.copy(error = check.message) }
        }
        null
    }

    fun askEnd() { _ask.value = PregnancyAsk.End }

    fun askMistake() { _ask.value = PregnancyAsk.Mistake }

    /** Refused while a pregnancy is recorded. The repository checks again when she confirms. */
    fun askReturn() {
        if (state.value.recorded) _notice.value = PregnancyNotice.RETURN_BLOCKED else _ask.value = PregnancyAsk.ReturnToUsual
    }

    fun setExercise(on: Boolean) {
        if (on) _ask.value = PregnancyAsk.ClearExercise else act { deps.setExerciseCleared(false); null }
    }

    fun cancel() { _ask.value = null }

    fun dismissNotice() { _notice.value = null }

    /** Only [shown], the confirmation on screen, can be confirmed, and only once. */
    fun confirm(shown: PregnancyAsk) {
        if (!_ask.compareAndSet(shown, null)) return
        when (shown) {
            is PregnancyAsk.Dates -> act { saveDates(shown.info) }
            PregnancyAsk.End -> clear {
                // Read first: ending clears the week from what she sent, in the same transaction.
                val offer = runCatching { deps.weekShared() }.getOrDefault(false)
                deps.end()
                if (offer) _offerUpdate.value = true
            }
            PregnancyAsk.Mistake -> clear { deps.removeMistaken() }
            PregnancyAsk.ReturnToUsual -> act(refused = PregnancyNotice.RETURN_BLOCKED) { deps.returnToUsual(); null }
            PregnancyAsk.ClearExercise -> act { deps.setExerciseCleared(true); null }
        }
    }

    private suspend fun saveDates(info: PregnancyInfo): PregnancyNotice? {
        val old = deps.settings().first()
        deps.start(info)
        _draft.value = DateDraft()
        val same = samePregnancy(old.pregnancyRecorded, old.pregnancy?.due?.toEpochDay(), info.due.toEpochDay())
        // With nothing recorded or confirmed before, there was nothing to reset.
        return PregnancyNotice.RESET.takeIf { !same && (old.pregnancyRecorded || old.care.exerciseCleared) }
    }

    private fun clear(change: suspend () -> Unit) {
        clearing.value = Clearing.SAVING
        act {
            var after = Clearing.NO
            try {
                change()
                after = Clearing.SAVED
                _draft.value = DateDraft() // a date typed before the end or removal doesn't stay in the form
            } finally {
                clearing.value = after
                if (!readRecorded) clearing.value = Clearing.NO
            }
            null
        }
    }

    fun editBirthday(text: String) { _birthday.value = BirthdayDraft(text) }

    fun saveBirthday() = act(PregnancyNotice.BIRTHDAY_NOT_SAVED, PregnancyNotice.BIRTHDAY_NOT_SAVED) {
        val today = deps.today.first()
        val date = birthdayFrom(_birthday.value.date, today)
        if (date == null) {
            _birthday.update { it.copy(error = PregnancyCopy.NOT_A_BIRTHDAY) }
        } else {
            deps.saveBirthday(date)
            _birthday.value = BirthdayDraft()
            birthdaySaved.update { it + 1 }
        }
        null
    }

    /** Runs [change] and shows its notice, or a fixed one if it's refused or fails. Finishes even if the page closes. */
    private fun act(
        refused: PregnancyNotice = PregnancyNotice.REFUSED,
        failed: PregnancyNotice = PregnancyNotice.NOT_SAVED,
        change: suspend () -> PregnancyNotice?,
    ) {
        scope.launch {
            withContext(NonCancellable) {
                val notice = when (val result = trySaving(change)) {
                    is SaveResult.Saved -> result.value
                    SaveResult.Refused -> refused
                    SaveResult.Failed -> failed
                }
                if (notice != null) _notice.value = notice
            }
        }
    }
}

sealed interface SaveResult<out T> {
    data class Saved<T>(val value: T) : SaveResult<T>
    data object Refused : SaveResult<Nothing>
    data object Failed : SaveResult<Nothing>
}

/** Never logs the error, not even its class name: that could show that protection or a pregnancy is recorded. */
suspend fun <T> trySaving(change: suspend () -> T): SaveResult<T> = try {
    SaveResult.Saved(change())
} catch (e: CancellationException) {
    throw e
} catch (e: IllegalArgumentException) {
    SaveResult.Refused
} catch (e: Exception) {
    SaveResult.Failed
} catch (e: LinkageError) { // the database library didn't load
    SaveResult.Failed
}
