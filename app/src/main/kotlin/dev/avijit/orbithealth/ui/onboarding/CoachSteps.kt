package dev.avijit.orbithealth.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.platform.CoachSetup
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.coach.AthletePicker
import dev.avijit.orbithealth.ui.coach.KitAndLimitsEditor
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachLine
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.StepBar

/** A coach-style setup step: Back and the step bar, the coach's line, the content, and Continue in thumb reach. */
@Composable
internal fun CoachStepFrame(
    step: Int,
    count: Int,
    line: String,
    onBack: (() -> Unit)?,
    onLater: (() -> Unit)?,
    primary: String,
    onPrimary: () -> Unit,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onBack != null) BackButton(onBack)
                if (step > 0) StepBar(step, count, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                if (onLater != null) LaterButton(onLater)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).align(Alignment.CenterHorizontally).widthIn(max = 560.dp)) {
                CoachLine(line, Modifier.padding(top = 22.dp))
                content()
                Spacer(Modifier.height(16.dp))
            }
            Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                footer?.let { Text(it, style = CoachType.Small, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
                GradientButton(primary, onPrimary, Modifier.fillMaxWidth(), height = 58.dp)
            }
        }
    }
}

/** Setup 3 › "Your kit and limits" (TrainSetup.dc.html). */
@Composable
fun TrainSetupScreen(
    setup: CoachSetup,
    catalog: List<ExerciseDef>,
    onChange: (CoachSetup) -> Unit,
    onNext: () -> Unit,
    onBack: (() -> Unit)?,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.TRAIN.number,
    count: Int = SetupStep.COUNT,
    /** 0.9: "Your places" (where they train, each place's kit and usual time), in place of the single "where" choice. */
    places: (@Composable () -> Unit)? = null,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    CoachStepFrame(
        step, count,
        "Your places. Tell me where you train and what's there: search for anything, or add your own. I'll only pick exercises you can actually do there.",
        onBack, onLater, "Continue", onNext,
    ) {
        KitAndLimitsEditor(setup, onChange, catalog, places = places)
        extra()
    }
}

/** 0.9 modes › "Food you love": saved as coach memory facts plus diet codes on Continue. */
@Composable
fun FoodYouLoveScreen(
    prefs: dev.avijit.orbithealth.coach.platform.FoodPrefs,
    onChange: (dev.avijit.orbithealth.coach.platform.FoodPrefs) -> Unit,
    onNext: () -> Unit,
    onBack: (() -> Unit)?,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.FOOD.number,
    count: Int = SetupStep.COUNT,
) {
    CoachStepFrame(
        step, count, "What do you love to eat? I'll plan meals you'll actually enjoy, and respect your rules.",
        onBack, onLater, "Continue", onNext,
        footer = "Skip anything you like. You can change it any time in You › Coach › Food.",
    ) { dev.avijit.orbithealth.ui.coach.FoodPrefsEditor(prefs, onChange) }
}

/**
 * 0.9 modes › "How should your coach work with you?": three cards with their rules, the private eligibility
 * questions, the 7-day lock, and for Commander the screen-time target and usage access.
 */
@Composable
fun ModeChoiceScreen(
    s: dev.avijit.orbithealth.ui.coach.ModeUi,
    picked: dev.avijit.orbithealth.coach.engine.CoachMode,
    screenTargetMin: Int,
    hasUsageAccess: Boolean,
    onPick: (dev.avijit.orbithealth.coach.engine.CoachMode) -> Unit,
    answers: dev.avijit.orbithealth.ui.coach.AnswerActions,
    onScreenTarget: (Int) -> Unit,
    onGrantAccess: () -> Unit,
    onNext: () -> Unit,
    onBack: (() -> Unit)?,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.MODE.number,
    count: Int = SetupStep.COUNT,
) {
    CoachStepFrame(
        step, count, "How should your coach work with you? Pick the push that keeps you going.",
        onBack, onLater, "Continue", onNext,
        footer = dev.avijit.orbithealth.ui.coach.ModeCopy.LOCK,
    ) {
        dev.avijit.orbithealth.ui.coach.ModeCards(picked, s.commanderBlocked, onPick, Modifier.padding(top = 18.dp))
        s.message?.let { Text(it, style = CoachType.Small.copy(color = dev.avijit.orbithealth.ui.design.CoachColors.PinkText), modifier = Modifier.padding(top = 8.dp)) }
        dev.avijit.orbithealth.ui.coach.EligibilityQuestions(s.eligibility, answers, pregnancyRecorded = s.pregnancyRecorded)
        if (picked == dev.avijit.orbithealth.coach.engine.CoachMode.COMMANDER && s.commanderBlocked == null) {
            dev.avijit.orbithealth.ui.coach.ScreenTimeTarget(screenTargetMin, hasUsageAccess, onScreenTarget, onGrantAccess)
        }
    }
}

/** Setup 3 › "Choose your athlete" (CoachPick.dc.html). */
@Composable
fun CoachPickScreen(
    selected: Gender,
    sampleExerciseId: String?,
    onPick: (Gender) -> Unit,
    onNext: () -> Unit,
    onBack: (() -> Unit)?,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.ATHLETE.number,
    count: Int = SetupStep.COUNT,
    primary: String = "Continue",
) {
    CoachStepFrame(
        step, count, "When we train, an athlete shows you each move. Who would you like to follow?",
        onBack, onLater, primary, onNext,
        footer = "Same moves, same coaching. You can switch any time in You › Coach.",
    ) { AthletePicker(selected, onPick, sampleExerciseId, Modifier.padding(top = 20.dp)) }
}

/**
 * For installs that finished setup before 0.9: meet the coach once, then kit and limits, then the athlete. Nothing
 * else is asked. [onDone] saves and builds the first programme.
 */
@Composable
fun MeetCoachIntro(
    setup: CoachSetup,
    catalog: List<ExerciseDef>,
    sampleExerciseId: String?,
    onChange: (CoachSetup) -> Unit,
    onDone: () -> Unit,
    /** "Your places" on the kit page (see [TrainSetupScreen]). */
    places: (@Composable () -> Unit)? = null,
    /** The athlete the user already chose, if any: the hero shows the female coach unless it is MALE. */
    athleteChosen: Gender? = null,
) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    when (page) {
        0 -> CoachGround(glow = true) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val heroHeight = maxHeight * 0.57f
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(BrandTitle, style = CoachType.Body, textAlign = TextAlign.Center)
                // The coach figure inside the Orbit ring (female unless the male athlete was already chosen).
                CoachHero(athleteChosen, Modifier.fillMaxWidth().height(heroHeight).padding(top = 8.dp))
                Text("Meet your coach", style = CoachType.H1, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                Text(
                    "Orbit now builds your training around your sleep and recovery, guides each workout with an athlete, and adapts as you go. Two quick questions and you're set.",
                    style = CoachType.Lead.copy(color = CoachColors.Soft), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp),
                )
                Spacer(Modifier.height(20.dp))
                GradientButton("Let's go", { page = 1 }, Modifier.fillMaxWidth(), height = 58.dp)
            }
            }
        }
        1 -> TrainSetupScreen(setup, catalog, onChange, onNext = { page = 2 }, onBack = { page = 0 }, step = 1, count = 2, places = places)
        else -> CoachPickScreen(
            setup.athlete, sampleExerciseId, { onChange(setup.copy(athlete = it)) }, onNext = onDone, onBack = { page = 1 },
            step = 2, count = 2, primary = "Build my plan",
        )
    }
}
