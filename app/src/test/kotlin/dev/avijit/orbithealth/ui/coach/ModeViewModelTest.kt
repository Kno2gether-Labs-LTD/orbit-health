package dev.avijit.orbithealth.ui.coach

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.ModeChange
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.engine.policyFor
import dev.avijit.orbithealth.coach.platform.CheckIn
import dev.avijit.orbithealth.coach.platform.ModeCard
import dev.avijit.orbithealth.coach.platform.ModeEnforcerTest
import dev.avijit.orbithealth.coach.platform.WellbeingTest
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Choosing and changing the mode through the engine's lock (Task A3; Review Focus 1). Synthetic ("Sam"). */
class ModeViewModelTest {
    private val sunday = LocalDate.of(2026, 11, 22)
    private fun clockOn(d: LocalDate) = Clock.fixed(Instant.parse("${d}T09:00:00Z"), ZoneOffset.UTC)
    private val insights = WellbeingTest.FakeInsights()
    private val platform = TestCoach.platform()

    private fun vm(modes: ModeEnforcerTest.FakeModes, on: LocalDate) =
        ModeViewModel(modes, platform.checkIns, insights, clockOn(on), dev.avijit.orbithealth.cycle.FakeCareGate(), CoroutineScope(Dispatchers.Unconfined), removeMistaken = {}, pregnancyRecorded = kotlinx.coroutines.flow.flowOf(false))

    @Test fun theFirstChoiceIsAlwaysAllowedAndLocksForAWeek() = runBlocking {
        val modes = ModeEnforcerTest.FakeModes(null)
        assertEquals(ModeChange.Allowed, vm(modes, sunday).change(CoachMode.COMMANDER, 120))
        val s = modes.stored.value!!
        assertEquals(CoachMode.COMMANDER, s.mode)
        assertEquals(sunday.plusDays(7), s.lockedUntil)
        assertEquals(120, s.screenTargetMin)
        assertEquals(InsightEventDto.MODE_CHOSEN, insights.logged.single().first)
    }

    @Test fun softerIsLockedOnSaturdayAndFreeOnSundayStricterAlwaysFine() = runBlocking {
        val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.PARTNER, sunday))
        val saturday = vm(modes, sunday.plusDays(6))
        assertEquals(ModeChange.Locked(sunday.plusDays(7)), saturday.change(CoachMode.GUIDE))
        assertEquals("Locked until Sun 29 Nov", saturday.state.value.message)
        assertEquals(InsightEventDto.MODE_LOCK_REFUSED, insights.logged.last().first)
        assertEquals(ModeChange.Allowed, vm(modes, sunday.plusDays(7)).change(CoachMode.GUIDE))
        assertEquals(ModeChange.Allowed, vm(modes, sunday.plusDays(8)).change(CoachMode.COMMANDER))
    }

    @Test fun unwellTodayUnlocksOneStepDown() = runBlocking {
        val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.COMMANDER, sunday))
        val tue = sunday.plusDays(2)
        platform.checkIns.save(CheckIn(tue, null, null, null, pain = true))
        val v = vm(modes, tue)
        assertTrue(v.change(CoachMode.GUIDE) is ModeChange.Locked)
        assertEquals(ModeChange.Allowed, v.change(CoachMode.PARTNER))
        assertEquals(true, insights.logged.last().second["unwellStepDown"])
    }

    @Test fun commanderIsNotOfferedWhenTheGuardSaysNo() = runBlocking {
        val modes = ModeEnforcerTest.FakeModes(null)
        modes.saveEligibility(pregnant = false, eatingDisorderHistory = true)
        val v = vm(modes, sunday)
        assertTrue(v.change(CoachMode.COMMANDER) is ModeChange.NotEligible)
        assertTrue(v.state.value.message!!.contains("Partner is the strictest"))
        assertEquals(ModeChange.Allowed, v.change(CoachMode.PARTNER))
    }

    @Test fun aPausedCommanderRestartsAfterTheCoolOffWithStrikesReset() = runBlocking {
        val paused = changeMode(null, CoachMode.COMMANDER, sunday).copy(
            paused = true, pausedOn = sunday.plusDays(1),
            misses = listOf(dev.avijit.orbithealth.coach.engine.Miss(sunday.plusDays(1), dev.avijit.orbithealth.coach.engine.MissKind.SESSION_SKIPPED)),
        )
        val modes = ModeEnforcerTest.FakeModes(paused)
        assertTrue(vm(modes, sunday.plusDays(2)).change(CoachMode.COMMANDER) is ModeChange.Locked)
        assertEquals(ModeChange.Allowed, vm(modes, sunday.plusDays(4)).change(CoachMode.COMMANDER))
        assertTrue(modes.stored.value!!.misses.isEmpty())
        assertEquals(false, modes.stored.value!!.paused)
        assertEquals(InsightEventDto.RESUME, insights.logged.last().first)
        // Switching to Partner from a pause is always allowed.
        val again = ModeEnforcerTest.FakeModes(paused)
        assertEquals(ModeChange.Allowed, vm(again, sunday.plusDays(2)).change(CoachMode.PARTNER))
    }

    @Test fun theCardsReadTheirRulesFromThePolicyTable() {
        assertEquals("Supportive. Log when you like.", ModeCopy.line(CoachMode.GUIDE))
        assertEquals("Accountable. Log every meal, check in daily.", ModeCopy.line(CoachMode.PARTNER))
        assertEquals("Strict. Proof photos, fixed times, make-ups. 3 strikes and we pause.", ModeCopy.line(CoachMode.COMMANDER))
        val commander = ModeCopy.rules(policyFor(CoachMode.COMMANDER))
        assertTrue("Train within 45 minutes of your usual time" in commander)
        assertTrue("2 misses a week are fine; 3 misses and I warn, the 4th pauses" in commander)
        assertTrue("Train within 2 h of your usual time" in ModeCopy.rules(policyFor(CoachMode.PARTNER)))
    }

    @Test fun eachTodayCardHasItsCopy() {
        assertEquals("Choose how your coach works with you", ModeCopy.card(ModeCard.Offer).first)
        assertEquals("Strike 3 of 4 this week", ModeCopy.card(ModeCard.Strike(3, 4)).first)
        assertEquals("One more miss and I'll pause your plan", ModeCopy.card(ModeCard.Warning).first)
        assertTrue(ModeCopy.card(ModeCard.Paused(false, sunday.plusDays(4))).second.contains("Switch to Partner"))
        assertTrue(ModeCopy.card(ModeCard.Paused(true, null)).second.contains("restart Commander"))
    }

    @Test fun tappingTheCurrentModeDoesNothingAndAnyChangeAsksFirst() = runBlocking {
        val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.PARTNER, sunday))
        val v = vm(modes, sunday.plusDays(1))
        v.request(CoachMode.PARTNER)
        assertEquals(null, v.state.value.confirm)
        v.request(CoachMode.COMMANDER)
        assertEquals(CoachMode.COMMANDER, v.state.value.confirm)
        assertEquals("Lock Commander until Mon 30 Nov?", ModeCopy.confirm(CoachMode.COMMANDER, v.state.value.confirmUntil))
        assertEquals(CoachMode.PARTNER, modes.stored.value!!.mode) // nothing until confirmed
        v.cancelPending()
        assertEquals(null, v.state.value.confirm)
        v.request(CoachMode.COMMANDER)
        v.confirmPending()
        assertEquals(CoachMode.COMMANDER, modes.stored.value!!.mode)
    }

    @Test fun becomingIneligibleStepsCommanderDownKindlyAndSofterIsAlwaysAllowed() = runBlocking {
        val modes = ModeEnforcerTest.FakeModes(changeMode(null, CoachMode.COMMANDER, sunday))
        val v = vm(modes, sunday.plusDays(1))
        v.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        assertEquals(CoachMode.PARTNER, modes.stored.value!!.mode)
        assertEquals(null, modes.stored.value!!.lockedUntil)
        assertEquals(dev.avijit.orbithealth.coach.platform.STEP_DOWN_NOTE, v.state.value.message)
        assertEquals("user", insights.logged.last().second["reason"])
        // Still locked in Commander but now ineligible: softer is allowed (the app's wrapper over canChange).
        val locked = changeMode(null, CoachMode.COMMANDER, sunday)
        val e = dev.avijit.orbithealth.coach.engine.Eligibility(30, 17.9, false, false)
        assertEquals(ModeChange.Allowed, dev.avijit.orbithealth.coach.platform.canChangeMode(locked, CoachMode.GUIDE, sunday.plusDays(1), false, e))
        assertTrue(dev.avijit.orbithealth.coach.platform.canChangeMode(locked, CoachMode.GUIDE, sunday.plusDays(1), false, e.copy(bmi = 22.0)) is ModeChange.Locked)
    }
}
