package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.MealLogRule
import dev.avijit.orbithealth.coach.engine.MissedRule
import dev.avijit.orbithealth.coach.engine.ModeChange
import dev.avijit.orbithealth.coach.engine.ModePolicy
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.canRestartCommander
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.engine.commanderBlockedReason
import dev.avijit.orbithealth.coach.engine.missesThisWeek
import dev.avijit.orbithealth.coach.engine.policyFor
import dev.avijit.orbithealth.coach.platform.CheckInStore
import dev.avijit.orbithealth.coach.platform.InsightLog
import dev.avijit.orbithealth.coach.platform.ModeCard
import dev.avijit.orbithealth.coach.platform.ModeStore
import dev.avijit.orbithealth.coach.platform.modeChanges
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.cycle.MistakeDialog
import dev.avijit.orbithealth.ui.cycle.NoticeDialog
import dev.avijit.orbithealth.ui.cycle.PREVIEW_LIMITS
import dev.avijit.orbithealth.ui.cycle.PageButton
import dev.avijit.orbithealth.ui.cycle.PregnancyCopy
import dev.avijit.orbithealth.ui.cycle.QuietButton
import dev.avijit.orbithealth.ui.cycle.SaveResult
import dev.avijit.orbithealth.ui.cycle.SecureDialog
import dev.avijit.orbithealth.ui.cycle.SecureScreen
import dev.avijit.orbithealth.ui.cycle.trySaving
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.LinkRow
import dev.avijit.orbithealth.ui.design.PillButton
import dev.avijit.orbithealth.ui.design.ScreenHeader
import java.time.Clock
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The copy for modes: the cards, their rules (from the engine's policy table), locks and Today's cards. */
object ModeCopy {
    fun name(m: CoachMode) = when (m) {
        CoachMode.GUIDE -> "Guide"
        CoachMode.PARTNER -> "Partner"
        CoachMode.COMMANDER -> "Commander"
    }

    fun line(m: CoachMode) = when (m) {
        CoachMode.GUIDE -> "Supportive. Log when you like."
        CoachMode.PARTNER -> "Accountable. Log every meal, check in daily."
        CoachMode.COMMANDER -> "Strict. Proof photos, fixed times, make-ups. 3 strikes and we pause."
    }

    /** The card's rules, read off the engine's [policyFor] table. */
    fun rules(p: ModePolicy): List<String> = buildList {
        add(
            when (p.mealLog) {
                MealLogRule.OPTIONAL -> "Logging meals is up to you"
                MealLogRule.EACH_MEAL -> "Log breakfast, lunch and dinner (a photo or a few words)"
                MealLogRule.PHOTO_EACH_MEAL -> "A photo of every main meal"
            },
        )
        if (p.portionProof) add("A photo of the scale when the plan names a portion")
        add(if (p.dailyCheckIn) "A check-in every day" else "A check-in once a week")
        add(
            when (p.missed) {
                MissedRule.REPLAN -> "Missed a session? I re-plan quietly"
                MissedRule.RESCHEDULE_3D -> "Missed a session? It moves within 3 days"
                MissedRule.MAKEUP -> "Missed a session? A make-up next training day (20 min at most)"
            },
        )
        p.windowMin?.let { add(if (it >= 60) "Train within ${it / 60} h of your usual time" else "Train within $it minutes of your usual time") }
        if (p.freeMissesPerWeek != null && p.warnAt != null && p.pauseAt != null) {
            add("${p.freeMissesPerWeek} misses a week are fine; ${p.warnAt} misses and I warn, the ${ordinal(p.pauseAt!!)} pauses")
        }
        if (p.screenTimeRule) add("A daily screen-time target")
    }

    /** Above the private questions, in You › Coach › Mode and in setup. */
    const val ANSWERS_NOTE = "Your answers change what the coach asks of you. Kept on this phone."

    const val LOCK = "Each choice holds for 7 days. Going stricter is always fine; going softer waits until the week is up."
    const val STRICTER_OK = "Stricter is always fine"
    const val UNWELL_STEP = "Not feeling well today? You can step down one level now, and please see a professional if it continues."
    const val NEVER_MISS = "A busy machine, a blurry photo or a day you're unwell never counts against you."

    private fun ordinal(n: Int) = "$n" + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

    private val DATE = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)
    /** "Fri 28 Nov". */
    fun date(d: LocalDate): String = DATE.format(d)

    fun lockedUntil(until: LocalDate) = "Locked until ${date(until)}"

    /** The confirm before any change: "Lock Commander until Fri 28 Nov?". */
    fun confirm(to: CoachMode, until: LocalDate) = "Lock ${name(to)} until ${date(until)}?"
    const val CONFIRM_BODY = "Going stricter is fine any time; going softer waits until then (unless you're unwell)."

    /** [reason] is a full sentence that already says Commander isn't available. */
    fun notEligible(reason: String) = "${reason.removeSuffix(".")}. Partner is the strictest mode for you."

    fun card(c: ModeCard): Pair<String, String> = when (c) {
        ModeCard.Offer -> "Choose how your coach works with you" to "Guide, Partner or Commander: as gentle or as strict as you like."
        is ModeCard.Strike -> "Strike ${c.count} of ${c.of} this week" to "A few misses are fine. Keep going and the week resets on Monday."
        ModeCard.Warning -> "One more miss and I'll pause your plan" to "Let's make today count: one session, three meals."
        is ModeCard.Paused -> "Your plan is paused" to (
            if (c.canRestart) "You can restart Commander now, or carry on with Partner."
            else "Take a breath. Switch to Partner now, or restart Commander" + (c.restartOn?.let { " from ${it.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK)}" } ?: " in 3 days") + "."
            )
    }
}

data class ModeUi(
    val loaded: Boolean = false,
    val state: ModeState? = null,
    val chosen: Boolean = false,
    val eligibility: Eligibility = Eligibility(null, null, false, false),
    val unwellToday: Boolean = false,
    val today: LocalDate = LocalDate.EPOCH,
    val message: String? = null,
    /** A change waiting for "Lock … until …?". */
    val confirm: CoachMode? = null,
    /** [state] with the rules that apply now (see [dev.avijit.orbithealth.coach.platform.rulesFor]). */
    val rules: ModeState? = state,
    /** Whether a pregnancy is recorded (dates or the switch). Null until it's read, or if it can't be. */
    val pregnancyRecorded: Boolean? = null,
) {
    val confirmUntil: LocalDate get() = today.plusDays(dev.avijit.orbithealth.coach.engine.MODE_LOCK_DAYS)
    val commanderBlocked: String? get() = commanderBlockedReason(eligibility)
    val strikes: Int get() = rules?.let { missesThisWeek(it, today) } ?: 0
    val canRestart: Boolean get() = rules?.let { canRestartCommander(it, today) } ?: false
}

/**
 * Choosing and changing the mode (onboarding, You › Coach › Mode, Today's pause card). Every change goes through the
 * engine's [canChange] (7-day lock, stricter always fine, the unwell step-down, the eligibility guard) and the record.
 */
class ModeViewModel(
    private val modes: ModeStore,
    private val checkIns: CheckInStore,
    private val insights: InsightLog,
    private val clock: Clock,
    private val care: dev.avijit.orbithealth.cycle.CareGate,
    scope: CoroutineScope? = null,
    private val removeMistaken: suspend () -> Unit,
    /** Whether a pregnancy is recorded, dates included. It opens the database, so it must not run on the main thread. */
    pregnancyRecorded: Flow<Boolean>,
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val _answers = MutableStateFlow(AnswerUi())
    val answers: StateFlow<AnswerUi> = _answers
    private val message = MutableStateFlow<String?>(null)
    private val pending = MutableStateFlow<Pair<CoachMode, Int?>?>(null)
    private fun today() = LocalDate.now(clock)

    private val recorded: Flow<Boolean?> = pregnancyRecorded.map<Boolean, Boolean?> { it }.onStart { emit(null) }
        .catch { emit(null) } // including the database library failing to load
        .distinctUntilChanged()

    val state: StateFlow<ModeUi> = combine(
        combine(modes.state, modes.chosen, modes.eligibility) { s, chosen, e -> Triple(s, chosen, e) },
        checkIns.forDate(today()), message, pending, combine(care.state, recorded) { protection, r -> protection to r },
    ) { (s, chosen, e), c, m, p, (protection, r) ->
        val blocked = protection.careMode || commanderBlockedReason(e) != null
        ModeUi(true, s, chosen, e, c?.unwell == true, today(), m, p?.first, dev.avijit.orbithealth.coach.platform.rulesFor(s, blocked), r)
    }.stateIn(this.scope, SharingStarted.Eagerly, ModeUi())

    /**
     * A tap on a mode: the current one (not paused) does nothing; anything else waits for the confirm
     * ("Lock Commander until Fri 28 Nov?").
     */
    fun request(to: CoachMode, screenTargetMin: Int? = null) = scope.launch {
        val current = modes.current()
        if (modes.chosen.first() && to == current.mode && !current.paused) return@launch
        pending.value = to to screenTargetMin
    }

    fun confirmPending() = scope.launch {
        val (to, target) = pending.value ?: return@launch
        pending.value = null
        change(to, target)
    }

    fun cancelPending() { pending.value = null }

    /** Tries [to]; on success saves it with a fresh 7-day lock (and [screenTargetMin] for Commander). Returns the engine's answer. */
    suspend fun change(to: CoachMode, screenTargetMin: Int? = null): ModeChange {
        val answer = modeChanges.withLock { changeNow(to, screenTargetMin) }
        // In case protection started at the same time.
        if (to == CoachMode.COMMANDER && answer == ModeChange.Allowed) stepDown()
        return answer
    }

    private suspend fun stepDown() = dev.avijit.orbithealth.coach.platform.stepDownIfIneligible(modes, insights, today(), checkIns.forDate(today()).first())

    private suspend fun changeNow(to: CoachMode, screenTargetMin: Int?): ModeChange {
        val today = today()
        val chosen = modes.chosen.first()
        val current = modes.current()
        val e = modes.eligibility.first()
        val checkIn = checkIns.forDate(today).first()
        val unwell = checkIn?.unwell == true
        val answer = if (to == CoachMode.COMMANDER && commanderBlockedReason(e) == null && care.current().careMode) {
            ModeChange.NotEligible("Commander isn't available right now") // protection can't be read
        } else if (!chosen) commanderBlockedReason(e)?.takeIf { to == CoachMode.COMMANDER }?.let { ModeChange.NotEligible(it) } ?: ModeChange.Allowed
        else dev.avijit.orbithealth.coach.platform.canChangeMode(current, to, today, unwell, e)
        when (answer) {
            ModeChange.Allowed -> {
                var next = changeMode(if (chosen) current else null, to, today)
                if (screenTargetMin != null) next = next.copy(screenTargetMin = screenTargetMin.coerceIn(60, 360))
                if (current.paused && to == CoachMode.COMMANDER) next = next.copy(misses = emptyList()) // a restart resets strikes
                modes.save(next)
                when {
                    !chosen -> insights.log(InsightEventDto.MODE_CHOSEN, mapOf("to" to to))
                    current.paused && to == CoachMode.COMMANDER -> insights.log(InsightEventDto.RESUME, mapOf("to" to to))
                    else -> insights.log(InsightEventDto.MODE_CHANGED, dev.avijit.orbithealth.coach.platform.modeChangedAttrs(current.mode, to, checkIn))
                }
                message.value = null
            }
            is ModeChange.Locked -> {
                insights.log(InsightEventDto.MODE_LOCK_REFUSED, mapOf("from" to current.mode, "to" to to))
                message.value = ModeCopy.lockedUntil(answer.until)
            }
            is ModeChange.NotEligible -> message.value = ModeCopy.notEligible(answer.reason)
        }
        return answer
    }

    fun choose(to: CoachMode, screenTargetMin: Int? = null) { scope.launch { change(to, screenTargetMin) } }

    fun setScreenTarget(min: Int) = scope.launch {
        modeChanges.withLock { modes.save(modes.current().copy(screenTargetMin = min.coerceIn(60, 360))) }
    }

    /** The "I'm pregnant" switch was tapped. Nothing changes until [confirmAnswer]. */
    fun askPregnant(on: Boolean) = _answers.update { it.copy(ask = if (on) AnswerAsk.TURN_ON else AnswerAsk.TURN_OFF) }

    fun askMistake() = _answers.update { it.copy(ask = AnswerAsk.MISTAKE) }

    fun cancelAnswer() = _answers.update { it.copy(ask = null) }

    fun dismissAnswerNotice() = _answers.update { it.copy(notice = null) }

    /** Only [shown], the confirmation on screen, can be confirmed, and only once. */
    fun confirmAnswer(shown: AnswerAsk) {
        if (_answers.value.ask != shown) return
        cancelAnswer()
        when (shown) {
            AnswerAsk.TURN_ON -> saveAnswer { modes.savePregnant(true); null }
            // What's still recorded comes from the save itself, never from the screen.
            AnswerAsk.TURN_OFF -> saveAnswer {
                when (modes.savePregnant(false)) {
                    true -> AnswerNotice.TURNED_OFF_RECORDED
                    false -> AnswerNotice.TURNED_OFF
                    null -> AnswerNotice.TURNED_OFF_UNKNOWN
                }
            }
            AnswerAsk.MISTAKE -> saveAnswer { removeMistaken(); AnswerNotice.REMOVED }
        }
    }

    /** Not about a pregnancy or protection, so a failure here never mentions protection. */
    fun saveEatingDisorder(yes: Boolean) { saveAnswer(failed = AnswerNotice.ANSWER_NOT_SAVED) { modes.saveEatingDisorder(yes); null } }

    /**
     * Saves the private answers without asking, so only tests call it. Screens use [askPregnant] and
     * [saveEatingDisorder].
     */
    @androidx.annotation.VisibleForTesting
    internal fun saveEligibility(pregnant: Boolean, eatingDisorderHistory: Boolean) =
        saveAnswer { modes.saveEligibility(pregnant, eatingDisorderHistory); null }

    /**
     * Saves an answer even if the screen closes; a Commander user it now rules out steps down to Partner with a kind
     * note. If saving fails, it says so. If only the step-down fails, the answer is still saved, and the step-down is
     * tried again at app start and at 00:15. Errors are never logged: see [trySaving]. [save] returns the notice to show.
     */
    private fun saveAnswer(failed: AnswerNotice = AnswerNotice.NOT_SAVED, save: suspend () -> AnswerNotice?) = scope.launch {
        withContext(NonCancellable) {
            val was = (trySaving { modes.current().mode } as? SaveResult.Saved)?.value
            val done = when (val result = trySaving(save)) {
                is SaveResult.Saved -> result.value
                else -> {
                    _answers.update { it.copy(notice = failed) }
                    return@withContext
                }
            }
            if (done != null) _answers.update { it.copy(notice = done) }
            trySaving {
                stepDown() // turning protection on has already done it
                if (was == CoachMode.COMMANDER && modes.current().mode == CoachMode.PARTNER) message.value = dev.avijit.orbithealth.coach.platform.STEP_DOWN_NOTE
            }
        }
    }
}

/** A pregnancy answer waiting for her to confirm. Nothing is saved until then. */
enum class AnswerAsk { TURN_ON, TURN_OFF, MISTAKE }

/**
 * NOT_SAVED is for the pregnancy answer and removing a record, ANSWER_NOT_SAVED for the other answer. After the switch
 * is turned off: TURNED_OFF_RECORDED if dates keep a pregnancy recorded, TURNED_OFF if nothing is, and
 * TURNED_OFF_UNKNOWN if the save couldn't tell.
 */
enum class AnswerNotice { NOT_SAVED, ANSWER_NOT_SAVED, TURNED_OFF, TURNED_OFF_RECORDED, TURNED_OFF_UNKNOWN, REMOVED }

data class AnswerUi(val ask: AnswerAsk? = null, val notice: AnswerNotice? = null)

/** What the two private answers can do. [pregnant] only asks: see [AnswerDialogs]. */
class AnswerActions(val pregnant: (Boolean) -> Unit, val eatingDisorder: (Boolean) -> Unit, val page: () -> Unit)

/**
 * The confirmations for the "I'm pregnant" switch. Put this on every screen with [EligibilityQuestions]. Protection
 * can't start without the limits showing first. [openPage] opens the pregnancy page.
 */
@Composable
fun AnswerDialogs(vm: ModeViewModel, openPage: () -> Unit) {
    val a by vm.answers.collectAsStateWithLifecycle()
    val s by vm.state.collectAsStateWithLifecycle()
    // The switch shows her answer, and the links show a recorded pregnancy. Also while that isn't known yet: nothing
    // private shows before the screen has loaded.
    if (s.eligibility.pregnant || (s.loaded && s.pregnancyRecorded != false)) SecureScreen {}
    val shown = a.ask
    val confirm = { if (shown != null) vm.confirmAnswer(shown) } // only the question on screen
    when (shown) {
        null -> Unit
        AnswerAsk.TURN_ON -> SecureDialog(PregnancyCopy.SWITCH_ON_TITLE, vm::cancelAnswer) {
            Text(PregnancyCopy.SWITCH_ON_BODY, style = CoachType.Body)
            Text(PREVIEW_LIMITS, style = CoachType.Body)
            PageButton(PregnancyCopy.SWITCH_ON_CONFIRM, confirm, strong = true)
            PageButton("Cancel", vm::cancelAnswer)
        }
        AnswerAsk.TURN_OFF -> SecureDialog(PregnancyCopy.SWITCH_OFF_TITLE, vm::cancelAnswer) {
            Text(PregnancyCopy.SWITCH_OFF_BODY, style = CoachType.Body)
            PageButton(PregnancyCopy.SWITCH_OFF_CONFIRM, confirm, strong = true)
            PageButton("Keep it on", vm::cancelAnswer)
            QuietButton(PregnancyCopy.MISTAKE, vm::askMistake, Modifier.padding(top = 24.dp))
        }
        AnswerAsk.MISTAKE -> MistakeDialog(confirm, vm::cancelAnswer)
    }
    when (a.notice) {
        null -> Unit
        AnswerNotice.NOT_SAVED -> NoticeDialog(PregnancyCopy.NOT_SAVED, vm::dismissAnswerNotice, protectionOn = s.eligibility.careMode)
        AnswerNotice.ANSWER_NOT_SAVED -> NoticeDialog(PregnancyCopy.NOT_SAVED, vm::dismissAnswerNotice)
        AnswerNotice.REMOVED -> NoticeDialog(PregnancyCopy.REMOVED, vm::dismissAnswerNotice, protectionOn = true)
        AnswerNotice.TURNED_OFF -> NoticeDialog(PregnancyCopy.SWITCH_OFF_DONE, vm::dismissAnswerNotice) {
            PageButton(PregnancyCopy.RETURN, { vm.dismissAnswerNotice(); openPage() })
        }
        AnswerNotice.TURNED_OFF_RECORDED -> NoticeDialog(PregnancyCopy.SWITCH_OFF_KEPT, vm::dismissAnswerNotice) {
            PageButton(PregnancyCopy.OPEN_PAGE, { vm.dismissAnswerNotice(); openPage() })
        }
        AnswerNotice.TURNED_OFF_UNKNOWN -> NoticeDialog(PregnancyCopy.SWITCH_OFF_UNKNOWN, vm::dismissAnswerNotice) {
            PageButton(PregnancyCopy.OPEN_PAGE, { vm.dismissAnswerNotice(); openPage() })
        }
    }
}

/** Three mode cards with their rules; Commander off (with its reason) when the eligibility guard says so. */
@Composable
fun ModeCards(selected: CoachMode?, blocked: String?, onPick: (CoachMode) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CoachMode.entries.forEach { m ->
            val off = m == CoachMode.COMMANDER && blocked != null
            val on = selected == m
            val shape = RoundedCornerShape(22.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape).background(if (on) CoachColors.Selected else CoachColors.Card)
                    .border(if (on) 1.5.dp else 1.dp, if (on) CoachColors.Violet else CoachColors.Hairline, shape)
                    .clickable(enabled = !off, role = Role.RadioButton) { onPick(m) }.semantics { this.selected = on }.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(ModeCopy.name(m), style = CoachType.H2.copy(color = if (off) CoachColors.Faint else CoachColors.Ink))
                Text(ModeCopy.line(m), style = CoachType.Body.copy(color = if (off) CoachColors.Faint else CoachColors.Soft))
                if (off) Text(ModeCopy.notEligible(blocked!!), style = CoachType.Small.copy(color = CoachColors.PinkText))
                else ModeCopy.rules(policyFor(m)).forEach { Text("· $it", style = CoachType.Small) }
            }
        }
    }
}

/**
 * The private eligibility questions. Nothing sends the answers anywhere. The switch only asks (see [AnswerDialogs]).
 * While protection is on, there are links to the pregnancy page. "Pregnancy has ended" shows while one is recorded,
 * including by dates with the switch off. Otherwise they never mention a pregnancy.
 */
@Composable
fun EligibilityQuestions(e: Eligibility, go: AnswerActions, modifier: Modifier = Modifier, pregnancyRecorded: Boolean? = null) {
    Column(modifier.fillMaxWidth()) {
        GroupLabel("Two private questions")
        Text(ModeCopy.ANSWERS_NOTE, style = CoachType.Small)
        SwitchRow("I'm pregnant", null, e.pregnant, go.pregnant)
        if (e.pregnant) Text(PregnancyCopy.SWITCH_INFO, style = CoachType.Small, modifier = Modifier.padding(horizontal = 14.dp))
        if (e.pregnant || pregnancyRecorded == true) LinkRow(PregnancyCopy.END, null, go.page)
        if (e.pregnant || e.careMode) LinkRow(PregnancyCopy.RETURN, null, go.page)
        SwitchRow("I've had an eating disorder", null, e.eatingDisorderHistory, go.eatingDisorder)
    }
}

/** Commander's screen-time target (1–6 h, default 3) and the usage-access ask. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScreenTimeTarget(targetMin: Int, hasAccess: Boolean, onTarget: (Int) -> Unit, onGrantAccess: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        GroupLabel("Daily screen time")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (1..6).forEach { h -> ChoiceChip("$h h", targetMin == h * 60, { onTarget(h * 60) }) }
        }
        if (hasAccess) Text("Usage access is on: I read yesterday's total each morning.", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
        else {
            Text(
                "I read your phone's total screen time for yesterday from Android's usage access, never from photos. Without it, the screen-time rule is simply off.",
                style = CoachType.Small, modifier = Modifier.padding(top = 8.dp),
            )
            PillButton("Allow usage access", onGrantAccess, Modifier.padding(top = 8.dp), filled = true)
        }
    }
}

/** You › Coach › Mode: the current mode, its lock, this week's misses, and changing it. */
@Composable
fun ModeContent(
    s: ModeUi,
    hasUsageAccess: Boolean,
    onPick: (CoachMode) -> Unit,
    answers: AnswerActions,
    onScreenTarget: (Int) -> Unit,
    onGrantAccess: () -> Unit,
    onBack: () -> Unit,
) {
    val st = s.state
    val rules = s.rules ?: st
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader("Coach mode", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                if (st != null) {
                    CoachCard(Modifier.padding(top = 12.dp)) {
                        Text(if (s.chosen) ModeCopy.name(st.mode) else "Guide (not chosen yet)", style = CoachType.H2)
                        val lock = st.lockedUntil?.takeIf { it > s.today }
                        Text(lock?.let { ModeCopy.lockedUntil(it) + " · " + ModeCopy.STRICTER_OK } ?: "Not locked: change any time", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
                        val pauseAt = rules?.let { policyFor(it.mode).pauseAt }
                        if (pauseAt != null) {
                            Text("This week: ${s.strikes} of $pauseAt misses" + if (rules.paused) " · paused" else "", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
                        }
                        Text(ModeCopy.NEVER_MISS, style = CoachType.Tiny, modifier = Modifier.padding(top = 6.dp))
                    }
                    if (s.unwellToday) Text(ModeCopy.UNWELL_STEP, style = CoachType.Small.copy(color = CoachColors.PinkText), modifier = Modifier.padding(top = 10.dp))
                    s.message?.let { Text(it, style = CoachType.BodyStrong.copy(color = CoachColors.PinkText), modifier = Modifier.padding(top = 10.dp)) }
                    if (s.canRestart) PillButton("Restart Commander", { onPick(CoachMode.COMMANDER) }, Modifier.padding(top = 10.dp), filled = true)
                    ModeCards(if (s.chosen) st.mode else null, s.commanderBlocked, onPick, Modifier.padding(top = 14.dp))
                    Text(ModeCopy.LOCK, style = CoachType.Tiny, modifier = Modifier.padding(top = 10.dp))
                    if (rules?.mode == CoachMode.COMMANDER) ScreenTimeTarget(st.screenTargetMin, hasUsageAccess, onScreenTarget, onGrantAccess)
                    EligibilityQuestions(s.eligibility, answers, pregnancyRecorded = s.pregnancyRecorded)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Today's mode card: the offer, a strike, the warning or the pause (with "Switch to Partner" / restart). */
@Composable
fun ModeTodayCard(card: ModeCard, onOpen: () -> Unit, onPartner: () -> Unit, onRestart: () -> Unit, modifier: Modifier = Modifier) {
    val (title, body) = ModeCopy.card(card)
    CoachCard(modifier.fillMaxWidth(), color = if (card is ModeCard.Paused || card == ModeCard.Warning) CoachColors.PinkSelected else CoachColors.Row) {
        Text(title, style = CoachType.BodyStrong)
        Text(body, style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (card) {
                ModeCard.Offer -> ChipAction("Choose a mode", onOpen, color = CoachColors.Lilac)
                is ModeCard.Paused -> {
                    ChipAction("Switch to Partner", onPartner, color = CoachColors.Mint)
                    if (card.canRestart) ChipAction("Restart Commander", onRestart, color = CoachColors.Lilac)
                    else ChipAction("Restart in 3 days", onOpen, color = CoachColors.Muted, underline = false)
                }
                else -> ChipAction("See my week", onOpen, color = CoachColors.Lilac)
            }
        }
    }
}

/** "Lock Commander until Fri 28 Nov?" before any mode change. */
@Composable
fun ModeConfirmDialog(s: ModeUi, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val to = s.confirm ?: return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onCancel,
        containerColor = CoachColors.Raised,
        title = { Text(ModeCopy.confirm(to, s.confirmUntil), style = CoachType.H2) },
        text = { Text(ModeCopy.CONFIRM_BODY, style = CoachType.Small) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onConfirm) { Text("Yes, ${ModeCopy.name(to)}", style = CoachType.BodyStrong.copy(color = CoachColors.Lilac)) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onCancel) { Text("Not now", style = CoachType.Body) } },
    )
}
