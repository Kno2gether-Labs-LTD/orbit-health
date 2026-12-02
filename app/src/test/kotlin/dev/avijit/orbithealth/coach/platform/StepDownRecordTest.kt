package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.data.CycleStateEntity
import dev.avijit.orbithealth.data.InsightEventEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.coach.ModeViewModel
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The stored record never shows why Commander stepped down, but Today can still explain it. Made-up data only. */
@RunWith(RobolectricTestRunner::class)
class StepDownRecordTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), OrbitDatabase::class.java)
        .allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val monday = LocalDate.of(2026, 11, 30)
    private val clock = Clock.fixed(Instant.parse("${monday}T09:00:00Z"), ZoneOffset.UTC)

    private val body = MutableStateFlow<Pair<Int?, Double?>>(30 to 23.0)
    private val modes = RoomModeStore(db, clock, { ZoneOffset.UTC }, body = { body.value }, bodyChanges = body.map { })
    private val insights = RoomInsightLog(db, mode = { modes.current().mode.name }, clock = clock)
    private val gate = dev.avijit.orbithealth.cycle.FakeCareGate()
    private val platform = TestCoach.platform()
    private val commander = changeMode(null, CoachMode.COMMANDER, monday.minusDays(7))

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    /** Each cause, and the answers she gives on the mode screen for it. */
    private enum class Cause(val pregnant: Boolean = false, val eatingDisorder: Boolean = false) {
        PREGNANT(pregnant = true), CARE_MODE, AGE, BMI, EATING_DISORDER(eatingDisorder = true)
    }

    private suspend fun reset(unwell: Boolean) {
        db.clearAllTables()
        body.value = 30 to 23.0
        platform.checkIns.save(CheckIn(monday, null, null, null, pain = unwell))
        modes.save(commander)
    }

    private suspend fun happen(cause: Cause) {
        if (cause == Cause.CARE_MODE) db.cycleDao().saveState(CycleStateEntity(careMode = true))
        if (cause == Cause.AGE) body.value = 17 to 23.0
        if (cause == Cause.BMI) body.value = 30 to 18.0
        modes.saveEligibility(cause.pregnant, cause.eatingDisorder)
    }

    private fun viewModel() = ModeViewModel(modes, platform.checkIns, insights, clock, gate, scope, removeMistaken = {}, pregnancyRecorded = kotlinx.coroutines.flow.flowOf(false))

    private suspend fun dailyCheck() = ModeEnforcer(
        modes, platform.training, platform.checkIns, insights, meals = { emptyMap() }, screenMinutes = { null }, clock = clock,
    ).run(monday)

    /** The stored mode change, with only its id and time removed. */
    private suspend fun storedChange(): InsightEventEntity {
        val all = db.insightDao().recent(50).first()
        for (event in all) for (word in listOf("pregnan", "care", "not_eligible")) assertFalse(word, word in event.toString().lowercase())
        return all.single { it.kind == InsightEventDto.MODE_CHANGED }.copy(uid = "", atMs = 0)
    }

    @Test fun everyStepDownIsStoredExactlyLikeHerOwnChange() = runBlocking {
        for (unwell in listOf(false, true)) {
            reset(unwell)
            viewModel().change(CoachMode.PARTNER)
            val own = storedChange()
            assertTrue(own.attrsJson, "\"reason\":\"user\"" in own.attrsJson && "\"unwellStepDown\":$unwell" in own.attrsJson)
            for (cause in Cause.entries) {
                reset(unwell)
                happen(cause)
                dailyCheck()
                assertEquals("$cause, daily check, unwell=$unwell", own, storedChange())

                reset(unwell)
                happen(cause)
                viewModel().saveEligibility(cause.pregnant, cause.eatingDisorder).join()
                assertEquals("$cause, mode settings, unwell=$unwell", own, storedChange())
            }
        }
    }

    private suspend fun noteShows() = steppedDownToday(insights.events.first(), modes.eligibility.first(), monday, ZoneOffset.UTC)

    @Test fun todayExplainsEveryCause() = runBlocking {
        for (cause in Cause.entries) {
            reset(unwell = false)
            happen(cause)
            assertFalse("$cause, before the step-down", noteShows())
            dailyCheck()
            assertTrue(cause.name, noteShows())
        }
    }

    @Test fun todayDoesntExplainAnOrdinaryChange() = runBlocking {
        for (unwell in listOf(false, true)) {
            reset(unwell)
            viewModel().change(CoachMode.PARTNER)
            storedChange()
            assertFalse(noteShows())
        }
    }

    @Test fun theNoteNeedsACommanderToPartnerChangeToday() {
        val blocked = Eligibility(30, 18.0, pregnant = false, eatingDisorderHistory = false)
        fun shows(from: CoachMode, to: CoachMode, at: String, kind: String = InsightEventDto.MODE_CHANGED) = steppedDownToday(
            listOf(InsightEvent("x", Instant.parse(at), kind, "PARTNER", mapOf("from" to from.name, "to" to to.name))),
            blocked, monday, ZoneOffset.UTC,
        )
        assertTrue("the reason isn't used", shows(CoachMode.COMMANDER, CoachMode.PARTNER, "${monday}T00:15:00Z"))
        assertFalse(shows(CoachMode.COMMANDER, CoachMode.PARTNER, "${monday.minusDays(1)}T23:59:00Z"))
        assertFalse(shows(CoachMode.COMMANDER, CoachMode.GUIDE, "${monday}T00:15:00Z"))
        assertFalse(shows(CoachMode.GUIDE, CoachMode.PARTNER, "${monday}T00:15:00Z"))
        assertFalse(shows(CoachMode.COMMANDER, CoachMode.PARTNER, "${monday}T00:15:00Z", InsightEventDto.MODE_CHOSEN))
    }

    @Test fun todayGetsNewBodyDataWithoutAModeChange() = runBlocking {
        reset(unwell = false)
        val state = viewModel().state
        suspend fun awaitBlocked(blocked: Boolean) = withTimeout(5_000) { state.first { it.loaded && (it.commanderBlocked != null) == blocked } }
        awaitBlocked(false)
        body.value = 30 to 18.0
        awaitBlocked(true)
        body.value = 30 to 23.0
        awaitBlocked(false)
        body.value = 17 to 23.0
        awaitBlocked(true)
        Unit
    }
}
