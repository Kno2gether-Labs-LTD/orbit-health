package dev.avijit.orbithealth.debug

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.cycle.AgeCheck
import dev.avijit.orbithealth.cycle.CareState
import dev.avijit.orbithealth.cycle.Confidence
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.CycleGoal
import dev.avijit.orbithealth.cycle.CycleSettings
import dev.avijit.orbithealth.cycle.CycleView
import dev.avijit.orbithealth.cycle.DayRange
import dev.avijit.orbithealth.cycle.FertileBasis
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.GpPrompt
import dev.avijit.orbithealth.cycle.OvulationTest
import dev.avijit.orbithealth.cycle.PregnancyInfo
import dev.avijit.orbithealth.cycle.Symptom
import dev.avijit.orbithealth.ui.cycle.CycleContent
import dev.avijit.orbithealth.ui.cycle.CycleDeps
import dev.avijit.orbithealth.ui.cycle.CycleLinks
import dev.avijit.orbithealth.ui.cycle.CycleToday
import dev.avijit.orbithealth.ui.cycle.CycleTodayCards
import dev.avijit.orbithealth.ui.cycle.CycleViewModel
import java.time.LocalDate
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Cycle screen states over made-up data, for manual screenshots: `--es cycle <state>` with setup, learning, early,
 * estimate, late, test, trying, checkdates, paused, pregnancy, care or today. Nothing is saved: changes only update
 * this preview. Not the real screen's screenshot block, so it can be captured.
 */
@Composable
fun CyclePreview(state: String) {
    val today = LocalDate.of(2026, 12, 2)
    if (state == "today") {
        Box(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
            CycleTodayCards(CycleToday(suggest = true, line = dev.avijit.orbithealth.ui.cycle.CycleCopy.TODAY_LINE), {}, {})
        }
        return
    }
    val vm = remember(state) { CycleViewModel(deps(state, today), MainScope()) }
    CycleContent(vm, CycleLinks({}, {}, {}))
}

private val BASE = CycleSettings(
    enabled = true, goal = CycleGoal.TRACK, tryingSince = null, usualLength = 28, declaredLastStart = null,
    fertileEstimates = true, ignoreBefore = null, paused = false, periodReminder = true, coachConsent = false,
    suggestionDismissed = true, pregnancy = null, pregnancyRecorded = false, pregnantSwitch = false, care = CareState(false, false),
)

private fun view(confidence: Confidence, next: DayRange?, late: Boolean = false, fertile: DayRange? = null, basis: FertileBasis? = null, day: Int? = 20, check: Boolean = false) =
    CycleView(day, emptyList(), listOf(27, 29, 28), confidence, next, late, fertile, basis, setOf(Symptom.CRAMPS, Symptom.TIRED), check)

private fun deps(state: String, today: LocalDate): CycleDeps {
    val start = today.minusDays(19)
    val logged = (0L..4L).map { CycleDay(start.plusDays(it), flow = if (it < 2) Bleeding.MEDIUM else Bleeding.LIGHT, symptoms = if (it == 0L) setOf(Symptom.CRAMPS) else emptySet()) } +
        CycleDay(today.minusDays(5), test = OvulationTest.POSITIVE) + CycleDay(today.minusDays(1), flow = Bleeding.SPOTTING)
    val next = DayRange(today.plusDays(6), today.plusDays(11))
    val (settings, v) = when (state) {
        "setup" -> BASE.copy(enabled = false) to view(Confidence.LEARNING, null)
        "learning" -> BASE to view(Confidence.LEARNING, null, day = 3)
        "early" -> BASE to view(Confidence.EARLY, DayRange(today.plusDays(4), today.plusDays(12)))
        "late" -> BASE.copy(goal = CycleGoal.TRYING) to view(Confidence.ESTIMATE, null, late = true, day = 36)
        "test" -> BASE.copy(goal = CycleGoal.TRYING) to view(Confidence.ESTIMATE, next, fertile = DayRange(today, today.plusDays(2)), basis = FertileBasis.TEST)
        "trying" -> BASE.copy(goal = CycleGoal.TRYING) to view(Confidence.ESTIMATE, next, fertile = DayRange(today.minusDays(2), today.plusDays(3)), basis = FertileBasis.DATES)
        "checkdates" -> BASE to view(Confidence.LEARNING, null, check = true)
        "paused" -> BASE.copy(paused = true, ignoreBefore = today.minusDays(20), pregnancyEndedOn = today.minusDays(20), care = CareState(true, false)) to view(Confidence.LEARNING, null, day = null)
        "pregnancy" -> BASE.copy(pregnancy = PregnancyInfo(today.plusDays(150), true), pregnancyRecorded = true, pregnantSwitch = true, care = CareState(true, false)) to view(Confidence.LEARNING, null)
        "care" -> BASE.copy(care = CareState(true, false)) to view(Confidence.ESTIMATE, next)
        else -> BASE to view(Confidence.ESTIMATE, next)
    }
    val prompts = if (state == "checkdates") setOf(GpPrompt.LONG_CYCLE) else emptySet()
    val s = MutableStateFlow(settings)
    val days = MutableStateFlow(logged)
    return CycleDeps(
        settings = { s }, view = { flowOf(v) }, prompts = { flowOf(prompts) }, days = { days }, ageCheck = { AgeCheck.ADULT },
        today = flowOf(today), update = { change -> s.value = change(s.value) },
        saveDay = { d -> days.value = days.value.filterNot { it.date == d.date } + d },
        clearDay = { date -> days.value = days.value.filterNot { it.date == date } },
        dismissPrompt = {}, resume = { true }, saveBirthday = {},
    )
}
