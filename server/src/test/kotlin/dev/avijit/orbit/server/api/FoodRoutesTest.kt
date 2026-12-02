package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbit.server.agent.ProviderFactory
import dev.avijit.orbit.server.agent.ProviderKind
import dev.avijit.orbit.server.agent.ScriptedProvider
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbit.server.food.FoodEstimatorTest
import dev.avijit.orbit.server.food.NutrientLookup
import dev.avijit.orbit.server.food.NutrientMatch
import dev.avijit.orbit.server.Limits
import dev.avijit.orbithealth.sync.FoodEstimateRequest
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodLookupRequest
import dev.avijit.orbithealth.sync.FoodLookupResponse
import dev.avijit.orbithealth.sync.Per100gDto
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class FoodRoutesTest {
    private val body = testJson.encodeToString(FoodEstimateRequest(FoodEstimatorTest.JPEG, "Sam: chicken curry", "DINNER"))

    /** Answers food estimates with the scripted JSON and remembers which model each provider was built for. */
    private class Vision(private val behaviour: suspend () -> ModelReply = { ModelReply.Text(ScriptedProvider.FOOD_ESTIMATE) }) : ProviderFactory {
        val models = mutableListOf<String>()
        override fun create(config: dev.avijit.orbit.server.agent.ProviderConfig): ModelProvider {
            models += config.model
            return object : ModelProvider {
                override val model = config.model
                override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply = behaviour()
            }
        }
    }

    private suspend fun ApiEnv.configure() {
        deps.agentSettings.save(ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "google/gemini-3.5-flash", "sk-or-test")
    }

    @Test fun estimateUsesTheVisionModelAndStoresNothing() {
        val vision = Vision()
        withApi(providerFactory = vision) {
            configure()
            deps.agentSettings.saveVision("google/gemini-3.1-flash-lite", zdr = true)
            val dev = pairedDevice()
            val r = postJson("/v1/food/estimate", body, dev.deviceToken)
            assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
            val est = testJson.decodeFromString<FoodEstimateResponse>(r.bodyAsText())
            assertEquals(652.0, est.totals.kcal, 1.0)
            assertFalse(est.lookupAvailable)
            assertEquals(listOf("google/gemini-3.1-flash-lite"), vision.models)
            val row = store.accessLog(1).single()
            assertEquals("food_estimate", row.action)
            assertTrue(row.detail, row.detail.contains("outcome=ok"))
            assertFalse("no food text in the log", row.detail.contains("curry"))
            // Nothing from the request reaches the database.
            val db = String(Files.readAllBytes(store.dbPath), Charsets.ISO_8859_1) +
                runCatching { String(Files.readAllBytes(java.nio.file.Paths.get(store.dbPath.toString() + "-wal")), Charsets.ISO_8859_1) }.getOrDefault("")
            assertFalse(db.contains(FoodEstimatorTest.JPEG))
            assertFalse(db.contains("Sam: chicken curry"))
            assertEquals(0, store.foodCount())
            // The /api alias answers too.
            assertEquals(HttpStatusCode.OK, postJson("/api/v1/food/estimate", body, dev.deviceToken).status)
        }
    }

    @Test fun clearErrors() {
        withApi(providerFactory = Vision()) {
            val dev = pairedDevice()
            val none = postJson("/v1/food/estimate", body, dev.deviceToken)
            assertEquals(HttpStatusCode.Conflict, none.status)
            assertEquals("""{"error":"no_model"}""", none.bodyAsText())
            configure()
            val bad = postJson("/v1/food/estimate", testJson.encodeToString(FoodEstimateRequest("aGVsbG8=")), dev.deviceToken)
            assertEquals(HttpStatusCode.BadRequest, bad.status)
            assertEquals("""{"error":"bad_image"}""", bad.bodyAsText())
            assertEquals(HttpStatusCode.Unauthorized, postJson("/v1/food/estimate", body, null).status)
        }
        withApi(providerFactory = Vision { throw ProviderException.http(400, """{"error":{"message":"This model does not support image input"}}""", hadImage = true) }) {
            configure()
            val r = postJson("/v1/food/estimate", body, pairedDevice().deviceToken)
            assertEquals(HttpStatusCode.UnprocessableEntity, r.status)
            assertEquals("""{"error":"no_vision"}""", r.bodyAsText())
        }
        withApi(providerFactory = Vision { throw ProviderException("provider timed out", ProviderException.Kind.TIMEOUT) }) {
            configure()
            val r = postJson("/v1/food/estimate", body, pairedDevice().deviceToken)
            assertEquals(HttpStatusCode.GatewayTimeout, r.status)
            assertEquals("""{"error":"model_timeout"}""", r.bodyAsText())
        }
        withApi(limits = Limits(estimateTimeoutMs = 200), providerFactory = Vision { kotlinx.coroutines.delay(30_000); ModelReply.Text("{}") }) {
            configure()
            assertEquals(HttpStatusCode.GatewayTimeout, postJson("/v1/food/estimate", body, pairedDevice().deviceToken).status)
        }
        withApi(providerFactory = Vision { ModelReply.Text("Looks tasty!") }) {
            configure()
            val r = postJson("/v1/food/estimate", body, pairedDevice().deviceToken)
            assertEquals(HttpStatusCode.BadGateway, r.status)
            assertEquals("""{"error":"bad_estimate"}""", r.bodyAsText())
        }
    }

    @Test fun estimatesAreRateLimitedPerPhone() = withApi(limits = Limits(foodEstimatesPerMinute = 2), providerFactory = Vision()) {
        configure()
        val dev = pairedDevice()
        repeat(2) { assertEquals(HttpStatusCode.OK, postJson("/v1/food/estimate", body, dev.deviceToken).status) }
        assertEquals(HttpStatusCode.TooManyRequests, postJson("/v1/food/estimate", body, dev.deviceToken).status)
    }

    @Test fun lookupNeedsUsdaAndReturnsPer100g() {
        withApi { 
            val r = postJson("/v1/food/lookup", testJson.encodeToString(FoodLookupRequest("brown rice")), pairedDevice().deviceToken)
            assertEquals(HttpStatusCode.Conflict, r.status)
            assertEquals("""{"error":"no_lookup"}""", r.bodyAsText())
        }
        val usda = NutrientLookup { q -> if ("rice" in q) NutrientMatch("Rice, brown, cooked", Per100gDto(123.0, 2.7, 25.6, 1.0)) else null }
        withApi(nutrientLookup = usda) {
            val dev = pairedDevice()
            val hit = testJson.decodeFromString<FoodLookupResponse>(postJson("/api/v1/food/lookup", testJson.encodeToString(FoodLookupRequest("brown rice")), dev.deviceToken).bodyAsText())
            assertTrue(hit.found); assertEquals(123.0, hit.per100g!!.kcal, 0.0)
            val miss = testJson.decodeFromString<FoodLookupResponse>(postJson("/v1/food/lookup", testJson.encodeToString(FoodLookupRequest("mystery stew")), dev.deviceToken).bodyAsText())
            assertFalse(miss.found)
        }
    }

    @Test fun aFailureWithZeroDataRetentionOnNamesTheSwitch() = withApi(providerFactory = Vision { throw ProviderException("HTTP 404 from provider") }) {
        configure() // a first provider on OpenRouter: zero data retention starts on
        val dev = pairedDevice()
        val r = postJson("/v1/food/estimate", body, dev.deviceToken)
        assertEquals(HttpStatusCode.BadGateway, r.status)
        assertTrue(r.bodyAsText(), r.bodyAsText().contains("Zero data retention"))
        val ask = postJson("/v1/agent/ask", """{"question":"How did I sleep?"}""", dev.deviceToken)
        assertTrue(ask.bodyAsText(), ask.bodyAsText().contains("\"error\":\"model_error\"") && ask.bodyAsText().contains("Zero data retention"))
        deps.agentSettings.saveVision(null, zdr = false)
        assertEquals("""{"error":"model_error"}""", postJson("/v1/food/estimate", body, dev.deviceToken).bodyAsText())
    }
}
