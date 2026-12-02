package dev.avijit.orbit.server.api

import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.IngestResult
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.InsightsSection
import dev.avijit.orbithealth.sync.SampleDto
import dev.avijit.orbithealth.sync.StateResponse
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sam's behaviour record through `/v1/ingest`, within the opt-in insights scope. */
class InsightsIngestTest {
    private val original = setOf("heart", "sleep", "activity", "stress", "spo2", "profile")

    private fun event(uid: String, kind: String = InsightEventDto.SESSION_FINISHED, at: Long = T0 - 60_000, mode: String = CoachModeDto.PARTNER, attrs: JsonObject = JsonObject(emptyMap())) =
        InsightEventDto(uid, at, kind, mode, attrs)

    private suspend fun ApiEnv.device(vararg extra: String): String {
        val dev = pairedDevice()
        store.updateDeviceScopes(dev.deviceId, original + extra)
        return dev.deviceToken
    }

    private suspend fun ApiEnv.ingest(b: IngestBatch, token: String): IngestResult {
        val r = postJson("/v1/ingest", testJson.encodeToString(b), bearer = token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        return testJson.decodeFromString(r.bodyAsText())
    }

    private fun batch(vararg events: InsightEventDto) = IngestBatch(samples = emptyList(), sleep = emptyList(), insights = InsightsSection(events.toList()))

    @Test fun withoutTheScopeEventsAreIgnored() = withApi {
        val token = device()
        val r = ingest(batch(event("sam-ev-00000001")), token)
        assertEquals(0, r.insightsStored)
        assertEquals(0, store.insightEvents(0, Long.MAX_VALUE).size)
    }

    @Test fun anOldPhoneWithoutInsightsKeepsWorking() = withApi {
        val token = device("insights")
        val r = postJson("/v1/ingest", """{"samples":[{"metric":"HEART_RATE","epochMs":${T0 - 1000},"value":61.0,"source":"LIVE"}],"sleep":[]}""", token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        val res = testJson.decodeFromString<IngestResult>(r.bodyAsText())
        assertEquals(1, res.samplesNew)
        assertEquals(0, res.insightsStored)
    }

    @Test fun theStateListsTheScope() = withApi {
        val token = device("insights")
        val s = testJson.decodeFromString<StateResponse>(client.get("/v1/state") { header(HttpHeaders.Authorization, "Bearer $token") }.bodyAsText())
        assertTrue(s.supportedScopes.toString(), "insights" in s.supportedScopes)
    }

    @Test fun ingestIsIdempotentByUid() = withApi {
        val token = device("insights")
        val busy = event("sam-ev-00000002", InsightEventDto.MACHINE_BUSY, attrs = buildJsonObject { put("station", "leg_press"); put("choice", "SWAP") })
        val r1 = ingest(batch(event("sam-ev-00000001"), busy), token)
        assertEquals(2, r1.insightsStored)
        val r2 = ingest(batch(event("sam-ev-00000001"), busy), token)
        assertEquals(2, r2.insightsStored) // accepted again; nothing duplicated
        val rows = store.insightEvents(0, Long.MAX_VALUE)
        assertEquals(2, rows.size)
        assertEquals("leg_press", (rows.single { it.event.kind == "machine_busy" }.event.attrs["station"] as JsonPrimitive).content)
    }

    @Test fun invalidEventsAreSkipped() = withApi {
        val token = device("insights")
        val longString = "x".repeat(41)
        val r = ingest(batch(
            event("sam-ev-00000010"), // ok
            event("sam-ev-00000011", kind = "invented_kind"),
            event("sam-ev-00000012", mode = "DRILL_SERGEANT"),
            event("bad uid!"),
            event("sam-ev-00000013", at = T0 + 3 * 86_400_000L), // the future
            event("sam-ev-00000014", attrs = buildJsonObject { put("note", longString) }),
            event("sam-ev-00000015", attrs = JsonObject((1..13).associate { "k$it" to JsonPrimitive(it) })),
            event("sam-ev-00000016", attrs = buildJsonObject { put("nested", buildJsonObject { put("a", 1) }) }),
            event("sam-ev-00000017", attrs = buildJsonObject { put("list", JsonArray(listOf(JsonPrimitive(1)))) }),
            event("sam-ev-00000018", attrs = JsonObject((1..12).associate { "k$it" to JsonPrimitive(it) } + ("ok" to JsonPrimitive("x".repeat(40))))),
            event("sam-ev-00000019", attrs = buildJsonObject { put("latencyMs", 1200); put("ok", true); put("model", "gemini-flash") }),
        ), token)
        assertEquals(2, r.insightsStored)
        assertEquals(setOf("sam-ev-00000010", "sam-ev-00000019"), store.insightEvents(0, Long.MAX_VALUE).map { it.event.uid }.toSet())
        assertTrue(r.extrasSkipped >= 9)
    }

    @Test fun overTwoThousandEventsIsRefusedWhole() = withApi {
        val token = device("insights")
        val events = (0..InsightEventDto.MAX_PER_BATCH).map { event("sam-ev-%08d".format(it)) }
        val r = postJson("/v1/ingest", testJson.encodeToString(IngestBatch(samples = listOf(SampleDto("HEART_RATE", T0 - 1000, 60.0, "LIVE")), sleep = emptyList(), insights = InsightsSection(events))), token)
        assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
        assertEquals(0, store.insightEvents(0, Long.MAX_VALUE).size)
        // Exactly the cap is fine.
        assertEquals(InsightEventDto.MAX_PER_BATCH, ingest(batch(*events.take(InsightEventDto.MAX_PER_BATCH).toTypedArray()), token).insightsStored)
    }

    @Test fun coachMomentEventsAreAccepted() = withApi {
        val token = device("insights")
        val kinds = listOf(InsightEventDto.MOMENT_SHOWN, InsightEventDto.MOMENT_ANSWERED, InsightEventDto.MOMENT_SNOOZED, InsightEventDto.MOMENT_LESS, InsightEventDto.OFF_PLAN)
        val events = kinds.mapIndexed { i, k -> event("sam-mo-%08d".format(i), k, attrs = buildJsonObject { put("momentKind", "MORNING_PLAN"); put("choice", "Gym") }) }
        val r = ingest(batch(*events.toTypedArray()), token)
        assertEquals(5, r.insightsStored)
        assertEquals(kinds.toSet(), store.insightEvents(0, Long.MAX_VALUE).map { it.event.kind }.toSet())
    }
}
