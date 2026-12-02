package dev.avijit.orbithealth.ui.onboarding

import android.Manifest
import dev.avijit.orbithealth.ui.theme.OrbitAccent
import android.app.Activity
import android.content.ActivityNotFoundException
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.coach.ActivityLevel
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.ReminderScheduler
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.sync.BatteryOptimization
import dev.avijit.orbithealth.ui.coach.GoalsMath
import dev.avijit.orbithealth.ui.coach.GoalsViewModel
import dev.avijit.orbithealth.ui.design.CoachSecondary
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListGroupLabel
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitIconButton
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.SegmentedPill
import dev.avijit.orbithealth.ui.components.StepperRow
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.TintedCardDefaults
import dev.avijit.orbithealth.ui.design.CoachPrimary
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.home.Mood
import dev.avijit.orbithealth.ui.home.MoodOrb
import dev.avijit.orbithealth.ui.sky.Sky
import dev.avijit.orbithealth.ui.sky.SkyKind
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.ui.theme.lineBox
import java.time.LocalDate
import java.time.Period
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

/** The setup steps, for the progress constellation (Welcome is step 1 and shows none). */
internal val OnboardingSteps = SetupStep.COUNT

/** Onboarding's content column never stretches past this (the Fold's inner screen, tablets). */
internal val OnboardingMaxWidth = 520.dp

/** From this width (the Fold's inner screen, tablets) a step is two panes: the sky and title left, the step right. */
internal val OnboardingTwoPaneWidth = 600.dp

/**
 * One onboarding step: a First light header whose sun climbs a little with each [step] (so the steps read as one
 * sunrise), the progress constellation, an eyebrow and a title with its [italic] accent word (the light violet span),
 * then scrolling [content] and the pinned [bottom] buttons in thumb reach. [onLater] adds "Finish later" to the header.
 * On a wide window the header becomes a left pane beside the step, so the inner screen shows the whole step at once.
 */
@Composable
internal fun StepFrame(
    step: Int,
    eyebrow: String,
    title: String,
    italic: String,
    lead: String,
    onBack: (() -> Unit)?,
    bottom: @Composable ColumnScope.() -> Unit,
    titleAfter: String = "",
    onLater: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Coach look (Intake.dc.html / PlanReady.dc.html): the night ground with its glow, a back square, the step bar,
    // "Finish later", then the eyebrow, the title with its violet accent and the lead; content scrolls, buttons pin.
    val header: @Composable ColumnScope.() -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onBack != null) dev.avijit.orbithealth.ui.design.BackButton(onBack) else Spacer(Modifier.size(44.dp))
            if (step > 0) dev.avijit.orbithealth.ui.design.StepBar(step, OnboardingSteps, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
            // Takes what is left (never pushing the bar off), wrapping to two lines at large font scales.
            if (onLater != null) LaterButton(onLater, Modifier.weight(0.6f, fill = false))
        }
        Column(Modifier.padding(horizontal = OnboardingGutter).padding(top = 18.dp)) {
            Text(eyebrow, style = dev.avijit.orbithealth.ui.design.CoachType.Eyebrow, modifier = Modifier.livingEnter(0))
            Text(
                buildAnnotatedString {
                    append(title)
                    withStyle(androidx.compose.ui.text.SpanStyle(color = dev.avijit.orbithealth.ui.design.CoachColors.Violet)) { append(italic) }
                    append(titleAfter)
                },
                style = dev.avijit.orbithealth.ui.design.CoachType.H1,
                modifier = Modifier.padding(top = 8.dp).livingEnter(60).semantics { heading() },
            )
            Text(
                lead, style = dev.avijit.orbithealth.ui.design.CoachType.Body.copy(color = dev.avijit.orbithealth.ui.design.CoachColors.Soft),
                modifier = Modifier.padding(top = 10.dp, end = 12.dp).livingEnter(120),
            )
        }
    }
    dev.avijit.orbithealth.ui.design.CoachGround(glow = true) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            if (maxWidth >= OnboardingTwoPaneWidth) {
                Row(Modifier.fillMaxSize().statusBarsPadding()) {
                    Column(Modifier.weight(0.44f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 32.dp), content = header)
                    Column(Modifier.weight(0.56f).fillMaxHeight().imePadding().navigationBarsPadding()) {
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).align(Alignment.CenterHorizontally)
                                .widthIn(max = OnboardingMaxWidth).fillMaxWidth().padding(horizontal = OnboardingGutter).padding(top = 16.dp, bottom = 16.dp),
                            content = content,
                        )
                        Column(
                            Modifier.align(Alignment.CenterHorizontally).widthIn(max = OnboardingMaxWidth).fillMaxWidth()
                                .padding(horizontal = OnboardingGutter).padding(top = 8.dp, bottom = 16.dp),
                            content = bottom,
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = OnboardingMaxWidth).fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), content = header)
                        Column(
                            Modifier.align(Alignment.CenterHorizontally).widthIn(max = OnboardingMaxWidth).fillMaxWidth()
                                .padding(horizontal = OnboardingGutter).padding(top = 8.dp, bottom = 16.dp),
                            content = content,
                        )
                    }
                    Column(
                        Modifier.align(Alignment.CenterHorizontally).widthIn(max = OnboardingMaxWidth).fillMaxWidth()
                            .padding(horizontal = OnboardingGutter).padding(top = 8.dp, bottom = 16.dp),
                        content = bottom,
                    )
                }
            }
        }
    }
}

/** "Finish later" in a step's header: always there, never the primary action. */
@Composable
internal fun LaterButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Finish later", style = dev.avijit.orbithealth.ui.design.CoachType.Small.copy(color = dev.avijit.orbithealth.ui.design.CoachColors.Lilac),
            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

/**
 * A step that is already set up: a "Done" card listing what is stored. Its buttons are "Keep" (writes nothing) and
 * "Change" (opens the editor), placed by the caller in the step's bottom.
 */
@Composable
internal fun AlreadySetCard(title: String, rows: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Optimal, modifier.fillMaxWidth().padding(top = 12.dp), amount = 0.08f, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(26.dp).clip(CircleShape).background(Brush.linearGradient(listOf(OrbitPalette.Violet, OrbitPalette.Pink))),
                contentAlignment = Alignment.Center,
            ) { Symbol(OrbitSymbol.Check, size = 16.dp, strokeWidth = 2.4f, tint = OrbitPalette.OnInk) }
            Spacer(Modifier.width(12.dp))
            Text(title, style = OrbitTypography.BodyStrong)
        }
        rows.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(k, style = OrbitTypography.Meta, modifier = Modifier.weight(1f))
                Text(v, style = OrbitTypography.Body)
            }
        }
    }
}

/** Keep (primary) and Change (ghost), for a step that is already set up. */
@Composable
internal fun ColumnScope.KeepOrChange(onKeep: () -> Unit, onChange: () -> Unit, keep: String = "Keep") {
    CoachPrimary(keep, onKeep, Modifier.fillMaxWidth())
    Spacer(Modifier.height(8.dp))
    CoachSecondary("Change", onChange, Modifier.fillMaxWidth())
}

/** The step planets on a thread: the done ones lit violet → pink, the current one larger with a halo. */
@Composable
internal fun Constellation(step: Int, modifier: Modifier = Modifier) {
    Canvas(
        modifier.size(width = 112.dp, height = 20.dp).semantics { contentDescription = "Step $step of $OnboardingSteps" },
    ) {
        val n = OnboardingSteps
        val gap = size.width / (n - 1).coerceAtLeast(1)
        val y = size.height / 2
        drawLine(OrbitPalette.Ink.copy(alpha = 0.18f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        val litTo = gap * (step - 1).coerceAtLeast(0)
        drawLine(
            Brush.horizontalGradient(listOf(OrbitPalette.Violet, OrbitPalette.Pink), 0f, litTo.coerceAtLeast(1f)),
            Offset(0f, y), Offset(litTo, y), 1.5.dp.toPx(),
        )
        for (i in 0 until n) {
            val x = gap * i
            val c = Offset(x.coerceIn(5.dp.toPx(), size.width - 5.dp.toPx()), y)
            val s = i + 1
            when {
                s < step -> drawCircle(OrbitPalette.Violet, 3.dp.toPx(), c)
                s == step -> {
                    drawCircle(Brush.radialGradient(listOf(OrbitPalette.Pink.copy(alpha = 0.55f), Color.Transparent), c, 9.dp.toPx()), 9.dp.toPx(), c)
                    drawCircle(Brush.radialGradient(listOf(Color.White, OrbitPalette.Pink), c, 5.dp.toPx()), 4.5.dp.toPx(), c)
                }
                else -> drawCircle(OrbitPalette.Ink.copy(alpha = 0.35f), 2.5.dp.toPx(), c)
            }
        }
    }
}

/** A large selectable card with a glyph disc, a feeling word in serif and a short why. */
@Composable
internal fun FeelingCard(
    word: String,
    detail: String,
    hue: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: OrbitSymbol? = null,
    role: Role = Role.Checkbox,
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) Brush.linearGradient(listOf(hue.copy(alpha = 0.26f), OrbitPalette.Pink.copy(alpha = 0.06f)))
                else Brush.linearGradient(listOf(OrbitPalette.Ink.copy(alpha = 0.05f), OrbitPalette.Ink.copy(alpha = 0.03f))),
            )
            .border(1.dp, if (selected) hue.copy(alpha = 0.7f) else OrbitPalette.HairlineWarm, shape)
            .clickable(remember { MutableInteractionSource() }, indication = null, role = role, onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = selected; stateDescription = if (selected) "Chosen" else "Not chosen" }
            .heightIn(min = 68.dp)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape)
                .background(Brush.radialGradient(listOf(hue.copy(alpha = if (selected) 0.9f else 0.35f), hue.copy(alpha = 0.08f))))
                .border(1.dp, hue.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Symbol(OrbitSymbol.Check, size = 20.dp, strokeWidth = 2.4f, tint = OrbitPalette.OnInk)
            else if (symbol != null) Symbol(symbol, size = 20.dp, strokeWidth = 1.7f, tint = OrbitPalette.Ink)
        }
        Column(Modifier.weight(1f)) {
            Text(word, style = OrbitTypography.H2)
            Text(detail, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Feeling → goal: the itch, in the user's words, mapped onto what the coach plans for. */
internal object Feelings {
    data class Feeling(val word: String, val detail: String, val goal: GoalKind, val hue: Color, val symbol: OrbitSymbol)

    val all = listOf(
        Feeling("Rested", "Steadier sleep and an easy wind-down", GoalKind.SLEEP_BETTER, OrbitPalette.SleepB, OrbitSymbol.Sleep),
        Feeling("Energised", "More movement through the day", GoalKind.MOVE_MORE, OrbitPalette.ActivityB, OrbitSymbol.Steps),
        Feeling("Lighter", "Lose fat gently, with a small daily gap", GoalKind.LOSE_FAT, OrbitPalette.ActivityA, OrbitSymbol.Flame),
        Feeling("Stronger", "Build muscle with protein and training", GoalKind.BUILD_MUSCLE, OrbitPalette.HeartA, OrbitSymbol.Run),
        Feeling("Steady", "Keep weight and waist where they are", GoalKind.MAINTAIN, OrbitPalette.ReadinessA, OrbitSymbol.Lotus),
    )
}

/**
 * Step 3, "How do you want to **feel**?": the goals (multi-select, pre-chosen from the coach's paved path or the user's
 * own), a target weight when a weight goal is chosen, and the usual wake time. When goals are already stored
 * ([done]) the step opens on a summary with Keep (nothing is written) or Change.
 */
@Composable
fun FeelScreen(
    vm: GoalsViewModel,
    onNext: () -> Unit,
    onBack: () -> Unit,
    done: Boolean = false,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.GOALS.number,
) {
    val st by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var saving by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(!done) }
    StepFrame(
        step = step, eyebrow = "Your goals", title = "How do you want to ", italic = "feel", titleAfter = "?",
        lead = if (editing) "Pick one or more. Orbit turns them into a short daily plan you can change any time."
        else "These are your goals now. Keep them, or change them.",
        onBack = onBack, onLater = onLater,
        bottom = {
            if (!editing) {
                KeepOrChange(onKeep = onNext, onChange = { editing = true })
            } else {
                CoachPrimary("Continue", {
                    focus.clearFocus()
                    saving = true
                    // Cleared again so Back from the next step finds Continue enabled.
                    scope.launch { try { vm.save(); onNext() } finally { saving = false } }
                }, Modifier.fillMaxWidth(), enabled = st.loaded, busy = saving, busyText = "Saving…")
                if (!done) {
                    // Saving goals switches the coach reminders on; "Not now" leaves them unchosen (and off).
                    Spacer(Modifier.height(8.dp))
                    CoachSecondary("Not now", { focus.clearFocus(); onNext() }, Modifier.fillMaxWidth())
                }
            }
        },
    ) {
        if (!st.loaded) return@StepFrame
        if (!editing) {
            AlreadySetCard(
                "Goals set",
                buildList {
                    add("Aiming to feel" to Feelings.all.filter { it.goal in st.goals.kinds }.joinToString(", ") { it.word })
                    st.goals.targetWeightKg?.let { add("Target weight" to "${GoalsMath.kg(it)} kg") }
                    add("Usual wake time" to st.goals.wakeTime.toString())
                },
                Modifier.livingEnter(160),
            )
            return@StepFrame
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 12.dp)) {
            Feelings.all.forEachIndexed { i, f ->
                FeelingCard(
                    f.word, f.detail, f.hue, f.goal in st.goals.kinds, { vm.toggle(f.goal) },
                    Modifier.livingEnter(160 + i * 50), symbol = f.symbol,
                )
            }
        }
        AnimatedVisibility(st.goals.hasWeightGoal, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column {
                ListGroupLabel("Target weight · optional", gutter = 0.dp)
                ListCard {
                    StepperRow(
                        label = "Target", unit = "kg", value = st.targetText, error = null, first = true, last = true,
                        onValue = vm::setTarget,
                        onStep = { d ->
                            val now = GoalsMath.parseKg(st.targetText) ?: 70.0
                            vm.setTarget(GoalsMath.kg((now + d).coerceIn(30.0, 250.0)))
                        },
                        onDone = { focus.clearFocus() },
                    )
                }
            }
        }
        ListGroupLabel("You usually wake at", Modifier.livingEnter(420), gutter = 0.dp)
        ListCard(Modifier.livingEnter(420)) {
            StepperRow(
                label = "Wake time", unit = "", value = st.goals.wakeTime.toString(), error = null, first = true, last = true,
                readOnly = true, onValue = {}, onStep = vm::stepWake,
            )
        }
        Text(
            "The wake time sets your morning weigh-in and quiet hours. Lighter, Stronger and Steady add meals, weigh-ins " +
                "and a weekly waist check to your plan.",
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** The typed birth year: four digits within the allowed ages (13–100). */
object BirthYear {
    fun parse(text: String, min: Int, max: Int): Int? = text.takeIf { it.length == 4 }?.toIntOrNull()?.takeIf { it in min..max }
    fun error(text: String, min: Int, max: Int): String? = when {
        text.isEmpty() -> "Enter the year you were born"
        parse(text, min, max) == null -> "Year must be $min–$max"
        else -> null
    }
}

/** Age in whole years on [today] (the ring and the body-composition maths use it). */
internal fun ageOn(birth: LocalDate, today: LocalDate): Int = Period.between(birth, today).years

/** The paved-path birthday: 1 January, 35 years ago (the default profile's age). */
internal fun defaultBirthday(today: LocalDate): LocalDate = LocalDate.of(today.year - 35, 1, 1)

/** A typed day or month: digits only, at most two; null until it is a whole number in [range]. */
internal object DatePart {
    fun clean(text: String): String = text.filter(Char::isDigit).take(2)
    fun parse(text: String, range: IntRange): Int? = text.toIntOrNull()?.takeIf { it in range }
}

/**
 * Step 2, "Your **profile**": optional name, the birthday (day, month and year, each typed or stepped), sex
 * (optional), height, weight and how active you are, all pre-filled (the latest weigh-in is the weight default).
 * Saved on this phone only; a ring paired next is set up with the same values. With a stored profile ([done]) the step
 * opens on a summary: Keep writes nothing, Change opens the fields.
 */
@Composable
fun AboutYouScreen(
    vm: OnboardingViewModel,
    onNext: () -> Unit,
    onBack: () -> Unit,
    today: LocalDate = LocalDate.now(),
    initialBirth: LocalDate = defaultBirthday(today),
    /** The stored activity level; null when never answered (the summary says "Not set", the editor starts on the default). */
    activity: ActivityLevel? = null,
    onSaveActivity: suspend (ActivityLevel) -> Unit = {},
    done: Boolean = false,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.PROFILE.number,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf(!done) }
    var birthEpoch by rememberSaveable { mutableStateOf(initialBirth.toEpochDay()) }
    val birth = LocalDate.ofEpochDay(birthEpoch)
    var level by rememberSaveable { mutableStateOf(activity ?: ActivityLevel.DEFAULT) }
    var saving by remember { mutableStateOf(false) }
    val minBirth = today.minusYears(100)
    val maxBirth = today.minusYears(13)
    // Every part is typed (steppers are the secondary way); a half-typed part waits until it is a valid one.
    var dayText by rememberSaveable { mutableStateOf(birth.dayOfMonth.toString()) }
    var monthText by rememberSaveable { mutableStateOf(birth.monthValue.toString()) }
    var yearText by rememberSaveable { mutableStateOf(birth.year.toString()) }
    fun setBirth(d: LocalDate) {
        val c = if (d.isBefore(minBirth)) minBirth else if (d.isAfter(maxBirth)) maxBirth else d
        birthEpoch = c.toEpochDay()
        dayText = c.dayOfMonth.toString()
        monthText = c.monthValue.toString()
        yearText = c.year.toString()
        vm.setAge(ageOn(c, today).toString())
    }
    val yearError = BirthYear.error(yearText, minBirth.year, maxBirth.year)
    val monthError = if (DatePart.parse(monthText, 1..12) == null) "Month is 1–12" else null
    val dayError = if (DatePart.parse(dayText, 1..YearMonth.of(birth.year, birth.month).lengthOfMonth()) == null) "Not a day in that month" else null
    LaunchedEffect(Unit) { vm.setAge(ageOn(birth, today).toString()) }
    val sexes = listOf(Sex.FEMALE to "Female", Sex.MALE to "Male", Sex.UNSPECIFIED to "Prefer not to say")

    StepFrame(
        step = step, eyebrow = "A few basics", title = "Your ", italic = "profile",
        lead = if (editing) "These tune calories, distance and body composition. They stay on this phone."
        else "This is what Orbit knows about you. Keep it, or change anything.",
        onBack = onBack, onLater = onLater,
        bottom = {
            if (!editing) {
                KeepOrChange(onKeep = onNext, onChange = { editing = true })
            } else {
                CoachPrimary("Continue", {
                    focus.clearFocus()
                    if (yearError != null || monthError != null || dayError != null) return@CoachPrimary
                    saving = true
                    scope.launch {
                        val ok = vm.saveAboutYou(birth)
                        if (ok) onSaveActivity(level)
                        saving = false
                        if (ok) onNext()
                    }
                }, Modifier.fillMaxWidth(), busy = saving, busyText = "Saving…")
            }
        },
    ) {
        if (!editing) {
            AlreadySetCard(
                "Profile saved",
                listOf(
                    "Name" to s.name.ifBlank { "Not given" },
                    "Birthday" to "${birth.dayOfMonth} ${birth.month.getDisplayName(TextStyle.SHORT, Locale.UK)} ${birth.year} · ${ageOn(birth, today)}",
                    "Height" to "${s.profile.height} cm",
                    "Weight" to "${s.profile.weight} kg",
                    "Sex" to (sexes.firstOrNull { it.first == s.profile.sex }?.second ?: "Prefer not to say"),
                    "Activity" to (activity?.label ?: "Not set"),
                ),
                Modifier.livingEnter(160),
            )
            return@StepFrame
        }
        ListGroupLabel("What should we call you? · optional", Modifier.livingEnter(160), gutter = 0.dp)
        dev.avijit.orbithealth.ui.design.CoachTintCard(
            OrbitPalette.Ink, Modifier.fillMaxWidth().livingEnter(160), amount = TintedCardDefaults.NeutralAmount,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        ) {
            BasicTextField(
                value = s.name,
                onValueChange = vm::setName,
                singleLine = true,
                textStyle = OrbitTypography.Value,
                cursorBrush = SolidColor(OrbitPalette.Violet),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics { contentDescription = "Your name" },
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (s.name.isEmpty()) Text("Your first name", style = OrbitTypography.Value.copy(color = OrbitPalette.Ink.copy(alpha = 0.35f)))
                        field()
                    }
                },
            )
        }
        ListGroupLabel("Birthday", Modifier.livingEnter(200), gutter = 0.dp)
        ListCard(Modifier.livingEnter(200)) {
            val ym = YearMonth.of(birth.year, birth.month)
            StepperRow(
                label = "Day", unit = "", value = dayText, error = dayError, first = true,
                onValue = { t ->
                    dayText = DatePart.clean(t)
                    DatePart.parse(dayText, 1..ym.lengthOfMonth())?.let { d -> setBirth(birth.withDayOfMonth(d)) }
                },
                onStep = { d -> setBirth(birth.withDayOfMonth(((birth.dayOfMonth - 1 + d).mod(ym.lengthOfMonth())) + 1)) },
            )
            StepperRow(
                label = "Month", unit = birth.month.getDisplayName(TextStyle.SHORT, Locale.UK), value = monthText, error = monthError, first = false,
                onValue = { t ->
                    monthText = DatePart.clean(t)
                    DatePart.parse(monthText, 1..12)?.let { m ->
                        val len = YearMonth.of(birth.year, m).lengthOfMonth()
                        setBirth(LocalDate.of(birth.year, m, birth.dayOfMonth.coerceAtMost(len)))
                    }
                },
                onStep = { d -> setBirth(birth.plusMonths(d.toLong())) },
            )
            StepperRow(
                label = "Year", unit = "", value = yearText, error = yearError, first = false, last = true, fieldWidth = 76.dp,
                onValue = { t ->
                    yearText = t.filter(Char::isDigit).take(4)
                    BirthYear.parse(yearText, minBirth.year, maxBirth.year)?.let { y -> setBirth(birth.withYear(y)) }
                },
                onStep = { d -> setBirth(birth.plusYears(d.toLong())) },
                onDone = { focus.clearFocus() },
            )
        }
        Text("You're ${ageOn(birth, today)}.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp))
        ListGroupLabel("Your body", Modifier.livingEnter(240), gutter = 0.dp)
        ListCard(Modifier.livingEnter(240)) {
            StepperRow(
                label = "Height", unit = "cm", value = s.profile.height, error = s.profileErrors.height, first = true,
                onValue = vm::setHeight, onStep = vm::stepHeight,
            )
            StepperRow(
                label = "Weight", unit = "kg", value = s.profile.weight, error = s.profileErrors.weight, first = false,
                onValue = vm::setWeight, onStep = vm::stepWeight, last = true, onDone = { focus.clearFocus() },
            )
        }
        ListGroupLabel("Sex · optional", Modifier.livingEnter(280), gutter = 0.dp)
        SegmentedPill(
            options = sexes.map { it.second },
            selected = sexes.indexOfFirst { it.first == s.profile.sex }.coerceAtLeast(0),
            onSelect = { vm.setSex(sexes[it].first) },
            modifier = Modifier.livingEnter(280),
        )
        Text("Used only for body-composition and calorie maths.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 8.dp))
        ListGroupLabel("How active are you?", Modifier.livingEnter(320), gutter = 0.dp)
        ListCard(Modifier.livingEnter(320)) {
            ActivityLevel.entries.forEachIndexed { i, a ->
                ListRow(
                    a.label, first = i == 0, caption = a.detail,
                    modifier = Modifier.semantics { selected = a == level },
                    onClick = { level = a },
                    trailing = { RadioMark(a == level) },
                )
            }
        }
        Text("Until a ring counts your steps, this sets the activity part of your calorie guide.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 8.dp))
    }
}

/** A radio dot in the brand violet. */
@Composable
internal fun RadioMark(on: Boolean) {
    Box(
        Modifier.size(22.dp).clip(CircleShape).border(1.5.dp, if (on) OrbitPalette.Violet else OrbitPalette.Ink.copy(alpha = 0.3f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (on) Box(Modifier.size(12.dp).clip(CircleShape).background(Brush.linearGradient(listOf(OrbitPalette.Violet, OrbitPalette.Pink))))
    }
}

/** Which devices the user has (kept for the ring-or-scale wiring and older tests). */
enum class DeviceChoice { RING, SCALE }

/** What each device unlocks, for its card. */
internal object DeviceUnlocks {
    val ring = listOf("Sleep", "Heart rate", "HRV", "SpO₂", "Readiness", "Steps", "Stress")
    val scale = listOf("Weight", "Body fat", "Muscle", "Water", "Trends")
    val ringGuide = listOf(
        "Charge it for a few minutes, so it's awake.",
        "Put it on, or hold it next to the phone.",
        "Close the ring's own app if it's open: only one app can talk to it at a time.",
    )
    val scaleGuide = listOf(
        "Put the scale on a hard, flat floor.",
        "Tap Weigh in now, then step on barefoot.",
        "Stand still until the number settles. Your first weigh-in pairs it.",
    )
}

/**
 * Step 4, "Your **devices**": a card each for a smart ring, a body scale and "I don't have one yet", with what each
 * unlocks. A paired device shows Connected. Connect opens a short guide on the card, then the existing pairing flow
 * (Pair and Saying hello for a ring, Weigh in for a scale), which returns here. No device is a first-class path.
 * [healthConnect] is the slot for the Health Connect step (the parallel lane's `HealthConnectSetup(onDone)`).
 */
@Composable
fun DevicesScreen(
    bridgeMode: Boolean,
    ringConnected: Boolean,
    ringLabel: String?,
    scaleConnected: Boolean,
    scaleLabel: String?,
    onConnectRing: () -> Unit,
    onConnectScale: () -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.DEVICES.number,
    healthConnect: (@Composable (onDone: () -> Unit) -> Unit)? = null,
    /** Content pack storefront cards (Orbit devices, partner list), shown under "I don't have one yet". */
    storefront: List<dev.avijit.orbithealth.content.StorefrontItem> = emptyList(),
    onStorefront: (String) -> Unit = {},
) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var none by rememberSaveable { mutableStateOf(false) }
    val gate = rememberBluetoothGate(bridgeMode, onConnectRing)
    val any = ringConnected || scaleConnected
    StepFrame(
        step = step, eyebrow = "Optional", title = "Your ", italic = "devices",
        lead = if (any) "Here's what's connected. Add another, or carry on." else "Orbit works on its own. Add a ring or a scale now, or any time later from Me.",
        onBack = onBack, onLater = onLater,
        bottom = {
            AnimatedVisibility(gate.blocker != BluetoothBlocker.None, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column(Modifier.padding(bottom = 12.dp)) { BluetoothExplanation(gate) }
            }
            // One warm button: the open guide's action (in thumb reach), else Continue.
            when {
                open == DeviceChoice.RING.name && !ringConnected -> CoachPrimary("Find my ring", gate.start, Modifier.fillMaxWidth())
                open == DeviceChoice.SCALE.name && !scaleConnected -> CoachPrimary("Weigh in now", onConnectScale, Modifier.fillMaxWidth())
                else -> CoachPrimary(if (any) "Continue" else if (none) "Continue without devices" else "Continue", onNext, Modifier.fillMaxWidth())
            }
            Footer(if (open == DeviceChoice.RING.name) "Bluetooth is used only to talk to your ring, never for location." else "Nothing is asked for until you need it.")
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 12.dp)) {
            DeviceCard(
                title = "A smart ring", hue = OrbitPalette.Violet, symbol = OrbitSymbol.Me,
                unlocks = DeviceUnlocks.ring, connected = ringConnected, connectedLabel = ringLabel,
                guide = DeviceUnlocks.ringGuide, guideOpen = open == DeviceChoice.RING.name,
                onOpen = { none = false; open = if (open == DeviceChoice.RING.name) null else DeviceChoice.RING.name },
                modifier = Modifier.livingEnter(160),
            )
            DeviceCard(
                title = "A body scale", hue = OrbitPalette.Optimal, symbol = OrbitSymbol.Gauge,
                unlocks = DeviceUnlocks.scale, connected = scaleConnected, connectedLabel = scaleLabel,
                guide = DeviceUnlocks.scaleGuide, guideOpen = open == DeviceChoice.SCALE.name,
                onOpen = { none = false; open = if (open == DeviceChoice.SCALE.name) null else DeviceChoice.SCALE.name },
                modifier = Modifier.livingEnter(210),
            )
            if (!any) {
                FeelingCard(
                    "I don't have one yet", "Log weight by hand, plus food, water and daily check-ins. Add a device any time.",
                    OrbitPalette.ReadinessA, none, { none = !none; if (none) open = null },
                    Modifier.livingEnter(260), symbol = OrbitSymbol.Lotus, role = Role.RadioButton,
                )
            }
        }
        if (healthConnect != null) {
            ListGroupLabel("Health Connect: share weight, meals and sleep with other apps (optional)", gutter = 0.dp)
            healthConnect {}
        }
        if (storefront.isNotEmpty() && !any) {
            ListGroupLabel("Looking for a device? These work with Orbit", gutter = 0.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                storefront.sortedByDescending { it.tier }.forEach { dev.avijit.orbithealth.ui.you.StorefrontCard(it, onStorefront) }
            }
        }
    }
}

/** A device: glyph, name, Connected or Connect, what it unlocks, and (when opened) its numbered guide. */
@Composable
private fun DeviceCard(
    title: String,
    hue: Color,
    symbol: OrbitSymbol,
    unlocks: List<String>,
    connected: Boolean,
    connectedLabel: String?,
    guide: List<String>,
    guideOpen: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(listOf(hue.copy(alpha = if (connected || guideOpen) 0.20f else 0.08f), OrbitPalette.Pink.copy(alpha = 0.04f))))
            .border(1.dp, if (connected || guideOpen) hue.copy(alpha = 0.6f) else OrbitPalette.HairlineWarm, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(Brush.radialGradient(listOf(hue.copy(alpha = if (connected) 0.9f else 0.35f), hue.copy(alpha = 0.08f))))
                    .border(1.dp, hue.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (connected) Symbol(OrbitSymbol.Check, size = 20.dp, strokeWidth = 2.4f, tint = OrbitPalette.OnInk)
                else Symbol(symbol, size = 20.dp, strokeWidth = 1.7f, tint = OrbitPalette.Ink)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { stateDescription = if (connected) "Connected" else "Not connected" }) {
                Text(title, style = OrbitTypography.H2)
                Text(
                    if (connected) "Connected" + (connectedLabel?.let { " · $it" } ?: "") else "Not connected",
                    style = OrbitTypography.Meta.copy(color = if (connected) OrbitPalette.Optimal else OrbitPalette.Ink2),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (!connected) CoachSecondary(if (guideOpen) "Close" else "Connect", onOpen, contentPadding = 14.dp)
        }
        Text(
            "Unlocks " + unlocks.joinToString(" · "),
            style = OrbitTypography.Meta.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(top = 12.dp),
        )
        AnimatedVisibility(guideOpen && !connected, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(top = 14.dp)) {
                guide.forEachIndexed { i, line ->
                    Row(Modifier.padding(top = if (i == 0) 0.dp else 10.dp), verticalAlignment = Alignment.Top) {
                        Text("${i + 1}", style = OrbitTypography.Label.copy(color = OrbitPalette.Violet), modifier = Modifier.width(22.dp))
                        Text(line, style = OrbitTypography.Body.copy(color = OrbitPalette.InkSky2))
                    }
                }
            }
        }
    }
}

@Composable
private fun BluetoothExplanation(gate: BluetoothGate) {
    val context = LocalContext.current
    when (gate.blocker) {
        BluetoothBlocker.None -> Unit
        BluetoothBlocker.PermissionDenied -> ExplanationCard(
            title = "Bluetooth access needed",
            body = "Orbit Health uses Bluetooth only to talk to your ring. It never uses it to find your location, and nothing leaves this phone.",
            first = "Try again" to gate.start,
            second = "Open settings" to { runCatching { context.startActivity(OnboardingPermissions.appSettingsIntent(context)) } },
        )
        BluetoothBlocker.BluetoothOff -> ExplanationCard(
            title = "Bluetooth is off",
            body = "Turn Bluetooth on so Orbit Health can find your ring nearby.",
            first = "Turn on Bluetooth" to gate.start,
            second = "Open settings" to {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
        )
    }
}

/**
 * Step 4b, after Pair: "Saying *hello*". Sends the About-you profile to the chosen ring in the final handshake
 * ([OnboardingViewModel.finish]), saves it, starts sync and asks once for the battery exemption. A failure offers
 * another try or carrying on without the ring (it can be added from Me).
 */
@Composable
fun RingHelloScreen(
    vm: OnboardingViewModel,
    step: Int,
    onDone: () -> Unit,
    onSkip: () -> Unit,
    onBack: () -> Unit,
    /** Loads the stored About you into [vm] first (after process death it starts from defaults). */
    prefill: suspend () -> Unit = {},
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val batteryPrompt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.onBatteryPromptHandled() }
    LaunchedEffect(Unit) {
        prefill()
        val now = vm.state.value
        if (!now.completed && !now.finishing) vm.finish()
    }
    LaunchedEffect(s.askBatteryExemption) {
        if (s.askBatteryExemption) {
            try { batteryPrompt.launch(BatteryOptimization.requestIntent(context)) } catch (e: ActivityNotFoundException) { vm.onBatteryPromptHandled() }
        }
    }
    LaunchedEffect(s.completed) { if (s.completed) onDone() }
    // Always handled here: Back during the handshake is swallowed instead of leaving the step mid-pairing.
    BackHandler { if (!s.finishing) onBack() }
    StepFrame(
        step = step, eyebrow = "Your ring", title = "Saying ", italic = "hello",
        lead = "Setting the ring up with your details. Keep it close to the phone.",
        onBack = if (s.finishing) null else onBack,
        bottom = {
            if (s.finishError != null) {
                CoachPrimary("Try again", vm::finish, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                CoachSecondary("Carry on without the ring", onSkip, Modifier.fillMaxWidth())
            } else {
                CoachPrimary("Connecting…", {}, Modifier.fillMaxWidth(), busy = true, busyText = "Connecting to your ring…")
            }
        },
    ) {
        AnimatedVisibility(s.finishError != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Attention, Modifier.padding(top = 16.dp).fillMaxWidth(), amount = 0.10f) {
                Text(s.finishError.orEmpty(), style = OrbitTypography.Body)
            }
        }
        s.device?.let { d ->
            Text(
                "Found it · battery ${d.batteryPct}% · firmware ${d.firmware}",
                style = OrbitTypography.Meta, modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

/**
 * Step 6, "Gentle **nudges**": the notification permission asked just in time with its reason ("Not now" an equal
 * choice), above the reminder times already set for you (from your goals, or your own from Me › Reminders).
 */
@Composable
fun NudgesScreen(
    onNext: (asked: Boolean) -> Unit,
    onBack: () -> Unit,
    reminders: List<ReminderLine> = emptyList(),
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.NUDGES.number,
    /** Me › Reminders › Device battery, as stored. */
    batteryAlerts: Boolean = true,
) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> onNext(true) }
    // Read again on every resume: the user may have changed it in Settings meanwhile.
    var resumes by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { resumes++ }
    val status = remember(resumes) {
        NotificationStatus.of(
            Build.VERSION.SDK_INT,
            permissionGranted = ReminderScheduler.notificationsAllowed(context),
            enabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled(),
        )
    }
    StepFrame(
        step = step, eyebrow = "Only if you want them", title = "Gentle ", italic = "nudges",
        lead = "A word at the right moment: a weigh-in after you wake, a wind-down before bed, a low ring battery.",
        onBack = onBack, onLater = onLater,
        bottom = {
            when (status) {
                NotificationStatus.ASK -> {
                    CoachPrimary("Allow nudges", { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    CoachSecondary("Not now", { onNext(false) }, Modifier.fillMaxWidth())
                }
                NotificationStatus.OFF -> {
                    CoachPrimary("Continue", { onNext(false) }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    CoachSecondary("Open notification settings", {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }, Modifier.fillMaxWidth())
                }
                NotificationStatus.ON -> CoachPrimary("Continue", { onNext(false) }, Modifier.fillMaxWidth())
            }
        },
    ) {
        when (status) {
            NotificationStatus.ON -> AlreadySetCard("Notifications are on", emptyList(), Modifier.livingEnter(140))
            NotificationStatus.OFF -> dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Attention, Modifier.padding(top = 12.dp).fillMaxWidth().livingEnter(140), amount = 0.10f) {
                Text("Notifications are off for Orbit Health", style = OrbitTypography.BodyStrong)
                Text("Reminders below won't show until you allow them in Settings.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp))
            }
            NotificationStatus.ASK -> Unit
        }
        ListGroupLabel("Your reminders", Modifier.livingEnter(160), gutter = 0.dp)
        ListCard(Modifier.livingEnter(160)) {
            reminders.forEachIndexed { i, r ->
                ListRow(
                    r.kind.label, first = i == 0,
                    caption = reminderWhy(r.kind),
                    value = if (r.on) r.time.toString() else "Off",
                    leading = { Symbol(reminderSymbol(r.kind), size = 20.dp, strokeWidth = 1.7f, tint = OrbitPalette.Violet) },
                )
            }
            ListRow(
                "Device battery", first = reminders.isEmpty(), caption = "When your ring or scale is running low", value = if (batteryAlerts) "On" else "Off",
                leading = { Symbol(OrbitSymbol.Battery, size = 20.dp, strokeWidth = 1.7f, tint = OrbitPalette.Violet) },
            )
        }
        Text(
            when (status) {
                NotificationStatus.ASK -> "Android will ask once. Times follow your wake time and bedtime; change any of them in Me › Reminders."
                else -> "Times follow your wake time and bedtime. Fine-tune them in Me › Reminders."
            },
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/** Where notifications stand for the Nudges step, from the real permission and the app's notification switch. */
enum class NotificationStatus {
    /** Allowed and switched on. */
    ON,
    /** Android 13+ and not granted yet: ask, with the reason. */
    ASK,
    /** Switched off (or refused) where the app can't ask: point to Settings. */
    OFF,
    ;

    companion object {
        fun of(sdk: Int, permissionGranted: Boolean, enabled: Boolean): NotificationStatus = when {
            sdk >= 33 && !permissionGranted -> ASK
            enabled -> ON
            else -> OFF
        }
    }
}

private fun reminderWhy(k: dev.avijit.orbithealth.coach.ReminderKind): String = when (k) {
    dev.avijit.orbithealth.coach.ReminderKind.WEIGH_IN -> "After you wake, before breakfast"
    dev.avijit.orbithealth.coach.ReminderKind.WIND_DOWN -> "Half an hour before your bedtime"
    dev.avijit.orbithealth.coach.ReminderKind.RING -> "If the ring hasn't synced today"
    dev.avijit.orbithealth.coach.ReminderKind.WAIST -> "Sunday mornings"
    dev.avijit.orbithealth.coach.ReminderKind.STEPS -> "A late-afternoon walk nudge"
    else -> "Only if the meal isn't logged yet"
}

private fun reminderSymbol(k: dev.avijit.orbithealth.coach.ReminderKind): OrbitSymbol = when (k) {
    dev.avijit.orbithealth.coach.ReminderKind.WEIGH_IN -> OrbitSymbol.Gauge
    dev.avijit.orbithealth.coach.ReminderKind.WIND_DOWN -> OrbitSymbol.Sleep
    dev.avijit.orbithealth.coach.ReminderKind.RING -> OrbitSymbol.Me
    dev.avijit.orbithealth.coach.ReminderKind.STEPS -> OrbitSymbol.Steps
    else -> OrbitSymbol.Bowl
}

/** One row of the first plan. */
data class FirstPlanItem(val title: String, val detail: String, val done: Boolean)

object FirstPlan {
    /** The first plan from the chosen goals: setup already ticked, then the check-in, then one row per goal. */
    fun items(goals: CoachGoals, checkedIn: Boolean, scaleWanted: Boolean, ringPaired: Boolean, stepGoal: Int, bedtime: java.time.LocalTime): List<FirstPlanItem> = buildList {
        add(FirstPlanItem("Set up Orbit", "Done. That's one already.", true))
        add(FirstPlanItem("Check in", if (checkedIn) "Logged for today" else "Tap how you feel, just above", checkedIn))
        if (GoalKind.SLEEP_BETTER in goals.kinds) add(FirstPlanItem("Wind down by $bedtime", "A steady bedtime does the heavy lifting", false))
        if (GoalKind.MOVE_MORE in goals.kinds) add(FirstPlanItem("Walk ${"%,d".format(Locale.UK, stepGoal)} steps", if (ringPaired) "Your ring counts them" else "Add a ring later to count them", false))
        if (goals.hasWeightGoal) add(FirstPlanItem("Log your meals", "A name is enough; numbers are optional", false))
        if (scaleWanted) add(FirstPlanItem("Step on your scale", "Your first weigh-in pairs it and starts your trend", false))
    }
}

/**
 * Step 6, "Your first *plan*": the plan from the goals with the first row already done and a one-tap first check-in
 * (so Today opens with progress, not a blank). "Open Today" finishes onboarding.
 */
@Composable
fun FirstPlanScreen(
    items: (checkedIn: Boolean) -> List<FirstPlanItem>,
    name: String?,
    onFinish: (Mood?) -> Unit,
    onBack: () -> Unit,
) {
    var mood by rememberSaveable { mutableStateOf<Mood?>(null) }
    var busy by remember { mutableStateOf(false) }
    StepFrame(
        step = SetupStep.PLAN.number, eyebrow = if (name.isNullOrBlank()) "You're set" else "You're set, $name", title = "Your first ", italic = "plan",
        lead = "Small and doable. Today keeps it fresh each day, and your streaks build from here.",
        onBack = onBack,
        bottom = {
            CoachPrimary("Open Today", { busy = true; onFinish(mood) }, Modifier.fillMaxWidth(), busy = busy, busyText = "Opening…")
        },
    ) {
        Text("How do you feel right now?", style = OrbitTypography.BodyStrong, modifier = Modifier.padding(top = 16.dp).livingEnter(140))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).livingEnter(160), horizontalArrangement = Arrangement.SpaceBetween) {
            Mood.entries.forEach { m ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.RadioButton) { mood = m }
                        .semantics(mergeDescendants = true) { selected = m == mood; contentDescription = "Feeling ${m.label.lowercase()}" }
                        .heightIn(min = 64.dp).padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    MoodOrb(m, 36.dp, breathing = false, ring = m == mood)
                    Text(m.label, style = OrbitTypography.Caption.copy(color = if (m == mood) OrbitPalette.Ink else OrbitPalette.Ink2), modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.Ink, Modifier.padding(top = 18.dp).fillMaxWidth().livingEnter(220), amount = TintedCardDefaults.NeutralAmount, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp)) {
            items(mood != null).forEachIndexed { i, it ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 60.dp).semantics(mergeDescendants = true) { stateDescription = if (it.done) "Done" else "To do" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shape = CircleShape
                    Box(
                        Modifier.size(26.dp).clip(shape)
                            .background(if (it.done) Brush.linearGradient(listOf(OrbitPalette.Violet, OrbitPalette.Pink)) else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
                            .border(1.5.dp, if (it.done) Color.Transparent else OrbitPalette.Ink.copy(alpha = 0.3f), shape),
                        contentAlignment = Alignment.Center,
                    ) { if (it.done) Symbol(OrbitSymbol.Check, size = 16.dp, strokeWidth = 2.4f, tint = OrbitPalette.OnInk) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(it.title, style = OrbitTypography.BodyStrong.copy(color = if (it.done) OrbitPalette.Ink2 else OrbitPalette.Ink))
                        Text(it.detail, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                if (i < items(mood != null).lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(OrbitPalette.Hairline))
            }
        }
    }
}

/** Adding a ring later: why Bluetooth is needed, before the system asks (just in time, with the reason). */
@Composable
fun RingPermissionScreen(bridgeMode: Boolean, onReady: () -> Unit, onBack: () -> Unit) {
    val gate = rememberBluetoothGate(bridgeMode, onReady)
    StepFrame(
        step = 0, eyebrow = "Add a ring", title = "Connect your ", italic = "ring",
        lead = "Orbit talks to your ring over Bluetooth, only to read your data onto this phone. Keep the ring close.",
        onBack = onBack,
        bottom = {
            AnimatedVisibility(gate.blocker != BluetoothBlocker.None, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column(Modifier.padding(bottom = 12.dp)) { BluetoothExplanation(gate) }
            }
            CoachPrimary("Find my ring", gate.start, Modifier.fillMaxWidth())
            Footer("Bluetooth is never used for location.")
        },
    ) {}
}

enum class BluetoothBlocker { None, PermissionDenied, BluetoothOff }

class BluetoothGate(val blocker: BluetoothBlocker, val start: () -> Unit)

/**
 * Bluetooth just in time: asks for scan/connect access, turns Bluetooth on if needed, then [onReady]. A refusal sets
 * [BluetoothGate.blocker] so the screen can explain calmly instead of dead-ending. The bridge build skips it.
 */
@Composable
fun rememberBluetoothGate(bridgeMode: Boolean, onReady: () -> Unit): BluetoothGate {
    val context = LocalContext.current
    var blocker by rememberSaveable { mutableStateOf(BluetoothBlocker.None) }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (OnboardingPermissions.bluetoothOn(context)) { blocker = BluetoothBlocker.None; onReady() } else blocker = BluetoothBlocker.BluetoothOff
    }
    fun continueWithBluetooth() {
        when {
            bridgeMode || OnboardingPermissions.bluetoothOn(context) -> { blocker = BluetoothBlocker.None; onReady() }
            else -> try {
                enableBluetooth.launch(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: ActivityNotFoundException) {
                blocker = BluetoothBlocker.BluetoothOff
            } catch (e: SecurityException) {
                blocker = BluetoothBlocker.PermissionDenied
            }
        }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (OnboardingPermissions.bluetoothGranted(context)) continueWithBluetooth() else blocker = BluetoothBlocker.PermissionDenied
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (blocker == BluetoothBlocker.PermissionDenied && OnboardingPermissions.bluetoothGranted(context)) blocker = BluetoothBlocker.None
        if (blocker == BluetoothBlocker.BluetoothOff && OnboardingPermissions.bluetoothOn(context)) blocker = BluetoothBlocker.None
    }
    return BluetoothGate(blocker) {
        if (bridgeMode || OnboardingPermissions.bluetoothGranted(context)) continueWithBluetooth()
        else request.launch(OnboardingPermissions.bluetooth)
    }
}
