package dev.avijit.orbit.server.agent

import dev.avijit.orbit.server.AccessLog
import dev.avijit.orbit.server.ServerHome
import dev.avijit.orbit.server.Store
import dev.avijit.orbit.server.api.MutableClock
import dev.avijit.orbit.server.api.T0
import dev.avijit.orbit.server.api.testJson
import dev.avijit.orbit.server.api.withApi
import dev.avijit.orbit.server.withTempDir
import dev.avijit.orbithealth.sync.AskRequest
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.Scope
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** The chat agent's tone follows the phone's coach mode; the safety line is always there. */
class AgentModeTest {
    private val zone = ZoneOffset.UTC

    private class Capture : ModelProvider {
        override val model = "capture"
        var system: String = ""
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply {
            system = (messages.first() as Msg.System).text
            return ModelReply.Text("Nice work this week.")
        }
    }

    private fun ask(mode: CoachModeDto?): String = withTempDirResult { store, clock ->
        val p = Capture()
        val data = StoreDataTools(store, AccessLog(store, clock), Caller("Pixel 9", Scope.ALL_WIRE), zone, clock)
        runBlocking { Agent(p, AgentTools(data, zone, clock), clock = clock, zone = zone, mode = mode).ask("How am I doing?", emptyList()) }
        p.system
    }

    private fun withTempDirResult(block: (Store, MutableClock) -> String): String {
        var out = ""
        withTempDir { dir -> Store(ServerHome(dir).dbFile).use { out = block(it, MutableClock(T0)) } }
        return out
    }

    @Test fun eachModeHasItsTone() {
        val guide = ask(CoachModeDto(CoachModeDto.GUIDE))
        val partner = ask(CoachModeDto(CoachModeDto.PARTNER))
        val commander = ask(CoachModeDto(CoachModeDto.COMMANDER))
        assertTrue(guide, guide.contains("Guide") && guide.contains("warm", ignoreCase = true))
        assertTrue(partner, partner.contains("Partner") && partner.contains("Direct and encouraging"))
        assertTrue(commander, commander.contains("Commander") && commander.contains("Firm and brief, never shaming"))
        for (s in listOf(guide, partner, commander)) {
            assertTrue(s.contains(Agent.SAFETY_LINE))
            assertTrue(s, s.contains("the phone enforces", ignoreCase = true))
        }
        assertFalse(guide.contains("Firm and brief"))
    }

    @Test fun thePausedCommanderIsExplainedNotThreatened() {
        val s = ask(CoachModeDto(CoachModeDto.COMMANDER, paused = true, strikesThisWeek = 4))
        assertTrue(s, s.contains("paused", ignoreCase = true))
    }

    @Test fun withoutAModeTheSafetyLineStillStands() {
        val s = ask(null)
        assertTrue(s.contains(Agent.SAFETY_LINE))
        assertEquals("If the user mentions pain, dizziness, chest symptoms or illness, tell them to stop and see a professional.", Agent.SAFETY_LINE)
        assertFalse(s.contains("Coach mode"))
    }

    @Test fun theAskRoutePassesTheMode() {
        val capture = Capture()
        withApi(providerFactory = { capture }) {
            deps.agentSettings.save(ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "google/gemini-3.5-flash", "sk-or-test")
            val token = pairedDevice().deviceToken
            val r = postJson("/v1/agent/ask", testJson.encodeToString(AskRequest("How am I doing?", mode = CoachModeDto(CoachModeDto.COMMANDER))), token)
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue(capture.system.contains("Firm and brief"))
            // An unknown mode from a newer phone is ignored, not an error.
            val odd = postJson("/v1/agent/ask", """{"question":"Hi","mode":{"mode":"DRILL"}}""", token)
            assertEquals(HttpStatusCode.OK, odd.status)
            assertFalse(capture.system.contains("Coach mode"))
        }
    }
}
