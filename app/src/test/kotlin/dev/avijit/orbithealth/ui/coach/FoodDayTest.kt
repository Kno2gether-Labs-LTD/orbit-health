package dev.avijit.orbithealth.ui.coach

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.FoodEntry
import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The Food tab's view model is kept across midnight: the day it shows and logs to must follow the clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class FoodDayTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private class MutableClock(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    @Test fun afterMidnightTheLogShowsAndWritesTheNewDay() = runTest(dispatcher) {
        val clock = MutableClock(Instant.parse("2026-11-20T23:58:00Z"))
        val ticks = MutableStateFlow(clock.now)
        val read = mutableListOf<LocalDate>()
        val logged = mutableListOf<LocalDate>()
        val water = mutableListOf<LocalDate>()
        val vm = FoodViewModel(
            FoodDeps(
                day = { d -> read += d; flowOf(emptyList<FoodEntry>()) },
                recents = flowOf(emptyList()), favourites = flowOf(emptyList()),
                settings = flowOf(SettingsSnapshot()),
                log = { _, _, d, _ -> logged += d },
                addWater = { _, d -> water += d },
                delete = {}, setFavourite = { _, _ -> },
                clock = clock, zone = ZoneOffset.UTC, now = ticks,
            ),
            Meal.LUNCH,
        )
        val job = backgroundScope.launch { vm.state.collect {} }
        assertEquals(LocalDate.of(2026, 11, 20), vm.state.value.today)

        clock.now = Instant.parse("2026-11-21T00:01:00Z")
        ticks.value = clock.now
        assertEquals(LocalDate.of(2026, 11, 21), vm.state.value.today)
        assertEquals(LocalDate.of(2026, 11, 21), read.last())

        vm.water()
        vm.relog(FoodItem("Porridge", "1 bowl"))
        assertEquals(listOf(LocalDate.of(2026, 11, 21)), water)
        assertEquals(listOf(LocalDate.of(2026, 11, 21)), logged)
        job.cancel()
    }
}
