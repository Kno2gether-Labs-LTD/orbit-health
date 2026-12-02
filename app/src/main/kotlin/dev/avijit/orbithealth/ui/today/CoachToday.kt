package dev.avijit.orbithealth.ui.today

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.PlanAction
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.platform.CheckIn
import dev.avijit.orbithealth.coach.platform.CoachSetup
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.ui.coach.CareAdvice
import dev.avijit.orbithealth.ui.coach.CareCopy
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.orbitBottomClearance
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.OptionButton
import dev.avijit.orbithealth.ui.design.SquareButton
import dev.avijit.orbithealth.ui.design.StatTile
import dev.avijit.orbithealth.ui.home.Mood
import dev.avijit.orbithealth.ui.orb.Orb
import dev.avijit.orbithealth.ui.orb.OrbState
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The morning check-in on the briefing card (Main.dc.html), stored in the CheckInStore. */
enum class CoachMood(val label: String, val wire: String, val mood: Mood) {
    // 0.9 modes: "How do you feel?" is great / ok / low / unwell (the check-in's feeling); the 0.8 wires still read.
    GREAT("Great", "great", Mood.BRIGHT), OK("OK", "ok", Mood.OKAY), LOW("Low", "low", Mood.LOW), UNWELL("Unwell", "unwell", Mood.DRAINED);

    companion object {
        fun of(wire: String?) = entries.firstOrNull { it.wire == wire } ?: when (wire) {
            "good" -> GREAT
            "okay" -> OK
            "drained" -> LOW
            else -> null
        }
    }
}

/** One row of "Your day": the session from the coach engine, or an existing plan action (weigh-in, meals, wind-down). */
data class DayItem(val time: LocalTime?, val title: String, val detail: String?, val done: Boolean, val session: SessionPlan? = null, val action: PlanAction? = null)

object CoachBriefing {
    /** Morning / afternoon / evening, by the hour. */
    fun greeting(hour: Int) = when (hour) { in 4..11 -> "Morning"; in 12..17 -> "Afternoon"; else -> "Evening" }

    /**
     * The coach's opening line: sleep and readiness when the ring has them (readiness is an estimate), then today's
     * session (or rest), and the mood when given. Never a diagnosis.
     */
    fun line(name: String?, hour: Int, sleepMin: Int?, readiness: Int?, hrvAbove: Boolean?, plan: TodayPlan?, sessionDone: Boolean, mood: CoachMood?): String {
        val hi = greeting(hour) + (name?.takeIf { it.isNotBlank() }?.let { ", $it." } ?: ".")
        val sleep = sleepMin?.let { "You slept ${it / 60}h ${it % 60}m" + if (hrvAbove == true) " and your HRV is back above your usual." else "." }
        val session = plan?.session
        val today = when {
            plan?.care == CareStatus.PAUSED -> CareCopy.PAUSED_TITLE + "."
            sessionDone && session != null -> "${session.name} is done. Nice work: refuel and rest well."
            plan?.reason != null && session != null -> "${plan.reason}."
            plan?.reason != null -> "${plan.reason}."
            session != null && mood == CoachMood.UNWELL -> "Rest is the plan today. Nothing counts as missed while you're unwell."
            session != null && mood == CoachMood.LOW -> "Today is ${session.name}. Take it steady: I'll trim it if it feels too much."
            session != null && readiness != null && readiness >= 70 -> "Good day for ${session.name}."
            session != null && readiness != null -> "Today is ${session.name}: keep it steady."
            session != null -> "Today is ${session.name}. Tell me how you feel and I'll tune it."
            plan?.restDay == true -> "Rest day today: an easy walk and an early night help you recover."
            else -> "Let's build your plan: tell me what kit you have in You › Coach."
        }
        return listOfNotNull(hi, sleep, today).joinToString(" ")
    }

    /** The session's time on the timeline, from the preferred training time. */
    fun sessionTime(preferred: String?): LocalTime = when (preferred) {
        "morning" -> LocalTime.of(7, 30)
        "lunch" -> LocalTime.of(12, 30)
        "evening" -> LocalTime.of(18, 0)
        else -> LocalTime.of(17, 30)
    }

    /** "Your day": plan actions and the session, by time (untimed last). */
    fun timeline(actions: List<PlanAction>, plan: TodayPlan?, setup: CoachSetup?, pack: ContentPack, sessionDone: Boolean, checkIn: CheckIn? = null): List<DayItem> {
        val items = actions.map { DayItem(it.due, it.title, it.detail.ifBlank { null }, it.done, action = it) }.toMutableList()
        plan?.session?.let { s ->
            val names = s.items.take(3).mapNotNull { pack.exercise(it.exerciseId)?.name?.lowercase() }
            items += DayItem(
                sessionTime(setup?.preferredTime), "${s.name} · ${CoachCopy.minutes(s)} min",
                "${CoachCopy.whereName(s.where)}" + (if (names.isEmpty()) "" else " · " + names.joinToString(", ")),
                sessionDone, session = s,
            )
        }
        // A Commander make-up comes after the day's own session (capped at 20 minutes by the engine).
        // Never on a day the check-in says unwell, pain or very sore (the make-up waits; nothing counts as missed).
        if (checkIn?.blocksMakeup != true) plan?.extras.orEmpty().forEach { x ->
            items += DayItem(sessionTime(setup?.preferredTime).plusHours(1), "Make-up · ${x.name} · ${CoachCopy.minutes(x).coerceAtMost(dev.avijit.orbithealth.coach.engine.MAKEUP_MAX_MINUTES)} min", "From a missed session", false, session = x)
        }
        return items.sortedWith(compareBy(nullsLast()) { it.time })
    }
}

data class CoachTodayState(
    val loaded: Boolean = false,
    val plan: TodayPlan? = null,
    val checkIn: CheckIn? = null,
    val setup: CoachSetup? = null,
    val pack: ContentPack = ContentPack.EMPTY,
    val doneToday: Boolean = false,
    val date: LocalDate? = null,
)

class CoachTodayViewModel(
    private val deps: CoachUiDeps,
    scope: CoroutineScope? = null,
    /** 0.9 modes: the check-in through Wellbeing (feeling, pain, the record). Null: the check-in store alone. */
    private val wellbeing: dev.avijit.orbithealth.coach.platform.Wellbeing? = null,
) : ViewModel() {
    private val scope = scope ?: viewModelScope
    @Volatile private var date = LocalDate.now(deps.clock)
    private val p = deps.platform

    /** Follows the date: a Today left open overnight shows the new day, not yesterday. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state: StateFlow<CoachTodayState> = deps.today.flatMapLatest { day ->
        date = day
        combine(
            p.training.today(day), p.checkIns.forDate(day), p.setupStore.setup, deps.pack, p.training.recentSessions,
        ) { plan, checkIn, setup, pack, recent ->
            CoachTodayState(true, plan, checkIn, setup, pack, doneToday(recent, plan, day), day)
        }
    }.stateIn(this.scope, SharingStarted.Eagerly, CoachTodayState())

    private fun doneToday(recent: List<WorkoutSessionRow>, plan: TodayPlan?, date: LocalDate): Boolean {
        val id = plan?.session?.id ?: return false
        val zone: ZoneId = deps.clock.zone
        // A guided treadmill walk counts as the day's session too (a desk walk never does).
        return recent.any { dev.avijit.orbithealth.coach.platform.doesSession(it, id) && it.endedAt != null && it.startedAt.atZone(zone).toLocalDate() == date }
    }

    fun checkIn(m: CoachMood) = scope.launch {
        val old = p.checkIns.forDate(date).first()
        if (wellbeing != null) wellbeing.feel(m.wire, old?.pain ?: false, mood = m.wire, date = date)
        else p.checkIns.save(CheckIn(date, m.wire, old?.soreness, old?.note, feeling = m.wire, pain = old?.pain ?: false))
    }

    fun sore(value: Int) = scope.launch {
        if (wellbeing != null) wellbeing.soreness(value, date)
        else {
            val old = p.checkIns.forDate(date).first()
            p.checkIns.save(CheckIn(date, old?.mood, value.takeIf { it != old?.soreness }, old?.note, old?.feeling, old?.pain ?: false))
        }
    }

    /** The pain toggle beside "How do you feel?". */
    fun pain(on: Boolean) = scope.launch {
        val old = p.checkIns.forDate(date).first()
        if (wellbeing != null) wellbeing.feel(old?.feeling, on, date = date)
        else p.checkIns.save(CheckIn(date, old?.mood, old?.soreness, old?.note, old?.feeling, pain = on))
    }
}

/** The facts from the rest of the app (ring, scale, check-ins) the briefing and tiles show. */
data class TodayFacts(
    val name: String? = null,
    val sleepMin: Int? = null,
    val readiness: Int? = null,
    val hrvAbove: Boolean? = null,
    val weightKg: Double? = null,
    val weightNote: String? = null,
    val streak: Int = 0,
    val devices: String? = null,
    val actions: List<PlanAction> = emptyList(),
)

/** Today (Main.dc.html): the coach briefing with the orb and check-in, three tiles, "Your day", and Start. */
@Composable
fun CoachTodayContent(
    s: CoachTodayState,
    facts: TodayFacts,
    now: java.time.LocalDateTime,
    onMood: (CoachMood) -> Unit,
    onSession: (String) -> Unit,
    onStart: (String) -> Unit,
    onAction: (PlanAction) -> Unit,
    onWeek: () -> Unit,
    onCoach: () -> Unit,
    onProfile: () -> Unit,
    orb: OrbState = OrbState.IDLE,
    top: (@Composable () -> Unit)? = null,
    onPain: (Boolean) -> Unit = {},
    onSore: (Int) -> Unit = {},
    /** A gentle line under the briefing (Commander's off-window note). */
    note: String? = null,
) {
    val mood = CoachMood.of(s.checkIn?.mood)
    val session = s.plan?.session
    CoachGround(glow = true) {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
            Row(Modifier.padding(start = 22.dp, end = 22.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK).format(now), style = CoachType.Small)
                    Text("Today", style = CoachType.Title, modifier = Modifier.semantics { heading() })
                }
                facts.devices?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(CoachColors.Mint))
                        Text(it, style = CoachType.Tiny)
                    }
                    Spacer(Modifier.width(10.dp))
                }
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(CoachColors.Raised).border(1.dp, CoachColors.BorderStrong, CircleShape)
                        .clickable(role = Role.Button, onClick = onProfile).semantics { contentDescription = "You" },
                    contentAlignment = Alignment.Center,
                ) { Text(facts.name?.firstOrNull()?.uppercase() ?: "•", style = CoachType.BodyStrong) }
            }
            top?.let { Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) { it() } }
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp))
                    .background(CoachColors.Card).border(1.dp, CoachColors.Hairline, RoundedCornerShape(26.dp)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Orb(orb, size = 30.dp)
                    Text("Orbit · your coach", style = CoachType.Small.copy(color = CoachColors.Lilac, fontWeight = FontWeight(600)), modifier = Modifier.weight(1f))
                    Text(DateTimeFormatter.ofPattern("H:mm").format(now), style = CoachType.Tiny.copy(color = CoachColors.Faint))
                }
                Text(
                    CoachBriefing.line(facts.name, now.hour, facts.sleepMin, facts.readiness, facts.hrvAbove, s.plan, s.doneToday, mood),
                    style = CoachType.Lead,
                )
                note?.let { Text(it, style = CoachType.Small.copy(color = CoachColors.Lilac)) }
                // A plan the coach changed today (rest swapped in, session eased): the fixed safety note.
                val hasSession = session != null || !s.plan?.extras.isNullOrEmpty()
                if (hasSession) CareAdvice(s.plan?.care)
                if (s.plan?.reason != null) dev.avijit.orbithealth.ui.design.SuggestionNote()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("How do you feel?", style = CoachType.Small)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CoachMood.entries.forEach { m -> OptionButton(m.label, mood == m, { onMood(m) }, Modifier.weight(1f)) }
                    }
                    val pain = s.checkIn?.pain == true
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        dev.avijit.orbithealth.ui.design.ChoiceChip("Any pain", pain, { onPain(!pain) })
                        CheckIn.SORENESS.forEach { (label, v) -> dev.avijit.orbithealth.ui.design.ChoiceChip(label, s.checkIn?.soreness == v, { onSore(v) }) }
                    }
                    // Unwell or pain: the professional advice, and strict rules pause for the day.
                    if (s.checkIn?.unwell == true) {
                        val actions = dev.avijit.orbithealth.ui.design.LocalSafetyActions.current
                        val number = dev.avijit.orbithealth.ui.design.SafetyCopy.emergencyNumber(actions.country)
                        Text("Rest today: nothing counts as missed.", style = CoachType.Small.copy(color = CoachColors.PinkText))
                        dev.avijit.orbithealth.ui.design.ProfessionalAdvice(number, actions.dial)
                    }
                }
            }
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val r = facts.readiness
                StatTile(
                    "Readiness", r?.toString() ?: "—",
                    when { r == null -> "needs a ring"; r >= 70 -> "Recovered"; r >= 40 -> "Steady"; else -> "Go easy" },
                    if (r != null && r >= 70) CoachColors.Mint else CoachColors.Soft, Modifier.weight(1f),
                )
                StatTile("Weight", facts.weightKg?.let { "%.1f".format(Locale.UK, it) } ?: "—", facts.weightNote ?: "kg", CoachColors.Soft, Modifier.weight(1f))
                StatTile("Streak", "${facts.streak}", if (facts.streak == 1) "day on plan" else "days on plan", CoachColors.PinkText, Modifier.weight(1f))
            }
            Row(Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Your day", style = CoachType.Section, modifier = Modifier.weight(1f))
                Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onWeek), contentAlignment = Alignment.Center) {
                    Text("This week", style = CoachType.Small.copy(color = CoachColors.Violet))
                }
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                CoachBriefing.timeline(facts.actions, s.plan, s.setup, s.pack, s.doneToday, s.checkIn).forEach { item ->
                    TimelineRow(item, onClick = {
                        when {
                            item.session != null -> onSession(item.session.id)
                            item.action != null -> onAction(item.action)
                        }
                    })
                }
            }
            Spacer(Modifier.height(orbitBottomClearance() + 76.dp))
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(0f to CoachColors.Ground.copy(alpha = 0f), 0.26f to CoachColors.Ground))
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = orbitBottomClearance() - 28.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    session != null && !s.doneToday -> GradientButton("Start ${session.name}", { onStart(session.id) }, Modifier.weight(1f), play = true)
                    else -> GradientButton("See this week", onWeek, Modifier.weight(1f))
                }
                SquareButton(OrbitSymbol.Mic, "Talk to your coach", onCoach)
            }
        }
    }
}

@Composable
private fun TimelineRow(item: DayItem, onClick: () -> Unit) {
    val highlight = item.session != null && !item.done
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
            .then(if (highlight) Modifier.background(CoachColors.Row).border(1.dp, CoachColors.Violet.copy(alpha = 0.22f), shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (highlight) 10.dp else 6.dp, vertical = if (highlight) 12.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(item.time?.let { DateTimeFormatter.ofPattern("HH:mm").format(it) } ?: "", style = CoachType.Small.copy(color = if (highlight) CoachColors.Lilac else CoachColors.Faint), modifier = Modifier.width(42.dp))
        Box(
            Modifier.size(26.dp).clip(CircleShape)
                .then(if (item.done) Modifier.background(CoachColors.Done) else Modifier.border(2.dp, if (highlight) CoachColors.Violet else CoachColors.Ring, CircleShape)),
            contentAlignment = Alignment.Center,
        ) { if (item.done) Symbol(OrbitSymbol.Check, size = 14.dp, strokeWidth = 2.4f, tint = CoachColors.Mint) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                item.title,
                style = (if (highlight) CoachType.BodyStrong else CoachType.Body).copy(
                    color = if (item.done) CoachColors.Muted else CoachColors.Ink, textDecoration = if (item.done) TextDecoration.LineThrough else null,
                ),
            )
            if (item.detail != null && !item.done) Text(item.detail, style = CoachType.Small.copy(color = if (highlight) CoachColors.Muted else CoachColors.Faint), maxLines = 2)
        }
    }
}
