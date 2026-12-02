package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.AddRestDay
import dev.avijit.orbithealth.coach.engine.ChangeLoad
import dev.avijit.orbithealth.coach.engine.CoachProfile
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.MoveMeal
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.Proposal
import dev.avijit.orbithealth.coach.engine.RememberFact
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.SetLog
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.UndoResult
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.apply as applyProposal
import dev.avijit.orbithealth.coach.engine.buildProgram as engineBuildProgram
import dev.avijit.orbithealth.coach.engine.isBig
import dev.avijit.orbithealth.coach.engine.nextLoad as engineNextLoad
import dev.avijit.orbithealth.coach.engine.pickTemplate
import dev.avijit.orbithealth.coach.engine.planToday
import dev.avijit.orbithealth.coach.engine.undo as undoProposal
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.Gender
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.cycle.FakeCareGate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A [CoachPlatform] held in memory, for UI tests only (production uses RoomCoachPlatform via AppGraph).
 * Nothing survives a restart. The first programme is built from the content pack with the engine's [engineBuildProgram]
 * the first time anyone asks for it. [pack] and [profile] are called off the main thread by the caller's flows.
 */
class InMemoryCoachPlatform(
    private val pack: suspend () -> ContentPack,
    private val profile: suspend () -> CoachProfile,
    private val clock: Clock = Clock.systemDefaultZone(),
    initialSetup: CoachSetup = DEFAULT_SETUP,
    private val careGate: CareGate = FakeCareGate(),
) : CoachPlatform {
    private val zone: ZoneId get() = clock.zone
    private fun today(): LocalDate = LocalDate.now(clock)

    private val setupState = MutableStateFlow(initialSetup)
    private val programState = MutableStateFlow<Program?>(null)
    private val sessions = MutableStateFlow<List<WorkoutSessionRow>>(emptyList())
    private val sets = MutableStateFlow<List<WorkoutSetRow>>(emptyList())
    private val proposalsState = MutableStateFlow<List<Held>>(emptyList())
    private val facts = MutableStateFlow<List<MemoryFact>>(emptyList())
    private val checkInState = MutableStateFlow<Map<LocalDate, CheckIn>>(emptyMap())
    private val buildLock = Mutex()

    /** A proposal and, once applied, the programme before it (for Undo) and the version it produced. */
    private data class Held(val stored: StoredProposal, val before: Program? = null, val appliedVersion: Int? = null, val factUid: String? = null)

    override val setupStore: CoachSetupStore = object : CoachSetupStore {
        override val setup: Flow<CoachSetup> = setupState
        override suspend fun save(setup: CoachSetup) { setupState.value = setup }
    }

    override val training: TrainingStore = object : TrainingStore {
        override val care = CareTraining(
            careGate, catalog = { pack().exercises }, limits = { setupState.value.limits },
            lastLoad = { id -> sets.value.lastOrNull { it.exerciseId == id && it.loadKg != null }?.loadKg },
        )
        override val activeProgram: Flow<Program?> = programState.onStart { ensureProgram() }

        override fun today(date: LocalDate): Flow<TodayPlan?> = combine(activeProgram, care.states) { p, c ->
            care.today(p, c) { program, catalog -> planToday(program, date, readiness = null, recentRpe = recentRpe(), catalog = catalog) }
        }

        override val recentSessions: Flow<List<WorkoutSessionRow>> = sessions.map { list -> list.sortedByDescending { it.startedAt } }

        override suspend fun saveProgram(program: Program) { care.requirePlanChanges(); programState.value = program }

        override suspend fun buildProgram(): Program = buildLock.withLock { build().also { programState.value = it } }

        override suspend fun startSession(plan: SessionPlan, where: Where): String {
            care.requireStart(plan)
            val uid = UUID.randomUUID().toString()
            sessions.update { it + WorkoutSessionRow(uid, plan.id, plan.name, where, clock.instant(), null, null) }
            return uid
        }

        override suspend fun logSet(sessionUid: String, set: WorkoutSetRow) {
            sets.update { list -> list.filterNot { it.uid == set.uid } + set.copy(sessionUid = sessionUid) }
        }

        override suspend fun finishSession(sessionUid: String, feeling: String?) {
            sessions.update { list -> list.map { if (it.uid == sessionUid) it.copy(endedAt = it.endedAt ?: clock.instant(), feeling = feeling ?: it.feeling) else it } }
        }

        override fun setsFor(sessionUid: String): Flow<List<WorkoutSetRow>> =
            sets.map { list -> list.filter { it.sessionUid == sessionUid }.sortedWith(compareBy({ it.exerciseId }, { it.setIndex })) }

        override fun history(exerciseId: String): Flow<List<SetLog>> = sets.map { list -> logsFor(exerciseId, list) }

        override suspend fun nextLoad(sessionId: String, exerciseId: String): Double? {
            val program = programState.value ?: ensureProgram()
            val item = program?.session(sessionId)?.items?.firstOrNull { it.exerciseId == exerciseId } ?: return null
            val history = logsFor(exerciseId, sets.value)
            return engineNextLoad(history, item, program.weekOf(today()), program.startDate)
        }
    }

    override val proposals: ProposalStore = object : ProposalStore {
        override val pending: Flow<List<StoredProposal>> =
            proposalsState.map { l -> l.map { it.stored }.filter { it.status == ProposalStatus.PENDING }.sortedByDescending { it.createdAt } }
        override val recent: Flow<List<StoredProposal>> =
            proposalsState.map { l -> l.map { it.stored }.filter { it.status != ProposalStatus.PENDING }.sortedByDescending { it.createdAt } }
        override val undoable: Flow<Set<String>> = kotlinx.coroutines.flow.combine(proposalsState, programState) { l, prog ->
            l.filter { it.stored.status == ProposalStatus.APPLIED && (it.appliedVersion == null || it.appliedVersion == prog?.version) }.map { it.stored.id }.toSet()
        }

        override suspend fun accept(id: String): Result<Unit> = runCatching {
            val held = proposalsState.value.firstOrNull { it.stored.id == id } ?: error("No such suggestion")
            check(held.stored.status == ProposalStatus.PENDING) { "Already answered" }
            replace(applyHeld(held))
        }

        override suspend fun decline(id: String): Result<Unit> = runCatching {
            val held = proposalsState.value.firstOrNull { it.stored.id == id } ?: error("No such suggestion")
            check(held.stored.status == ProposalStatus.PENDING) { "Already answered" }
            replace(held.copy(stored = held.stored.copy(status = ProposalStatus.DECLINED)))
        }

        override suspend fun undo(id: String): Result<Unit> = runCatching {
            val held = proposalsState.value.firstOrNull { it.stored.id == id } ?: error("No such suggestion")
            check(held.stored.status == ProposalStatus.APPLIED) { "Nothing to undo" }
            val before = held.before
            val current = programState.value
            if (held.factUid != null) {
                memory.forget(held.factUid)
            } else if (before != null && current != null && held.appliedVersion != null) {
                when (val r = undoProposal(before, held.appliedVersion, current)) {
                    is UndoResult.Undone -> programState.value = r.program
                    is UndoResult.Refused -> error(r.reason)
                }
            }
            replace(held.copy(stored = held.stored.copy(status = ProposalStatus.UNDONE)))
        }

        override suspend fun propose(proposal: Proposal): Result<StoredProposal> = runCatching { this@InMemoryCoachPlatform.propose(proposal) }
    }

    override val memory: MemoryStore = object : MemoryStore {
        override val facts: Flow<List<MemoryFact>> = this@InMemoryCoachPlatform.facts.map { l -> l.sortedByDescending { it.updatedAt } }
        override suspend fun remember(text: String, kind: String) {
            rememberFact(text, kind, "user")
        }
        override suspend fun forget(uid: String) { this@InMemoryCoachPlatform.facts.update { l -> l.filterNot { it.uid == uid } } }
        override suspend fun forgetAll() { this@InMemoryCoachPlatform.facts.value = emptyList() }
    }

    override val checkIns: CheckInStore = object : CheckInStore {
        override fun forDate(date: LocalDate): Flow<CheckIn?> = checkInState.map { it[date] }
        override suspend fun save(checkIn: CheckIn) { checkInState.update { it + (checkIn.date to checkIn) } }
    }

    /**
     * Adds a suggestion as the brain or the engine would (not part of [CoachPlatform]: the Room lane pulls them from the
     * server). Small ones are applied at once when the setup says so; [isBig] decides which are small.
     */
    suspend fun propose(p: Proposal, source: String = "engine"): StoredProposal {
        val program = programState.value
        val big = isBig(p, program, today())
        var held = Held(StoredProposal(p.id, p, big, ProposalStatus.PENDING, clock.instant(), source))
        proposalsState.update { it.filterNot { h -> h.stored.id == p.id } + held }
        if (!big && setupState.value.autoApplySmall) {
            held = applyHeld(held)
            replace(held)
        }
        return held.stored
    }

    private fun applyHeld(held: Held): Held {
        val p = held.stored.proposal
        if (p is RememberFact) {
            val uid = rememberFact(p.text, "note", "chat")
            return held.copy(stored = held.stored.copy(status = ProposalStatus.APPLIED), factUid = uid)
        }
        if (p is MoveMeal) {
            // The meal plan reads applied MoveMeal proposals; nothing in the programme changes.
            return held.copy(stored = held.stored.copy(status = ProposalStatus.APPLIED))
        }
        val before = programState.value ?: error("No programme yet")
        val after = applyProposal(before, p)
        programState.value = after
        return held.copy(stored = held.stored.copy(status = ProposalStatus.APPLIED), before = before, appliedVersion = after.version)
    }

    private fun replace(held: Held) {
        proposalsState.update { l -> l.map { if (it.stored.id == held.stored.id) held else it } }
    }

    private fun rememberFact(text: String, kind: String, source: String): String {
        val uid = UUID.randomUUID().toString()
        facts.update { it + MemoryFact(uid, text.trim(), kind, source, clock.instant()) }
        return uid
    }

    private suspend fun ensureProgram(): Program? {
        programState.value?.let { return it }
        return buildLock.withLock {
            programState.value ?: runCatching { build() }.getOrNull()?.also { programState.value = it }
        }
    }

    private suspend fun build(): Program {
        val content = pack()
        val setup = setupState.value
        val base = profile()
        val p = base.copy(
            where = setup.defaultWhere,
            athlete = setup.athlete,
            trainingDays = setup.trainingDays.mapNotNull { d -> runCatching { DayOfWeek.of(d) }.getOrNull() }.toSet()
                .ifEmpty { CoachProfile.DEFAULT_DAYS },
        )
        val template = pickTemplate(p, setup.kit, content.programs)
        val start = today().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val version = (programState.value?.version ?: 0) + 1
        return engineBuildProgram(template, p, setup.kit, setup.limits, content.exercises, start, seed = 1L).copy(version = version)
    }

    private fun recentRpe(): Int? = sets.value.filter { it.rpe != null }.takeLast(6).mapNotNull { it.rpe }.maxOrNull()

    private fun logsFor(exerciseId: String, list: List<WorkoutSetRow>): List<SetLog> {
        val started = sessions.value.associate { it.uid to it.startedAt }
        return list.filter { it.exerciseId == exerciseId }.map { s ->
            val at = started[s.sessionUid] ?: Instant.EPOCH
            SetLog(s.exerciseId, at.atZone(zone).toLocalDate(), s.reps, s.loadKg, s.rpe)
        }
    }

    companion object {
        val DEFAULT_SETUP = CoachSetup(
            kit = Kit(gym = Kit.FULL_GYM.gym, home = setOf("mat")),
            limits = Limits.NONE,
            defaultWhere = Where.HOME,
            athlete = Gender.FEMALE,
            trainingDays = setOf(1, 3, 5),
            preferredTime = null,
            autoApplySmall = true,
            learnFromChats = true,
        )

        /** A convenience for callers that only need the current value. */
        suspend fun CoachSetupStore.current(): CoachSetup = setup.first()
    }
}
