package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.agent.AgentSettings
import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.OutputFormat
import dev.avijit.orbit.server.agent.ProviderFactory
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachProfileDto
import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.CoachReviewRequest
import dev.avijit.orbithealth.sync.CoachReviewResponse
import dev.avijit.orbithealth.sync.EligibleExerciseDto
import dev.avijit.orbithealth.sync.HealthSummaryDto
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.MemoryFactUpsert
import dev.avijit.orbithealth.sync.MemoryFactsResponse
import dev.avijit.orbithealth.sync.ProgramDraftDto
import dev.avijit.orbithealth.sync.ProposalAck
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.ProposalsResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachRoutesTest {
    private val original = setOf("heart", "sleep", "activity", "stress", "spo2", "profile")
    private val scripted = mapOf(AgentSettings.SCRIPTED_ENV to "1")
    private val ctx = CoachContextDto(
        profile = CoachProfileDto(daysPerWeek = 3, where = "HOME"),
        eligible = listOf(
            EligibleExerciseDto("bodyweight_squat", "squat"), EligibleExerciseDto("push_up", "push"),
            EligibleExerciseDto("glute_bridge", "hinge"), EligibleExerciseDto("towel_row", "pull"), EligibleExerciseDto("dead_bug", "core"),
        ),
    )

    private class Fixed(private val text: String) : ModelProvider {
        override val model = "fixed-model"
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>) = ModelReply.Text(text)
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>, format: OutputFormat?) = ModelReply.Text(text)
    }

    private suspend fun ApiEnv.device(vararg extra: String): String {
        val dev = pairedDevice()
        store.updateDeviceScopes(dev.deviceId, original + extra)
        return dev.deviceToken
    }

    private suspend fun ApiEnv.get(path: String, token: String): HttpResponse = client.get(path) { header(HttpHeaders.Authorization, "Bearer $token") }
    private suspend fun ApiEnv.del(path: String, token: String): HttpResponse = client.delete(path) { header(HttpHeaders.Authorization, "Bearer $token") }

    @Test fun everyCoachEndpointNeedsItsScope() = withApi {
        val token = device() // an existing pairing: nothing new granted
        assertEquals(HttpStatusCode.Forbidden, postJson("/v1/coach/program", testJson.encodeToString(CoachProgramRequest(ctx)), token).status)
        assertEquals(HttpStatusCode.Forbidden, postJson("/v1/coach/review", "{}", token).status)
        assertEquals(HttpStatusCode.Forbidden, get("/v1/coach/proposals", token).status)
        assertEquals(HttpStatusCode.Forbidden, get("/v1/coach/memory", token).status)
        val r = postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("x")), token)
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertEquals("""{"error":"scope_denied"}""", r.bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, postJson("/v1/coach/program", "{}", null).status)
    }

    @Test fun noModelGivesTheDeterministicFallback() = withApi {
        val token = device("training")
        val r = postJson("/v1/coach/program", testJson.encodeToString(CoachProgramRequest(ctx, seed = 4)), token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        val d = testJson.decodeFromString<ProgramDraftDto>(r.bodyAsText())
        assertEquals(ProgramDraftDto.SOURCE_FALLBACK, d.source)
        assertEquals(listOf(1, 3, 5), d.program.sessions.map { it.dayOfWeek })
        assertTrue(d.program.sessions.flatMap { it.items }.all { it.exerciseId in ctx.allowedIds() })
        assertTrue(store.accessLog(5).any { it.action == "coach_program" && it.detail.contains("source=fallback") })
    }

    @Test fun anEmptyModelDraftFallsBackToTheTemplateFill() = withApi(
        env = scripted,
        providerFactory = ProviderFactory {
            Fixed("""{"name":"x","templateId":"x","weeks":4,"sessions":[{"id":"a","name":"A","dayOfWeek":1,"where":"HOME","items":[
                {"exerciseId":"made_up","sets":3,"reps":"8","restSec":60,"loadKg":null},
                {"exerciseId":"push_up","sets":3,"reps":"0","restSec":60,"loadKg":null}]}]}""")
        },
    ) {
        val token = device("training")
        val r = postJson("/v1/coach/program", testJson.encodeToString(CoachProgramRequest(ctx)), token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        assertEquals(ProgramDraftDto.SOURCE_FALLBACK, testJson.decodeFromString<ProgramDraftDto>(r.bodyAsText()).source)
        // No eligible exercises at all is still a 422 with a hint for the user.
        val none = postJson("/v1/coach/program", testJson.encodeToString(CoachProgramRequest(CoachContextDto())), token)
        assertEquals(HttpStatusCode.UnprocessableEntity, none.status)
        assertTrue(none.bodyAsText(), none.bodyAsText().contains("\"error\":\"no_eligible_exercises\"") && none.bodyAsText().contains("hint"))
    }

    @Test fun scriptedModelDraftsAProgramme() = withApi(env = scripted) {
        val token = device("training")
        val d = testJson.decodeFromString<ProgramDraftDto>(postJson("/v1/coach/program", testJson.encodeToString(CoachProgramRequest(ctx)), token).bodyAsText())
        assertEquals(ProgramDraftDto.SOURCE_AI, d.source)
        assertEquals("scripted", d.model)
    }

    @Test fun reviewProposalsAreListedAndAckedNeverApplied() = withApi {
        val token = device("training")
        val r = postJson("/v1/coach/review", testJson.encodeToString(CoachReviewRequest(ctx.copy(health = HealthSummaryDto(readiness = 25)))), token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        val review = testJson.decodeFromString<CoachReviewResponse>(r.bodyAsText())
        val p = review.proposals.single()
        assertEquals(ProposalDto.ADD_REST_DAY, p.kind)

        val listed = testJson.decodeFromString<ProposalsResponse>(get("/v1/coach/proposals?since=0", token).bodyAsText())
        assertEquals(listOf(p.id), listed.proposals.map { it.id })
        assertEquals(p.seq, listed.cursor)
        assertFalse(listed.hasMore)
        clock.advance(1_000)
        val ack = postJson("/v1/coach/proposals/${p.id}/ack", testJson.encodeToString(ProposalAck(ProposalDto.APPLIED)), token)
        assertEquals(ack.bodyAsText(), HttpStatusCode.OK, ack.status)
        assertEquals(ProposalDto.APPLIED, testJson.decodeFromString<ProposalDto>(ack.bodyAsText()).status)
        val since = testJson.decodeFromString<ProposalsResponse>(get("/v1/coach/proposals?since=${listed.cursor}", token).bodyAsText())
        assertEquals(ProposalDto.APPLIED, since.proposals.single().status)
        // Repeating an ack changes nothing; an impossible move is a conflict.
        val again = postJson("/v1/coach/proposals/${p.id}/ack", testJson.encodeToString(ProposalAck(ProposalDto.APPLIED)), token)
        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(since.cursor, testJson.decodeFromString<ProposalDto>(again.bodyAsText()).seq)
        assertEquals(HttpStatusCode.Conflict, postJson("/v1/coach/proposals/${p.id}/ack", testJson.encodeToString(ProposalAck(ProposalDto.DECLINED)), token).status)
        assertEquals(HttpStatusCode.OK, postJson("/v1/coach/proposals/${p.id}/ack", testJson.encodeToString(ProposalAck(ProposalDto.UNDONE)), token).status)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/coach/proposals/${p.id}/ack", """{"status":"PENDING"}""", token).status)
        assertEquals(HttpStatusCode.NotFound, postJson("/v1/coach/proposals/nope/ack", """{"status":"APPLIED"}""", token).status)
        assertEquals(HttpStatusCode.BadRequest, get("/v1/coach/proposals?since=soon", token).status)
    }

    @Test fun memoryCrudWithForgetAsTombstone() = withApi {
        val token = device("coach_memory")
        val created = postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("  Knees dislike jumping ", MemoryFactDto.LIMITATION)), token)
        assertEquals(created.bodyAsText(), HttpStatusCode.OK, created.status)
        val fact = testJson.decodeFromString<MemoryFactDto>(created.bodyAsText())
        assertEquals("Knees dislike jumping", fact.text)
        assertEquals(MemoryFactDto.SOURCE_USER, fact.source)
        clock.advance(1_000)
        val edited = testJson.decodeFromString<MemoryFactDto>(postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("Knees dislike deep jumps", uid = fact.uid)), token).bodyAsText())
        assertEquals(fact.createdAt, edited.createdAt)
        assertEquals(T0 + 1_000, edited.updatedAt)
        assertEquals(HttpStatusCode.BadRequest, postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("   ")), token).status)

        val all = testJson.decodeFromString<MemoryFactsResponse>(get("/v1/coach/memory", token).bodyAsText())
        assertEquals(listOf("Knees dislike deep jumps"), all.facts.map { it.text })
        clock.advance(1_000)
        val gone = del("/v1/coach/memory/${fact.uid}", token)
        assertEquals(HttpStatusCode.OK, gone.status)
        assertTrue(testJson.decodeFromString<MemoryFactDto>(gone.bodyAsText()).forgotten)
        assertEquals(HttpStatusCode.OK, del("/v1/coach/memory/${fact.uid}", token).status) // idempotent
        // Forgetting a fact this server never saw leaves a tombstone, so the phone's late push can't create it.
        assertEquals(HttpStatusCode.OK, del("/v1/coach/memory/sam-fact-unseen1", token).status)
        assertEquals(HttpStatusCode.BadRequest, del("/v1/coach/memory/x", token).status)
        val changed = testJson.decodeFromString<MemoryFactsResponse>(get("/v1/coach/memory?since=${all.cursor}", token).bodyAsText())
        assertEquals(listOf(fact.uid, "sam-fact-unseen1"), changed.facts.map { it.uid })
        assertTrue(changed.facts.all { it.forgotten && it.text.isEmpty() })
        // Editing a forgotten fact cannot bring it back.
        assertEquals(HttpStatusCode.Conflict, postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("again", uid = fact.uid)), token).status)

        postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("Trains before work", MemoryFactDto.SCHEDULE)), token)
        assertEquals(HttpStatusCode.NoContent, del("/v1/coach/memory", token).status)
        assertTrue(store.activeMemory(40).isEmpty())
        assertFalse(store.accessLog(20).any { it.detail.contains("Knees") || it.detail.contains("Trains") }) // no fact text in the log
    }

    @Test fun rememberFactProposalsAreOnlyForCoachMemoryDevices() = withApi {
        val token = device("training")
        val hidden = ProposalDto("pr-mem-1", ProposalDto.REMEMBER_FACT, "Remember: mornings", true,
            kotlinx.serialization.json.buildJsonObject { put("text", "mornings") }, T0)
        store.insertProposal(hidden, null)
        assertTrue(testJson.decodeFromString<ProposalsResponse>(get("/v1/coach/proposals", token).bodyAsText()).proposals.isEmpty())
        assertEquals(HttpStatusCode.NotFound, postJson("/v1/coach/proposals/pr-mem-1/ack", """{"status":"APPLIED"}""", token).status)
        val both = device("training", "coach_memory")
        assertEquals(listOf("pr-mem-1"), testJson.decodeFromString<ProposalsResponse>(get("/v1/coach/proposals", both).bodyAsText()).proposals.map { it.id })
    }

    @Test fun memoryWritesAndProposalReadsAreRateLimitedAndCapped() = withApi(limits = dev.avijit.orbit.server.Limits(coachWritesPerMinute = 3)) {
        val dev = pairedDevice()
        store.updateDeviceScopes(dev.deviceId, original + "training" + "coach_memory")
        val token = dev.deviceToken
        repeat(Ingest.MAX_FACTS_PER_DEVICE) { i -> store.upsertMemory(MemoryFactDto("sam-cap-%05d".format(i), "f$i", "OTHER", "USER", 1, 1), dev.deviceId) }
        assertEquals(HttpStatusCode.Conflict, postJson("/v1/coach/memory", testJson.encodeToString(MemoryFactUpsert("one more")), token).status)
        assertEquals(HttpStatusCode.OK, get("/v1/coach/proposals", token).status)
        assertEquals(HttpStatusCode.OK, get("/v1/coach/memory", token).status)
        assertEquals(HttpStatusCode.TooManyRequests, get("/v1/coach/proposals", token).status)
    }
}
