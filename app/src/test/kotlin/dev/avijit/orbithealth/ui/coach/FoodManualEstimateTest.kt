package dev.avijit.orbithealth.ui.coach

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.FoodEntry
import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.food.FoodGuess
import dev.avijit.orbithealth.food.FoodGuesser
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.server.NoModel
import dev.avijit.orbithealth.sync.EstimateTotalsDto
import dev.avijit.orbithealth.sync.EstimatedItemDto
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.Per100gDto
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Manual entries left without kcal get a guess (server, then the phone), shown before saving and saved as estimated. */
@OptIn(ExperimentalCoroutinesApi::class)
class FoodManualEstimateTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun response(kcal: Double) = FoodEstimateResponse(
        "ok", listOf(EstimatedItemDto("toast", true, 70.0, 60.0, 80.0, "", Per100gDto(290.0, 9.0, 50.0, 4.0), "model", "medium", kcal, 9.0, 50.0, 4.0)),
        null, "medium", EstimateTotalsDto(kcal, kcal, kcal, 10.0, 50.0, 20.0), "test",
    )

    private class Logged(val item: FoodItem, val estimated: Boolean)

    private inner class Harness(server: (suspend (String, Meal) -> FoodEstimateResponse)?, nutrition: Boolean = true, outlive: kotlinx.coroutines.CoroutineScope? = null) {
        val logged = mutableListOf<Logged>()
        var serverCalls = 0
        private fun counted(s: (suspend (String, Meal) -> FoodEstimateResponse)?): (suspend (String, Meal) -> FoodEstimateResponse)? {
            if (s == null) return null
            return { d, m -> serverCalls++; s(d, m) }
        }
        val vm = FoodViewModel(
            FoodDeps(
                day = { flowOf(emptyList<FoodEntry>()) }, recents = flowOf(emptyList()), favourites = flowOf(emptyList()),
                settings = flowOf(SettingsSnapshot()),
                log = { i, _, _, _ -> logged += Logged(i, false) },
                logEstimated = { i, _, _ -> logged += Logged(i, true) },
                addWater = { _, _ -> }, delete = {}, setFavourite = { _, _ -> },
                guesser = FoodGuesser(counted(server), serverAllowed = { nutrition }),
                clock = Clock.fixed(Instant.parse("2026-11-21T08:00:00Z"), ZoneOffset.UTC), zone = ZoneOffset.UTC,
                now = flowOf(Instant.parse("2026-11-21T08:00:00Z")),
                outlive = outlive,
            ),
            Meal.BREAKFAST,
        )

        fun TestScope.type(name: String, portion: String = "", kcal: String = "") {
            vm.edit(vm.state.value.draft.copy(name = name, portion = portion, kcal = kcal))
        }
    }

    private fun TestScope.harness(nutrition: Boolean = true, server: (suspend (String, Meal) -> FoodEstimateResponse)?): Harness {
        val h = Harness(server, nutrition)
        backgroundScope.launch { h.vm.state.collect {} }
        advanceUntilIdle()
        return h
    }

    @Test fun aSaveWaitingOnTheServersGuessSurvivesLeavingTheScreen() = runTest(dispatcher) {
        val app = kotlinx.coroutines.CoroutineScope(dispatcher)
        val h = Harness({ _, _ -> kotlinx.coroutines.delay(5_000); response(420.0) }, outlive = app)
        with(h) { type("toast with butter", "2 slices") }
        h.vm.save() // straight away: the server's guess is still on its way
        runCurrent()
        // Leaving the screen clears the view model (its scope is cancelled).
        val clear = androidx.lifecycle.ViewModel::class.java.declaredMethods.first { it.name == "clear\$lifecycle_viewmodel_release" || it.name == "clear" }
        clear.isAccessible = true
        clear.invoke(h.vm)
        advanceUntilIdle()
        assertEquals(420, h.logged.single().item.kcal)
        assertTrue(h.logged.single().estimated)
    }

    @Test fun serverGuessIsShownThenSavedAsEstimated() = runTest(dispatcher) {
        val h = harness { _, _ -> response(420.0) }
        with(h) { type("toast with butter", "2 slices") }
        advanceUntilIdle()
        val g = (h.vm.state.value.guess as GuessState.Guessed)
        assertEquals("≈ 420 kcal · estimate", g.guess.label)
        assertEquals(FoodGuess.Source.SERVER, g.guess.source)
        assertTrue(g.settled)
        h.vm.save(); advanceUntilIdle()
        val l = h.logged.single()
        assertTrue(l.estimated)
        assertEquals(420, l.item.kcal); assertEquals(10.0, l.item.proteinG!!, 0.0)
        assertEquals(1, h.serverCalls)
        assertTrue(h.vm.state.value.toast!!.contains("≈ 420 kcal · estimate"))
    }

    @Test fun withoutNutritionScopeTheTypedFoodNeverReachesTheServer() = runTest(dispatcher) {
        val h = harness(nutrition = false) { _, _ -> response(999.0) }
        with(h) { type("2 slices of toast with butter") }
        advanceUntilIdle()
        val g = h.vm.state.value.guess as GuessState.Guessed
        assertEquals(262, g.guess.kcal); assertEquals(FoodGuess.Source.LOCAL, g.guess.source)
        h.vm.save(); advanceUntilIdle()
        assertEquals(262, h.logged.single().item.kcal)
        assertEquals(0, h.serverCalls)
    }

    @Test fun withNoModelTheLocalGuessIsUsed() = runTest(dispatcher) {
        val h = harness { _, _ -> throw NoModel() }
        with(h) { type("2 slices of toast with butter") }
        advanceUntilIdle()
        assertEquals(262, (h.vm.state.value.guess as GuessState.Guessed).guess.kcal)
        h.vm.save(); advanceUntilIdle()
        assertEquals(262, h.logged.single().item.kcal)
        assertTrue(h.logged.single().estimated)
    }

    @Test fun savingStraightAwayStillGuessesWithQuantity() = runTest(dispatcher) {
        val h = harness(server = null)
        with(h) { type("banana", "2") }
        h.vm.save() // before the typing pause has passed
        advanceUntilIdle()
        assertEquals(210, h.logged.single().item.kcal)
        assertTrue(h.logged.single().estimated)
    }

    @Test fun unknownFoodSavesWithoutKcal() = runTest(dispatcher) {
        val h = harness { _, _ -> throw NoModel() }
        with(h) { type("Grandma's special") }
        advanceUntilIdle()
        assertEquals(GuessState.Unknown, h.vm.state.value.guess)
        h.vm.save(); advanceUntilIdle()
        assertNull(h.logged.single().item.kcal)
        assertTrue(!h.logged.single().estimated)
        assertTrue(h.vm.state.value.toast!!.endsWith(FoodViewModel.UNKNOWN))
    }

    @Test fun typedKcalAlwaysWins() = runTest(dispatcher) {
        val h = harness { _, _ -> response(999.0) }
        with(h) { type("toast", "2 slices", kcal = "180") }
        advanceUntilIdle()
        assertEquals(GuessState.None, h.vm.state.value.guess)
        h.vm.save(); advanceUntilIdle()
        assertEquals(180, h.logged.single().item.kcal)
        assertTrue(!h.logged.single().estimated)
        assertEquals(0, h.serverCalls)
    }

    @Test fun editCopiesTheGuessAndAChangedNumberIsTheUsers() = runTest(dispatcher) {
        val h = harness(server = null)
        with(h) { type("banana") }
        advanceUntilIdle()
        h.vm.useGuess(); advanceUntilIdle()
        assertEquals("105", h.vm.state.value.draft.kcal)
        h.vm.save(); advanceUntilIdle()
        assertTrue(h.logged.last().estimated) // kept as guessed

        with(h) { type("banana") }
        advanceUntilIdle()
        h.vm.useGuess(); advanceUntilIdle()
        h.vm.edit(h.vm.state.value.draft.copy(kcal = "120"))
        h.vm.save(); advanceUntilIdle()
        assertEquals(120, h.logged.last().item.kcal)
        assertTrue(!h.logged.last().estimated)
    }
}
