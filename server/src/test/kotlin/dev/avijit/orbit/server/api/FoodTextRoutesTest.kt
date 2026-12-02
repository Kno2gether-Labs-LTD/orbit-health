package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.Limits
import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbit.server.agent.ProviderFactory
import dev.avijit.orbit.server.agent.ProviderKind
import dev.avijit.orbit.server.agent.ScriptedProvider
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbit.server.food.FoodEstimatorTest
import dev.avijit.orbithealth.sync.FoodEstimateRequest
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodEstimateTextRequest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** `POST /v1/food/estimate-text`: device-authenticated, rate-limited with the photo estimate, never stored or logged. */
class FoodTextRoutesTest {
    private val description = "Sam: two eggs on toast with butter and a latte"
    private val body = testJson.encodeToString(FoodEstimateTextRequest(description, "BREAKFAST"))

    private class Models(private val behaviour: suspend () -> ModelReply = { ModelReply.Text(ScriptedProvider.FOOD_ESTIMATE) }) : ProviderFactory {
        val models = mutableListOf<String>()
        val texts = mutableListOf<String>()
        override fun create(config: dev.avijit.orbit.server.agent.ProviderConfig): ModelProvider {
            models += config.model
            return object : ModelProvider {
                override val model = config.model
                override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply {
                    texts += messages.filterIsInstance<Msg.User>().map { it.text }
                    return behaviour()
                }
            }
        }
    }

    private suspend fun ApiEnv.configure() {
        deps.agentSettings.save(ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "google/gemini-3.5-flash", "sk-or-test")
        deps.agentSettings.saveVision("google/gemini-3.1-flash-lite", zdr = true)
    }

    @Test fun estimatesFromTextWithTheChatModelAndStoresNothing() {
        val models = Models()
        withApi(providerFactory = models) {
            configure()
            val dev = pairedDevice()
            val r = postJson("/v1/food/estimate-text", body, dev.deviceToken)
            assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
            val est = testJson.decodeFromString<FoodEstimateResponse>(r.bodyAsText())
            assertEquals(652.0, est.totals.kcal, 1.0)
            // The chat model, not the vision one: no image goes out.
            assertEquals(listOf("google/gemini-3.5-flash"), models.models)
            assertTrue(models.texts.single().contains("two eggs on toast"))
            val row = store.accessLog(1).single()
            assertEquals("food_estimate_text", row.action)
            assertTrue(row.detail, row.detail.contains("outcome=ok"))
            assertFalse("no food text in the log", row.detail.contains("eggs"))
            val db = String(Files.readAllBytes(store.dbPath), Charsets.ISO_8859_1) +
                runCatching { String(Files.readAllBytes(java.nio.file.Paths.get(store.dbPath.toString() + "-wal")), Charsets.ISO_8859_1) }.getOrDefault("")
            assertFalse(db.contains("two eggs on toast"))
            assertEquals(0, store.foodCount())
            assertEquals(HttpStatusCode.OK, postJson("/api/v1/food/estimate-text", body, dev.deviceToken).status)
        }
    }

    @Test fun clearErrors() {
        withApi(providerFactory = Models()) {
            val dev = pairedDevice()
            assertEquals(HttpStatusCode.Unauthorized, postJson("/v1/food/estimate-text", body, null).status)
            val none = postJson("/v1/food/estimate-text", body, dev.deviceToken)
            assertEquals(HttpStatusCode.Conflict, none.status)
            assertEquals("""{"error":"no_model"}""", none.bodyAsText())
            configure()
            val empty = postJson("/v1/food/estimate-text", testJson.encodeToString(FoodEstimateTextRequest("  \u0007 ")), dev.deviceToken)
            assertEquals(HttpStatusCode.BadRequest, empty.status)
            assertEquals("""{"error":"bad_description"}""", empty.bodyAsText())
            val huge = postJson("/v1/food/estimate-text", testJson.encodeToString(FoodEstimateTextRequest("x".repeat(20_000))), dev.deviceToken)
            assertEquals(HttpStatusCode.PayloadTooLarge, huge.status)
        }
        withApi(providerFactory = Models { throw ProviderException("provider timed out", ProviderException.Kind.TIMEOUT) }) {
            configure()
            val r = postJson("/v1/food/estimate-text", body, pairedDevice().deviceToken)
            assertEquals(HttpStatusCode.GatewayTimeout, r.status)
        }
        withApi(providerFactory = Models { ModelReply.Text("Sounds tasty!") }) {
            configure()
            val r = postJson("/v1/food/estimate-text", body, pairedDevice().deviceToken)
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertEquals("""{"error":"bad_estimate"}""", r.bodyAsText())
        }
    }

    @Test fun sharesThePhotoRateLimit() = withApi(limits = Limits(foodEstimatesPerMinute = 2), providerFactory = Models()) {
        configure()
        val dev = pairedDevice()
        val photo = testJson.encodeToString(FoodEstimateRequest(FoodEstimatorTest.JPEG))
        assertEquals(HttpStatusCode.OK, postJson("/v1/food/estimate", photo, dev.deviceToken).status)
        assertEquals(HttpStatusCode.OK, postJson("/v1/food/estimate-text", body, dev.deviceToken).status)
        assertEquals(HttpStatusCode.TooManyRequests, postJson("/v1/food/estimate-text", body, dev.deviceToken).status)
        // Another phone has its own allowance.
        assertEquals(HttpStatusCode.OK, postJson("/v1/food/estimate-text", body, pairedDevice("Pixel 8").deviceToken).status)
    }
}
