package dev.avijit.orbithealth.ui.coach

import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.DayFacts
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.FoodEntry
import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.data.FoodTotals
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.ring.UserProfile
import dev.avijit.orbithealth.scale.WaistBand
import dev.avijit.orbithealth.ui.nav.Routes
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoachUiTest {
    private val today = LocalDate.of(2026, 11, 20)
    private val noon = today.atTime(12, 0).toInstant(ZoneOffset.UTC)

    private fun facts(weighed: Boolean, done: Map<ActionKind, Set<LocalDate>> = emptyMap()) = DayFacts(
        today = today, now = LocalTime.of(7, 20), goals = CoachGoals(setOf(GoalKind.MAINTAIN, GoalKind.SLEEP_BETTER)),
        bedtime = LocalTime.of(23, 15), scalePaired = true, ringPaired = true, weighedToday = weighed, mealsToday = emptySet(),
        lastSyncedAt = noon, nowInstant = noon, doneDays = done,
    )

    @Test fun planStateCountsDoneAndCelebratesAMilestone() {
        val week = (0L..6L).map { today.minusDays(it) }.toSet()
        val st = PlanUi.state(facts(weighed = true, done = mapOf(ActionKind.WEIGH_IN to week)), goalsAsked = true)
        assertEquals(1, st.doneCount)
        assertEquals("7 days of weigh-ins in a row", st.milestone)
        assertFalse(st.showGoalsCard)
        assertNotNull(st.primary)
        assertTrue(st.line.isNotBlank())
        // Not asked yet: the one-time card.
        assertTrue(PlanUi.state(facts(weighed = false), goalsAsked = false).showGoalsCard)
        assertNull(PlanUi.state(facts(weighed = false), goalsAsked = true).milestone)
    }

    @Test fun planViewModelRecomputesWhenDataChangesAndRecords() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val weighed = MutableStateFlow(false)
        val recorded = mutableListOf<DayFacts>()
        val vm = PlanViewModel(
            PlanDeps(
                facts = { _, _, _ -> facts(weighed.value) },
                record = { recorded += it },
                changes = weighed,
                settings = flowOf(SettingsSnapshot(goalsAsked = true)),
                clock = Clock.fixed(noon, ZoneOffset.UTC), zone = ZoneOffset.UTC,
                now = flowOf(noon), compute = dispatcher,
            ),
            TestScope(dispatcher),
        )
        val job = launch(dispatcher) { vm.state.collect { } }
        advanceUntilIdle()
        assertEquals(ActionKind.WEIGH_IN, vm.state.value.primary?.kind)
        weighed.value = true
        advanceUntilIdle()
        assertTrue(vm.state.value.actions.first { it.kind == ActionKind.WEIGH_IN }.done)
        assertTrue(recorded.last().weighedToday)
        job.cancel()
    }

    @Test fun foodDraftNeedsOnlyAName() {
        assertFalse(FoodDraft().canSave)
        val d = FoodDraft(name = " Porridge ", kcal = "320", protein = "10,5", fat = "x")
        assertTrue(d.canSave)
        val i = d.toItem()
        assertEquals("Porridge", i.name)
        assertEquals("1 portion", i.portion)
        assertEquals(320, i.kcal)
        assertEquals(10.5, i.proteinG!!, 0.0)
        assertNull(i.fatG)
        assertEquals(FoodDraft("Oat bar", "40 g", "162", "3", "24", "5.5"), FoodDraft.of(FoodItem("Oat bar", "40 g", 162, 3.0, 24.0, 5.5)))
    }

    @Test fun totalsKeepWaterApartAndCountEntriesWithoutKcal() {
        fun e(meal: Meal, kcal: Int?, water: Int? = null) =
            FoodEntry(0, today, noon, meal, FoodItem("x", "y", kcal, 10.0, null, null), water, null)
        val t = FoodTotals.of(listOf(e(Meal.BREAKFAST, 300), e(Meal.LUNCH, null), e(Meal.WATER, null, 250), e(Meal.WATER, null, 250)))
        assertEquals(300, t.kcal)
        assertEquals(500, t.waterMl)
        assertEquals(1, t.withoutKcal)
        assertEquals(20.0, t.proteinG, 0.0)
    }

    @Test fun kcalGuideNeedsAProfile() {
        assertNull(FoodMath.guide(SettingsSnapshot(), null, null, today))
        val s = SettingsSnapshot(profile = UserProfile(180, 80, Sex.MALE, 35), coachGoalsStored = CoachGoals(setOf(GoalKind.LOSE_FAT)))
        assertEquals(2010, FoodMath.guide(s, null, null, today)!!.kcal) // 1755 x 1.375 - 400 = 2013, to the nearest 10
    }

    @Test fun waistBandsFollowNice() {
        assertEquals(WaistBand.LOW, WaistMath.band(68.0, 175.0)!!.second)
        assertEquals(WaistBand.HEALTHY, WaistMath.band(80.0, 175.0)!!.second)
        assertEquals(WaistBand.INCREASED, WaistMath.band(90.0, 175.0)!!.second)
        assertEquals(WaistBand.HIGH, WaistMath.band(106.0, 175.0)!!.second)
        assertEquals(0.5, WaistMath.band(87.5, 175.0)!!.first, 1e-9)
        assertNull(WaistMath.band(10.0, 175.0))
    }

    @Test fun onlyKnownRoutesOpenFromAReminder() {
        assertTrue(Routes.isOpenable(Routes.WEIGH_IN))
        assertTrue(Routes.isOpenable(Routes.food(Meal.LUNCH)))
        assertFalse(Routes.isOpenable(Routes.AGENT_SYNC))
        assertFalse(Routes.isOpenable("me/licences"))
        assertFalse(Routes.isOpenable(null))
    }

    @Test fun goalsTargetParsing() {
        assertEquals(72.5, GoalsMath.parseKg("72,5")!!, 0.0)
        assertNull(GoalsMath.parseKg("7"))
        assertEquals("72", GoalsMath.kg(72.0))
    }

}
