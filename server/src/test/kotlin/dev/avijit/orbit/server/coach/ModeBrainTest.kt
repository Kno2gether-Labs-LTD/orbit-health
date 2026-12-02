package dev.avijit.orbit.server.coach

import dev.avijit.orbit.server.DeviceRow
import dev.avijit.orbit.server.ServerHome
import dev.avijit.orbit.server.Store
import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.OutputFormat
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbit.server.api.MutableClock
import dev.avijit.orbit.server.api.T0
import dev.avijit.orbit.server.withTempDir
import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.CoachProfileDto
import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.CoachReviewRequest
import dev.avijit.orbithealth.sync.EligibleExerciseDto
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProgramDraftDto
import dev.avijit.orbithealth.sync.SessionContextDto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** 0.9 modes and places in the brain: mode and diet as context, busy stations avoided, busy patterns remembered. */
class ModeBrainTest {
    private val zone = ZoneOffset.UTC

    private class Fixed(private val text: String) : ModelProvider {
        override val model = "fixed-model"
        val sent = mutableListOf<List<Msg>>()
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply = chat(messages, tools, null)
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>, format: OutputFormat?): ModelReply {
            sent += messages
            return ModelReply.Text(text)
        }
        fun system(i: Int = 0) = (sent[i].first() as Msg.System).text
        fun user(i: Int = 0) = (sent[i].last() as Msg.User).text
    }

    private val gym = listOf(
        EligibleExerciseDto("leg_press", "squat", listOf("leg_press"), station = "leg_press"),
        EligibleExerciseDto("goblet_squat", "squat", listOf("dumbbell"), station = "free"),
        EligibleExerciseDto("db_bench_press", "push", listOf("dumbbell", "bench"), station = "bench"),
        EligibleExerciseDto("cable_row", "pull", listOf("cable"), station = "cable_stack"),
        EligibleExerciseDto("db_rdl", "hinge", listOf("dumbbell"), station = "free"),
        EligibleExerciseDto("dead_bug", "core", listOf("mat"), station = "free"),
    )

    private fun ctx(busy: Map<String, Int> = emptyMap(), mode: CoachModeDto? = null, diet: List<String> = emptyList(), eligible: List<EligibleExerciseDto> = gym) =
        CoachContextDto(
            profile = CoachProfileDto(daysPerWeek = 2, where = "GYM"), eligible = eligible, mode = mode, diet = diet,
            session = SessionContextDto("place-0001", "GYM", setOf("dumbbell", "bench", "leg_press", "cable"), 45, hour = 18, busy = busy.isNotEmpty(), busyStations = busy),
        )

    private class Env(val store: Store, val clock: MutableClock, val brain: CoachBrain)

    private fun env(block: suspend Env.() -> Unit) = withTempDir { dir ->
        Store(ServerHome(dir).dbFile).use { store ->
            store.insertDevice(DeviceRow("d1", "Pixel 9", "h", setOf("training", "coach_memory"), 1, null, false))
            val clock = MutableClock(T0)
            runBlocking { Env(store, clock, CoachBrain(store, clock)).block() }
        }
    }

    private fun ProgramDraftDto.ids() = program.sessions.flatMap { s -> s.items.map { it.exerciseId } }

    @Test fun machineStationsFromThePhoneAreKeptAndWordedPlainly() {
        val session = SessionContextDto(
            "place-0001", "GYM", emptySet(), 45, hour = 7,
            busyStations = mapOf("machine:rowing_machine" to 3, "leg_press" to 2, "Bad Station!" to 9, "machine:" to 5),
        )
        assertEquals(setOf("machine:rowing_machine", "leg_press"), ModeContext.busyStations(session))
        val facts = ModeContext.patternFacts(session, 18, 1L)
        assertEquals(listOf("Rowing machine is often busy around 07:00 at your gym", "Leg press is often busy around 07:00 at your gym"), facts.map { it.text })
    }

    @Test fun theFallbackAvoidsABusyStationWhenAnEquivalentExists() = env {
        // Seeds that would pick the leg press for the squat slot without the busy rule.
        for (seed in 0L..5L) {
            val d = brain.program(null, CoachProgramRequest(ctx(busy = mapOf("leg_press" to 3)), seed = seed), zone)
            assertEquals(ProgramDraftDto.SOURCE_FALLBACK, d.source)
            assertFalse("seed $seed: ${d.ids()}", "leg_press" in d.ids())
            assertTrue(d.ids().contains("goblet_squat"))
        }
        // One busy report is not a pattern: the leg press stays possible.
        val once = (0L..5L).flatMap { brain.program(null, CoachProgramRequest(ctx(busy = mapOf("leg_press" to 1)), seed = it), zone).ids() }
        assertTrue(once.contains("leg_press"))
    }

    @Test fun anExerciseWithNoEquivalentIsKept() = env {
        val onlyCable = gym.filter { it.pattern != "pull" } + EligibleExerciseDto("cable_row", "pull", listOf("cable"), station = "cable_stack")
        val d = brain.program(null, CoachProgramRequest(ctx(busy = mapOf("cable_stack" to 4), eligible = onlyCable)), zone)
        assertTrue(d.ids().contains("cable_row"))
    }

    @Test fun anAiDraftOnABusyStationIsSwappedToAnEquivalent() = env {
        val items = listOf("leg_press", "db_bench_press", "cable_row", "db_rdl").joinToString(",") { """{"exerciseId":"$it","sets":3,"reps":"8-12","restSec":90,"loadKg":null}""" }
        val ai = Fixed("""{"name":"Gym","templateId":"ai","weeks":8,"sessions":[{"id":"s1","name":"A","dayOfWeek":1,"where":"GYM","items":[$items]},{"id":"s2","name":"B","dayOfWeek":4,"where":"GYM","items":[$items]}]}""")
        val d = brain.program(ai, CoachProgramRequest(ctx(busy = mapOf("leg_press" to 2), mode = CoachModeDto(CoachModeDto.COMMANDER), diet = listOf("halal", "vegetarian"))), zone)
        assertEquals(ProgramDraftDto.SOURCE_AI, d.source)
        assertFalse(d.ids().toString(), "leg_press" in d.ids())
        assertTrue(d.ids().contains("goblet_squat"))
        assertTrue(d.notes.toString(), d.notes.any { "busy" in it })
        // The mode, the busy stations and the diet went to the model as context, with the explain-only rule.
        val system = ai.system(); val user = ai.user()
        assertTrue(system, system.contains("The phone enforces"))
        assertTrue(system, system.contains("never cut food", ignoreCase = true))
        assertTrue(user, user.contains("COMMANDER"))
        assertTrue(user, user.contains("Firm and brief, never shaming"))
        assertTrue(user, user.contains("leg_press"))
        assertTrue(user, user.contains("halal"))
    }

    @Test fun reviewPromptCarriesModeDietAndTheExplainOnlyRule() = env {
        val ai = Fixed("""{"proposals":[]}""")
        brain.review(ai, CoachReviewRequest(ctx(mode = CoachModeDto(CoachModeDto.PARTNER), diet = listOf("halal", "allergy:peanut"))), "d1", emptyList(), zone)
        val system = ai.system(); val user = ai.user()
        assertTrue(system, system.contains("The phone enforces"))
        assertTrue(system, system.contains("never threaten", ignoreCase = true))
        assertTrue(user, user.contains("Direct and encouraging"))
        assertTrue(user, user.contains("check ingredients"))
        assertTrue(user, user.contains("allergy:peanut"))
    }

    @Test fun aRepeatedBusyStationBecomesOnePatternFact() = env {
        val req = CoachReviewRequest(ctx(busy = mapOf("leg_press" to 3, "bench" to 1)))
        repeat(2) { brain.review(null, req, "d1", emptyList(), zone, memoryScope = true) }
        val facts = store.activeMemory(100).filter { it.kind == MemoryFactDto.PATTERN }
        assertEquals(1, facts.size)
        assertEquals("Leg press is often busy around 18:00 at your gym", facts.single().text)
        assertEquals(MemoryFactDto.SOURCE_REVIEW, facts.single().source)
        // Forgotten stays forgotten: the next review does not bring it back.
        store.forgetMemory(facts.single().uid, T0)
        brain.review(null, req, "d1", emptyList(), zone, memoryScope = true)
        assertEquals(0, store.activeMemory(100).count { it.kind == MemoryFactDto.PATTERN })
    }

    @Test fun noPatternFactWithoutTheMemoryScope() = env {
        brain.review(null, CoachReviewRequest(ctx(busy = mapOf("leg_press" to 3))), "d1", emptyList(), zone, memoryScope = false)
        assertEquals(0, store.activeMemory(100).size)
    }

    @Test fun anOldPhoneWithoutSessionContextIsUnchanged() = env {
        val plain = CoachContextDto(profile = CoachProfileDto(daysPerWeek = 2, where = "GYM"), eligible = gym.map { it.copy(station = null) })
        val d = brain.program(null, CoachProgramRequest(plain), zone)
        assertTrue(d.program.sessions.isNotEmpty())
        assertTrue(d.notes.none { "busy" in it })
        brain.review(null, CoachReviewRequest(plain), "d1", emptyList(), zone, memoryScope = true)
        assertEquals(0, store.activeMemory(100).size)
    }
}
