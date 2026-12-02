package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.Proposal
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.SetLog
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.content.Gender
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalDate

/*
 * The contract between the coach-platform data layer (lane D-data: Room v9, sync, sources) and the
 * coach-first UI (lane D-ui). D-data implements these in AppGraph; D-ui only depends on these types
 * (and fakes them in tests). Change them only together, in one commit.
 */

/** The user's coaching setup: kit, limits, where they train by default, and the chosen demonstrator. */
data class CoachSetup(
    val kit: Kit,
    val limits: Limits,
    val defaultWhere: Where,
    val athlete: Gender,
    val trainingDays: Set<Int>, // ISO day of week 1..7
    val preferredTime: String?, // "morning" | "lunch" | "evening" | null
    val autoApplySmall: Boolean,
    val learnFromChats: Boolean,
)

interface CoachSetupStore {
    val setup: Flow<CoachSetup>
    suspend fun save(setup: CoachSetup)
}

data class WorkoutSessionRow(
    val uid: String,
    val sessionId: String?,
    val name: String,
    val where: Where,
    val startedAt: Instant,
    val endedAt: Instant?,
    val feeling: String?, // "easy" | "solid" | "brutal"
)

data class WorkoutSetRow(
    val uid: String,
    val sessionUid: String,
    val exerciseId: String,
    val setIndex: Int,
    val reps: Int,
    val loadKg: Double?,
    val rpe: Int?,
    val durationSec: Int?,
    /** 0.9 player: free text on the set, kept on the phone only. */
    val note: String? = null,
)

interface TrainingStore {
    /** The check every plan must pass before it's shown or started. */
    val care: CareTraining
    /**
     * The saved programme, or null before one is built. **Not checked**: only for changing it, or for facts like its
     * name and week. Never show or start its sessions; use [today], or [CareTraining.shown] or [CareTraining.check].
     */
    val activeProgram: Flow<Program?>
    /**
     * Today's plan from the coach engine (readiness, overrides and rest days already applied), checked by [care]. Emits
     * nothing until protection has been read.
     */
    fun today(date: LocalDate): Flow<TodayPlan?>
    val recentSessions: Flow<List<WorkoutSessionRow>>
    /** This, [buildProgram] and any other plan change throw [TrainingPausedException] during protection. */
    suspend fun saveProgram(program: Program)
    /** Builds a programme locally (engine) and, when a server with TRAINING is paired, asks the brain for a draft. */
    suspend fun buildProgram(): Program
    /**
     * Starts a workout. Throws [TrainingPausedException] unless [plan] is exactly what [care] allows now. A plan with no
     * exercises only records something (a treadmill walk, training elsewhere), so it's always allowed.
     */
    suspend fun startSession(plan: SessionPlan, where: Where): String
    suspend fun logSet(sessionUid: String, set: WorkoutSetRow)
    suspend fun finishSession(sessionUid: String, feeling: String?)
    fun setsFor(sessionUid: String): Flow<List<WorkoutSetRow>>
    fun history(exerciseId: String): Flow<List<SetLog>>
    /** Next working load for a planned exercise (progression + applied ChangeLoad). */
    suspend fun nextLoad(sessionId: String, exerciseId: String): Double?
}

enum class ProposalStatus { PENDING, APPLIED, DECLINED, UNDONE }

data class StoredProposal(
    val id: String,
    val proposal: Proposal, // always the validated, normalised proposal
    val big: Boolean, // decided on the phone (engine isBig)
    val status: ProposalStatus,
    val createdAt: Instant,
    val source: String, // "brain" | "engine"
)

interface ProposalStore {
    val pending: Flow<List<StoredProposal>>
    val recent: Flow<List<StoredProposal>>
    /** Ids of applied proposals Undo would accept now (the newest change to the current programme, facts, meals). */
    val undoable: Flow<Set<String>>
    suspend fun accept(id: String): Result<Unit>
    suspend fun decline(id: String): Result<Unit>
    suspend fun undo(id: String): Result<Unit>
    /**
     * A suggestion made on this phone (engine rules, Library "Add to a workout"): validated like a server one, stored
     * with source "engine", applied at once when small and the setup allows it, else left pending. Fails when invalid.
     */
    suspend fun propose(proposal: Proposal): Result<StoredProposal>

    /**
     * Like [propose], but it always waits for the user's tap, whatever the auto-apply setting (a coach moment's
     * suggestion: "Move to tomorrow?", "Lighter next time?").
     */
    suspend fun suggest(proposal: Proposal): Result<StoredProposal> = propose(proposal)
}

/** [kind]: "note", "preference", "limitation", "goal", "schedule", "equipment" or "pattern"; [source]: "user", "chat" or "brain" (a review). */
data class MemoryFact(val uid: String, val text: String, val kind: String, val source: String, val updatedAt: Instant)

interface MemoryStore {
    val facts: Flow<List<MemoryFact>>
    suspend fun remember(text: String, kind: String = "note")
    suspend fun forget(uid: String)
    suspend fun forgetAll()
}

/**
 * [feeling] (0.9 modes, "How do you feel?"): "great", "ok", "low" or "unwell"; [pain] the pain toggle. Either one
 * marks the day [unwell]: today's misses are excused and no make-up is added.
 */
data class CheckIn(
    val date: LocalDate, val mood: String?, val soreness: Int?, val note: String?,
    val feeling: String? = null, val pain: Boolean = false,
) {
    val unwell: Boolean get() = feeling == FEEL_UNWELL || pain
    /** No make-up today: unwell, pain, or soreness at [SORE_BLOCKS] of 10 or more (the spec's 4 of 5). */
    val blocksMakeup: Boolean get() = unwell || (soreness ?: 0) >= SORE_BLOCKS

    companion object {
        const val FEEL_GREAT = "great"
        const val FEEL_OK = "ok"
        const val FEEL_LOW = "low"
        const val FEEL_UNWELL = "unwell"
        val FEELINGS = listOf(FEEL_GREAT, FEEL_OK, FEEL_LOW, FEEL_UNWELL)
        const val SORE_BLOCKS = 8
        /** The check-in's soreness chips: a little, some, very sore (0..10). */
        val SORENESS = listOf("A little" to 2, "Some" to 5, "Very sore" to 8)
    }
}

interface CheckInStore {
    fun forDate(date: LocalDate): Flow<CheckIn?>
    suspend fun save(checkIn: CheckIn)
}

/** One source of all four stores plus content, wired by AppGraph. */
interface CoachPlatform {
    val setupStore: CoachSetupStore
    val training: TrainingStore
    val proposals: ProposalStore
    val memory: MemoryStore
    val checkIns: CheckInStore
}
