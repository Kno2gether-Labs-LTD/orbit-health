package dev.avijit.orbithealth.ui.food

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.PhotoLogItem
import dev.avijit.orbithealth.server.NoModel
import dev.avijit.orbithealth.server.NotPaired
import dev.avijit.orbithealth.server.ServerOutdated
import dev.avijit.orbithealth.server.ServerUnreachable
import dev.avijit.orbithealth.sync.ClarifyingQuestionDto
import dev.avijit.orbithealth.sync.EstimateTotalsDto
import dev.avijit.orbithealth.sync.EstimatedItemDto
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodLookupResponse
import dev.avijit.orbithealth.sync.Per100gDto
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Describe it": the photo flow's three steps from a description, with the same fallbacks to manual entry. */
@OptIn(ExperimentalCoroutinesApi::class)
class DescribeMealViewModelTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-20T08:30:00Z"), ZoneOffset.UTC)

    private fun item(name: String, g: Double, kcal: Double, visible: Boolean = true) =
        EstimatedItemDto(name, visible, g, g * 0.8, g * 1.2, "", Per100gDto(kcal, 5.0, 10.0, 5.0), "model", "medium", g * kcal / 100, 0.0, 0.0, 0.0)

    private val breakfast = FoodEstimateResponse(
        "ok",
        listOf(item("egg, fried", 100.0, 196.0), item("toast", 60.0, 290.0), item("butter", 10.0, 717.0, visible = false), item("latte", 350.0, 54.0)),
        ClarifyingQuestionDto("Whole or oat milk?", listOf("Whole", "Oat")), "medium",
        EstimateTotalsDto(630.0, 500.0, 760.0, 30.0, 50.0, 30.0), "test",
    )

    private inner class Fake {
        var estimateText: suspend (String, Meal) -> FoodEstimateResponse = { _, _ -> breakfast }
        val sent = mutableListOf<String>()
        var photos = 0
        val logged = mutableListOf<Pair<List<PhotoLogItem>, Meal>>()
        fun deps() = PhotoEstimateDeps(
            paired = { true },
            estimate = { _, _, _ -> photos++; breakfast },
            estimateText = { d, m -> sent += d; estimateText(d, m) },
            lookup = { FoodLookupResponse(false) },
            log = { items, meal, _: LocalDate -> logged += items to meal },
            clock = clock, zone = ZoneOffset.UTC,
        )
    }

    private fun TestScope.vm(f: Fake) = PhotoEstimateViewModel(f.deps(), Meal.BREAKFAST, backgroundScope, EstimateSource.TEXT).also { runCurrent() }

    @Test fun describeRunsTheSameThreeStepsWithoutAPhoto() = runTest {
        val f = Fake()
        val vm = vm(f)
        assertEquals(EstimateSource.TEXT, vm.state.value.source)
        vm.describe() // nothing typed: nothing sent
        runCurrent()
        assertTrue(f.sent.isEmpty())

        vm.setDescription("  two eggs on toast with butter and a latte ")
        vm.describe(); runCurrent()
        assertEquals(listOf("two eggs on toast with butter and a latte"), f.sent)
        assertEquals(0, f.photos)
        val s = vm.state.value
        assertEquals(PhotoStep.SEE, s.step)
        assertNull(s.photo)
        assertEquals(3, s.visibleItems.size)
        assertEquals(listOf("butter"), s.hiddenItems.map { it.name })

        vm.looksRight(); runCurrent()
        assertEquals(PhotoStep.HOW_MUCH, vm.state.value.step)
        vm.confirm()
        assertEquals(PhotoStep.RESULT, vm.state.value.step)
        var done = false
        vm.log { done = true }; runCurrent()
        assertTrue(done)
        assertEquals(Meal.BREAKFAST, f.logged.single().second)
        assertEquals(4, f.logged.single().first.size)
        assertEquals("ESTIMATED", f.logged.single().first.first().basis)
    }

    @Test fun aClarifyingAnswerResendsTheDescription() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.setDescription("eggs on toast and a latte")
        vm.describe(); runCurrent()
        vm.answer("Oat"); runCurrent()
        assertEquals("eggs on toast and a latte. Whole or oat milk? Oat", f.sent.last())
    }

    @Test fun descriptionsAreCappedAt300Characters() = runTest {
        val vm = vm(Fake())
        vm.setDescription("rice ".repeat(100))
        assertEquals(PhotoEstimateViewModel.MAX_DESCRIPTION, vm.state.value.description.length)
    }

    @Test fun offlineOldServerOrNoServerFallBackToManualEntry() = runTest {
        for ((error, blocker) in listOf(
            ServerUnreachable(IOException("down")) to PhotoBlocker.OFFLINE,
            ServerOutdated() to PhotoBlocker.SERVER_OUTDATED,
            NotPaired() to PhotoBlocker.NOT_PAIRED,
            NoModel() to PhotoBlocker.NO_MODEL,
        )) {
            val f = Fake().apply { estimateText = { _, _ -> throw error } }
            val vm = vm(f)
            vm.setDescription("soup")
            vm.describe(); runCurrent()
            assertEquals(blocker, vm.state.value.blocker)
            assertEquals(PhotoStep.CAPTURE, vm.state.value.step)
            assertNull(vm.state.value.error)
            val (title, body) = EstimateCopy.blocker(blocker, EstimateSource.TEXT)
            assertTrue(title.isNotBlank())
            assertTrue(body, body.contains("type the food in"))
        }
    }

    @Test fun photoModeKeepsItsOwnWording() {
        assertTrue(EstimateCopy.blocker(PhotoBlocker.NOT_PAIRED, EstimateSource.PHOTO).second.startsWith("Photo estimates"))
        assertTrue(EstimateCopy.blocker(PhotoBlocker.NOT_PAIRED, EstimateSource.TEXT).second.startsWith("Meal estimates"))
    }
}
