package dev.avijit.orbithealth.ui.food

import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.coach.platform.ProofOutcome
import dev.avijit.orbithealth.sync.ProofRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** "Prove this meal" and "Show the scale": the three result states (Task A2). */
class ProofViewModelTest {
    private val unconfined = CoroutineScope(Dispatchers.Unconfined)

    @Test fun eachOutcomeIsShownAndNotFoodCanBeRetried() {
        var next = ProofOutcome.LOGGED
        val asked = mutableListOf<String>()
        val vm = ProofViewModel(Meal.LUNCH, ProofRequest.MEAL, null, prove = { _, meal, kind, _ -> asked += "$meal/$kind"; next }, scope = unconfined)
        vm.onPhoto(byteArrayOf(1))
        assertEquals(ProofOutcome.LOGGED, vm.state.value.outcome)
        assertEquals("Logged ✓", vm.state.value.outcome!!.message)
        assertFalse(vm.state.value.checking)
        next = ProofOutcome.SAVED_UNCHECKED
        vm.onPhoto(byteArrayOf(1))
        assertEquals("Saved — couldn't check it this time", vm.state.value.outcome!!.message)
        next = ProofOutcome.NOT_FOOD
        vm.onPhoto(byteArrayOf(1))
        assertEquals("That doesn't look like food — try again", vm.state.value.outcome!!.message)
        vm.again()
        assertNull(vm.state.value.outcome)
        assertEquals(listOf("lunch/MEAL", "lunch/MEAL", "lunch/MEAL"), asked)
    }

    @Test fun showTheScaleCarriesThePlansPortion() {
        var grams: Int? = null
        val vm = ProofViewModel(Meal.DINNER, ProofRequest.PORTION, 400, prove = { _, _, kind, g -> grams = g; assertEquals(ProofRequest.PORTION, kind); ProofOutcome.LOGGED }, scope = unconfined)
        assertEquals("Show the " to "scale", ProofCopy.title(vm.state.value.kind))
        vm.onPhoto(byteArrayOf(1))
        assertEquals(400, grams)
    }
}
