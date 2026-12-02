package dev.avijit.orbithealth.ui.food

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.PhotoLogItem
import dev.avijit.orbithealth.server.NoModel
import dev.avijit.orbithealth.server.NoVision
import dev.avijit.orbithealth.sync.ClarifyingQuestionDto
import dev.avijit.orbithealth.sync.EstimateTotalsDto
import dev.avijit.orbithealth.sync.EstimatedItemDto
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodLookupResponse
import dev.avijit.orbithealth.sync.Per100gDto
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhotoEstimateViewModelTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-20T12:30:00Z"), ZoneOffset.UTC)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1)

    private fun item(name: String, g: Double, lo: Double, hi: Double, kcal: Double, p: Double, c: Double, f: Double, visible: Boolean = true) =
        EstimatedItemDto(name, visible, g, lo, hi, "", Per100gDto(kcal, p, c, f), "model", "medium", g * kcal / 100, g * p / 100, g * c / 100, g * f / 100)

    /** Sam's lunch: rice, chicken curry and the oil it implies. */
    private val lunch = FoodEstimateResponse(
        "ok",
        listOf(item("rice", 180.0, 140.0, 230.0, 130.0, 2.7, 28.0, 0.3), item("chicken curry", 220.0, 170.0, 290.0, 150.0, 14.0, 5.0, 8.0),
            item("cooking oil", 10.0, 5.0, 15.0, 884.0, 0.0, 0.0, 100.0, visible = false)),
        ClarifyingQuestionDto("Was it made with cream?", listOf("No", "A little")), "medium",
        EstimateTotalsDto(652.0, 481.0, 867.0, 34.0, 61.0, 28.0), "test", lookupAvailable = true,
    )

    private inner class Fake {
        var paired = true
        var estimate: suspend (ByteArray, String?, Meal) -> FoodEstimateResponse = { _, _, _ -> lunch }
        val hints = mutableListOf<String?>()
        val lookups = mutableListOf<String>()
        val logged = mutableListOf<Triple<List<PhotoLogItem>, Meal, LocalDate>>()
        fun deps() = PhotoEstimateDeps(
            paired = { paired },
            estimate = { j, h, m -> hints += h; estimate(j, h, m) },
            lookup = { n -> lookups += n; if ("brown" in n) FoodLookupResponse(true, "Rice, brown, cooked", Per100gDto(123.0, 2.7, 25.6, 1.0)) else FoodLookupResponse(false) },
            log = { items, meal, day -> logged += Triple(items, meal, day) },
            clock = clock, zone = ZoneOffset.UTC,
        )
    }

    private fun TestScope.vm(f: Fake, meal: Meal = Meal.LUNCH) = PhotoEstimateViewModel(f.deps(), meal, backgroundScope).also { runCurrent() }

    @Test fun thePavedPathLogsTheBestGuessAsEstimated() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.setHint("home-made")
        vm.onPhoto(jpeg)
        runCurrent()
        assertEquals(PhotoStep.SEE, vm.state.value.step)
        assertEquals(listOf("home-made"), f.hints)
        assertEquals(2, vm.state.value.visibleItems.size)
        assertEquals(1, vm.state.value.hiddenItems.size)
        vm.looksRight(); runCurrent()
        assertTrue("nothing renamed, nothing looked up", f.lookups.isEmpty())
        assertEquals(PhotoStep.HOW_MUCH, vm.state.value.step)
        vm.confirm()
        assertEquals(PhotoStep.RESULT, vm.state.value.step)
        val t = PhotoMath.totals(vm.state.value.items)
        assertEquals(652, t.kcal)
        assertEquals("about 652 kcal · 481–867", PhotoMath.headline(t))
        assertTrue("nothing saved before Log", f.logged.isEmpty())
        var done = false
        vm.log { done = true }; runCurrent()
        assertTrue(done)
        val (items, meal, day) = f.logged.single()
        assertEquals(Meal.LUNCH, meal); assertEquals(LocalDate.parse("2026-11-20"), day)
        assertEquals(listOf("rice", "chicken curry", "cooking oil"), items.map { it.item.name })
        assertTrue(items.all { it.basis == "ESTIMATED" })
        assertEquals(234, items[0].item.kcal)
        assertEquals("180 g", items[0].item.portion)
        assertEquals(180.0, items[0].estimatedGrams!!, 0.0)
    }

    @Test fun editsRenamesAndWeighingAreRecorded() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.onPhoto(jpeg); runCurrent()
        val (rice, curry, oil) = vm.state.value.items
        vm.rename(rice.key, "brown rice")
        vm.toggleHidden(oil.key) // the user says no oil
        vm.add("mango lassi")
        vm.looksRight(); runCurrent()
        assertEquals(listOf("brown rice", "mango lassi"), f.lookups.sorted())
        val s = vm.state.value
        assertEquals("usda", s.items.first { it.key == rice.key }.per100gSource)
        assertEquals(123.0, s.items.first { it.key == rice.key }.per100g!!.kcal, 0.0)
        val lassi = s.items.first { it.added }
        assertNull("no match: kcal must be typed", lassi.per100g)
        assertFalse(s.canConfirm)
        vm.setManualKcal(lassi.key, "260")
        assertTrue(vm.state.value.canConfirm)

        vm.portion(curry.key, 1.5)
        vm.setWeighing(rice.key, true)
        vm.typeGrams(rice.key, "200")
        vm.confirm()
        val items = vm.state.value.counted.associateBy { it.name }
        assertEquals(GramsBasis.WEIGHED, items.getValue("brown rice").basis)
        assertEquals(GramsBasis.EDITED, items.getValue("chicken curry").basis)
        assertEquals(330.0, items.getValue("chicken curry").grams, 0.0)
        assertFalse("oil switched off", "cooking oil" in items)
        // 200 g × 123 + 330 g × 150 + 260 typed
        assertEquals(246 + 495 + 260, PhotoMath.totals(vm.state.value.items).kcal)
        vm.log {}; runCurrent()
        val saved = f.logged.single().first.associateBy { it.item.name }
        assertEquals("WEIGHED", saved.getValue("brown rice").basis)
        assertEquals(180.0, saved.getValue("brown rice").estimatedGrams!!, 0.0)
        assertEquals("EDITED", saved.getValue("chicken curry").basis)
        assertNull(saved.getValue("mango lassi").estimatedGrams)
        assertEquals(260, saved.getValue("mango lassi").item.kcal)
    }

    @Test fun allWeighedDropsTheRange() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.onPhoto(jpeg); runCurrent()
        for (i in vm.state.value.items) { vm.setWeighing(i.key, true); vm.typeGrams(i.key, i.grams.toInt().toString()) }
        val t = PhotoMath.totals(vm.state.value.items)
        assertTrue(t.allWeighed)
        assertEquals("652 kcal · from your weights", PhotoMath.headline(t))
    }

    @Test fun backStepsThroughTheFlowWithoutSaving() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.onPhoto(jpeg); runCurrent()
        vm.looksRight(); runCurrent(); vm.confirm()
        assertTrue(vm.back()); assertEquals(PhotoStep.HOW_MUCH, vm.state.value.step)
        assertTrue(vm.back()); assertEquals(PhotoStep.SEE, vm.state.value.step)
        assertTrue(vm.back()); assertEquals(PhotoStep.CAPTURE, vm.state.value.step)
        assertFalse(vm.back())
        assertTrue(f.logged.isEmpty())
    }

    @Test fun aClarifyingAnswerAsksAgainWithIt() = runTest {
        val f = Fake()
        val vm = vm(f)
        vm.onPhoto(jpeg); runCurrent()
        vm.answer("A little"); runCurrent()
        assertEquals("Was it made with cream? A little", f.hints.last())
        assertEquals(PhotoStep.SEE, vm.state.value.step)
    }

    @Test fun noServerNoModelAndNoVisionOfferManualEntry() = runTest {
        val none = Fake().apply { paired = false }
        assertEquals(PhotoBlocker.NOT_PAIRED, vm(none).state.value.blocker)
        val noModel = Fake().apply { estimate = { _, _, _ -> throw NoModel() } }
        val vm = vm(noModel)
        vm.onPhoto(jpeg); runCurrent()
        assertEquals(PhotoBlocker.NO_MODEL, vm.state.value.blocker)
        assertEquals(PhotoStep.CAPTURE, vm.state.value.step)
        val blind = Fake().apply { estimate = { _, _, _ -> throw NoVision() } }
        val vm2 = vm(blind)
        vm2.onPhoto(jpeg); runCurrent()
        assertEquals(PhotoBlocker.NO_VISION, vm2.state.value.blocker)
    }
}
