package dev.avijit.orbit.server.api

import dev.avijit.orbithealth.sync.DeletionDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.IngestResult
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.MemorySection
import dev.avijit.orbithealth.sync.PlannedExerciseDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ScopesUpdate
import dev.avijit.orbithealth.sync.SessionPlanDto
import dev.avijit.orbithealth.sync.StateResponse
import dev.avijit.orbithealth.sync.TrainingSection
import dev.avijit.orbithealth.sync.WorkoutSessionDto
import dev.avijit.orbithealth.sync.WorkoutSetDto
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sam's workouts and coach memory through `/v1/ingest`, within the opt-in training and coach_memory scopes. */
class CoachIngestTest {
    private val original = arrayOf("heart", "sleep", "activity", "stress", "spo2", "profile")
    private fun session(uid: String, start: Long = T0 - 4_000_000) = WorkoutSessionDto(uid, start, start + 3_000_000, "p1", "s1", "HOME", "GOOD")
    private fun set(uid: String, session: String, i: Int, load: Double? = 12.0, reps: Int = 10, rpe: Int? = 7) =
        WorkoutSetDto(uid, session, "goblet_squat", i, reps, load, rpe)
    private fun fact(uid: String, text: String, at: Long = T0 - 1_000) = MemoryFactDto(uid, text, MemoryFactDto.LIMITATION, MemoryFactDto.SOURCE_USER, at, at)
    private val program = ProgramDto("p1", "home_no_kit", "Home no-kit", "2026-05-25", 6,
        listOf(SessionPlanDto("s1", "Legs", 1, "HOME", listOf(PlannedExerciseDto("goblet_squat", 3, "8-12", 90, 12.0)))), 2)

    private suspend fun ApiEnv.ingestOk(b: IngestBatch, token: String): IngestResult {
        val r = postJson("/v1/ingest", testJson.encodeToString(b), bearer = token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        return testJson.decodeFromString(r.bodyAsText())
    }

    private suspend fun ApiEnv.grant(token: String, vararg scopes: String) {
        val r = client.patch("/v1/devices/me/scopes") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(testJson.encodeToString(ScopesUpdate(scopes.toSet())))
        }
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
    }

    private suspend fun ApiEnv.state(token: String): StateResponse =
        testJson.decodeFromString(client.get("/v1/state") { header(HttpHeaders.Authorization, "Bearer $token") }.bodyAsText())

    private fun batch(training: TrainingSection? = null, memory: MemorySection? = null, deletions: List<DeletionDto>? = null) =
        IngestBatch(emptyList(), emptyList(), training = training, memory = memory, deletions = deletions)

    @Test fun anExistingPairingGainsNothingAndTheSectionsAreDropped() = withApi {
        val dev = pairedDevice()
        val r = ingestOk(batch(TrainingSection(listOf(session("sam-sess-0001")), listOf(set("sam-set-00001", "sam-sess-0001", 0))), MemorySection(listOf(fact("sam-fact-0001", "Bad knees")))), dev.deviceToken)
        assertEquals(0, r.workoutSessionsStored); assertEquals(0, r.memoryStored)
        assertEquals(5, r.extrasSkipped) // two sections, one workout, one set, one fact
        assertTrue(store.workoutSessions(0, Long.MAX_VALUE).isEmpty())
        assertTrue(store.activeMemory(40).isEmpty())
        val s = state(dev.deviceToken)
        assertTrue("training" in s.supportedScopes && "coach_memory" in s.supportedScopes)
        assertNull(s.lastWorkoutMs); assertNull(s.memorySeq)
    }

    @Test fun trainingIsStoredCleanedAndTombstoned() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, *original, "training")
        val r = ingestOk(
            batch(
                TrainingSection(
                    sessions = listOf(
                        session("sam-sess-0001"),
                        session("sam-sess-0002", start = T0 + 3 * 86_400_000L), // in the future
                        session("bad"), // uid too short
                        WorkoutSessionDto("sam-sess-0003", T0 - 9_000_000, T0 - 9_500_000, where = "MOON"), // ends before it starts
                    ),
                    sets = listOf(
                        set("sam-set-00001", "sam-sess-0001", 0),
                        set("sam-set-00002", "sam-sess-0001", 1, load = 900.0, rpe = 42), // absurd load and RPE are cleared
                        WorkoutSetDto("sam-set-00003", "sam-sess-0001", "Robert'); DROP TABLE", 2, 10), // bad exercise id
                        set("sam-set-00004", "sam-sess-0001", 3, reps = 5_000), // impossible reps
                    ),
                    program = program,
                ),
            ),
            dev.deviceToken,
        )
        assertEquals(1, r.workoutSessionsStored)
        assertEquals(2, r.workoutSetsStored)
        assertEquals(5, r.extrasSkipped)
        val sets = store.workoutSets(0, Long.MAX_VALUE)
        assertNull(sets[1].loadKg); assertNull(sets[1].rpe)
        assertNotNull(store.snapshot("program"))
        assertEquals(T0 - 4_000_000, state(dev.deviceToken).lastWorkoutMs)

        // A tombstone removes the workout and its sets; memory tombstones without coach_memory are skipped.
        val d = ingestOk(batch(deletions = listOf(DeletionDto(DeletionDto.WORKOUT_SESSION, "sam-sess-0001"), DeletionDto(DeletionDto.MEMORY_FACT, "sam-fact-0001"))), dev.deviceToken)
        assertEquals(1, d.deletionsApplied); assertEquals(1, d.extrasSkipped)
        assertTrue(store.workoutSets(0, Long.MAX_VALUE).isEmpty())
    }

    @Test fun memoryIsStoredForgottenAndNeverResurrected() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, *original, "coach_memory")
        val r = ingestOk(
            batch(memory = MemorySection(listOf(
                fact("sam-fact-0001", "  Knees\u0000 don't like   jumping "),
                fact("sam-fact-0002", "   "), // empty
                fact("sam-fact-0003", "x".repeat(500)).copy(kind = "WHATEVER", source = "HACKER"),
            ))),
            dev.deviceToken,
        )
        assertEquals(2, r.memoryStored); assertEquals(1, r.extrasSkipped)
        val facts = store.activeMemory(40).associateBy { it.uid }
        assertEquals("Knees don't like jumping", facts.getValue("sam-fact-0001").text)
        assertEquals(MemoryFactDto.MAX_TEXT, facts.getValue("sam-fact-0003").text.length)
        assertEquals(MemoryFactDto.OTHER, facts.getValue("sam-fact-0003").kind)
        assertEquals(MemoryFactDto.SOURCE_USER, facts.getValue("sam-fact-0003").source)
        assertNotNull(state(dev.deviceToken).memorySeq)

        val d = ingestOk(batch(deletions = listOf(DeletionDto(DeletionDto.MEMORY_FACT, "sam-fact-0001"))), dev.deviceToken)
        assertEquals(1, d.deletionsApplied)
        ingestOk(batch(memory = MemorySection(listOf(fact("sam-fact-0001", "Knees don't like jumping", at = T0)))), dev.deviceToken)
        assertEquals(setOf("sam-fact-0003"), store.activeMemory(40).map { it.uid }.toSet())
    }

    @Test fun aTombstoneAlwaysWinsAndAnUnknownForgetBlocksALateSend() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, *original, "coach_memory")
        ingestOk(batch(memory = MemorySection(listOf(fact("sam-fact-0001", "Likes rowing", at = T0 - 1_000)))), dev.deviceToken)
        // Another phone with a slow clock forgets it with an older timestamp: still forgotten.
        val stale = fact("sam-fact-0001", "", at = T0 - 900_000).copy(forgotten = true)
        assertEquals(1, ingestOk(batch(memory = MemorySection(listOf(stale))), dev.deviceToken).memoryStored)
        assertTrue(store.activeMemory(40).isEmpty())
        // A tombstone for a fact the server never saw; the fact's own (delayed) push then cannot create it.
        assertEquals(1, ingestOk(batch(deletions = listOf(DeletionDto(DeletionDto.MEMORY_FACT, "sam-fact-0009"))), dev.deviceToken).deletionsApplied)
        assertEquals(0, ingestOk(batch(memory = MemorySection(listOf(fact("sam-fact-0009", "Hates burpees")))), dev.deviceToken).memoryStored)
        assertTrue(store.activeMemory(40).isEmpty())
    }
}
