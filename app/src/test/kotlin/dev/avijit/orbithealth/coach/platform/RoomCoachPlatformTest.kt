package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.engine.EngineJson
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.ReplaceProgram
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.platform.CoachWire.toDto
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProgramDraftDto
import dev.avijit.orbithealth.sync.ProposalDto
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Room-backed coach platform: upgrade path, brain drafts, proposals (validate, auto-apply, undo), memory. Synthetic ("Sam"). */
@RunWith(RobolectricTestRunner::class)
class RoomCoachPlatformTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
    // Monday 23 Nov 2026, 08:00 UTC.
    private val now = Instant.parse("2026-11-23T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val today: LocalDate = LocalDate.of(2026, 11, 23)
    private val starter: ContentPack = ContentPack.parse(File("src/main/assets/content/starter.json").readText())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val goals = CoachGoals(setOf(GoalKind.LOSE_FAT, GoalKind.SLEEP_BETTER))

    private class FakeSetup(initial: CoachSetup) : CoachSetupStore {
        val state = MutableStateFlow(initial)
        override val setup: Flow<CoachSetup> = state
        override suspend fun save(setup: CoachSetup) { state.value = setup }
    }

    private val setup = FakeSetup(CoachSetupDefaults.of(male = true).copy(autoApplySmall = true))
    private val prefetched = mutableListOf<Pair<List<String>, Gender>>()
    private var draft: ProgramDraftDto? = null
    private var autoBuild = true
    private var changes = 0

    private val platform = RoomCoachPlatform(
        careGate = FakeCareGate(), db = db, setupStore = setup, pack = { starter }, goals = { goals }, mayAutoBuild = { autoBuild },
        brain = { draft }, scope = scope, clock = clock, zone = { ZoneOffset.UTC },
        prefetch = { ids, g -> synchronized(prefetched) { prefetched += ids to g } }, onChanged = { changes++ },
        io = Dispatchers.Unconfined,
    )

    @After fun close() { db.close() }

    private suspend fun settle() { scope.coroutineContext.job.children.forEach { it.join() } }

    @Test fun anUpgradeWithGoalsButNoProgrammeBuildsOneOnFirstRead() = runBlocking {
        assertEquals(0, db.trainingDao().programCount())
        val program = platform.training.activeProgram.first()
        assertNotNull(program)
        assertTrue(program!!.sessions.isNotEmpty())
        assertTrue(program.sessions.all { it.items.size >= 3 && it.where == Where.HOME })
        // Bodyweight at home: nothing needs kit.
        val byId = starter.exercises.associateBy { it.id }
        assertTrue(program.sessions.flatMap { it.items }.all { Kit.ALWAYS.containsAll(byId.getValue(it.exerciseId).equipment) })
        // Monday is a training day by default: Today has a session.
        val plan = platform.training.today(today).first()!!
        assertFalse(plan.restDay)
        assertNotNull(plan.session)
        // Read again: no second programme.
        platform.training.activeProgram.first()
        assertEquals(1, db.trainingDao().programCount())
        settle()
        assertEquals(Gender.MALE, prefetched.single().second)
        assertTrue(prefetched.single().first.containsAll(program.sessions.flatMap { s -> s.items.map { it.exerciseId } }))
    }

    @Test fun aFreshInstallWithoutGoalsWaitsForOnboarding() = runBlocking {
        autoBuild = false
        assertNull(platform.training.activeProgram.first())
        assertNull(platform.training.today(today).first())
        assertEquals(0, db.trainingDao().programCount())
    }

    @Test fun saidGymWithNoKitListedBuildsWithAFullGym() = runBlocking {
        setup.state.value = setup.state.value.copy(defaultWhere = Where.GYM, kit = Kit.NONE)
        val program = platform.training.buildProgram()
        val byId = starter.exercises.associateBy { it.id }
        assertTrue(program.sessions.all { it.where == Where.GYM })
        assertTrue(program.sessions.flatMap { it.items }.any { !Kit.ALWAYS.containsAll(byId.getValue(it.exerciseId).equipment) })
    }

    private fun aiDraft(from: Program, mutate: (Program) -> Program = { it }) =
        ProgramDraftDto(mutate(from.copy(id = "AI-Draft 1", name = "Sam's AI plan")).toDto(), ProgramDraftDto.SOURCE_AI, "test-model")

    @Test fun anAiDraftThatPassesTheChecksWaitsAsABigReplaceProgramProposal() = runBlocking {
        val local = platform.training.buildProgram()
        settle()
        assertTrue(platform.proposals.pending.first().isEmpty()) // no draft configured
        draft = aiDraft(local)
        platform.training.buildProgram()
        settle()
        val pending = platform.proposals.pending.first().single()
        assertTrue(pending.big)
        assertEquals(ProposalStatus.PENDING, pending.status)
        val p = pending.proposal as ReplaceProgram
        assertEquals("ai_draft_1", p.program.id) // ids normalised to the engine's shape
        // Accepting replaces the programme; undo brings the local one back.
        assertTrue(platform.proposals.accept(pending.id).isSuccess)
        assertEquals("ai_draft_1", platform.training.activeProgram.first()!!.id)
        assertTrue(platform.proposals.undo(pending.id).isSuccess)
        assertEquals(local.id, platform.training.activeProgram.first()!!.id)
        // A draft is the phone's own: nothing to acknowledge on the server.
        assertTrue(platform.unackedProposals(50).isEmpty())
    }

    @Test fun fallbackAndInvalidDraftsAreNotOffered() = runBlocking {
        val local = platform.training.buildProgram()
        draft = aiDraft(local).copy(source = ProgramDraftDto.SOURCE_FALLBACK)
        platform.training.buildProgram(); settle()
        assertTrue(platform.proposals.pending.first().isEmpty())
        // Review Focus 2 on the phone: an unknown exercise id or an absurd load is rejected.
        draft = aiDraft(local) { p -> p.copy(sessions = p.sessions.mapIndexed { i, s -> if (i == 0) s.copy(items = s.items.map { it.copy(exerciseId = "made_up_move") }) else s }) }
        platform.training.buildProgram(); settle()
        draft = aiDraft(local) { p -> p.copy(sessions = p.sessions.map { s -> s.copy(items = s.items.map { it.copy(loadKg = 500.0) }) }) }
        platform.training.buildProgram(); settle()
        assertTrue(platform.proposals.pending.first().isEmpty())
    }

    private fun dto(id: String, kind: String, payload: JsonObject, summary: String = "A change") =
        ProposalDto(id, kind, summary, big = false, payload = payload, createdAt = now.toEpochMilli() - 1000)

    @Test fun smallProposalsApplyOnTheirOwnOnlyWhenAllowed() = runBlocking {
        platform.training.buildProgram()
        val restDay = today.plusDays(2).toString()
        platform.receiveProposals(listOf(dto("prop-aaaa1111", ProposalDto.ADD_REST_DAY, buildJsonObject { put("date", JsonPrimitive(restDay)) })))
        assertTrue(platform.proposals.pending.first().isEmpty())
        assertEquals(ProposalStatus.APPLIED, platform.proposals.recent.first().single().status)
        assertTrue(platform.training.today(LocalDate.parse(restDay)).first()!!.restDay)
        assertEquals(listOf("prop-aaaa1111" to ProposalDto.APPLIED), platform.unackedProposals(50))
        platform.proposalAcked("prop-aaaa1111", ProposalDto.APPLIED)
        assertTrue(platform.unackedProposals(50).isEmpty())

        setup.state.value = setup.state.value.copy(autoApplySmall = false)
        platform.receiveProposals(listOf(dto("prop-bbbb2222", ProposalDto.ADD_REST_DAY, buildJsonObject { put("date", JsonPrimitive(today.plusDays(4).toString())) })))
        val waiting = platform.proposals.pending.first().single()
        assertEquals("prop-bbbb2222", waiting.id)
        assertFalse(waiting.big)
        assertTrue(platform.proposals.decline(waiting.id).isSuccess)
        assertEquals(listOf("prop-bbbb2222" to ProposalDto.DECLINED), platform.unackedProposals(50))
    }

    @Test fun aTreadmillWalkAlwaysWaitsForATapAndOnlyNamesThePacksProgrammes() = runBlocking {
        platform.training.buildProgram()
        val day = today.plusDays(1).toString()
        // Small changes auto-apply here, but a treadmill walk is big: it waits.
        platform.receiveProposals(listOf(
            dto("prop-walk0001", ProposalDto.ADD_TREADMILL_SESSION, buildJsonObject { put("date", JsonPrimitive(day)); put("programmeId", JsonPrimitive("pyramid_24")) }),
            dto("prop-walk0002", ProposalDto.ADD_TREADMILL_SESSION, buildJsonObject { put("date", JsonPrimitive(day)); put("programmeId", JsonPrimitive("sprint_99")) }),
        ))
        val waiting = platform.proposals.pending.first().single()
        assertEquals("prop-walk0001", waiting.id)
        assertTrue(waiting.big)
        assertEquals("unknown programme declined", listOf("prop-walk0002" to ProposalDto.DECLINED), platform.unackedProposals(50))
        val before = platform.training.activeProgram.first()
        assertTrue(platform.proposals.accept(waiting.id).isSuccess)
        assertEquals(ProposalStatus.APPLIED, platform.proposals.recent.first().first { it.id == waiting.id }.status)
        assertEquals("the programme is untouched", before, platform.training.activeProgram.first())
        assertTrue(waiting.id in platform.proposals.undoable.first())
        assertTrue(platform.proposals.undo(waiting.id).isSuccess)
    }

    @Test fun bigProposalsAlwaysWaitAndCanBeUndone() = runBlocking {
        val program = platform.training.buildProgram()
        // Give one exercise a planned load first (a small change, applied).
        val item = program.sessions.first().items.first()
        platform.receiveProposals(listOf(dto("prop-load0001", ProposalDto.CHANGE_LOAD, buildJsonObject { put("exerciseId", JsonPrimitive(item.exerciseId)); put("loadKg", JsonPrimitive(20.0)) })))
        // No load before: big, so it waits even with auto-apply on.
        val pending = platform.proposals.pending.first().single()
        assertTrue(pending.big)
        assertTrue(platform.proposals.accept(pending.id).isSuccess)
        val after = platform.training.activeProgram.first()!!
        assertEquals(20.0, after.sessions.flatMap { it.items }.first { it.exerciseId == item.exerciseId }.loadKg!!, 0.0)
        assertEquals(program.version + 1, after.version)
        // A wire "big": false never makes it small.
        assertEquals(false, dto("x", ProposalDto.CHANGE_LOAD, JsonObject(emptyMap())).big)

        assertTrue(platform.proposals.undo(pending.id).isSuccess)
        val undone = platform.training.activeProgram.first()!!
        assertNull(undone.sessions.flatMap { it.items }.first { it.exerciseId == item.exerciseId }.loadKg)
        assertEquals(program.version, undone.version) // the snapshot comes back as it was
        assertEquals(ProposalStatus.UNDONE, platform.proposals.recent.first().first { it.id == pending.id }.status)
        assertEquals(ProposalDto.UNDONE, platform.unackedProposals(50).single { it.first == pending.id }.second)
        // Undo twice is refused.
        assertTrue(platform.proposals.undo(pending.id).isFailure)
    }

    @Test fun undoIsRefusedAfterALaterChange() = runBlocking {
        platform.training.buildProgram()
        setup.state.value = setup.state.value.copy(autoApplySmall = false)
        platform.receiveProposals(listOf(
            dto("prop-rest0001", ProposalDto.ADD_REST_DAY, buildJsonObject { put("date", JsonPrimitive(today.plusDays(2).toString())) }),
            dto("prop-rest0002", ProposalDto.ADD_REST_DAY, buildJsonObject { put("date", JsonPrimitive(today.plusDays(4).toString())) }),
        ))
        assertTrue(platform.proposals.accept("prop-rest0001").isSuccess)
        assertTrue(platform.proposals.accept("prop-rest0002").isSuccess)
        assertTrue(platform.proposals.undo("prop-rest0001").isFailure)
        assertTrue(platform.proposals.undo("prop-rest0002").isSuccess)
        // Undo walks back: the earlier change is the newest applied one again.
        assertTrue(platform.proposals.undo("prop-rest0001").isSuccess)
        assertFalse(platform.training.today(today.plusDays(2)).first()!!.restDay)
    }

    @Test fun invalidProposalsAreDeclinedAndTheDeclineIsAcknowledged() = runBlocking {
        platform.training.buildProgram()
        platform.receiveProposals(listOf(
            dto("prop-bad00001", ProposalDto.CHANGE_LOAD, buildJsonObject { put("exerciseId", JsonPrimitive("made_up_move")); put("loadKg", JsonPrimitive(500.0)) }),
            dto("prop-bad00002", "NOT_A_KIND", JsonObject(emptyMap())),
        ))
        assertTrue(platform.proposals.pending.first().isEmpty())
        assertEquals(setOf("prop-bad00001" to ProposalDto.DECLINED, "prop-bad00002" to ProposalDto.DECLINED), platform.unackedProposals(50).toSet())
        // The invalid payload is never kept.
        assertEquals("{}", db.proposalDao().byId("prop-bad00001")!!.json)
        assertEquals("{}", db.proposalDao().byId("prop-bad00002")!!.json)
        // Seen again: nothing changes.
        platform.receiveProposals(listOf(dto("prop-bad00001", ProposalDto.CHANGE_LOAD, JsonObject(emptyMap()))))
        assertEquals(2, platform.unackedProposals(50).size)
    }

    @Test fun rememberedFactsComeFromAcceptedProposalsAndUndoForgetsThem() = runBlocking {
        platform.receiveProposals(listOf(dto("prop-fact0001", ProposalDto.REMEMBER_FACT, buildJsonObject { put("text", JsonPrimitive("Sam trains before work")) })))
        val p = platform.proposals.pending.first().single()
        assertTrue(p.big)
        assertTrue(platform.proposals.accept(p.id).isSuccess)
        assertEquals("Sam trains before work", platform.memory.facts.first().single().text)
        assertTrue(platform.proposals.undo(p.id).isSuccess)
        assertTrue(platform.memory.facts.first().isEmpty())
    }

    @Test fun learningSwitchedOffDeclinesRememberProposals() = runBlocking {
        setup.state.value = setup.state.value.copy(learnFromChats = false)
        platform.receiveProposals(listOf(dto("prop-fact0002", ProposalDto.REMEMBER_FACT, buildJsonObject { put("text", JsonPrimitive("Sam likes rowing")) })))
        assertTrue(platform.proposals.pending.first().isEmpty())
        assertTrue(platform.memory.facts.first().isEmpty())
    }

    @Test fun memoryForgettingIsFinalAndTravelsAsATombstone() = runBlocking {
        platform.memory.remember("Knees don't like jumping", "limitation")
        val fact = platform.memory.facts.first().single()
        assertEquals("limitation", fact.kind)
        assertEquals(MemoryFactDto.LIMITATION, platform.unpushedFacts(200).single().kind)
        platform.factsPushed(platform.unpushedFacts(200))
        assertTrue(platform.unpushedFacts(200).isEmpty())
        platform.memory.forget(fact.uid)
        assertTrue(platform.memory.facts.first().isEmpty())
        assertEquals("memory_fact" to fact.uid, db.tombstoneDao().oldest(10).single().let { it.kind to it.uid })
        // A late copy from the server does not bring it back.
        platform.receiveMemory(listOf(MemoryFactDto(fact.uid, "Knees don't like jumping", createdAt = 1, updatedAt = now.toEpochMilli() + 5)))
        assertTrue(platform.memory.facts.first().isEmpty())
        // New facts from the server appear; a server tombstone removes them.
        platform.receiveMemory(listOf(MemoryFactDto("fact-remote01", "Prefers evening sessions", MemoryFactDto.SCHEDULE, MemoryFactDto.SOURCE_CHAT, 1, 2)))
        assertEquals("schedule", platform.memory.facts.first().single().kind)
        platform.receiveMemory(listOf(MemoryFactDto("fact-remote01", "", createdAt = 1, updatedAt = 3, forgotten = true)))
        assertTrue(platform.memory.facts.first().isEmpty())
        platform.memory.remember("a"); platform.memory.remember("b")
        platform.memory.forgetAll()
        assertTrue(platform.memory.facts.first().isEmpty())
    }

    @Test fun workoutsAreLoggedAndOnlyFinishedOnesArePushed() = runBlocking {
        val program = platform.training.buildProgram()
        val session = program.sessions.first()
        val uid = platform.training.startSession(session, Where.HOME)
        val ex = session.items.first().exerciseId
        platform.training.logSet(uid, WorkoutSetRow("", uid, ex, 0, 12, 10.0, 7, null))
        platform.training.logSet(uid, WorkoutSetRow("", uid, ex, 1, 12, 10.0, 8, null))
        assertEquals(2, platform.training.setsFor(uid).first().size)
        assertTrue(platform.trainingChangedAfter(0, 100).sessions.isEmpty()) // still going
        platform.training.finishSession(uid, "Solid")
        val changes = platform.trainingChangedAfter(0, 100)
        assertEquals("SOLID", changes.sessions.single().feeling)
        assertEquals("HOME", changes.sessions.single().where)
        assertEquals(2, changes.sets.size)
        assertEquals(0, platform.trainingChangedAfter(changes.cursor, 100).sets.size)
        assertEquals("solid", platform.training.recentSessions.first().single().feeling)
        assertEquals(2, platform.training.history(ex).first().size)
        // Bodyweight item, history at 10 kg: the engine's progression from the logged load.
        assertNotNull(platform.training.nextLoad(session.id, ex))
        assertNull(platform.training.nextLoad("no_such_session", ex))
        assertEquals(program.toDto().id, platform.activeProgramDto()!!.id)
    }

    @Test fun checkInsArePerDay() = runBlocking {
        platform.checkIns.save(CheckIn(today, "good", 3, "Slept well"))
        assertEquals(3, platform.checkIns.forDate(today).first()!!.soreness)
        assertNull(platform.checkIns.forDate(today.minusDays(1)).first())
    }

    @Test fun storedProgrammesAreTheEnginesJson() = runBlocking {
        val p = platform.training.buildProgram()
        val json = db.trainingDao().activeProgramNow()!!.json
        assertEquals(p, EngineJson.decodeFromString(Program.serializer(), json))
        assertTrue(changes > 0)
        // Undo of a small applied change.
        platform.receiveProposals(listOf(dto("prop-rest9999", ProposalDto.ADD_REST_DAY, buildJsonObject { put("date", JsonPrimitive(today.toString())) })))
        assertTrue(platform.proposals.undo("prop-rest9999").isSuccess)
        assertFalse(platform.training.today(today).first()!!.restDay)
    }

    @Test fun phoneSuggestionsAreStoredAsEngineProposalsAndValidated() = runBlocking {
        val program = platform.training.buildProgram()
        // Small and allowed: applied at once, kept in recent, never acknowledged to a server.
        val rest = platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest0001", "Rest today: readiness is low", today)).getOrThrow()
        assertEquals(RoomCoachPlatform.SOURCE_ENGINE, rest.source)
        assertTrue(platform.training.today(today).first()!!.restDay)
        assertEquals(ProposalStatus.APPLIED, platform.proposals.recent.first().first { it.id == rest.id }.status)
        // Big (a swapped exercise) waits for the tap.
        val s = program.sessions.first()
        val from = s.items.first().exerciseId
        val to = starter.exercises.first { e -> e.pattern == starter.exercises.first { it.id == from }.pattern && e.id != from && Kit.ALWAYS.containsAll(e.equipment) }.id
        val swap = platform.proposals.propose(dev.avijit.orbithealth.coach.engine.ReplaceExercise("eng-swap0001", "Swap it", s.id, from, to)).getOrThrow()
        assertTrue(swap.big)
        assertEquals(swap.id, platform.proposals.pending.first().single().id)
        // Invalid (an unknown exercise) fails and stores nothing.
        val bad = platform.proposals.propose(dev.avijit.orbithealth.coach.engine.ReplaceExercise("eng-bad00001", "Swap", s.id, from, "no_such_move"))
        assertTrue(bad.isFailure)
        assertNull(db.proposalDao().byId("eng-bad00001"))
        // The same id twice is refused.
        assertTrue(platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest0001", "Again", today)).isFailure)
        assertTrue(platform.unackedProposals(50).isEmpty())
    }

    @Test fun aMomentSuggestionAlwaysWaitsForTheTapEvenWhenSmall() = runBlocking {
        platform.training.buildProgram()
        // The same small rest day propose() would apply at once stays pending through suggest().
        val rest = platform.proposals.suggest(dev.avijit.orbithealth.coach.engine.AddRestDay("moment_rest_1", "Rest today", today)).getOrThrow()
        assertEquals(ProposalStatus.PENDING, rest.status)
        assertTrue(platform.proposals.recent.first().none { it.id == rest.id && it.status == ProposalStatus.APPLIED })
        assertEquals(rest.id, platform.proposals.pending.first().single().id)
        assertTrue(platform.proposals.accept(rest.id).isSuccess)
        assertTrue(platform.training.today(today).first()!!.restDay)
    }

    @Test fun anAppliedMealMoveIsInRecentForTheMealPlan() = runBlocking {
        platform.training.buildProgram()
        val meal = starter.meals.first { it.meal == "lunch" }
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.MoveMeal("eng-meal0001", "Swap lunch", today.plusDays(1), "lunch", meal.id)).getOrThrow()
        val applied = platform.proposals.recent.first().filter { it.status == ProposalStatus.APPLIED }.mapNotNull { it.proposal as? dev.avijit.orbithealth.coach.engine.MoveMeal }
        assertEquals(meal.id, applied.single().mealTemplateId)
    }

    @Test fun reviewFactsShowAsTheBrainsAndPatternsKeepTheirKind() = runBlocking {
        platform.receiveMemory(
            listOf(
                MemoryFactDto("fact-review01", "Skips Friday sessions", MemoryFactDto.PATTERN, MemoryFactDto.SOURCE_REVIEW, 1, 2),
                MemoryFactDto("fact-chat0001", "Trains before work", MemoryFactDto.SCHEDULE, MemoryFactDto.SOURCE_CHAT, 1, 2),
            ),
        )
        platform.memory.remember("Likes rowing", "pattern")
        val facts = platform.memory.facts.first().associateBy { it.text }
        assertEquals("brain", facts.getValue("Skips Friday sessions").source)
        assertEquals("pattern", facts.getValue("Skips Friday sessions").kind)
        assertEquals("chat", facts.getValue("Trains before work").source)
        assertEquals("user", facts.getValue("Likes rowing").source)
        assertEquals("pattern", facts.getValue("Likes rowing").kind)
        assertEquals(MemoryFactDto.PATTERN, platform.unpushedFacts(10).single().kind)
    }

    @Test fun undoAfterARebuildNeverBringsBackTheOldProgramme() = runBlocking {
        val first = platform.training.buildProgram()
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest1001", "Rest", today.plusDays(2))).getOrThrow()
        // Same template, same day: the same programme id, but a newer version.
        val rebuilt = platform.training.buildProgram()
        assertEquals(first.id, rebuilt.id)
        assertTrue(rebuilt.version > first.version + 1)
        assertTrue(platform.proposals.undo("eng-rest1001").isFailure)
        assertEquals(rebuilt, platform.training.activeProgram.first())
        assertFalse(platform.training.today(today.plusDays(2)).first()!!.restDay)
    }

    @Test fun onlyTheNewestAppliedChangeCanBeUndone() = runBlocking {
        platform.training.buildProgram()
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest2001", "Rest", today.plusDays(2))).getOrThrow()
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest2002", "Rest", today.plusDays(9))).getOrThrow()
        assertTrue(platform.proposals.undo("eng-rest2001").isFailure)
        assertTrue(platform.proposals.undo("eng-rest2002").isSuccess)
        assertTrue(platform.proposals.undoable.first().contains("eng-rest2001")) // the one before is undoable again
        assertTrue(platform.training.today(today.plusDays(2)).first()!!.restDay)
        assertFalse(platform.training.today(today.plusDays(9)).first()!!.restDay)
    }

    @Test fun smallLoadChangesApplyOnTheirOwnOncePerDayAndWithinAWeeklyLimit() = runBlocking {
        val built = platform.training.buildProgram()
        val ex = built.sessions.first().items.first().exerciseId
        platform.training.saveProgram(built.copy(sessions = built.sessions.map { s -> s.copy(items = s.items.map { if (it.exerciseId == ex) it.copy(loadKg = 20.0) else it }) }))
        fun load(id: String, kg: Double) = dev.avijit.orbithealth.coach.engine.ChangeLoad(id, "Load", ex, kg)
        fun planned() = runBlocking { platform.training.activeProgram.first()!!.sessions.flatMap { it.items }.first { it.exerciseId == ex }.loadKg }
        assertEquals(ProposalStatus.APPLIED, platform.proposals.propose(load("eng-load0001", 22.0)).getOrThrow().let { db.proposalDao().byId(it.id)!!.status }.let(ProposalStatus::valueOf))
        assertEquals(22.0, planned()!!, 0.0)
        // A second small step the same day waits.
        platform.proposals.propose(load("eng-load0002", 22.5)).getOrThrow()
        assertEquals("eng-load0002", platform.proposals.pending.first().single().id)
        assertTrue(platform.proposals.decline("eng-load0002").isSuccess)
        // The first was yesterday: 2.0 kg moved this week, so +0.9 waits and +0.4 applies.
        val first = db.proposalDao().byId("eng-load0001")!!
        db.proposalDao().upsert(first.copy(updatedAtMs = now.toEpochMilli() - 86_400_000L))
        platform.proposals.propose(load("eng-load0003", 22.9)).getOrThrow()
        assertEquals("eng-load0003", platform.proposals.pending.first().single().id)
        assertTrue(platform.proposals.decline("eng-load0003").isSuccess)
        platform.proposals.propose(load("eng-load0004", 22.4)).getOrThrow()
        assertTrue(platform.proposals.pending.first().isEmpty())
        assertEquals(22.4, planned()!!, 0.0)
    }

    @Test fun smallChangesWaitByDefault() {
        assertFalse(CoachSetupDefaults.of(male = null).autoApplySmall)
    }

    @Test fun anEmptyServerGetsEveryFactAgain() = runBlocking {
        platform.memory.remember("Likes rowing")
        platform.factsPushed(platform.unpushedFacts(10))
        assertTrue(platform.unpushedFacts(10).isEmpty())
        platform.repushFacts()
        assertEquals(listOf("Likes rowing"), platform.unpushedFacts(10).map { it.text })
    }

    @Test fun undoableListsOnlyWhatUndoWouldTake() = runBlocking {
        platform.training.buildProgram()
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest3001", "Rest", today.plusDays(2))).getOrThrow()
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest3002", "Rest", today.plusDays(9))).getOrThrow()
        val meal = starter.meals.first { it.meal == "lunch" }
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.MoveMeal("eng-meal3001", "Swap lunch", today, "lunch", meal.id)).getOrThrow()
        assertEquals(setOf("eng-rest3002", "eng-meal3001"), platform.proposals.undoable.first())
        platform.training.buildProgram() // a rebuild: nothing on the old programme can be undone
        assertEquals(setOf("eng-meal3001"), platform.proposals.undoable.first())
    }

    @Test fun autoApplyCapsRestDaysAndMealMovesPerWeek() = runBlocking {
        platform.training.buildProgram()
        platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest4001", "Rest", today.plusDays(2))).getOrThrow()
        val second = platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest4002", "Rest", today.plusDays(4))).getOrThrow()
        assertEquals(ProposalStatus.PENDING, second.status) // one rest day a week on its own; the second waits
        val nextWeek = platform.proposals.propose(dev.avijit.orbithealth.coach.engine.AddRestDay("eng-rest4003", "Rest", today.plusDays(9))).getOrThrow()
        assertEquals(ProposalStatus.APPLIED, nextWeek.status)
        val lunch = starter.meals.filter { it.meal == "lunch" }
        val moves = (0 until 4).map { i ->
            platform.proposals.propose(dev.avijit.orbithealth.coach.engine.MoveMeal("eng-meal400$i", "Swap", today.plusDays(i.toLong()), "lunch", lunch[i % lunch.size].id)).getOrThrow()
        }
        assertEquals(listOf(ProposalStatus.APPLIED, ProposalStatus.APPLIED, ProposalStatus.APPLIED, ProposalStatus.PENDING), moves.map { it.status })
    }

    @Test fun undoWalksBackThroughSeveralChanges() = runBlocking {
        val built = platform.training.buildProgram()
        val ex = built.sessions.first().items.first().exerciseId
        platform.training.saveProgram(built.copy(sessions = built.sessions.map { s -> s.copy(items = s.items.map { if (it.exerciseId == ex) it.copy(loadKg = 20.0) else it }) }))
        setup.state.value = setup.state.value.copy(autoApplySmall = false)
        for ((i, kg) in listOf(21.0, 22.0, 23.0).withIndex()) {
            val p = platform.proposals.propose(dev.avijit.orbithealth.coach.engine.ChangeLoad("eng-chain00$i", "Load", ex, kg)).getOrThrow()
            assertTrue(platform.proposals.accept(p.id).isSuccess)
        }
        fun load() = runBlocking { platform.training.activeProgram.first()!!.sessions.flatMap { it.items }.first { it.exerciseId == ex }.loadKg }
        assertEquals(23.0, load()!!, 0.0)
        for ((id, kg) in listOf("eng-chain002" to 22.0, "eng-chain001" to 21.0, "eng-chain000" to 20.0)) {
            assertTrue(id, platform.proposals.undo(id).isSuccess)
            assertEquals(kg, load()!!, 0.0)
        }
    }

    @Test fun theReviewCarriesTheLatestSessionContextAndEachExercisesStation() = runBlocking {
        val ctx = dev.avijit.orbithealth.sync.SessionContextDto("gym", "GYM", setOf("dumbbell"), 30, 18, busy = true, busyStations = mapOf("machine:rowing_machine" to 2))
        val p = RoomCoachPlatform(
            careGate = FakeCareGate(), db = db, setupStore = setup, pack = { starter }, goals = { goals }, mayAutoBuild = { false }, brain = null, scope = scope, clock = clock,
            zone = { ZoneOffset.UTC }, io = Dispatchers.Unconfined, session = { ctx },
        )
        val review = p.reviewContext()
        assertEquals(ctx, review.session)
        assertTrue(review.eligible.all { it.station != null })
        val station = review.eligible.firstOrNull { it.id == "db_goblet_squat" }?.station
        if (station != null) assertEquals("free", station)
    }
}
