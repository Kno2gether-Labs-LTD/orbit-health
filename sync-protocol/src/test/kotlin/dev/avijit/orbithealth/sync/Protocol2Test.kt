package dev.avijit.orbithealth.sync

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Protocol2Test {
    private val lenient = Json { ignoreUnknownKeys = true }
    private val phone = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @Test fun newScopesAreOptInAndPairingKeepsTheOriginalSix() {
        assertEquals(setOf("heart", "sleep", "activity", "stress", "spo2", "profile"), Scope.PAIRING_DEFAULT_WIRE)
        assertEquals(setOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING) + Scope.COACH_PLATFORM, Scope.OPT_IN)
        assertTrue(Scope.BODY.optIn)
        assertFalse(Scope.HEART.optIn)
        assertEquals(Scope.NUTRITION, Scope.fromWire("nutrition"))
        assertNull(Scope.fromWire("Nutrition"))
        assertEquals(13, Scope.ALL_WIRE.size)
    }

    @Test fun protocol1BatchIsByteForByteUnchangedFromTheNewApp() {
        // An old server's strict-on-required decoder still sees exactly what it used to: absent sections are omitted.
        val b = IngestBatch(listOf(SampleDto("HEART_RATE", 1L, 60.0, "HISTORY")), emptyList(), null, "Europe/London")
        val o = Json.parseToJsonElement(phone.encodeToString(b)).jsonObject
        assertEquals(setOf("samples", "sleep", "zone"), o.keys)
    }

    @Test fun oldServerIgnoresTheNewSections() {
        // What a protocol-1 server's model of the batch looks like: only the original fields.
        @kotlinx.serialization.Serializable
        data class OldBatch(val samples: List<SampleDto>, val sleep: List<SleepDto>, val device: DeviceInfoDto? = null, val zone: String? = null)
        val b = IngestBatch(
            emptyList(), emptyList(), zone = "Europe/London",
            body = BodySection(0, Long.MAX_VALUE, listOf(WeighInDto(1_000L, 72.4, 480))),
            nutrition = NutritionSection("2026-11-19", "2026-11-20", listOf(FoodEntryDto("2026-11-20", 2L, "LUNCH", "Soup"))),
        )
        val old = lenient.decodeFromString<OldBatch>(phone.encodeToString(b))
        assertEquals("Europe/London", old.zone)
    }

    @Test fun newServerAcceptsOldAppsAndOldStateDecodesOnTheNewApp() {
        val old = """{"samples":[],"sleep":[],"zone":"Europe/London"}"""
        val b = lenient.decodeFromString<IngestBatch>(old)
        assertNull(b.body); assertNull(b.nutrition); assertNull(b.coach); assertNull(b.breathing)
        val state = lenient.decodeFromString<StateResponse>("""{"lastEpochMsByMetric":{"HEART_RATE":5}}""")
        assertEquals(1, state.protocol)
        assertTrue(state.supportedScopes.isEmpty())
        assertNull(state.lastWeighInMs)
        val r = lenient.decodeFromString<IngestResult>("""{"samplesNew":1,"samplesDup":0,"sleepNew":0,"sleepDup":0}""")
        assertEquals(0, r.weighInsStored)
    }

    @Test fun sectionsRoundTrip() {
        val b = IngestBatch(
            emptyList(), emptyList(),
            body = BodySection(
                10L, 20L,
                listOf(WeighInDto(15L, 72.4, 480, 23.1, 21.0, "OFFLINE", true, BodyEstimatesDto("open-bia-2", "IMPEDANCE", 23.1, 21.5, 15.6, 56.8, 56.7, 30.2, 1650.0, 0.47))),
                WaistDto("2026-11-18", 84.0),
            ),
            nutrition = NutritionSection("2026-11-20", "2026-11-20", listOf(FoodEntryDto("2026-11-20", 3L, "DINNER", "Pasta", "1 bowl", 640, 22.0, 80.0, 20.0, source = "PHOTO_ESTIMATE"))),
            coach = CoachSection(9L, CoachGoalsDto(listOf("LOSE_FAT"), 70.0, 2100, 8000, 450, "23:00", "07:00"),
                listOf(CompletionDto("STEPS", "2026-11-19", 8L)), listOf(StreakDto("STEPS", 3, 9, "2026-11-19"))),
            breathing = BreathingSection(7L, 12, 10, 95.8, 88.0, 0.01, 1, false, listOf(BreathingNightDto(1L, 95.1, 91.0, 14))),
        )
        assertEquals(b, lenient.decodeFromString<IngestBatch>(phone.encodeToString(b)))
    }

    @Test fun estimateResponseRoundTrip() {
        val r = FoodEstimateResponse(
            "ok",
            listOf(EstimatedItemDto("rice", true, 180.0, 140.0, 230.0, "a cupped hand", Per100gDto(130.0, 2.7, 28.0, 0.3), "usda", "high", 234.0, 4.9, 50.4, 0.5)),
            ClarifyingQuestionDto("Cooked in oil?", listOf("None", "~1 tsp")),
            "medium", EstimateTotalsDto(234.0, 182.0, 299.0, 4.9, 50.4, 0.5), "scripted",
        )
        assertEquals(r, lenient.decodeFromString<FoodEstimateResponse>(phone.encodeToString(r)))
    }
}
