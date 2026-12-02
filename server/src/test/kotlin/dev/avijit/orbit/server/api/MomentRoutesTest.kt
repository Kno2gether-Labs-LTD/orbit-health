package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.Limits
import dev.avijit.orbit.server.agent.AgentSettings
import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbit.server.agent.ProviderFactory
import dev.avijit.orbit.server.agent.ProviderKind
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbit.server.coach.ModeContext
import dev.avijit.orbit.server.coach.MomentWriter
import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.HealthSummaryDto
import dev.avijit.orbithealth.sync.MomentRequest
import dev.avijit.orbithealth.sync.MomentResponse
import dev.avijit.orbithealth.sync.SessionContextDto
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentRoutesTest {
    private val scripted = mapOf(AgentSettings.SCRIPTED_ENV to "1")

    private suspend fun ApiEnv.moment(token: String?, req: MomentRequest, path: String = "/v1/coach/moment") =
        postJson(path, testJson.encodeToString(req), bearer = token)

    private val morning = MomentRequest(
        MomentRequest.MORNING_PLAN,
        context = CoachContextDto(mode = CoachModeDto(CoachModeDto.PARTNER)),
        facts = mapOf("place" to "Gym", "session" to "Lower body"),
    )

    /** A provider that records what it was sent and answers [reply] (or throws / stalls). */
    private class Recording(val reply: suspend () -> String) : ModelProvider {
        val sent = mutableListOf<List<Msg>>()
        override val model = "rec-1"
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply {
            sent += messages.toList()
            return ModelReply.Text(reply())
        }
        val prompt get() = sent.single().joinToString("\n") { m -> when (m) { is Msg.System -> m.text; is Msg.User -> m.text; else -> "" } }
    }

    private fun withModel(p: ModelProvider, limits: Limits = Limits(), block: suspend ApiEnv.() -> Unit) =
        withApi(limits = limits, providerFactory = ProviderFactory { p }) {
            deps.agentSettings.save(ProviderKind.ANTHROPIC, null, "", "sk-ant-test-key")
            block()
        }

    // ---------------------------------------------------------------- validation

    @Test fun needsADeviceToken() = withApi(env = scripted) {
        assertEquals(HttpStatusCode.Unauthorized, moment(null, morning).status)
    }

    @Test fun badRequestsAre400() = withApi(env = scripted) {
        val t = pairedDevice().deviceToken
        val cases = listOf(
            "bad_kind" to morning.copy(kind = "NAP_TIME"),
            "bad_topic" to MomentRequest(MomentRequest.GET_TO_KNOW, topic = "politics"),
            "bad_facts" to morning.copy(facts = (1..13).associate { "k$it" to "v" }),
            "bad_facts" to morning.copy(facts = mapOf("k".repeat(33) to "v")),
            "bad_facts" to morning.copy(facts = mapOf("place" to "x".repeat(81))),
            "bad_facts" to morning.copy(facts = mapOf(" " to "v")),
        )
        for ((code, req) in cases) {
            val r = moment(t, req)
            assertEquals(req.toString(), HttpStatusCode.BadRequest, r.status)
            assertEquals("""{"error":"$code"}""", r.bodyAsText())
        }
        // The limits themselves are fine.
        val edge = morning.copy(facts = (1..12).associate { "k".repeat(30) + "%02d".format(it) to "v".repeat(80) })
        assertEquals(HttpStatusCode.OK, moment(t, edge).status)
        assertEquals(HttpStatusCode.OK, moment(t, MomentRequest(MomentRequest.GET_TO_KNOW, topic = "food")).status)
    }

    // ---------------------------------------------------------------- no model and failures → 204

    @Test fun noModelIs204AndLogsTheKindOnly() = withApi {
        val t = pairedDevice("Pixel 9").deviceToken
        val r = moment(t, morning)
        assertEquals(HttpStatusCode.NoContent, r.status)
        assertEquals("", r.bodyAsText())
        val row = store.accessLog(10).single()
        assertEquals("coach_moment", row.action)
        assertEquals("kind=MORNING_PLAN", row.detail)
        assertEquals("Pixel 9", row.actor)
    }

    @Test fun providerErrorIs204() = withModel(Recording { throw ProviderException("HTTP 500 from provider") }) {
        assertEquals(HttpStatusCode.NoContent, moment(pairedDevice().deviceToken, morning).status)
    }

    @Test fun slowModelIs204() = withModel(Recording { delay(5_000); "late" }, Limits(momentTimeoutMs = 200)) {
        assertEquals(HttpStatusCode.NoContent, moment(pairedDevice().deviceToken, morning).status)
    }

    @Test fun anEmptyAnswerIs204() = withModel(Recording { "  **  ** \n" }) {
        assertEquals(HttpStatusCode.NoContent, moment(pairedDevice().deviceToken, morning).status)
    }

    @Test fun theDefaultTimeoutIs15Seconds() = assertEquals(15_000L, Limits().momentTimeoutMs)

    // ---------------------------------------------------------------- the text

    @Test fun theScriptedModelAnswersTrimmedPlainText() = withApi(env = scripted) {
        val t = pairedDevice().deviceToken
        for (path in listOf("/v1/coach/moment", "/api/v1/coach/moment")) {
            val r = moment(t, morning, path)
            assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
            val body = testJson.decodeFromString<MomentResponse>(r.bodyAsText())
            assertEquals("scripted", body.model)
            assertTrue(body.text, body.text.length in 1..MomentRequest.MAX_TEXT)
            assertEquals(body.text.trim(), body.text)
            assertFalse(body.text, body.text.contains("*") || body.text.contains("\n"))
        }
    }

    @Test fun anOverLongAnswerIsCutAtASentence() {
        val first = "Morning! Gym today for lower body, and I've got your warm-up ready."
        val long = "$first " + "Then we build from there with plenty more words. ".repeat(10)
        withModel(Recording { "## Hey\n\n**$long**" }) {
            val r = moment(pairedDevice().deviceToken, morning)
            val text = testJson.decodeFromString<MomentResponse>(r.bodyAsText()).text
            assertTrue(text, text.length <= MomentRequest.MAX_TEXT)
            assertTrue(text, text.startsWith("Hey Morning!") || text.startsWith(first))
            assertTrue(text, text.endsWith("."))
            assertEquals("rec-1", testJson.decodeFromString<MomentResponse>(r.bodyAsText()).model)
        }
    }

    @Test fun cleaning() {
        assertEquals("Gym or home today? 💪", MomentWriter.clean("  \"**Gym** or _home_ today? 💪\"  "))
        assertEquals("Go easy tonight.", MomentWriter.clean("- Go easy\ntonight."))
        assertEquals("See your plan.", MomentWriter.clean("See [your plan](https://x.y)."))
        assertNull(MomentWriter.clean("   "))
        assertNull(MomentWriter.clean("x".repeat(300))) // no sentence boundary to cut at
        val cut = MomentWriter.clean("One. " + "Two words here. ".repeat(30))!!
        assertTrue(cut, cut.length <= 240 && cut.endsWith("."))
    }

    // ---------------------------------------------------------------- the prompt

    @Test fun thePromptHasTheToneAndTheSafetyRulesAndOnlyTheSentFacts() {
        val p = Recording { "Gym or home today? 💪" }
        withModel(p) {
            assertEquals(HttpStatusCode.OK, moment(pairedDevice().deviceToken, morning).status)
            val prompt = p.prompt
            assertTrue(prompt, prompt.contains(ModeContext.tone(CoachModeDto.PARTNER)))
            for (rule in listOf("invent no numbers", "never diagnose", "never shame", "threaten", "eating less", "at most one emoji", "end with")) {
                assertTrue(rule, prompt.lowercase().contains(rule.lowercase()))
            }
            assertTrue(prompt.contains("place: Gym"))
            assertTrue(prompt.contains("session: Lower body"))
            // Nothing that was not sent: no health, no session context, no diet, no goals.
            for (absent in listOf("Readiness", "Sleep", "Steps", "Today's session", "Diet", "Goals", "Recent training", "Protect")) {
                assertFalse(absent, prompt.contains(absent))
            }
            // And the access log has the kind only.
            val row = store.accessLog(10).single { it.action == "coach_moment" }
            assertEquals("kind=MORNING_PLAN", row.detail)
            assertFalse(store.accessLog(10).any { it.detail.contains("Gym") || it.detail.contains("Lower") })
        }
    }

    @Test fun contextGoesInOnlyWhenPresent() {
        val p = Recording { "How are you feeling tonight?" }
        withModel(p) {
            val req = MomentRequest(
                MomentRequest.EVENING_CHECK,
                context = CoachContextDto(
                    mode = CoachModeDto(CoachModeDto.COMMANDER),
                    health = HealthSummaryDto(readiness = 72),
                    session = SessionContextDto("p1", "HOME", minutes = 30),
                    diet = listOf("vegetarian"),
                ),
            )
            assertEquals(HttpStatusCode.OK, moment(pairedDevice().deviceToken, req).status)
            val prompt = p.prompt
            assertTrue(prompt.contains(ModeContext.tone(CoachModeDto.COMMANDER)))
            assertTrue(prompt, prompt.contains("Readiness") && prompt.contains("72"))
            assertTrue(prompt.contains("home"))
            assertTrue(prompt.contains("vegetarian"))
            assertFalse(prompt.contains("Sleep"))
            assertFalse(prompt.contains("Steps"))
        }
    }

    @Test fun getToKnowAsksAboutTheTopic() {
        val p = Recording { "What do you love to eat?" }
        withModel(p) {
            assertEquals(HttpStatusCode.OK, moment(pairedDevice().deviceToken, MomentRequest(MomentRequest.GET_TO_KNOW, topic = "food")).status)
            assertTrue(p.prompt, p.prompt.contains("food"))
            assertTrue(p.prompt, p.prompt.contains(ModeContext.tone(CoachModeDto.GUIDE))) // no mode: Guide's tone
        }
    }

    @Test fun everyKindHasABrief() {
        for (k in MomentRequest.KINDS) assertTrue(k, MomentWriter.brief(k, null).isNotBlank())
        assertFalse(MomentWriter.asksQuestion(MomentRequest.WEEKLY_REVIEW))
        assertTrue(MomentWriter.asksQuestion(MomentRequest.MORNING_PLAN))
    }

    // ---------------------------------------------------------------- rate limit

    @Test fun sixtyADayPerDevice() = withApi(env = scripted) {
        val a = pairedDevice("A").deviceToken
        val b = pairedDevice("B").deviceToken
        repeat(60) { assertEquals(HttpStatusCode.OK, moment(a, morning).status) }
        val r = moment(a, morning)
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals(HttpStatusCode.OK, moment(b, morning).status) // per device
        clock.advance(86_400_001)
        assertEquals(HttpStatusCode.OK, moment(a, morning).status)
    }
}
