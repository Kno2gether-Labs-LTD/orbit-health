package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.BusyEvent
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.Place
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/*
 * 0.9 coach modes, places and the behaviour record: the app-side store contract (plan Lane A, Task A1), on the
 * engine's types (ModeState, Eligibility, Place, BusyEvent). Room implementations: RoomModeStores.kt.
 */

/** The state before any mode is chosen (an upgrade from 0.8, or a fresh install): GUIDE, no lock. */
fun defaultModeState(today: LocalDate) = ModeState(CoachMode.GUIDE, today, lockedUntil = null)

interface ModeStore {
    /** The current mode state; [defaultModeState] (GUIDE, unlocked) until a mode is chosen. */
    val state: Flow<ModeState>
    /** Whether the user ever chose a mode (false after an upgrade: Today offers "Choose how your coach works with you"). */
    val chosen: Flow<Boolean>
    suspend fun current(): ModeState
    suspend fun save(state: ModeState)
    /** Age and BMI from the profile, the two private answers from onboarding, and whether protection is on. */
    val eligibility: Flow<Eligibility>
    /**
     * Turning [pregnant] on starts protection, at any age. Turning it off never ends protection. If no dates are
     * recorded, it also makes the same changes as ending a pregnancy.
     */
    suspend fun saveEligibility(pregnant: Boolean, eatingDisorderHistory: Boolean)
    /**
     * Like [saveEligibility], but saves only the "I'm pregnant" answer: the other one is kept as stored. Returns whether a
     * pregnancy is still recorded once it's saved, or null if that can't be told. The default is for fakes: the real
     * store keeps the other answer inside its own transaction.
     */
    suspend fun savePregnant(pregnant: Boolean): Boolean? {
        saveEligibility(pregnant, eligibility.first().eatingDisorderHistory)
        return null
    }
    /** Saves only this answer, so it can never change the pregnancy one or protection. */
    suspend fun saveEatingDisorder(yes: Boolean) = saveEligibility(eligibility.first().pregnant, yes)
    /** The last day the daily mode check evaluated, or null before the first. */
    suspend fun lastEvaluated(): LocalDate?
    suspend fun markEvaluated(date: LocalDate)
}

interface PlaceStore {
    /**
     * Saved places, the default first. The first read with none seeds them from the coaching setup's kit (the 0.8
     * upgrade: "Gym" with the gym kit and "Home" with the home kit).
     */
    val places: Flow<List<Place>>
    suspend fun save(place: Place)
    /** False (nothing removed) for the last remaining place: there is always somewhere to train. */
    suspend fun delete(id: String): Boolean
    fun machineSetting(placeId: String, exerciseId: String): Flow<String?>
    /** Blank [text] clears it. */
    suspend fun saveMachineSetting(placeId: String, exerciseId: String, text: String)
    /** A Machine busy tap, with the [choice] taken (WAIT, SWAP or LATER) when there was one. */
    suspend fun recordBusy(event: BusyEvent, choice: String? = null)
    /** Busy events at [placeId] since [since] (the engine's `busyStations` reads the last 28 days). */
    suspend fun busyHistory(placeId: String, since: Instant): List<BusyEvent>
    /** The last pre-session answer at [placeId] ("Same as last time?"), or null before the first. */
    suspend fun lastAnswer(placeId: String): PrecheckAnswer?
    suspend fun saveAnswer(answer: PrecheckAnswer)
    /** The place the last session was at (the pre-session sheet's default), or null. */
    suspend fun lastPlaceId(): String?
}

/** One pre-session answer at a place: the minutes chosen, kit unticked for the day and "Gym is busy". */
data class PrecheckAnswer(val placeId: String, val minutes: Int, val unavailable: Set<String>, val busy: Boolean)

/** One stored proof judgement (no photo). [kind] MEAL or PORTION; [verdict] FOOD, NOT_FOOD or UNCLEAR. */
data class ProofRecord(
    val uid: String,
    val date: LocalDate,
    val meal: String,
    val kind: String,
    val judged: Boolean,
    val verdict: String,
    val confidence: Double,
    val grams: Int?,
    val readingGrams: Int?,
    val createdAt: Instant,
)

interface ProofStore {
    fun forDate(date: LocalDate): Flow<List<ProofRecord>>
    suspend fun save(proof: ProofRecord)
}

/** One behaviour-record event as the phone shows it (You › Coach › Your record). */
data class InsightEvent(val uid: String, val at: Instant, val kind: String, val mode: String, val attrs: Map<String, String>)

/**
 * The behaviour record: append-only, kept on the phone whatever the scopes; synced only with INSIGHTS.
 * [log] keeps only kinds from `InsightEventDto.KINDS`, and only number, boolean and short code-like string attributes
 * (at most `InsightEventDto.MAX_ATTRS`): no names, free text or photos ever get in. Never throws.
 */
interface InsightLog {
    val events: Flow<List<InsightEvent>>
    suspend fun log(kind: String, attrs: Map<String, Any?> = emptyMap())
}
