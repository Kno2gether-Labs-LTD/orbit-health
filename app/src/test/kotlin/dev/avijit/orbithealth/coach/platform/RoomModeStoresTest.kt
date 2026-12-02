package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.engine.BusyEvent
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Miss
import dev.avijit.orbithealth.coach.engine.MissKind
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.ProofRequest
import dev.avijit.orbithealth.sync.ProofResponse
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Modes, places, proofs and the behaviour record on Room (Task A1). Synthetic ("Sam"). */
@RunWith(RobolectricTestRunner::class)
class RoomModeStoresTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
    // Monday 23 Nov 2026, 08:00 UTC.
    private val now = Instant.parse("2026-11-23T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val today = LocalDate.of(2026, 11, 23)

    private var setup = CoachSetupDefaults.of(male = true).copy(
        kit = Kit(gym = setOf("dumbbell", "bench", "cable"), home = setOf("band")), defaultWhere = Where.HOME, preferredTime = "evening",
    )
    private val modes = RoomModeStore(db, clock, { ZoneOffset.UTC }, body = { 34 to 23.1 })
    private val places = RoomPlaceStore(db, { setup }, clock)
    private val proofs = RoomProofStore(db)
    private val insights = RoomInsightLog(db, mode = { modes.current().mode.name }, clock = clock)

    @After fun close() { db.close() }

    // ---- Review Focus 5: an upgrade from 0.8 ----

    @Test fun anUpgradeRunsGuideUnlockedAndOffersTheChoice() = runBlocking {
        val s = modes.state.first()
        assertEquals(CoachMode.GUIDE, s.mode)
        assertNull(s.lockedUntil)
        assertFalse(s.paused)
        assertTrue(s.misses.isEmpty())
        assertFalse(modes.chosen.first())
    }

    @Test fun theOldKitBecomesAGymAndAHome() = runBlocking {
        val list = places.places.first()
        assertEquals(listOf("home", "gym"), list.map { it.id }) // the default place (HOME) first
        val gym = list.single { it.id == "gym" }
        assertEquals("Gym", gym.name)
        assertEquals(PlaceKind.GYM, gym.kind)
        assertEquals(setOf("dumbbell", "bench", "cable"), gym.kit)
        val home = list.single { it.id == "home" }
        assertEquals("Home", home.name)
        assertEquals(PlaceKind.HOME, home.kind)
        assertEquals(setOf("band"), home.kit)
        assertEquals(18, home.usualHour) // "evening"
        assertEquals(45, home.usualMinutes)
        // Seeded once: a second read does not duplicate.
        assertEquals(2, places.places.first().size)
    }

    @Test fun aGymUserWithNoKitListedGetsTheFullGymTheyHadBefore() = runBlocking {
        setup = setup.copy(kit = Kit.NONE, defaultWhere = Where.GYM, preferredTime = null)
        val list = places.places.first()
        assertEquals("gym", list.first().id)
        assertEquals(Kit.FULL_GYM.gym, list.first().kit)
        assertNull(list.first().usualHour)
    }

    @Test fun aFreshInstallGymUserWithNothingTickedGetsTheFullGymButEditsAreNeverOverwritten() = runBlocking {
        // Seeded before onboarding: the defaults (home, nothing listed).
        setup = CoachSetupDefaults.of(male = true)
        val seeded = places.places.first()
        assertTrue(seeded.all { it.kit.isEmpty() })
        // Onboarding: a gym, nothing ticked.
        setup = setup.copy(defaultWhere = Where.GYM)
        for (p in RoomPlaceStore.fillFromSetup(seeded, setup)) places.save(p)
        assertEquals(Kit.FULL_GYM.gym, places.places.first().single { it.id == "gym" }.kit)
        // The user trims the gym in Places; a later coach-settings toggle does not undo it.
        places.save(places.places.first().single { it.id == "gym" }.copy(kit = setOf("dumbbell")))
        setup = setup.copy(kit = Kit(gym = setOf("dumbbell", "bench", "cable"), home = setOf("band")))
        val changed = RoomPlaceStore.fillFromSetup(places.places.first(), setup)
        assertEquals(listOf("home"), changed.map { it.id }) // only the empty home is filled
        assertEquals(setOf("band"), changed.single().kit)
    }

    // ---- modes ----

    @Test fun aChosenModeIsKeptWithItsLockAndMisses() = runBlocking {
        val chosen = ModeState(
            CoachMode.COMMANDER, today, today.plusDays(7),
            misses = listOf(Miss(today.minusDays(1), MissKind.SESSION_SKIPPED), Miss(today, MissKind.MEAL_UNLOGGED, "lunch")),
            screenTargetMin = 120,
        )
        modes.save(chosen)
        assertEquals(chosen, modes.state.first())
        assertEquals(chosen, modes.current())
        assertTrue(modes.chosen.first())
        // Sunday 22 Nov is the previous ISO week (and before the mode was chosen).
        assertEquals(1, dev.avijit.orbithealth.coach.engine.missesThisWeek(chosen, today))
    }

    @Test fun eligibilityTakesAgeAndBmiFromTheProfileAndKeepsTheAnswersPrivate() = runBlocking {
        assertEquals(Eligibility(34, 23.1, pregnant = false, eatingDisorderHistory = false), modes.eligibility.first())
        modes.saveEligibility(pregnant = true, eatingDisorderHistory = false)
        assertEquals(Eligibility(34, 23.1, pregnant = true, eatingDisorderHistory = false, careMode = true), modes.eligibility.first())
        // Answering eligibility is not choosing a mode.
        assertFalse(modes.chosen.first())
        modes.save(defaultModeState(today).copy(mode = CoachMode.PARTNER))
        assertTrue(modes.eligibility.first().pregnant) // saving the mode keeps the answers
    }

    // ---- places ----

    @Test fun placesAreAddedEditedAndNeverAllRemoved() = runBlocking {
        places.places.first()
        places.save(Place("city", "City Gym", PlaceKind.GYM, setOf("leg_press"), usualHour = 7, usualMinutes = 60))
        assertEquals(listOf("home", "gym", "city"), places.places.first().map { it.id })
        places.save(Place("city", "City Gym", PlaceKind.GYM, setOf("leg_press", "rack"), usualHour = 7, usualMinutes = 90))
        assertEquals(90, places.places.first().single { it.id == "city" }.usualMinutes)
        assertTrue(places.delete("gym"))
        assertTrue(places.delete("city"))
        assertFalse(places.delete("home"))
        assertEquals(listOf("home"), places.places.first().map { it.id })
    }

    @Test fun machineSettingsAreKeptPerPlaceAndExercise() = runBlocking {
        places.saveMachineSetting("gym", "leg_press", "  seat 4, back 2 ")
        assertEquals("seat 4, back 2", places.machineSetting("gym", "leg_press").first())
        assertNull(places.machineSetting("home", "leg_press").first())
        places.saveMachineSetting("gym", "leg_press", " ")
        assertNull(places.machineSetting("gym", "leg_press").first())
    }

    @Test fun busyEventsAreReadBackSinceACutOff() = runBlocking {
        places.recordBusy(BusyEvent("gym", "leg_press", now.minusSeconds(40L * 86_400)), "WAIT")
        places.recordBusy(BusyEvent("gym", "leg_press", now.minusSeconds(3_600)), "SWAP")
        places.recordBusy(BusyEvent("home", "bench", now))
        val recent = places.busyHistory("gym", now.minusSeconds(28L * 86_400))
        assertEquals(listOf(BusyEvent("gym", "leg_press", now.minusSeconds(3_600))), recent)
    }

    @Test fun theLastPreSessionAnswerIsRememberedPerPlace() = runBlocking {
        places.places.first()
        assertNull(places.lastAnswer("gym"))
        assertNull(places.lastPlaceId())
        places.saveAnswer(PrecheckAnswer("gym", 30, setOf("cable", "bench"), busy = true))
        assertEquals(PrecheckAnswer("gym", 30, setOf("bench", "cable"), true), places.lastAnswer("gym"))
        assertNull(places.lastAnswer("home"))
        assertEquals("gym", places.lastPlaceId())
        // Editing the place keeps the answer.
        places.save(places.places.first().single { it.id == "gym" }.copy(usualMinutes = 60))
        assertEquals(30, places.lastAnswer("gym")!!.minutes)
    }

    // ---- proofs ----

    @Test fun proofsAreStoredByDateWithoutAPhoto() = runBlocking {
        val p = ProofRecord("proof0001", today, "lunch", ProofRequest.MEAL, true, ProofResponse.FOOD, 0.92, 450, null, now)
        proofs.save(p)
        assertEquals(listOf(p), proofs.forDate(today).first())
        assertTrue(proofs.forDate(today.minusDays(1)).first().isEmpty())
    }

    @Test fun aNetworkFailureStoresTheProofSubmittedUnjudgedNeverAMiss() = runBlocking {
        val capture = ProofCapture(proofs, judge = { _, _ -> throw IOException("offline") }, insights = insights, clock = clock, zone = { ZoneOffset.UTC })
        val r = capture.prove(byteArrayOf(1, 2, 3), meal = "dinner", kind = ProofRequest.MEAL)
        assertEquals(ProofOutcome.SAVED_UNCHECKED, r)
        val stored = proofs.forDate(today).first().single()
        assertFalse(stored.judged)
        assertEquals(ProofResponse.UNCLEAR, stored.verdict)
        assertEquals("Saved — couldn't check it this time", r.message)
    }

    @Test fun noServerAndNoModelAreUnjudgedToo() = runBlocking {
        val none = ProofCapture(proofs, judge = null, insights = insights, clock = clock, zone = { ZoneOffset.UTC })
        assertEquals(ProofOutcome.SAVED_UNCHECKED, none.prove(byteArrayOf(1), "breakfast", ProofRequest.MEAL))
        val noModel = ProofCapture(proofs, judge = { _, _ -> ProofResponse(judged = false) }, insights = insights, clock = clock, zone = { ZoneOffset.UTC })
        assertEquals(ProofOutcome.SAVED_UNCHECKED, noModel.prove(byteArrayOf(1), "lunch", ProofRequest.MEAL))
        assertEquals(2, proofs.forDate(today).first().count { !it.judged })
    }

    @Test fun onlyAConfidentNotFoodAsksForAnotherPhoto() = runBlocking {
        var answer = ProofResponse(judged = true, verdict = ProofResponse.NOT_FOOD, confidence = 0.9)
        var asked: ProofRequest? = null
        val capture = ProofCapture(proofs, judge = { _, req -> asked = req; answer }, insights = insights, clock = clock, zone = { ZoneOffset.UTC })
        val sure = capture.prove(byteArrayOf(1), "lunch", ProofRequest.MEAL, planMeal = "chicken_rice")
        assertEquals(ProofOutcome.NOT_FOOD, sure)
        assertEquals("That doesn't look like food — try again", sure.message)
        assertEquals("chicken_rice", asked!!.planMeal)
        answer = answer.copy(confidence = 0.6) // low confidence: allowed this time
        assertEquals(ProofOutcome.LOGGED, capture.prove(byteArrayOf(1), "lunch", ProofRequest.MEAL))
        answer = ProofResponse(judged = true, verdict = ProofResponse.FOOD, confidence = 0.8, grams = 420)
        val ok = capture.prove(byteArrayOf(1), "lunch", ProofRequest.PORTION, portionGrams = 400)
        assertEquals(ProofOutcome.LOGGED, ok)
        assertEquals("Logged ✓", ok.message)
        assertEquals(400, asked!!.portionGrams)
        assertEquals(ProofRequest.PORTION, proofs.forDate(today).first().last().kind)
        // The record has the submission and the judgement, with confidence, and nothing else.
        val kinds = insights.events.first().map { it.kind }
        assertTrue(InsightEventDto.PROOF_SUBMITTED in kinds && InsightEventDto.PROOF_JUDGED in kinds)
    }

    // ---- the behaviour record ----

    @Test fun theRecordKeepsKnownKindsAndOnlyCodeLikeAttributes() = runBlocking {
        modes.save(defaultModeState(today).copy(mode = CoachMode.PARTNER))
        insights.log(InsightEventDto.MACHINE_BUSY, mapOf("station" to "leg_press", "choice" to "WAIT", "note" to "the guy in red never leaves", "n" to 2, "ok" to true, "none" to null))
        insights.log("made_up_kind", mapOf("n" to 1))
        val events = insights.events.first()
        val e = events.single()
        assertEquals(InsightEventDto.MACHINE_BUSY, e.kind)
        assertEquals("PARTNER", e.mode)
        assertEquals(mapOf("station" to "leg_press", "choice" to "WAIT", "n" to "2", "ok" to "true"), e.attrs)
        assertEquals(now, e.at)
        // The push sees it once.
        val up = insights.unsyncedInsights(100)
        assertEquals(1, up.size)
        assertEquals("2", up.single().attrs["n"]!!.jsonPrimitive.content)
        insights.insightsSynced(up.map { it.uid })
        assertTrue(insights.unsyncedInsights(100).isEmpty())
    }

    @Test fun theRecordCapsAttributes() = runBlocking {
        insights.log(InsightEventDto.CHECK_IN, (1..20).associate { "a$it" to it })
        assertEquals(InsightEventDto.MAX_ATTRS, insights.events.first().single().attrs.size)
    }
}
