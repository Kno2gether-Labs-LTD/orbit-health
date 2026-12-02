package dev.avijit.orbithealth.ui.cycle

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.Confidence
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.CycleRepository
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.CycleView
import dev.avijit.orbithealth.cycle.DayRange
import dev.avijit.orbithealth.cycle.FertileBasis
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.GpPrompt
import dev.avijit.orbithealth.cycle.OvulationTest
import dev.avijit.orbithealth.cycle.Symptom
import dev.avijit.orbithealth.ring.Sex
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fixed text for the cycle screens. Estimates say "may" or "likely". Never "safe", "infertile", "normal", "abnormal" or
 * "ovulation confirmed", and nothing here mentions the coach.
 */
object CycleCopy {
    const val TITLE = "Cycle"

    /** The whole period reminder, on the lock screen and off it. */
    const val REMINDER_TEXT = "You have an Orbit reminder"

    /** The spec's exact text (preview only). */
    const val PREVIEW_DATA = "Your entries are kept on this phone. This preview can't delete everything at once, but you can " +
        "clear days one by one."

    const val LEARNING = "Still learning your cycle"
    const val LEARNING_BODY = "Log the days you bleed. Once Orbit knows when your last period started, and has 2 cycle " +
        "lengths or the usual length you gave in setup, it can estimate when your next period may start."
    const val EARLY_BODY = "Early estimate, from the usual cycle length you gave. It gets better as you log your periods."
    const val ESTIMATE_BODY = "Estimated from your logged periods."
    const val LATE = "Your period is later than expected"
    const val LATE_BODY = "There's no new estimate until you log your next period."
    const val TEST_BODY = "From your positive ovulation test. Ovulation tests can be wrong."
    const val NOT_CONTRACEPTION = "These are estimates and can be wrong. Never use them as contraception."
    const val PREGNANCY = "Cycle estimates are paused while a pregnancy is recorded"
    const val PREGNANCY_BODY = "You can change this on the pregnancy page. You can still log days. They show in the calendar " +
        "exactly as you log them."
    /** R116: a pregnancy is recorded and tracking isn't set up, so there's no calendar and nothing to log in yet. */
    const val PREGNANCY_BEFORE_SETUP = "Cycle estimates stay off while a pregnancy is recorded"
    const val PREGNANCY_BEFORE_SETUP_BODY = "You can change this on the pregnancy page. To log days, set up cycle tracking below."
    const val PAUSED = "Cycle estimates are paused"
    const val PAUSED_BODY = "Bleeding straight after a pregnancy may not be a period. When your periods come back, tap Resume " +
        "and pick the first day of your first period."
    /** R107: says how estimates come back. "Protection" alone can read as contraception on this screen. */
    const val CARE = "Cycle estimates stay off until you choose Return to usual plans."
    const val LOG_ANYWAY = "You can still log days. They show in the calendar exactly as you log them."
    const val UNREADABLE = "Your cycle can't be read right now. Nothing has changed."

    const val PREGNANCY_TEST = "You could take a pregnancy test."

    const val CHECK_DATES = "Some of your dates don't fit together, so some estimates are hidden for now. Check your logged " +
        "days and the period date you gave in setup."
    const val DATES_RIGHT = "If these dates are right, talk to your GP."
    const val SEE_DAYS = "Check your logged days"
    const val SEE_SETUP = "Check your setup date"

    const val GP_HIDE = "Hide this for 30 days"
    private const val SOONER = "Ask sooner if you have a known condition or any concern."
    val GP: Map<GpPrompt, String> = mapOf(
        GpPrompt.SHORT_CYCLE to "Your log shows at least one cycle shorter than 21 days. It's worth talking to your GP about it.",
        GpPrompt.LONG_CYCLE to "Your log shows a long time between periods. $DATES_RIGHT",
        GpPrompt.LONG_PERIOD to "Your log shows a period that lasted more than 7 days. It's worth talking to your GP about it.",
        // It also fires for bleeds that start too close together.
        GpPrompt.BLEEDING_BETWEEN to "Your log shows bleeding between periods, or bleeds that started close together. It's worth " +
            "talking to your GP about it.",
        GpPrompt.IRREGULAR_TRYING to "Your cycle lengths vary quite a lot. As you're trying for a baby, it's worth talking to " +
            "your GP. $SOONER",
        GpPrompt.TRYING_12_MONTHS to "You've been trying for a baby for 12 months. It's worth talking to your GP. $SOONER",
    )

    const val USUAL = "What you usually notice before a period"
    const val PREPARING = "Preparing for pregnancy"
    const val LENGTHS = "Your recent cycle lengths"

    const val REMINDER = "Remind me before my period"
    /** R114 (d): it can come when quiet hours end, not only at 9am (R111). */
    const val REMINDER_INFO = "2 days before your period may start, at 9am, or when your quiet hours end. The notification " +
        "only says \"$REMINDER_TEXT\", and it opens Orbit behind your app lock if you use one."
    const val PREGNANCY_PAGE = "Pregnancy and support"
    const val OPEN_PREGNANCY = "Open the pregnancy page"
    /** Added to the Resume dialog while protection is on (R107). */
    const val RESUME_PROTECTED = "Estimates will stay off until you choose Return to usual plans on the pregnancy page."
    /** Later than expected, for adults (R110). */
    const val LATE_TEST = "You could take a pregnancy test. An early test can be negative, so if your period still doesn't " +
        "come, test again or talk to your GP."
    /** Later than expected, under 18 or age unknown (R110). */
    const val LATE_YOUNG = "If your period is late and you're worried, talk to your GP, a school nurse or a trusted adult."
    const val LOG_ANOTHER = "Log another day"
    const val LOG_ANOTHER_DATE = "The day to log"
    const val OPEN_DAY = "Open this day"
    const val CLEAR_CONFIRM = "Clear everything logged for this day? This can't be undone."
    const val CLEAR_YES = "Yes, clear this day"
    const val KEEP_DAY = "Keep it"
    const val EDIT_SETUP = "Change your setup"

    const val RESUME = "Resume estimates"
    const val RESUME_TITLE = "First day of your first period"
    const val RESUME_BODY = "Pick the first day of your first period since the pregnancy. Bleeding straight after a pregnancy " +
        "may not be a period, so only pick a day you're sure was a period."
    const val RESUME_CHANGE = "Change the first day of your first period since the pregnancy"
    const val RESUME_SAVE = "Save and resume"
    fun resumeRange(from: LocalDate?) =
        if (from == null) "Pick a day up to today." else "Pick a day from ${DAY.format(from)} up to today."

    const val NOT_A_DATE = "Enter a real date as day, month and year, like 31.01.2026."
    const val NO_FUTURE = "That date is in the future. Pick today or an earlier day."
    const val LENGTH_RANGE = "Enter a cycle length from 21 to 35 days, or leave it empty."
    const val TEMPERATURE_RANGE = "Enter a temperature from 34.0 to 42.0 °C, or leave it empty."
    const val NOTE_LIMIT = "Notes can be up to 500 characters."
    const val NOT_SAVED = "That didn't save. Please try again."
    const val REFUSED = "That can't be saved. Nothing has changed. Check the dates and try again."

    // Setup
    const val SETUP_TITLE = "Set up cycle tracking"
    const val GOAL = "What would you like to do?"
    const val GOAL_TRACK = "Track my cycle"
    const val GOAL_TRYING = "Prepare for pregnancy and try for a baby"
    const val LAST_START = "First day of your last period (optional)"
    // R114 (f): instead of the date field, once a pregnancy has ended. Each names only a button there is in its state:
    // Resume shows above the form while paused, and the change button shows in the form itself.
    const val LOCKED_RESUME = "Since a pregnancy ended, the first day of your first period is set on this screen, with \"$RESUME\"."
    const val LOCKED_CHANGE = "Since a pregnancy ended, the first day of your first period is set with \"$RESUME_CHANGE\" below."
    const val LOCKED_RECORDED = "Since a pregnancy ended, the first day of your first period is set on this screen. It can't be " +
        "set while a pregnancy is recorded."
    fun lastStartLocked(s: CycleSettings) = when {
        s.pregnancyRecorded -> LOCKED_RECORDED
        s.paused -> LOCKED_RESUME
        else -> LOCKED_CHANGE
    }
    const val LENGTH = "Your usual cycle length in days, 21 to 35 (optional)"
    const val CHANGES = "Anything that can change your cycle?"
    const val CHANGES_INFO = "With any answer except \"None of these\", Orbit doesn't estimate fertile days. The calendar " +
        "and period estimates still work."
    const val ADULT_ONLY = "Trying for a baby and fertile estimates are for ages 18 and over. Period tracking works at any age."
    const val NEEDS_BIRTHDAY = "Trying for a baby and fertile estimates are for ages 18 and over, so Orbit needs your birthday " +
        "for them. ${PregnancyCopy.PROFILE_BIRTHDAY} Period tracking works without one."
    const val SAVE_SETUP = "Save"

    // Log
    const val LOG_TODAY = "Log today"
    const val QUICK = "Bleeding today"
    const val FLOW = "Bleeding"
    const val NO_FLOW = "None"
    const val SYMPTOMS = "Anything you noticed"
    const val BETWEEN = "Bleeding between periods"
    const val TEST = "Ovulation test"
    const val NO_TEST = "Not done"
    const val TEMPERATURE = "Temperature in °C (optional)"
    const val NOTE = "Note (optional, up to 500 characters)"
    const val SAVE_DAY = "Save this day"
    const val CLEAR_DAY = "Clear this day"
    const val CANCEL = "Cancel"

    // Calendar
    const val LEGEND = "Key"
    const val PREVIOUS = "Previous month"
    const val NEXT = "Next month"
    const val LOGGED_TITLE = "Your logged days"
    const val NOTHING_LOGGED = "Nothing logged yet."

    // Today
    const val SUGGEST_TITLE = "Track your cycle?"
    const val SUGGEST_BODY = "Log your periods and see when the next one may start. Your entries are kept on this phone."
    const val SUGGEST_OPEN = "Set it up"
    const val SUGGEST_LATER = "Not now"
    /** The local coach's only cycle line. It never changes a workout or says how she feels. */
    const val TODAY_LINE = "Period may start in the next few days: plan an easier day if you want one."


    val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)
    val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK)

    fun flowName(f: Bleeding): String = when (f) {
        Bleeding.SPOTTING -> "Spotting"
        Bleeding.LIGHT -> "Light"
        Bleeding.MEDIUM -> "Medium"
        Bleeding.HEAVY -> "Heavy"
    }

    fun symptomName(s: Symptom): String = when (s) {
        Symptom.CRAMPS -> "Cramps"
        Symptom.HEADACHE -> "Headache"
        Symptom.BLOATING -> "Bloating"
        Symptom.TENDER_BREASTS -> "Tender breasts"
        Symptom.ACNE -> "Spots or acne"
        Symptom.TIRED -> "Tired"
        Symptom.LOW_MOOD -> "Low mood"
        Symptom.IRRITABLE -> "Irritable"
        Symptom.BACK_PAIN -> "Back pain"
    }

    fun testName(t: OvulationTest): String = when (t) {
        OvulationTest.NEGATIVE -> "Negative"
        OvulationTest.POSITIVE -> "Positive"
    }

    /** "3–8 Dec", "28 Dec–3 Jan", or "3 Dec" for one day. */
    fun range(r: DayRange): String {
        val short = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
        return when {
            r.from == r.to -> short.format(r.from)
            r.from.month == r.to.month && r.from.year == r.to.year -> "${r.from.dayOfMonth}–${short.format(r.to)}"
            else -> "${short.format(r.from)}–${short.format(r.to)}"
        }
    }
}

/** What the screen leads with, in order of priority. */
enum class HeadlineKind { PREGNANCY, PAUSED, CARE, LATE, TEST, LEARNING, EARLY, ESTIMATE }

data class Headline(val kind: HeadlineKind, val text: String, val body: String)

/** Estimates are hidden while a pregnancy is recorded, while paused after one, and during protection (or if unknown). */
fun estimatesOff(s: CycleSettings): Boolean = s.pregnancyRecorded || s.paused || s.care.careMode

/** The large sentence at the top of the cycle screen. */
fun cycleHeadline(s: CycleSettings, v: CycleView): Headline {
    val fertile = v.fertile
    val next = v.nextPeriod
    return when {
    s.pregnancyRecorded && !s.enabled ->
        Headline(HeadlineKind.PREGNANCY, CycleCopy.PREGNANCY_BEFORE_SETUP, CycleCopy.PREGNANCY_BEFORE_SETUP_BODY)
    s.pregnancyRecorded -> Headline(HeadlineKind.PREGNANCY, CycleCopy.PREGNANCY, CycleCopy.PREGNANCY_BODY)
    s.paused -> Headline(HeadlineKind.PAUSED, CycleCopy.PAUSED, CycleCopy.PAUSED_BODY)
    s.care.careMode -> Headline(HeadlineKind.CARE, CycleCopy.CARE, CycleCopy.LOG_ANYWAY)
    v.late -> Headline(HeadlineKind.LATE, CycleCopy.LATE, CycleCopy.LATE_BODY)
    fertile != null && v.fertileBasis == FertileBasis.TEST ->
        Headline(HeadlineKind.TEST, "Good days to try: ${CycleCopy.range(fertile)}", CycleCopy.TEST_BODY)
    next == null || v.confidence == Confidence.LEARNING -> Headline(HeadlineKind.LEARNING, CycleCopy.LEARNING, CycleCopy.LEARNING_BODY)
    v.confidence == Confidence.EARLY ->
        Headline(HeadlineKind.EARLY, "Early estimate: your period may start ${CycleCopy.range(next)}", CycleCopy.EARLY_BODY)
    else -> Headline(HeadlineKind.ESTIMATE, "Your period may start ${CycleCopy.range(next)}", CycleCopy.ESTIMATE_BODY)
    }
}

/** Under the headline: the period range when the headline is about something else, and the fertile range by dates. */
fun cycleDetailLines(s: CycleSettings, v: CycleView): List<String> {
    if (estimatesOff(s)) return emptyList()
    val head = cycleHeadline(s, v).kind
    val fertile = v.fertile
    val next = v.nextPeriod
    return buildList {
        if (head == HeadlineKind.TEST && next != null) add("Your period may start ${CycleCopy.range(next)}")
        if (head == HeadlineKind.LATE && fertile != null && v.fertileBasis == FertileBasis.TEST) {
            add("Good days to try: ${CycleCopy.range(fertile)}")
            add(CycleCopy.TEST_BODY)
        }
        if (fertile != null && v.fertileBasis == FertileBasis.DATES) add("Likely fertile days: ${CycleCopy.range(fertile)}")
        if (fertile != null) add(CycleCopy.NOT_CONTRACEPTION)
    }
}

/**
 * In TRYING (adults only), a pregnancy test is suggested when she's past cycle day 35. Later than expected, adults get
 * [CycleCopy.LATE_TEST] (it starts with the same suggestion), and anyone under 18 or of unknown age gets
 * [CycleCopy.LATE_YOUNG] (R110). Never while estimates are off.
 */
fun pregnancyTestLine(s: CycleSettings, v: CycleView, age: AgeCheck): String? {
    if (estimatesOff(s)) return null
    val adult = age == AgeCheck.ADULT
    return when {
        v.late -> if (adult) CycleCopy.LATE_TEST else CycleCopy.LATE_YOUNG
        adult && s.goal == CycleGoal.TRYING && (v.cycleDay ?: 0) > TEST_AFTER_DAY -> CycleCopy.PREGNANCY_TEST
        else -> null
    }
}

private const val TEST_AFTER_DAY = 35

/** Only shown with estimates: it's about why some are missing. */
fun showCheckDates(s: CycleSettings, v: CycleView): Boolean = !estimatesOff(s) && v.checkDates

/** Ranges the calendar marks as estimates, only when the screen shows estimates. [tryDays]: [fertile] is from a test. */
data class CalendarMarks(val nextPeriod: DayRange?, val fertile: DayRange?, val tryDays: Boolean = false)

fun calendarMarks(s: CycleSettings, v: CycleView): CalendarMarks =
    if (estimatesOff(s)) CalendarMarks(null, null) else CalendarMarks(v.nextPeriod, v.fertile, v.fertileBasis == FertileBasis.TEST)

/** What a Today card shows. Both are null whenever anything is unknown. */
data class CycleToday(val suggest: Boolean = false, val line: String? = null)

/**
 * The one-time Today suggestion: only for a profile that says female, before she turns tracking on or dismisses it,
 * and never during protection (or while it isn't known).
 */
fun showSuggestion(sex: Sex?, s: CycleSettings, care: CareState?): Boolean =
    sex == Sex.FEMALE && !s.enabled && !s.suggestionDismissed && care != null && !care.careMode && !estimatesOff(s)

/**
 * The local coach's Today line, from 3 days before the estimated range until its end. It's only text: it never changes
 * a plan or a workout.
 */
fun todayLine(s: CycleSettings, v: CycleView, care: CareState?, today: LocalDate): String? {
    if (!s.enabled || care == null || care.careMode || estimatesOff(s) || v.late) return null
    val next = v.nextPeriod ?: return null
    return CycleCopy.TODAY_LINE.takeIf { today >= next.from.minusDays(TODAY_LINE_DAYS) && today <= next.to }
}

private const val TODAY_LINE_DAYS = 3L

/** The estimate marks the key lists: only those that can show. */
fun legendMarks(s: CycleSettings, age: AgeCheck): List<EstimateMark> = when {
    estimatesOff(s) -> emptyList()
    s.fertileEstimates && age == AgeCheck.ADULT -> EstimateMark.entries
    else -> listOf(EstimateMark.PERIOD)
}

/** While a pregnancy is recorded: the urgent groups whose signs mention bleeding, picked from [Guidance.urgent], never copied. */
val pregnancyBleeding: List<dev.avijit.orbithealth.cycle.UrgentGroup> =
    dev.avijit.orbithealth.cycle.Guidance.urgent.filter { g -> g.signs.any { "bleeding" in it.lowercase() } }

/** Whether the period reminder may be armed. Off unless protection is known to be off. */
fun reminderOn(s: CycleSettings, care: CareState): Boolean = s.enabled && s.periodReminder && !care.careMode && !estimatesOff(s)

/** Today's cards, worked out again when anything changes. Any failure hides them. */
fun cycleToday(
    sex: Flow<Sex?>,
    settings: suspend () -> Flow<CycleSettings>,
    view: suspend () -> Flow<CycleView>,
    care: Flow<CareState?>,
    today: Flow<LocalDate>,
): Flow<CycleToday> = flow {
    emitAll(combine(sex, settings(), view(), care, today) { x, s, v, c, d -> CycleToday(showSuggestion(x, s, c), todayLine(s, v, c, d)) })
}.catch { emit(CycleToday()) }

// ---- the view model ----

/** What the cycle screen reads and changes. [CycleDeps.of] opens the database, so never on the main thread. */
class CycleDeps(
    val settings: suspend () -> Flow<CycleSettings>,
    val view: suspend () -> Flow<CycleView>,
    val prompts: suspend () -> Flow<Set<GpPrompt>>,
    val days: suspend () -> Flow<List<CycleDay>>,
    val ageCheck: suspend () -> AgeCheck,
    /** Today's date, again whenever it changes (midnight or a time-zone change). */
    val today: Flow<LocalDate>,
    val update: suspend ((CycleSettings) -> CycleSettings) -> Unit,
    val saveDay: suspend (CycleDay) -> Unit,
    val clearDay: suspend (LocalDate) -> Unit,
    /** Uses the repository's own clock, the same one [prompts] uses. */
    val dismissPrompt: suspend (GpPrompt) -> Unit,
    val resume: suspend (LocalDate) -> Boolean,
    val saveBirthday: suspend (LocalDate) -> Unit,
) {
    companion object {
        fun of(today: Flow<LocalDate>, saveBirthday: suspend (LocalDate) -> Unit, cycle: suspend () -> CycleRepository) = CycleDeps(
            settings = { cycle().settings }, view = { cycle().view() }, prompts = { cycle().prompts() },
            days = { cycle().days(LocalDate.EPOCH) }, ageCheck = { cycle().ageCheck() }, today = today,
            update = { cycle().update(it) }, saveDay = { cycle().saveDay(it) }, clearDay = { cycle().clearDay(it) },
            dismissPrompt = { cycle().dismissPrompt(it) }, resume = { cycle().resumeEstimates(it) }, saveBirthday = saveBirthday,
        )
    }
}

data class CycleUi(
    val status: PageStatus = PageStatus.LOADING,
    val settings: CycleSettings? = null,
    val view: CycleView? = null,
    val prompts: Set<GpPrompt> = emptySet(),
    val days: Map<LocalDate, CycleDay> = emptyMap(),
    val today: LocalDate? = null,
    val age: AgeCheck = AgeCheck.UNKNOWN,
)

/** Setup answers. Only "None of these" allows fertile estimates. */
enum class CycleChange(val label: String) {
    HORMONAL("Hormonal contraception"),
    PREGNANT("Pregnant or recently pregnant"),
    BREASTFEEDING("Breastfeeding"),
    CONDITION("Perimenopause or a condition affecting cycles"),
    NOT_SURE("Not sure"),
    NONE("None of these"),
}

/** What she's typing in setup. Only in memory. */
data class SetupDraft(
    val goal: CycleGoal = CycleGoal.TRACK,
    val lastStart: String = "",
    val length: String = "",
    val change: CycleChange? = null,
    val error: String? = null,
)

/** One day's log while she edits it. [exists] is whether anything is saved for that day. */
data class LogDraft(
    val date: LocalDate,
    val flow: Bleeding? = null,
    val symptoms: Set<Symptom> = emptySet(),
    val between: Boolean = false,
    val test: OvulationTest? = null,
    val temperature: String = "",
    val note: String = "",
    val exists: Boolean = false,
    val error: String? = null,
    /** "Clear this day" was tapped, and it's asking whether she's sure. */
    val confirmClear: Boolean = false,
)

data class ResumeDraft(val date: String = "", val error: String? = null)

/** "Log another day": the date she's typing. */
data class DayPick(val date: String = "", val error: String? = null)

enum class CycleNotice { NOT_SAVED, REFUSED }

private const val MAX_NOTE = 500
private val TEMPERATURES = 34.0..42.0
private val USUAL_LENGTHS = 21..35
private const val RETRY_MS = 5_000L
private val TYPED_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.UK)

/** The cycle screen. Nothing here is logged or put in saved state. [pause] is the wait before reading again after a failure. */
@OptIn(ExperimentalCoroutinesApi::class)
class CycleViewModel(
    private val deps: CycleDeps,
    scope: CoroutineScope? = null,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val birthdaySaved = MutableStateFlow(0)

    private val read: Flow<CycleUi> = combine(deps.today, birthdaySaved) { today, _ -> today }
        .flatMapLatest { today ->
            flow {
                emitAll(
                    combine(deps.settings(), deps.view(), deps.prompts(), deps.days()) { s, v, p, d ->
                        CycleUi(PageStatus.READY, s, v, p, d.associateBy { it.date }, today, deps.ageCheck())
                    },
                )
            }
        }
        .retryWhen { _, _ -> // including the database library failing to load
            emit(CycleUi(PageStatus.UNREADABLE))
            pause(RETRY_MS)
            true
        }

    /** Starts again at LOADING each time it's shown. */
    val state: StateFlow<CycleUi> = read.stateIn(this.scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), CycleUi())

    private val _setup = MutableStateFlow<SetupDraft?>(null)
    val setup: StateFlow<SetupDraft?> = _setup
    private val _log = MutableStateFlow<LogDraft?>(null)
    val log: StateFlow<LogDraft?> = _log
    private val _resume = MutableStateFlow<ResumeDraft?>(null)
    val resume: StateFlow<ResumeDraft?> = _resume
    private val _birthday = MutableStateFlow(BirthdayDraft())
    val birthday: StateFlow<BirthdayDraft> = _birthday
    private val _notice = MutableStateFlow<CycleNotice?>(null)
    val notice: StateFlow<CycleNotice?> = _notice
    private val _loggedDays = MutableStateFlow(false)
    val loggedDays: StateFlow<Boolean> = _loggedDays

    fun dismissNotice() { _notice.value = null }

    // ---- setup ----

    fun openSetup() {
        val s = state.value.settings ?: return
        _setup.value = SetupDraft(
            goal = s.goal,
            lastStart = s.declaredLastStart?.takeIf { s.ignoreBefore == null }?.let(TYPED_FORMAT::format).orEmpty(),
            length = s.usualLength?.toString().orEmpty(),
            change = if (s.enabled && s.fertileEstimates) CycleChange.NONE else null,
        )
    }

    /** Before tracking is turned on, setup shows straight away, from an empty draft. */
    fun editSetup(change: (SetupDraft) -> SetupDraft) = _setup.update { change(it ?: SetupDraft()).copy(error = null) }

    fun closeSetup() { _setup.value = null }

    /**
     * Saves setup and turns tracking on. Fertile estimates only with "None of these" and an adult birthday. It never
     * changes the coach permission, protection or a pregnancy.
     */
    fun saveSetup() = act {
        val draft = _setup.value ?: SetupDraft()
        val today = deps.today.first()
        val adult = deps.ageCheck() == AgeCheck.ADULT
        fun wrong(message: String): CycleNotice? { _setup.update { (it ?: draft).copy(error = message) }; return null }
        if (draft.goal == CycleGoal.TRYING && !adult) return@act wrong(CycleCopy.ADULT_ONLY)
        val last = if (draft.lastStart.isBlank()) null else parseDate(draft.lastStart) ?: return@act wrong(CycleCopy.NOT_A_DATE)
        if (last != null && last > today) return@act wrong(CycleCopy.NO_FUTURE)
        val length = if (draft.length.isBlank()) null else draft.length.trim().toIntOrNull()?.takeIf { it in USUAL_LENGTHS }
            ?: return@act wrong(CycleCopy.LENGTH_RANGE)
        val fertile = adult && draft.change == CycleChange.NONE
        deps.update { old ->
            old.copy(
                enabled = true,
                goal = draft.goal,
                tryingSince = when {
                    draft.goal != CycleGoal.TRYING -> null
                    old.goal == CycleGoal.TRYING && old.tryingSince != null -> old.tryingSince
                    else -> today
                },
                usualLength = length,
                // After a pregnancy, the first day back is set only by Resume.
                declaredLastStart = if (old.ignoreBefore == null) last else old.declaredLastStart,
                fertileEstimates = fertile,
            )
        }
        _setup.value = null
        null
    }

    fun setReminder(on: Boolean) = act { deps.update { it.copy(periodReminder = on) }; null }

    // ---- logging ----

    /** Future days can't be opened. */
    fun openLog(date: LocalDate) {
        val today = state.value.today ?: return
        if (date > today) return
        val day = state.value.days[date]
        _log.value = if (day == null) LogDraft(date) else LogDraft(
            date, day.flow, day.symptoms, day.bleedingBetween, day.test,
            day.temperatureC?.let { String.format(Locale.UK, "%.2f", it).trimEnd('0').trimEnd('.') }.orEmpty(),
            day.note.orEmpty(), exists = true,
        )
    }

    fun editLog(change: (LogDraft) -> LogDraft) = _log.update { it?.let(change)?.let { d -> d.copy(note = d.note.take(MAX_NOTE), error = null) } }

    fun closeLog() { _log.value = null }

    fun saveLog() = act {
        val d = _log.value ?: return@act null
        val temperature = if (d.temperature.isBlank()) null else d.temperature.trim().replace(',', '.').toDoubleOrNull()
            ?.takeIf { it in TEMPERATURES }
        if (d.temperature.isNotBlank() && temperature == null) {
            _log.update { it?.copy(error = CycleCopy.TEMPERATURE_RANGE) }
            return@act null
        }
        if (d.note.codePointCount(0, d.note.length) > MAX_NOTE) {
            _log.update { it?.copy(error = CycleCopy.NOTE_LIMIT) }
            return@act null
        }
        deps.saveDay(CycleDay(d.date, d.flow, d.symptoms, d.between, d.test, temperature, d.note.ifBlank { null }))
        _log.value = null
        null
    }

    /** Only after [askClear], so one slip can't lose a day. */
    fun clearLog() = act {
        val d = _log.value?.takeIf { it.confirmClear } ?: return@act null
        deps.clearDay(d.date)
        _log.value = null
        null
    }

    /** One tap for today's bleeding. Keeps anything else already logged today. */
    fun quickLog(flow: Bleeding) = act {
        val today = deps.today.first()
        // Read now, not from the screen, so a save that hasn't reached the screen yet isn't overwritten.
        val day = deps.days().first().firstOrNull { it.date == today } ?: CycleDay(today)
        deps.saveDay(day.copy(flow = flow))
        null
    }

    fun showLoggedDays(show: Boolean) { _loggedDays.value = show }

    private val _pick = MutableStateFlow<DayPick?>(null)
    val pick: StateFlow<DayPick?> = _pick

    fun openPick() { _pick.value = DayPick() }

    fun editPick(text: String) { _pick.value = DayPick(text) }

    fun closePick() { _pick.value = null }

    /** Opens the typed day's log. Future days can't be opened. */
    fun openPicked() {
        val draft = _pick.value ?: return
        val today = state.value.today ?: return
        val date = parseDate(draft.date)
        val problem = when {
            date == null -> CycleCopy.NOT_A_DATE
            date > today -> CycleCopy.NO_FUTURE
            else -> null
        }
        if (problem != null) {
            _pick.value = draft.copy(error = problem)
            return
        }
        _pick.value = null
        openLog(date!!)
    }

    /** "Clear this day" asks first. */
    fun askClear() = _log.update { it?.copy(confirmClear = true) }

    fun keepDay() = _log.update { it?.copy(confirmClear = false) }

    // ---- prompts ----

    fun dismiss(p: GpPrompt) = act { deps.dismissPrompt(p); null }

    // ---- after a pregnancy ----

    fun openResume() { _resume.value = ResumeDraft() }

    fun editResume(text: String) { _resume.value = ResumeDraft(text) }

    fun closeResume() { _resume.value = null }

    /** Any day from the day the pregnancy ended up to today. The repository checks again. */
    fun saveResume() = act {
        val draft = _resume.value ?: return@act null
        val today = deps.today.first()
        val ended = state.value.settings?.pregnancyEndedOn
        val date = parseDate(draft.date)
        val problem = when {
            date == null -> CycleCopy.NOT_A_DATE
            date > today -> CycleCopy.NO_FUTURE
            ended != null && date < ended -> CycleCopy.resumeRange(ended)
            else -> null
        }
        if (problem != null) {
            _resume.update { it?.copy(error = problem) }
            return@act null
        }
        if (!deps.resume(date!!)) return@act CycleNotice.REFUSED
        _resume.value = null
        null
    }

    // ---- birthday ----

    fun editBirthday(text: String) { _birthday.value = BirthdayDraft(text) }

    fun saveBirthday() = act {
        val date = birthdayFrom(_birthday.value.date, deps.today.first())
        if (date == null) {
            _birthday.update { it.copy(error = PregnancyCopy.NOT_A_BIRTHDAY) }
        } else {
            deps.saveBirthday(date)
            _birthday.value = BirthdayDraft()
            birthdaySaved.update { it + 1 }
        }
        null
    }

    /** Runs [change] and shows its notice, or a fixed one if it's refused or fails. Finishes even if the screen closes. */
    private fun act(change: suspend () -> CycleNotice?) {
        scope.launch {
            withContext(NonCancellable) {
                val notice = when (val result = trySaving(change)) {
                    is SaveResult.Saved -> result.value
                    SaveResult.Refused -> CycleNotice.REFUSED
                    SaveResult.Failed -> CycleNotice.NOT_SAVED
                }
                if (notice != null) _notice.value = notice
            }
        }
    }
}
