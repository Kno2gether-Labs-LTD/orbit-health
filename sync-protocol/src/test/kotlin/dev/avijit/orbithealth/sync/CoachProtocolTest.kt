package dev.avijit.orbithealth.sync

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 0.9 coach-platform wire contract: training, coach memory, programme drafts and proposals. */
class CoachProtocolTest {
    private val lenient = Json { ignoreUnknownKeys = true }
    private val phone = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @Test fun trainingAndMemoryAreOptInAndNeverGrantedAtPairing() {
        assertTrue(Scope.TRAINING.optIn)
        assertTrue(Scope.COACH_MEMORY.optIn)
        assertEquals("training", Scope.TRAINING.wire)
        assertEquals("coach_memory", Scope.COACH_MEMORY.wire)
        assertEquals(Scope.COACH_MEMORY, Scope.fromWire("coach_memory"))
        assertFalse("training" in Scope.PAIRING_DEFAULT_WIRE)
        assertFalse("coach_memory" in Scope.PAIRING_DEFAULT_WIRE)
        assertEquals(setOf(Scope.TRAINING, Scope.COACH_MEMORY, Scope.INSIGHTS), Scope.COACH_PLATFORM)
        assertEquals(setOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING), Scope.OPT_IN - Scope.COACH_PLATFORM)
    }

    @Test fun aBatchWithoutTrainingIsUnchangedOnTheWire() {
        val b = IngestBatch(listOf(SampleDto("HEART_RATE", 1L, 60.0, "HISTORY")), emptyList(), null, "Europe/London")
        val o = Json.parseToJsonElement(phone.encodeToString(b)).jsonObject
        assertEquals(setOf("samples", "sleep", "zone"), o.keys)
    }

    @Test fun oldServerIgnoresTrainingAndMemorySections() {
        @kotlinx.serialization.Serializable
        data class OldBatch(val samples: List<SampleDto>, val sleep: List<SleepDto>, val zone: String? = null)
        val b = IngestBatch(
            emptyList(), emptyList(), zone = "Europe/London",
            training = TrainingSection(
                sessions = listOf(WorkoutSessionDto("sam-sess-0001", 1_000, 2_000, where = "HOME")),
                sets = listOf(WorkoutSetDto("sam-set-00001", "sam-sess-0001", "goblet_squat", 0, 10, 12.0, 7)),
            ),
            memory = MemorySection(listOf(MemoryFactDto("sam-fact-0001", "Prefers mornings", "SCHEDULE", "USER", 1, 1))),
        )
        val old = lenient.decodeFromString<OldBatch>(phone.encodeToString(b))
        assertEquals("Europe/London", old.zone)
    }

    @Test fun programRoundTripsInTheEngineShape() {
        val p = ProgramDto(
            id = "p1", templateId = "home_no_kit", name = "Home no-kit", startDate = "2026-11-23", weeks = 6,
            sessions = listOf(
                SessionPlanDto("s1", "Full body A", 1, "HOME", listOf(PlannedExerciseDto("bodyweight_squat", 3, "8-12", 60, null))),
            ),
            version = 1,
        )
        val text = phone.encodeToString(p)
        val o = Json.parseToJsonElement(text).jsonObject
        assertEquals(setOf("id", "templateId", "name", "startDate", "weeks", "sessions", "version"), o.keys)
        val item = o["sessions"]!!.let { it as kotlinx.serialization.json.JsonArray }[0].jsonObject
        assertEquals(setOf("id", "name", "dayOfWeek", "where", "items"), item.keys)
        assertEquals(p, lenient.decodeFromString<ProgramDto>(text))
    }

    @Test fun contextDecodesWithOnlyTheEssentials() {
        val ctx = lenient.decodeFromString<CoachContextDto>(
            """{"eligible":[{"id":"push_up","pattern":"push","equipment":["none"],"level":"BEGINNER"}]}""",
        )
        assertEquals(listOf("push_up"), ctx.allowedIds().toList())
        assertEquals(KitDto(), ctx.kit)
        assertFalse(ctx.limits.knees)
        assertNull(ctx.health)
    }

    @Test fun proposalCarriesATypedPayload() {
        val p = ProposalDto(
            "pr1", ProposalDto.CHANGE_LOAD, "Nudge goblet squats up to 14 kg", big = false,
            payload = buildJsonObject { put("exerciseId", "goblet_squat"); put("loadKg", 14.0) }, createdAt = 5, status = ProposalDto.PENDING,
        )
        assertEquals(p, lenient.decodeFromString<ProposalDto>(phone.encodeToString(p)))
        assertTrue(ProposalDto.CHANGE_LOAD in ProposalDto.KINDS)
        // A guided treadmill walk on a date (always big: never applied without a tap).
        val walk = ProposalDto(
            "pr2", ProposalDto.ADD_TREADMILL_SESSION, "A brisk treadmill walk on Wednesday?", big = true,
            payload = buildJsonObject { put("date", "2026-11-25"); put("programmeId", "brisk_intervals_25") }, createdAt = 6,
        )
        assertEquals(walk, lenient.decodeFromString<ProposalDto>(phone.encodeToString(walk)))
        assertTrue(ProposalDto.ADD_TREADMILL_SESSION in ProposalDto.KINDS)
        assertTrue(ProposalDto.APPLIED in ProposalDto.ACK_STATUSES)
        assertFalse(ProposalDto.PENDING in ProposalDto.ACK_STATUSES)
    }
}
