package dev.avijit.orbithealth.coach.platform

import androidx.room.withTransaction
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.engine.AddRestDay
import dev.avijit.orbithealth.coach.engine.ChangeLoad
import dev.avijit.orbithealth.coach.engine.CoachProfile
import dev.avijit.orbithealth.coach.engine.MAX_FACT_CHARS
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.Proposal
import dev.avijit.orbithealth.coach.engine.RememberFact
import dev.avijit.orbithealth.coach.engine.ReplaceExercise
import dev.avijit.orbithealth.coach.engine.ReplaceProgram
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.SetLog
import dev.avijit.orbithealth.coach.engine.SwapSession
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.EngineJson
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.UndoResult
import dev.avijit.orbithealth.coach.engine.UpdateKit
import dev.avijit.orbithealth.coach.engine.applyKitUpdate
import dev.avijit.orbithealth.coach.engine.kitTargetProblem
import dev.avijit.orbithealth.coach.engine.undoKitUpdate
import dev.avijit.orbithealth.coach.engine.ValidationResult
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.cleanText
import dev.avijit.orbithealth.coach.engine.decodeProposal
import dev.avijit.orbithealth.coach.engine.isBig
import dev.avijit.orbithealth.coach.engine.pickTemplate
import dev.avijit.orbithealth.coach.engine.planToday
import dev.avijit.orbithealth.coach.engine.validate
import dev.avijit.orbithealth.coach.engine.apply as applyProposal
import dev.avijit.orbithealth.coach.engine.buildProgram as engineBuild
import dev.avijit.orbithealth.coach.engine.nextLoad as engineNextLoad
import dev.avijit.orbithealth.coach.engine.undo as engineUndo
import dev.avijit.orbithealth.coach.platform.CoachWire.toDto
import dev.avijit.orbithealth.coach.platform.CoachWire.toProgram
import dev.avijit.orbithealth.coach.platform.CoachWire.toProposal
import dev.avijit.orbithealth.coach.platform.CoachWire.wireCode
import dev.avijit.orbithealth.coach.platform.CoachWire.wireKind
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.data.CheckInEntity
import dev.avijit.orbithealth.data.CoachMemoryEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.ProgramEntity
import dev.avijit.orbithealth.data.ProposalEntity
import dev.avijit.orbithealth.data.SyncTombstoneEntity
import dev.avijit.orbithealth.data.WorkoutSessionEntity
import dev.avijit.orbithealth.data.WorkoutSetEntity
import dev.avijit.orbithealth.data.newUid
import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.DeletionDto
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProgramDraftDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.RecentTrainingDto
import dev.avijit.orbithealth.sync.WorkoutSessionDto
import dev.avijit.orbithealth.sync.WorkoutSetDto
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The paired server's coach brain, as the phone uses it. Faked in tests. */
fun interface BrainLink {
    /**
     * A programme draft for [request], or null when no server sharing training is paired (or the call failed: the
     * local programme stands). Never throws except for cancellation.
     */
    suspend fun programDraft(request: CoachProgramRequest): ProgramDraftDto?
}

/**
 * [CoachPlatform] on the encrypted Room database (programmes, workouts, proposals, memory, check-ins) and the
 * DataStore [setupStore].
 *
 * - The phone owns the plan: every proposal is validated here (engine `validate`, the normalised result is what is
 *   stored and applied), its size is decided here ([isBig]), small ones apply on their own only when
 *   [CoachSetup.autoApplySmall] is on, and every applied one keeps the programme's pre-image so it can be undone.
 * - Upgrade path (Review Focus 4): the first read of [TrainingStore.activeProgram] or [TrainingStore.today] with no
 *   programme stored builds one from the stored goals and the setup's kit ([CoachSetupDefaults.kitFor]), off the main
 *   thread, when [mayAutoBuild] says the user has answered goals (an upgrade from 0.8 or a finished onboarding).
 * - [TrainingStore.buildProgram] builds locally first, then asks [brain] for a draft: an AI draft that passes the
 *   phone's validation becomes a pending ReplaceProgram proposal for the user to accept.
 * - During protection ([careGate]), the saved programme never changes: [changingPlan] checks in the same transaction
 *   as the save. New suggestions from the server are kept but hidden, and can't be applied until protection ends.
 * - After a programme is built or changed, [prefetch] fetches the week's exercises for the chosen athlete.
 *
 * [onChanged] is called after anything the server push carries changed (workouts, memory, acks).
 */
/** An applied UPDATE_KIT's pre-image: the place as it was, or the id of the place it created. */
@kotlinx.serialization.Serializable
internal data class KitPreImage(val before: Place? = null, val created: String? = null)

class RoomCoachPlatform(
    private val db: OrbitDatabase,
    override val setupStore: CoachSetupStore,
    private val pack: suspend () -> ContentPack,
    private val goals: suspend () -> CoachGoals,
    private val mayAutoBuild: suspend () -> Boolean,
    private val brain: BrainLink?,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val readiness: suspend (LocalDate) -> Int? = { null },
    private val prefetch: suspend (List<String>, Gender) -> Unit = { _, _ -> },
    private val onChanged: () -> Unit = {},
    private val log: (String) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** 0.9 modes: the coach mode and the diet codes the brain plans with (explain-only; null / empty: none). */
    private val modeContext: suspend () -> dev.avijit.orbithealth.sync.CoachModeDto? = { null },
    private val diet: suspend () -> List<String> = { emptyList() },
    /** 0.9 places: the latest pre-session context (place kind, free kit, minutes, busy stations), or null. */
    private val session: suspend () -> dev.avijit.orbithealth.sync.SessionContextDto? = { null },
    /** 0.9 places: where an UPDATE_KIT applies (null: kit changes can't be applied). */
    private val places: () -> PlaceStore? = { null },
    careGate: CareGate,
) : CoachPlatform, dev.avijit.orbithealth.server.CoachSyncSource {
    private val trainingDao = db.trainingDao()
    private val proposalDao = db.proposalDao()
    private val memoryDao = db.memoryDao()
    private val checkInDao = db.checkInDao()

    /** Serialises every programme change (build, save, apply, undo). */
    private val programLock = Mutex()
    private val upgradeChecked = AtomicBoolean(false)

    private fun today(): LocalDate = LocalDate.now(clock.withZone(zone()))

    private suspend fun setupNow(): CoachSetup = setupStore.setup.first()

    // ---------------------------------------------------------------- training

    private val care = CareTraining(
        careGate, catalog = { pack().exercises }, limits = { setupNow().limits },
        lastLoad = { id -> trainingDao.setsOfNow(id).lastOrNull { it.loadKg != null }?.loadKg },
    )

    override val training: TrainingStore = object : TrainingStore {
        override val care = this@RoomCoachPlatform.care

        override val activeProgram: Flow<Program?> = trainingDao.activeProgram()
            .onStart { ensureProgram() }
            .map { e -> e?.let { parseProgram(it.json) } }
            .distinctUntilChanged()
            .flowOn(io)

        override fun today(date: LocalDate): Flow<TodayPlan?> = combine(activeProgram, care.states) { p, c ->
            care.today(p, c) { program, catalog -> planToday(program, date, readiness(date), recentRpe(), catalog) }
        }.flowOn(io)

        override val recentSessions: Flow<List<WorkoutSessionRow>> =
            trainingDao.recentSessions(RECENT_SESSIONS).map { l -> l.map { it.toRow() } }

        override suspend fun saveProgram(program: Program) {
            val saved = programLock.withLock { fresh(program).also { store(it) } }
            afterProgramChange(saved)
        }

        override suspend fun buildProgram(): Program = withContext(io) {
            care.requirePlanChanges()
            val setup = setupNow()
            val built = programLock.withLock {
                val p = buildLocal(setup).let { (program, template) -> fresh(program) to template }
                store(p.first)
                p
            }
            afterProgramChange(built.first)
            scope.launch(io) { askBrain(setup, built.first, built.second) }
            built.first
        }

        override suspend fun startSession(plan: SessionPlan, where: Where): String {
            care.requireStart(plan)
            val uid = newUid()
            val now = clock.millis()
            val programId = trainingDao.activeProgramNow()?.id
            trainingDao.upsertSession(WorkoutSessionEntity(uid, programId, plan.id, plan.name, where.wireCode(), now, null, null, now))
            return uid
        }

        override suspend fun logSet(sessionUid: String, set: WorkoutSetRow) {
            val now = clock.millis()
            val uid = set.uid.takeIf { UID.matches(it) } ?: newUid()
            trainingDao.upsertSet(
                WorkoutSetEntity(
                    uid, sessionUid, set.exerciseId, set.setIndex.coerceAtLeast(0), set.reps.coerceAtLeast(0),
                    set.loadKg?.takeIf { it.isFinite() && it >= 0 }, set.rpe?.takeIf { it in 1..10 }, set.durationSec?.takeIf { it >= 0 }, now, now,
                    note = set.note?.let { cleanText(it) }?.trim()?.take(200)?.ifBlank { null },
                ),
            )
        }

        override suspend fun finishSession(sessionUid: String, feeling: String?) {
            val s = trainingDao.session(sessionUid) ?: return
            val now = clock.millis()
            // The first call (the last set, or Save) ends it; a later one (the finish screen) only adds the feeling.
            val first = s.endedAtMs == null
            trainingDao.upsertSession(
                s.copy(endedAtMs = s.endedAtMs ?: maxOf(now, s.startedAtMs), feeling = feeling?.lowercase()?.takeIf { it in FEELINGS } ?: s.feeling, updatedAtMs = now),
            )
            if (first) writeBackLoads(s)
            onChanged()
        }

        override fun setsFor(sessionUid: String): Flow<List<WorkoutSetRow>> = trainingDao.setsFor(sessionUid).map { l -> l.map { it.toRow() } }

        override fun history(exerciseId: String): Flow<List<SetLog>> = trainingDao.setsOf(exerciseId).map { l -> l.map { it.toLog(zone()) } }

        override suspend fun nextLoad(sessionId: String, exerciseId: String): Double? {
            val program = trainingDao.activeProgramNow()?.let { parseProgram(it.json) } ?: return null
            val item = (program.session(sessionId) ?: program.session(sessionId.removeSuffix(RECOVERY_SUFFIX)))
                ?.items?.firstOrNull { it.exerciseId == exerciseId } ?: return null
            val history = trainingDao.setsOfNow(exerciseId).map { it.toLog(zone()) }
            return engineNextLoad(history, item, program.weekOf(today()), program.startDate)
        }
    }

    /** Builds the first programme when none exists (the 0.8 → 0.9 upgrade, or onboarding left it to Today). */
    private suspend fun ensureProgram() {
        if (upgradeChecked.get()) return
        try {
            care.requirePlanChanges()
            val built = withContext(io) {
                programLock.withLock {
                    if (upgradeChecked.get()) return@withLock null
                    val result = if (trainingDao.programCount() == 0 && mayAutoBuild()) fresh(buildLocal(setupNow()).first).also { store(it) } else null
                    upgradeChecked.set(true)
                    result
                }
            }
            if (built != null) {
                log("built a first programme (${built.sessions.size} sessions)")
                afterProgramChange(built)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TrainingPausedException) {
            // Not now: the next read tries again.
        } catch (e: Exception) {
            upgradeChecked.set(true) // try again next process start, never in a loop
            log("could not build a first programme: ${e.javaClass.simpleName}")
        }
    }

    /** The engine's programme for [setup] and the stored goals, starting today; with the template it filled. */
    private suspend fun buildLocal(setup: CoachSetup): Pair<Program, dev.avijit.orbithealth.content.ProgramTemplate> {
        val content = pack()
        val kit = CoachSetupDefaults.kitFor(setup)
        val profile = CoachProfile(
            body = null, goals = goals(), trainingDays = setup.trainingDays.map { DayOfWeek.of(it) }.toSet(),
            where = setup.defaultWhere, athlete = setup.athlete,
        )
        val template = pickTemplate(profile, kit, content.programs)
        val start = today()
        return engineBuild(template, profile, kit, setup.limits, content.exercises, start, start.toEpochDay()) to template
    }

    /**
     * [program] with a version above every stored one: a rebuild (same template and day gives the same id, version 1)
     * must never look like a state an old proposal produced, so Undo can't bring back a stale programme.
     */
    private suspend fun fresh(program: Program): Program {
        val top = trainingDao.maxVersion() ?: 0
        return if (program.version > top) program else program.copy(version = top + 1)
    }

    /** Stores [program] as the active one (the others stay, inactive, for Undo). Call under [programLock]. */
    private suspend fun store(program: Program) {
        val now = clock.millis()
        changingPlan {
            val created = trainingDao.activeProgramNow()?.takeIf { it.id == program.id }?.createdAtMs ?: now
            trainingDao.upsertProgram(ProgramEntity(program.id, CoachWire.encode(program), program.version, true, created, now))
            trainingDao.deactivateOthers(program.id)
        }
    }

    /** A change to the saved plan. Every one goes through this, so protection that starts first always stops it. */
    private suspend fun <T> changingPlan(change: suspend () -> T): T = db.withTransaction {
        care.requirePlanChanges()
        change()
    }

    private suspend fun afterProgramChange(program: Program) {
        onChanged()
        val ids = program.sessions.flatMap { s -> s.items.map { it.exerciseId } }.distinct()
        if (ids.isEmpty()) return
        scope.launch(io) {
            try {
                prefetch(ids, setupNow().athlete)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("prefetch failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * A planned load moved by the user's own lifting: after a session, each planned item with a load takes the load
     * actually worked at (the top logged load), so the engine's double progression moves on from it. No version bump
     * (not a proposal; an applied proposal stays undoable).
     */
    private suspend fun writeBackLoads(session: WorkoutSessionEntity) {
        val sessionId = session.sessionId ?: return
        programLock.withLock {
            val entity = trainingDao.activeProgramNow() ?: return
            val program = parseProgram(entity.json) ?: return
            if (program.id != session.programId) return
            val sets = trainingDao.setsFor(session.uid).first()
            val tops = sets.groupBy { it.exerciseId }.mapValues { (_, l) -> l.mapNotNull { it.loadKg }.maxOrNull() }
            var changed = false
            val sessions = program.sessions.map { s ->
                if (s.id != sessionId) s else s.copy(items = s.items.map { item ->
                    val top = tops[item.exerciseId]
                    val planned = item.loadKg
                    if (planned != null && top != null && kotlin.math.abs(top - planned) > 0.01) { changed = true; item.copy(loadKg = top) } else item
                })
            }
            if (changed) {
                try {
                    store(program.copy(sessions = sessions))
                } catch (e: TrainingPausedException) {
                    // The workout is still saved. Only the plan's loads stay as they were.
                }
            }
        }
    }

    private suspend fun recentRpe(): Int? {
        val last = trainingDao.recentSessions(1).first().firstOrNull() ?: return null
        val ended = last.endedAtMs ?: return null
        if (clock.millis() - ended > RPE_WINDOW_MS) return null
        return trainingDao.lastSessionMaxRpe()
    }

    /** Asks the brain for a draft of the programme just built; a valid AI draft waits as a ReplaceProgram proposal. */
    private suspend fun askBrain(setup: CoachSetup, local: Program, template: dev.avijit.orbithealth.content.ProgramTemplate) {
        val link = brain ?: return
        try {
            care.requirePlanChanges()
            val content = pack()
            val kit = CoachSetupDefaults.kitFor(setup)
            val request = CoachProgramRequest(
                context = CoachWire.context(setup, goals(), content.exercises, kit, recentSummary(), modeContext(), diet(), session()),
                templateHint = template.id, template = template.toDto(), startDate = local.startDate.toString(),
                seed = local.startDate.toEpochDay(), zone = zone().id,
            )
            val draft = link.programDraft(request) ?: return
            if (draft.source != ProgramDraftDto.SOURCE_AI) return // the server's fallback is no better than ours
            val program = draft.program.toProgram()?.let(::normaliseIds) ?: return
            val name = cleanText(program.name)?.take(60)?.ifBlank { null } ?: "a new programme"
            care.requirePlanChanges()
            val proposal = ReplaceProgram("draft-" + newUid(), "Your coach drafted $name", program)
            receiveValidated(proposal, SOURCE_BRAIN, acked = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TrainingPausedException) {
            // No drafts now.
        } catch (e: Exception) {
            log("programme draft failed: ${e.javaClass.simpleName}")
        }
    }

    /** The draft's own ids brought to the engine's id shape (exercise ids are left: they must match the catalogue). */
    private fun normaliseIds(p: Program): Program {
        fun id(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9' || it == '_') it else '_' }.joinToString("").take(64).ifEmpty { "x" }
        return p.copy(id = id(p.id), templateId = id(p.templateId), sessions = p.sessions.map { it.copy(id = id(it.id)) }, overrides = emptyList())
    }

    suspend fun recentSummary(): RecentTrainingDto {
        val from = clock.millis() - 28 * DAY_MS
        val sessions = trainingDao.sessionsSince(from)
        val sets = trainingDao.setsSince(from)
        val rpes = sets.mapNotNull { it.rpe }
        val last = sessions.maxByOrNull { it.startedAtMs }?.let { Instant.ofEpochMilli(it.startedAtMs).atZone(zone()).toLocalDate().toString() }
        return RecentTrainingDto(sessions.size, sets.size, rpes.takeIf { it.isNotEmpty() }?.average(), last)
    }

    // ---------------------------------------------------------------- proposals

    override val proposals: ProposalStore = object : ProposalStore {
        /** Nothing is offered during protection, because nothing can be applied. */
        override val pending: Flow<List<StoredProposal>> = combine(proposalDao.pending(), care.gate.state) { l, c ->
            if (c.careMode) emptyList() else l.mapNotNull { it.toStored() }
        }

        override val recent: Flow<List<StoredProposal>> = proposalDao.recent(RECENT_PROPOSALS).map { l -> l.mapNotNull { it.toStored() } }

        override val undoable: Flow<Set<String>> = combine(proposalDao.recent(RECENT_PROPOSALS), trainingDao.activeProgram(), care.gate.state) { rows, active, c ->
            val program = active?.let { parseProgram(it.json) }
            val newest = program?.let { p -> rows.filter { it.status == ProposalStatus.APPLIED.name && it.appliedProgramId == p.id }.maxWithOrNull(compareBy({ it.updatedAtMs }, { it.appliedVersion ?: 0 })) }
            rows.filter { it.status == ProposalStatus.APPLIED.name }.filter { row ->
                if (row.kind !in PROGRAM_KINDS) true
                else !c.careMode && row.id == newest?.id && row.appliedVersion == program?.version
            }.map { it.id }.toSet()
        }

        override suspend fun accept(id: String): Result<Unit> = withContext(io) {
            val row = proposalDao.byId(id) ?: return@withContext Result.failure(IllegalArgumentException("No such suggestion"))
            if (row.status != ProposalStatus.PENDING.name) return@withContext Result.failure(IllegalStateException("Already answered"))
            applyRow(row)
        }

        override suspend fun decline(id: String): Result<Unit> = withContext(io) {
            val row = proposalDao.byId(id) ?: return@withContext Result.failure(IllegalArgumentException("No such suggestion"))
            if (row.status != ProposalStatus.PENDING.name) return@withContext Result.failure(IllegalStateException("Already answered"))
            proposalDao.upsert(row.copy(status = ProposalStatus.DECLINED.name, updatedAtMs = clock.millis(), ackPending = ackFor(row, ProposalStatus.DECLINED)))
            onChanged()
            Result.success(Unit)
        }

        override suspend fun undo(id: String): Result<Unit> = withContext(io) {
            val row = proposalDao.byId(id) ?: return@withContext Result.failure(IllegalArgumentException("No such suggestion"))
            if (row.status != ProposalStatus.APPLIED.name) return@withContext Result.failure(IllegalStateException("Only an applied change can be undone"))
            undoRow(row)
        }

        override suspend fun propose(proposal: Proposal): Result<StoredProposal> = storeProposal(proposal, autoApply = true)

        override suspend fun suggest(proposal: Proposal): Result<StoredProposal> = storeProposal(proposal, autoApply = false)

        private suspend fun storeProposal(proposal: Proposal, autoApply: Boolean): Result<StoredProposal> = withContext(io) {
            try {
                care.requirePlanChanges()
                when (val r = receiveValidated(proposal, SOURCE_ENGINE, acked = true, autoApply = autoApply)) {
                    is Received.Stored -> proposalDao.byId(r.id)?.toStored()?.let { Result.success(it) }
                        ?: Result.failure(IllegalStateException("Unreadable suggestion"))
                    is Received.Invalid -> Result.failure(IllegalArgumentException(r.problems.joinToString("; ")))
                    Received.Duplicate -> Result.failure(IllegalStateException("Already suggested"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private sealed interface Received {
        data class Stored(val id: String) : Received
        data class Invalid(val problems: List<String>) : Received
        data object Duplicate : Received
    }

    private fun ackFor(row: ProposalEntity, status: ProposalStatus): String? =
        if (row.source == SOURCE_BRAIN && !row.id.startsWith(DRAFT_PREFIX)) status.name else null

    private suspend fun equipmentIds(): Set<String> = dev.avijit.orbithealth.content.EquipmentCatalog.of(pack()).ids

    /** The pack's treadmill programmes an ADD_TREADMILL_SESSION may name. */
    private suspend fun cardioIds(): Set<String> = pack().cardio(dev.avijit.orbithealth.content.CardioProgramme.TREADMILL).map { it.id }.toSet()

    private fun touchesProgram(p: Proposal) = p is SwapSession || p is ReplaceExercise || p is ChangeLoad || p is AddRestDay || p is ReplaceProgram

    private suspend fun applyRow(row: ProposalEntity): Result<Unit> = unlessPaused {
        care.requirePlanChanges()
        applyChecked(row)
    }

    private suspend fun undoRow(row: ProposalEntity): Result<Unit> = unlessPaused { undoChecked(row) }

    private suspend fun unlessPaused(change: suspend () -> Result<Unit>): Result<Unit> = try {
        change()
    } catch (e: TrainingPausedException) {
        Result.failure(e)
    }

    private suspend fun applyChecked(row: ProposalEntity): Result<Unit> {
        val p = decodeProposal(row.json) ?: return Result.failure(IllegalStateException("Unreadable suggestion"))
        val now = clock.millis()
        if (p is UpdateKit) return applyKit(row, p)
        if (!touchesProgram(p)) {
            if (p is RememberFact) rememberFrom(p, factUid(row.id))
            proposalDao.upsert(row.copy(status = ProposalStatus.APPLIED.name, updatedAtMs = now, ackPending = ackFor(row, ProposalStatus.APPLIED)))
            onChanged()
            return Result.success(Unit)
        }
        val next = programLock.withLock {
            val currentEntity = trainingDao.activeProgramNow()
            val current = currentEntity?.let { parseProgram(it.json) }
            if (current == null && p !is ReplaceProgram) return Result.failure(IllegalStateException("There is no programme to change yet"))
            val setup = setupNow()
            val checked = validate(p, pack().exercises, CoachSetupDefaults.kitFor(setup), setup.limits, current, today(), equipmentIds())
            if (checked !is ValidationResult.Valid) {
                return Result.failure(IllegalStateException((checked as ValidationResult.Invalid).problems.joinToString("; ")))
            }
            val next = fresh(if (current == null) (checked.proposal as ReplaceProgram).program.copy(version = 1) else applyProposal(current, checked.proposal))
            db.withTransaction {
                store(next)
                proposalDao.upsert(
                    row.copy(
                        status = ProposalStatus.APPLIED.name, updatedAtMs = now, appliedPreImageJson = currentEntity?.json,
                        appliedVersion = next.version, ackPending = ackFor(row, ProposalStatus.APPLIED), appliedProgramId = next.id,
                    ),
                )
            }
            next
        }
        afterProgramChange(next)
        return Result.success(Unit)
    }

    private suspend fun undoChecked(row: ProposalEntity): Result<Unit> {
        val p = decodeProposal(row.json) ?: return Result.failure(IllegalStateException("Unreadable suggestion"))
        val now = clock.millis()
        val done = row.copy(status = ProposalStatus.UNDONE.name, updatedAtMs = now, ackPending = ackFor(row, ProposalStatus.UNDONE))
        if (p is UpdateKit) return undoKit(row, done)
        if (!touchesProgram(p)) {
            if (p is RememberFact) memory.forget(factUid(row.id))
            proposalDao.upsert(done)
            onChanged()
            return Result.success(Unit)
        }
        val restored = programLock.withLock {
            val current = trainingDao.activeProgramNow()?.let { parseProgram(it.json) }
                ?: return Result.failure(IllegalStateException("There is no programme to restore"))
            val appliedVersion = row.appliedVersion ?: return Result.failure(IllegalStateException("Nothing to undo"))
            // Only the newest change still applied to the current programme (a rebuild since leaves nothing to undo).
            if (row.appliedProgramId == null || row.appliedProgramId != current.id || current.version != appliedVersion ||
                proposalDao.latestApplied(current.id)?.id != row.id
            ) {
                return Result.failure(IllegalStateException("The programme has changed since: undo the later change first"))
            }
            val before = row.appliedPreImageJson?.let(::parseProgram)
            if (before == null) {
                // A programme accepted when there was none: undo leaves no programme (Today offers to build one).
                if (current.version != appliedVersion) return Result.failure(IllegalStateException("The programme has changed since: undo the later change first"))
                changingPlan {
                    trainingDao.deactivateOthers("")
                    proposalDao.upsert(done)
                }
                return Result.success(Unit).also { onChanged() }
            }
            when (val r = engineUndo(before, appliedVersion, current)) {
                is UndoResult.Refused -> return Result.failure(IllegalStateException(r.reason))
                // The snapshot comes back exactly as it was, version included: the change before this one produced
                // that version, so it becomes the newest applied change again and can be undone in turn (the chain of
                // pre-images, one per applied row, walks back as far as the user goes).
                is UndoResult.Undone -> db.withTransaction {
                    store(before)
                    proposalDao.upsert(done)
                }.let { before }
            }
        }
        afterProgramChange(restored)
        return Result.success(Unit)
    }

    /**
     * UPDATE_KIT: the place's kit changes in the [places] store ([applyKitUpdate]); the place as it was is kept as the
     * row's pre-image (`{"before": place}` or `{"created": id}`) so Undo puts the old kit back. The setup's kit follows
     * the places ([CoachSetup.withKitFrom]), so programmes and the brain see the new kit.
     */
    private suspend fun applyKit(row: ProposalEntity, p: UpdateKit): Result<Unit> {
        val store = places() ?: return Result.failure(IllegalStateException("Places aren't ready yet"))
        val setup = setupNow()
        val checked = validate(p, pack().exercises, CoachSetupDefaults.kitFor(setup), setup.limits, null, today(), equipmentIds())
        if (checked !is ValidationResult.Valid) return Result.failure(IllegalStateException((checked as ValidationResult.Invalid).problems.joinToString("; ")))
        val now = store.places.first()
        kitTargetProblem(now, checked.proposal as UpdateKit)?.let { return Result.failure(IllegalStateException(it)) }
        val r = applyKitUpdate(now, checked.proposal as UpdateKit, { newUid().take(12) }, RoomPlaceStore::defaultName)
        store.save(r.after)
        val pre = if (r.before != null) KitPreImage(before = r.before) else KitPreImage(created = r.after.id)
        proposalDao.upsert(
            row.copy(
                status = ProposalStatus.APPLIED.name, updatedAtMs = clock.millis(), ackPending = ackFor(row, ProposalStatus.APPLIED),
                appliedPreImageJson = EngineJson.encodeToString(KitPreImage.serializer(), pre),
            ),
        )
        setupStore.save(setupNow().withKitFrom(store.places.first()))
        onChanged()
        return Result.success(Unit)
    }

    private suspend fun undoKit(row: ProposalEntity, done: ProposalEntity): Result<Unit> {
        val store = places() ?: return Result.failure(IllegalStateException("Places aren't ready yet"))
        val pre = row.appliedPreImageJson?.let { runCatching { EngineJson.decodeFromString(KitPreImage.serializer(), it) }.getOrNull() }
            ?: return Result.failure(IllegalStateException("Nothing to undo"))
        val id = pre.before?.id ?: pre.created
        val current = store.places.first().firstOrNull { it.id == id }
        if (current != null) {
            val restored = undoKitUpdate(current, pre.before)
            if (restored != null) store.save(restored)
            else if (!store.delete(current.id)) store.save(current.copy(kit = emptySet()))
        } else if (pre.before != null) {
            store.save(pre.before)
        }
        proposalDao.upsert(done)
        setupStore.save(setupNow().withKitFrom(store.places.first()))
        onChanged()
        return Result.success(Unit)
    }

    /**
     * Proposals from the server (`GET /v1/coach/proposals`). New pending ones are decoded, validated against this
     * phone's catalogue, kit, limits and programme, and stored normalised; invalid ones are stored declined (and the
     * decline acknowledged). Small ones apply at once when the user allows it; big ones wait. One already known
     * that the server says was answered elsewhere leaves the pending list.
     */
    override suspend fun receiveProposals(remote: List<ProposalDto>): Unit = withContext(io) {
        for (dto in remote) {
            try {
                val known = proposalDao.byId(dto.id)
                if (known != null) {
                    if (known.status == ProposalStatus.PENDING.name && known.ackPending == null && dto.status != ProposalDto.PENDING) {
                        proposalDao.upsert(known.copy(status = ProposalStatus.DECLINED.name, updatedAtMs = clock.millis()))
                    }
                    continue
                }
                if (dto.status != ProposalDto.PENDING) continue
                val p = dto.toProposal()
                if (p == null) {
                    storeDeclined(dto.id, "{}", dto.kind, dto.summary)
                    continue
                }
                receiveValidated(p, SOURCE_BRAIN, acked = false, createdAt = dto.createdAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("could not store a proposal: ${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun storeDeclined(id: String, json: String, kind: String, summary: String) {
        val now = clock.millis()
        proposalDao.insert(ProposalEntity(id, json, kind, summary.take(200), true, ProposalStatus.DECLINED.name, SOURCE_BRAIN, now, now, ackPending = ProposalDto.DECLINED))
        onChanged()
    }

    /** Validates [p], stores it (normalised) and auto-applies it when small and allowed. [acked]: no server row to tell. */
    private suspend fun receiveValidated(p: Proposal, source: String, acked: Boolean, createdAt: Long = clock.millis(), autoApply: Boolean = true): Received {
        val setup = setupNow()
        val current = trainingDao.activeProgramNow()?.let { parseProgram(it.json) }
        val now = clock.millis()
        val validated = validate(p, pack().exercises, CoachSetupDefaults.kitFor(setup), setup.limits, current, today(), equipmentIds(), cardioIds())
        // A kit change must name a stored place of its kind (or none): the card names exactly the place it changes.
        val checked = (validated as? ValidationResult.Valid)?.proposal?.let { it as? UpdateKit }?.let { k ->
            val problem = places()?.places?.first()?.let { kitTargetProblem(it, k) } ?: if (places() == null) "places aren't ready" else null
            problem?.let { ValidationResult.Invalid(listOf(it)) }
        } ?: validated
        if (checked !is ValidationResult.Valid) {
            val problems = (checked as ValidationResult.Invalid).problems
            log("declined an invalid proposal: ${problems.size} problems")
            if (!acked) storeDeclined(p.id, "{}", p.wireKind(), p.summary) // never the raw, invalid payload
            return Received.Invalid(problems)
        }
        val clean = checked.proposal
        val big = isBig(clean, current, today())
        val row = ProposalEntity(
            clean.id, CoachWire.encode(clean), clean.wireKind(), clean.summary, big, ProposalStatus.PENDING.name, source,
            createdAt.coerceAtMost(now), now,
        )
        if (proposalDao.insert(row) == -1L) return Received.Duplicate
        when {
            clean is RememberFact && !setup.learnFromChats -> proposals.decline(clean.id)
            clean is UpdateKit -> Unit // kit changes always wait for the user's tap, whatever the auto-apply setting
            !big && autoApply && setup.autoApplySmall && withinAutoLimits(clean, current) -> applyRow(row).onFailure { if (it !is TrainingPausedException) log("auto-apply failed: ${it.javaClass.simpleName}") }
        }
        return Received.Stored(clean.id)
    }

    /**
     * Small load changes apply on their own at most once per exercise per day and by at most [AUTO_KG_PER_WEEK] per
     * exercise over seven days (counting this one); past that they wait for the user's tap like big ones.
     */
    private suspend fun withinAutoLimits(p: Proposal, program: Program?): Boolean {
        // Rest days: at most one applied per ISO week of the date; meal moves: at most three. More wait for a tap.
        if (p is AddRestDay) return appliedInWeek(ProposalDto.ADD_REST_DAY, p.date) { (it as? AddRestDay)?.date } < AUTO_REST_DAYS_PER_WEEK
        if (p is dev.avijit.orbithealth.coach.engine.MoveMeal) return appliedInWeek(ProposalDto.MOVE_MEAL, p.date) { (it as? dev.avijit.orbithealth.coach.engine.MoveMeal)?.date } < AUTO_MEAL_MOVES_PER_WEEK
        if (p !is ChangeLoad) return true
        val now = clock.millis()
        val dayStart = today().atStartOfDay(zone()).toInstant().toEpochMilli()
        fun loadOf(prog: Program?) = prog?.sessions?.flatMap { it.items }?.firstOrNull { it.exerciseId == p.exerciseId }?.loadKg
        var moved = kotlin.math.abs(p.loadKg - (loadOf(program) ?: p.loadKg))
        for (row in proposalDao.appliedOfKindSince(ProposalDto.CHANGE_LOAD, now - 7 * DAY_MS)) {
            val past = decodeProposal(row.json) as? ChangeLoad ?: continue
            if (past.exerciseId != p.exerciseId) continue
            if (row.updatedAtMs >= dayStart) return false
            val before = row.appliedPreImageJson?.let(::parseProgram)
            moved += kotlin.math.abs(past.loadKg - (loadOf(before) ?: past.loadKg))
        }
        return moved <= AUTO_KG_PER_WEEK + 1e-9
    }

    /** Applied proposals of [kind] whose date ([dateOf]) falls in the ISO week of [date]. */
    private suspend fun appliedInWeek(kind: String, date: LocalDate, dateOf: (Proposal) -> LocalDate?): Int {
        val week = java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR
        val year = java.time.temporal.IsoFields.WEEK_BASED_YEAR
        return proposalDao.appliedOfKindSince(kind, 0).count { row ->
            val d = decodeProposal(row.json)?.let(dateOf) ?: return@count false
            d.get(week) == date.get(week) && d.get(year) == date.get(year)
        }
    }

    /** Statuses waiting for `POST /v1/coach/proposals/{id}/ack`, oldest first. */
    override suspend fun unackedProposals(limit: Int): List<Pair<String, String>> = proposalDao.unacked(limit).map { it.id to it.ackPending!! }

    override suspend fun proposalAcked(id: String, status: String) = proposalDao.acked(id, status)

    private fun ProposalEntity.toStored(): StoredProposal? {
        val p = decodeProposal(json) ?: return null
        val status = ProposalStatus.entries.firstOrNull { it.name == status } ?: return null
        return StoredProposal(id, p, big, status, Instant.ofEpochMilli(createdAtMs), source)
    }

    // ---------------------------------------------------------------- memory

    override val memory: MemoryStore = object : MemoryStore {
        override val facts: Flow<List<MemoryFact>> = memoryDao.active().map { l ->
            l.map { MemoryFact(it.uid, it.text, kindLabel(it.kind), sourceLabel(it.source), Instant.ofEpochMilli(it.updatedAtMs)) }
        }

        override suspend fun remember(text: String, kind: String) {
            val clean = cleanText(text)?.take(MemoryFactDto.MAX_TEXT)?.trim()?.ifEmpty { null } ?: return
            val now = clock.millis()
            memoryDao.upsert(CoachMemoryEntity(newUid(), clean, kindCode(kind), MemoryFactDto.SOURCE_USER, false, now, now, dirty = true))
            onChanged()
        }

        override suspend fun forget(uid: String) {
            val now = clock.millis()
            db.withTransaction {
                val f = memoryDao.byUid(uid)
                if (f != null && f.forgotten) return@withTransaction
                memoryDao.upsert(
                    (f ?: CoachMemoryEntity(uid, "", MemoryFactDto.OTHER, MemoryFactDto.SOURCE_USER, true, now, now, false))
                        .copy(text = "", forgotten = true, updatedAtMs = maxOf(now, (f?.updatedAtMs ?: 0) + 1), dirty = false),
                )
                db.tombstoneDao().insert(SyncTombstoneEntity(kind = DeletionDto.MEMORY_FACT, uid = uid, deletedAtMs = now))
            }
            onChanged()
        }

        override suspend fun forgetAll() {
            for (f in memoryDao.activeNow()) forget(f.uid)
        }
    }

    private suspend fun rememberFrom(p: RememberFact, uid: String) {
        val text = cleanText(p.text)?.take(minOf(MAX_FACT_CHARS, MemoryFactDto.MAX_TEXT))?.ifBlank { null } ?: return
        val now = clock.millis()
        if (memoryDao.byUid(uid)?.forgotten == true) return
        memoryDao.upsert(CoachMemoryEntity(uid, text, MemoryFactDto.OTHER, MemoryFactDto.SOURCE_CHAT, false, now, now, dirty = true))
    }

    /** Facts from the server (`GET /v1/coach/memory`): a tombstone always wins; otherwise the newer edit, unless ours is unsent. */
    override suspend fun receiveMemory(remote: List<MemoryFactDto>): Unit = withContext(io) {
        for (f in remote) {
            val local = memoryDao.byUid(f.uid)
            if (local?.forgotten == true) continue
            if (f.forgotten) {
                val now = clock.millis()
                memoryDao.upsert((local ?: CoachMemoryEntity(f.uid, "", f.kind, f.source, true, f.createdAt, f.updatedAt, false, f.seq)).copy(text = "", forgotten = true, dirty = false, seq = f.seq, updatedAtMs = maxOf(now, f.updatedAt)))
                continue
            }
            if (local != null && (local.dirty || local.updatedAtMs >= f.updatedAt)) continue
            val text = cleanText(f.text)?.take(MemoryFactDto.MAX_TEXT)?.ifBlank { null } ?: continue
            memoryDao.upsert(CoachMemoryEntity(f.uid, text, kindCode(f.kind), f.source.takeIf { it in MemoryFactDto.SOURCES } ?: MemoryFactDto.SOURCE_USER, false, f.createdAt, f.updatedAt, false, f.seq))
        }
    }

    /** Facts added or edited on the phone and not yet pushed (forgets travel as tombstones). */
    override suspend fun unpushedFacts(limit: Int): List<MemoryFactDto> = memoryDao.dirty(limit).filter { !it.forgotten }.map {
        MemoryFactDto(it.uid, it.text, it.kind, it.source, it.createdAtMs, it.updatedAtMs)
    }

    override suspend fun repushFacts() = memoryDao.markAllDirty()

    override suspend fun reviewContext(): dev.avijit.orbithealth.sync.CoachContextDto = withContext(io) {
        val setup = setupNow()
        CoachWire.context(setup, goals(), pack().exercises, CoachSetupDefaults.kitFor(setup), recentSummary(), modeContext(), diet(), session())
    }

    override suspend fun factsPushed(facts: List<MemoryFactDto>) { for (f in facts) memoryDao.pushed(f.uid, f.updatedAt) }

    // ---------------------------------------------------------------- check-ins

    override val checkIns: CheckInStore = object : CheckInStore {
        override fun forDate(date: LocalDate): Flow<CheckIn?> = checkInDao.forDay(date.toEpochDay()).map { e ->
            e?.let { CheckIn(LocalDate.ofEpochDay(it.day), it.mood, it.soreness, it.notes, it.feeling, it.pain) }
        }

        override suspend fun save(checkIn: CheckIn) {
            checkInDao.upsert(
                CheckInEntity(
                    checkIn.date.toEpochDay(), checkIn.mood?.take(20), checkIn.soreness?.coerceIn(0, 10),
                    checkIn.note?.let { cleanText(it) }?.take(200)?.ifBlank { null }, clock.millis(),
                    feeling = checkIn.feeling?.takeIf { it in CheckIn.FEELINGS }, pain = checkIn.pain,
                ),
            )
        }
    }

    // ---------------------------------------------------------------- server push (training scope)

    /** Workouts and sets changed after [afterMs] (finished workouts only), and the newest change time read. */
    override suspend fun trainingChangedAfter(afterMs: Long, limit: Int): TrainingChanges {
        val sessions = trainingDao.sessionsChangedAfter(afterMs, limit)
        val sets = trainingDao.setsChangedAfter(afterMs, limit)
        val top = (sessions.map { it.updatedAtMs } + sets.map { it.updatedAtMs }).maxOrNull() ?: afterMs
        // A page cut short by [limit] must not move past rows it did not read.
        val safeTop = listOfNotNull(
            sessions.takeIf { it.size >= limit }?.last()?.updatedAtMs?.minus(1),
            sets.takeIf { it.size >= limit }?.last()?.updatedAtMs?.minus(1),
            top,
        ).min()
        return TrainingChanges(
            sessions.filter { it.endedAtMs != null && it.updatedAtMs <= safeTop }.map { s ->
                WorkoutSessionDto(s.uid, s.startedAtMs, s.endedAtMs!!, s.programId, s.sessionId, s.place, s.feeling?.uppercase())
            },
            sets.filter { it.updatedAtMs <= safeTop }.map { WorkoutSetDto(it.uid, it.sessionUid, it.exerciseId, it.setIndex, it.reps, it.loadKg, it.rpe, it.durationSec) },
            safeTop,
            more = sessions.size >= limit || sets.size >= limit,
        )
    }

    override suspend fun activeProgramDto(): ProgramDto? = trainingDao.activeProgramNow()?.let { parseProgram(it.json) }?.toDto()

    private fun parseProgram(json: String): Program? = try {
        Program.parse(json)
    } catch (e: Exception) {
        null
    }

    companion object {
        const val SOURCE_BRAIN = "brain"
        const val SOURCE_ENGINE = "engine"
        private const val DRAFT_PREFIX = "draft-"
        private const val RECENT_SESSIONS = 50
        private const val RECENT_PROPOSALS = 50
        private const val DAY_MS = 86_400_000L
        const val AUTO_KG_PER_WEEK = 2.5
        const val AUTO_REST_DAYS_PER_WEEK = 1
        const val AUTO_MEAL_MOVES_PER_WEEK = 3
        private val PROGRAM_KINDS = setOf(ProposalDto.SWAP_SESSION, ProposalDto.REPLACE_EXERCISE, ProposalDto.CHANGE_LOAD, ProposalDto.ADD_REST_DAY, ProposalDto.REPLACE_PROGRAM)
        private const val RPE_WINDOW_MS = 7 * DAY_MS
        private const val RECOVERY_SUFFIX = "_recovery"
        val FEELINGS = setOf("easy", "solid", "brutal")
        private val UID = Regex("[A-Za-z0-9-]{8,64}")
        private val KIND_LABELS = mapOf(
            MemoryFactDto.PREFERENCE to "preference", MemoryFactDto.LIMITATION to "limitation", MemoryFactDto.GOAL to "goal",
            MemoryFactDto.SCHEDULE to "schedule", MemoryFactDto.EQUIPMENT to "equipment", MemoryFactDto.OTHER to "note",
            MemoryFactDto.PATTERN to "pattern",
        )

        /** The contract's kinds ("note", "preference", ...) as the server's codes (OTHER, PREFERENCE, ...). */
        fun kindCode(kind: String): String =
            KIND_LABELS.entries.firstOrNull { it.value == kind.lowercase() }?.key ?: kind.uppercase().takeIf { it in MemoryFactDto.KINDS } ?: MemoryFactDto.OTHER

        fun kindLabel(code: String): String = KIND_LABELS[code] ?: "note"

        /** The server's source codes as the UI's: USER → "user", CHAT → "chat", REVIEW (the weekly review) → "brain". */
        fun sourceLabel(code: String): String = when (code.uppercase()) {
            MemoryFactDto.SOURCE_CHAT -> "chat"
            MemoryFactDto.SOURCE_REVIEW -> SOURCE_BRAIN
            else -> "user"
        }

        /** The memory uid a RememberFact proposal writes (stable, so Undo forgets exactly that fact). */
        fun factUid(proposalId: String): String =
            ("fact-" + proposalId.filter { it.isLetterOrDigit() || it == '-' }).take(64).let { if (it.length < 8) it.padEnd(8, '0') else it }

    }
}

data class TrainingChanges(val sessions: List<WorkoutSessionDto>, val sets: List<WorkoutSetDto>, val cursor: Long, val more: Boolean)

private fun WorkoutSessionEntity.toRow() = WorkoutSessionRow(
    uid, sessionId, name, CoachWire.whereOf(place), Instant.ofEpochMilli(startedAtMs), endedAtMs?.let(Instant::ofEpochMilli), feeling,
)

private fun WorkoutSetEntity.toRow() = WorkoutSetRow(uid, sessionUid, exerciseId, setIndex, reps, loadKg, rpe, durationSec, note)

private fun WorkoutSetEntity.toLog(zone: ZoneId) = SetLog(exerciseId, Instant.ofEpochMilli(loggedAtMs).atZone(zone).toLocalDate(), reps, loadKg, rpe)
