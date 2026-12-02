package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.eligible
import dev.avijit.orbithealth.coach.platform.CoachSetup
import dev.avijit.orbithealth.coach.platform.MemoryFact
import dev.avijit.orbithealth.coach.platform.TrainingPausedException
import dev.avijit.orbithealth.coach.platform.status
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.ScreenHeader
import dev.avijit.orbithealth.ui.design.Segmented
import dev.avijit.orbithealth.ui.workout.ExerciseMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How much of the catalogue the kit covers. */
object KitFit {
    /** How many catalogue exercises fit somewhere (gym, home or outdoors) with this kit and these limits. */
    fun fitting(catalog: List<ExerciseDef>, kit: Kit, limits: Limits): Int =
        Where.entries.flatMap { eligible(catalog, it, kit, limits) }.map { it.id }.distinct().size
}

/**
 * "Your kit and limits": where they train, which days, the kit at each place, and what to go easy on. Shared by
 * setup and You › Coach. Kit is edited per place: [places] (onboarding's [PlacesSetupEditor]) takes the place of the
 * single "where" choice; without it the kit lives in You › Coach › Places.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KitAndLimitsEditor(
    setup: CoachSetup,
    onChange: (CoachSetup) -> Unit,
    catalog: List<ExerciseDef>,
    modifier: Modifier = Modifier,
    showWhen: Boolean = true,
    places: (@Composable () -> Unit)? = null,
) {
    Column(modifier) {
        if (places != null) {
            places()
        } else if (showWhen) {
            GroupLabel("Where do you train most weeks?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Where.entries.forEach { w -> ChoiceChip(CoachCopy.whereName(w).let { if (w == Where.GYM) "A gym" else if (w == Where.HOME) "At home" else it }, setup.defaultWhere == w, { onChange(setup.copy(defaultWhere = w)) }) }
            }
        }
        if (showWhen) {
            GroupLabel("Which days can you train?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..7).forEach { d ->
                    val on = d in setup.trainingDays
                    ChoiceChip(CoachCopy.dayShort(d), on, {
                        val next = if (on) setup.trainingDays - d else setup.trainingDays + d
                        if (next.isNotEmpty()) onChange(setup.copy(trainingDays = next))
                    })
                }
            }
        }
        GroupLabel("Anything to go easy on?")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val l = setup.limits
            ChoiceChip("Knees", l.knees, { onChange(setup.copy(limits = l.copy(knees = !l.knees))) }, pink = true)
            ChoiceChip("Lower back", l.back, { onChange(setup.copy(limits = l.copy(back = !l.back))) }, pink = true)
            ChoiceChip("Wrists", l.wrists, { onChange(setup.copy(limits = l.copy(wrists = !l.wrists))) }, pink = true)
            ChoiceChip("No jumping", l.noJumping, { onChange(setup.copy(limits = l.copy(noJumping = !l.noJumping))) }, pink = true)
        }
        if (catalog.isNotEmpty()) {
            Text(
                "${KitFit.fitting(catalog, setup.kit, setup.limits)} of ${catalog.size} exercises fit your kit",
                style = CoachType.Small, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            )
        }
    }
}

/** "Choose your workout demonstrator" (CoachPick.dc.html): two athlete cards. */
@Composable
fun AthletePicker(selected: Gender, onPick: (Gender) -> Unit, sampleExerciseId: String?, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Gender.entries.forEach { g ->
            val on = g == selected
            val shape = RoundedCornerShape(24.dp)
            Column(
                Modifier.weight(1f).clip(shape).background(CoachColors.Card)
                    .border(if (on) 2.dp else 1.dp, if (on) CoachColors.Violet else CoachColors.Hairline, shape)
                    .clickable(role = Role.RadioButton) { onPick(g) }.semantics { this.selected = on },
            ) {
                ExerciseMedia(sampleExerciseId ?: "", g, Modifier.fillMaxWidth().aspectRatio(0.72f), loop = on, chip = false, orbSize = 64.dp)
                Text(
                    if (g == Gender.FEMALE) "Female" else "Male", style = CoachType.BodyStrong, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                )
            }
        }
    }
}

class CoachSetupViewModel(private val deps: CoachUiDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope = scope ?: viewModelScope
    val setup: StateFlow<CoachSetup?> = deps.platform.setupStore.setup.stateIn(this.scope, SharingStarted.Eagerly, null)
    val catalog: StateFlow<List<ExerciseDef>> = deps.pack.map { it.exercises }.stateIn(this.scope, SharingStarted.Eagerly, emptyList())

    val care: StateFlow<CareScreen> =
        deps.platform.training.care.states.map { CareScreen(it.status) }.stateIn(this.scope, SharingStarted.Eagerly, CareScreen.LOADING)

    fun save(s: CoachSetup) = scope.launch { deps.platform.setupStore.save(s) }

    /**
     * Saves and rebuilds the programme for the new kit, limits and days (the old one's history stays). [then] gets true
     * if the setup was saved but the programme can't change now.
     */
    fun saveAndRebuild(s: CoachSetup, then: (paused: Boolean) -> Unit = {}) = scope.launch {
        deps.platform.setupStore.save(s)
        val built = runCatching { deps.platform.training.buildProgram() }
        then(built.exceptionOrNull() is TrainingPausedException)
    }

    suspend fun current(): CoachSetup = deps.platform.setupStore.setup.first()

    private val _addResult = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val addResult: StateFlow<String?> = _addResult

    /** Library › exercise › "Add to a workout": an engine proposal through the store (small ones may apply at once). */
    fun addToWorkout(e: ExerciseDef) = scope.launch {
        if (deps.platform.training.care.gate.current().careMode) {
            _addResult.value = CareCopy.NO_PLAN_CHANGES
            return@launch
        }
        val program = deps.platform.training.activeProgram.first()
        val today = java.time.LocalDate.now(deps.clock)
        val p = dev.avijit.orbithealth.ui.library.addToWorkoutProposal(program, today, e, catalog.value, "add-" + java.util.UUID.randomUUID().toString().take(12))
        _addResult.value = if (p == null) {
            "None of this week's sessions has a ${e.pattern} exercise to swap it for."
        } else deps.platform.proposals.propose(p).fold(
            { s -> if (s.status == dev.avijit.orbithealth.coach.platform.ProposalStatus.APPLIED) "Done: ${p.summary.replaceFirstChar(Char::lowercase)}." else "Suggested: ${p.summary.replaceFirstChar(Char::lowercase)}. Say yes on Plan or in Coach." },
            { if (it is TrainingPausedException) CareCopy.NO_PLAN_CHANGES else "That doesn't fit your kit or limits, so I left your plan as it is." },
        )
    }
}

/** You › Coach: kit, limits, athlete, training days, and how changes are applied. */
@Composable
fun CoachSetupContent(
    setup: CoachSetup,
    catalog: List<ExerciseDef>,
    onChange: (CoachSetup) -> Unit,
    onRebuild: () -> Unit,
    onBack: () -> Unit,
    onMemory: () -> Unit,
    /** You › Coach › Food ("Food you love"). Null hides the row. */
    onFood: (() -> Unit)? = null,
    /** You › Coach › Mode. Null hides the row. */
    onMode: (() -> Unit)? = null,
    onPlaces: (() -> Unit)? = null,
    onRecord: (() -> Unit)? = null,
    onCheckIns: (() -> Unit)? = null,
) {
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader("Coach", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                GroupLabel("Your athlete")
                Segmented(listOf("Female", "Male"), if (setup.athlete == Gender.FEMALE) 0 else 1, { onChange(setup.copy(athlete = if (it == 0) Gender.FEMALE else Gender.MALE)) }, Modifier.fillMaxWidth())
                KitAndLimitsEditor(setup, onChange, catalog)
                GroupLabel("When you like to train")
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("morning" to "Mornings", "lunch" to "Lunchtime", "evening" to "Evenings", null to "It varies").forEach { (wire, label) ->
                        ChoiceChip(label, setup.preferredTime == wire, { onChange(setup.copy(preferredTime = wire)) })
                    }
                }
                GroupLabel("Changes")
                CoachCard(padding = 4.dp) {
                    SwitchRow("Apply small changes myself", "Rest days, meal swaps and small load steps. Big ones always wait for your OK.", setup.autoApplySmall) {
                        onChange(setup.copy(autoApplySmall = it))
                    }
                    SwitchRow("Learn new things from our chats", "Remembered facts are listed in What Orbit knows, and you can forget any.", setup.learnFromChats) {
                        onChange(setup.copy(learnFromChats = it))
                    }
                }
                if (onPlaces != null) dev.avijit.orbithealth.ui.design.LinkRow("Places", "Gyms, home and where else you train", onPlaces, Modifier.padding(top = 12.dp))
                if (onCheckIns != null) dev.avijit.orbithealth.ui.design.LinkRow("Check-ins", "When your coach starts a conversation, and quiet hours", onCheckIns, Modifier.padding(top = 12.dp))
                if (onRecord != null) dev.avijit.orbithealth.ui.design.LinkRow("Your record", "How coaching is going, week by week", onRecord, Modifier.padding(top = 12.dp))
                if (onMode != null) dev.avijit.orbithealth.ui.design.LinkRow("Mode", "Guide, Partner or Commander", onMode, Modifier.padding(top = 12.dp))
                if (onFood != null) dev.avijit.orbithealth.ui.design.LinkRow("Food", "Food you love, diet rules and meal times", onFood, Modifier.padding(top = 12.dp))
                dev.avijit.orbithealth.ui.design.LinkRow("What Orbit knows", "Memory: change or forget anything", onMemory, Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(16.dp))
            }
            GradientButton("Rebuild my programme", onRebuild, Modifier.fillMaxWidth().padding(16.dp))
        }
    }
}

@Composable
fun SwitchRow(title: String, detail: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Switch) { onChange(!on) }.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = CoachType.Body)
            if (detail != null) Text(detail, style = CoachType.Tiny)
        }
        OrbitToggle(on, onChange, Modifier.semantics { contentDescription = title })
    }
}

// ---- Memory ----

data class MemoryUi(val facts: List<MemoryFact> = emptyList(), val setup: CoachSetup? = null, val loaded: Boolean = false)

class MemoryViewModel(private val deps: CoachUiDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope = scope ?: viewModelScope
    val state: StateFlow<MemoryUi> = kotlinx.coroutines.flow.combine(deps.platform.memory.facts, deps.platform.setupStore.setup) { f, s -> MemoryUi(f, s, true) }
        .stateIn(this.scope, SharingStarted.Eagerly, MemoryUi())

    fun forget(uid: String) = scope.launch { deps.platform.memory.forget(uid) }
    fun forgetAll() = scope.launch { deps.platform.memory.forgetAll() }
    fun setLearning(on: Boolean) = scope.launch {
        val s = deps.platform.setupStore.setup.first()
        deps.platform.setupStore.save(s.copy(learnFromChats = on))
    }
}

/** What your coach remembers (Memory.dc.html): learning switch, about you, remembered facts with Forget, forget all. */
@Composable
fun MemoryContent(state: MemoryUi, goal: String?, onBack: () -> Unit, onForget: (String) -> Unit, onForgetAll: () -> Unit, onLearning: (Boolean) -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.UK)
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            ScreenHeader("What Orbit knows", onBack, Modifier.padding(top = 18.dp))
            Text(
                "Your coach uses this to personalise your plan. It's stored on your phone and your own server. Change or forget anything.",
                style = CoachType.Body.copy(color = CoachColors.Soft), modifier = Modifier.padding(top = 14.dp),
            )
            CoachCard(Modifier.padding(top = 16.dp), padding = 4.dp) {
                SwitchRow("Learn new things from our chats", null, state.setup?.learnFromChats ?: true, onLearning)
            }
            GroupLabel("About you")
            CoachCard(padding = 16.dp) {
                val s = state.setup
                val rows = listOfNotNull(
                    goal?.let { "Goal" to it },
                    s?.let { "Trains" to "${CoachCopy.whereName(it.defaultWhere)}, ${it.trainingDays.size} days" + (it.preferredTime?.let { t -> ", ${t}s" } ?: "") },
                    s?.limits?.let { l -> listOfNotNull("knees".takeIf { l.knees }, "lower back".takeIf { l.back }, "wrists".takeIf { l.wrists }, "no jumping".takeIf { l.noJumping }).takeIf { it.isNotEmpty() }?.let { "Go easy on" to it.joinToString(", ") } },
                )
                rows.forEachIndexed { i, (k, v) ->
                    Row(Modifier.padding(top = if (i == 0) 0.dp else 12.dp)) {
                        Text(k, style = CoachType.Small, modifier = Modifier.weight(0.35f))
                        Text(v, style = CoachType.Body, modifier = Modifier.weight(0.65f))
                    }
                }
            }
            val notes = state.facts.filter { it.kind != "pattern" }
            val patterns = state.facts.filter { it.kind == "pattern" }
            GroupLabel("Remembered from chats")
            if (notes.isEmpty()) Text("Nothing yet. When you tell me something worth keeping, it shows here.", style = CoachType.Small, modifier = Modifier.padding(horizontal = 4.dp))
            notes.forEach { f -> FactRow(f.text, fmt.format(f.updatedAt.atZone(java.time.ZoneId.systemDefault())), onForget = { onForget(f.uid) }) }
            if (patterns.isNotEmpty()) {
                GroupLabel("Patterns I've noticed")
                patterns.forEach { f -> FactRow(f.text, "An observation, not a diagnosis", onForget = { onForget(f.uid) }) }
            }
            if (state.facts.isNotEmpty()) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 24.dp).heightIn(min = 48.dp).clickable(role = Role.Button) { confirm = true },
                    contentAlignment = Alignment.Center,
                ) { Text("Forget everything Orbit has learned", style = CoachType.Body.copy(color = CoachColors.PinkText)) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Forget everything?") },
            text = { Text("Orbit forgets every fact it has learned, here and on your server. Your plan, workouts and health data stay.") },
            confirmButton = { TextButton(onClick = { confirm = false; onForgetAll() }) { Text("Forget everything") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun FactRow(text: String, detail: String, onForget: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(18.dp)).background(CoachColors.Card).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = CoachType.Body)
            Text(detail, style = CoachType.Tiny)
        }
        BackButton(onForget, symbol = OrbitSymbol.Close, label = "Forget: $text")
    }
}
