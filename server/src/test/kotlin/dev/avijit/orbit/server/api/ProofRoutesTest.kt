package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.Limits
import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.OutputFormat
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbit.server.agent.ProviderFactory
import dev.avijit.orbit.server.agent.ProviderKind
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbithealth.sync.ProofRequest
import dev.avijit.orbithealth.sync.ProofResponse
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Paths

class ProofRoutesTest {
    private val original = setOf("heart", "sleep", "activity", "stress", "spo2", "profile")

    /** A tiny JPEG-shaped photo: the server checks the magic bytes and the size only. */
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + "SAMPROOFBYTES".toByteArray()

    /** Answers every proof with [behaviour]; records the messages and the format the judge sent. */
    private class Vision(private val behaviour: suspend () -> ModelReply) : ProviderFactory {
        val models = mutableListOf<String>()
        var sent: List<Msg> = emptyList()
        var format: OutputFormat? = null
        override fun create(config: dev.avijit.orbit.server.agent.ProviderConfig): ModelProvider {
            models += config.model
            val outer = this
            return object : ModelProvider {
                override val model = config.model
                override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply = behaviour()
                override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>, format: OutputFormat?): ModelReply {
                    outer.sent = messages; outer.format = format
                    return behaviour()
                }
            }
        }
    }

    private fun reply(text: String) = Vision { ModelReply.Text(text) }

    private suspend fun ApiEnv.configure(vision: String? = "google/gemini-3.1-flash-lite") {
        deps.agentSettings.save(ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "google/gemini-3.5-flash", "sk-or-test")
        deps.agentSettings.saveVision(vision, zdr = false)
    }

    private suspend fun ApiEnv.device(vararg extra: String): String {
        val dev = pairedDevice()
        store.updateDeviceScopes(dev.deviceId, original + extra)
        return dev.deviceToken
    }

    private suspend fun ApiEnv.proof(token: String?, meta: ProofRequest = ProofRequest(), photo: ByteArray? = jpeg, path: String = "/v1/coach/proof"): HttpResponse =
        client.submitFormWithBinaryData(path, formData {
            append("meta", testJson.encodeToString(meta), Headers.build { append(HttpHeaders.ContentType, "application/json") })
            if (photo != null) append("photo", photo, Headers.build {
                append(HttpHeaders.ContentType, "image/jpeg")
                append(HttpHeaders.ContentDisposition, "filename=\"proof.jpg\"")
            })
        }) { token?.let { header(HttpHeaders.Authorization, "Bearer $it") } }

    private fun ProofResponse(r: String) = testJson.decodeFromString<ProofResponse>(r)

    @Test fun withNoModelTheProofIsStoredUnjudged() = withApi(providerFactory = reply("{}")) {
        val token = device("nutrition")
        val r = proof(token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        val p = ProofResponse(r.bodyAsText())
        assertFalse(p.judged)
        assertEquals(ProofResponse.UNCLEAR, p.verdict)
        assertEquals(0.0, p.confidence, 0.0)
        val row = store.proofJudgements(0, Long.MAX_VALUE).single()
        assertFalse(row.judged)
        assertEquals("MEAL", row.kind)
        assertEquals("UNCLEAR", row.verdict)
        assertNull(row.model)
        assertTrue(store.accessLog(1).single().detail, store.accessLog(1).single().detail.contains("outcome=no_model"))
    }

    @Test fun eachVerdictFromTheModel() {
        val cases = listOf(
            """{"verdict":"food","confidence":0.92,"items":["rice","dal"],"grams":420,"reading_grams":null,"matches_plan":true,"note":"Looks like your plan."}""" to ProofResponse.FOOD,
            """{"verdict":"not_food","confidence":0.88,"items":[],"grams":null,"reading_grams":null,"matches_plan":null,"note":"That's a desk."}""" to ProofResponse.NOT_FOOD,
            """Here you go: {"verdict":"unclear","confidence":0.3,"items":[],"grams":null,"reading_grams":null,"matches_plan":null,"note":null}""" to ProofResponse.UNCLEAR,
        )
        for ((text, verdict) in cases) {
            val vision = reply(text)
            withApi(providerFactory = vision) {
                configure()
                val r = proof(device("nutrition"), ProofRequest(planMeal = "dal_rice"))
                assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
                val p = ProofResponse(r.bodyAsText())
                assertTrue(p.judged)
                assertEquals(verdict, p.verdict)
                assertEquals("google/gemini-3.1-flash-lite", p.model)
                assertEquals(listOf("google/gemini-3.1-flash-lite"), vision.models)
                assertEquals("coach_proof", vision.format?.name)
                assertEquals(1, (vision.sent.last() as Msg.User).images.size)
                val row = store.proofJudgements(0, Long.MAX_VALUE).single()
                assertTrue(row.judged)
                assertEquals(verdict, row.verdict)
                assertEquals(p.confidence, row.confidence, 1e-9)
                if (verdict == ProofResponse.FOOD) {
                    assertEquals(listOf("rice", "dal"), p.items)
                    assertEquals(420, p.grams)
                    assertEquals(true, p.matchesPlan)
                    assertEquals(0.92, p.confidence, 1e-9)
                }
                // Never the photo, the prompt or the note in the database or the log.
                val db = String(Files.readAllBytes(store.dbPath), Charsets.ISO_8859_1) +
                    runCatching { String(Files.readAllBytes(Paths.get(store.dbPath.toString() + "-wal")), Charsets.ISO_8859_1) }.getOrDefault("")
                assertFalse(db.contains("SAMPROOFBYTES"))
                assertFalse(db.contains("dal_rice"))
                assertFalse(store.accessLog(10).any { "rice" in it.detail })
            }
        }
    }

    @Test fun aPortionProofReadsTheScale() = withApi(providerFactory = reply(
        """{"verdict":"food","confidence":0.8,"items":["oats"],"grams":80,"reading_grams":82,"matches_plan":null,"note":null}""",
    )) {
        configure()
        val token = device("nutrition")
        val portion = ProofResponse(proof(token, ProofRequest(ProofRequest.PORTION, portionGrams = 80)).bodyAsText())
        assertEquals(82, portion.readingGrams)
        // A meal proof never reports a scale reading.
        val meal = ProofResponse(proof(token, ProofRequest(ProofRequest.MEAL)).bodyAsText())
        assertNull(meal.readingGrams)
    }

    @Test fun modelFailuresAndTimeoutsAreUnjudgedNotErrors() {
        val failures = listOf(
            Vision { throw ProviderException("HTTP 500 from provider") },
            Vision { throw ProviderException("provider timed out", ProviderException.Kind.TIMEOUT) },
            Vision { ModelReply.Text("Looks tasty!") },
            Vision { kotlinx.coroutines.delay(30_000); ModelReply.Text("{}") },
        )
        for (f in failures) withApi(limits = Limits(proofTimeoutMs = 200), providerFactory = f) {
            configure()
            val r = proof(device("nutrition"))
            assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
            val p = ProofResponse(r.bodyAsText())
            assertFalse(p.judged)
            assertEquals(ProofResponse.UNCLEAR, p.verdict)
            assertFalse(store.proofJudgements(0, Long.MAX_VALUE).single().judged)
        }
    }

    @Test fun oversizeIs413() = withApi(limits = Limits(maxProofPhotoBytes = 1_000), providerFactory = reply("{}")) {
        val token = device("nutrition")
        val big = jpeg + ByteArray(5_000)
        assertEquals(HttpStatusCode.PayloadTooLarge, proof(token, photo = big).status)
        assertEquals(0, store.proofJudgements(0, Long.MAX_VALUE).size)
    }

    @Test fun theDefaultLimitIsFourMegabytes() {
        assertEquals(4 * 1024 * 1024, Limits().maxProofPhotoBytes)
        assertEquals(30, Limits().proofsPerHour)
        assertEquals(20_000L, Limits().proofTimeoutMs)
    }

    @Test fun wrongScopeIs403AndNoTokenIs401() = withApi(providerFactory = reply("{}")) {
        val token = device("training")
        assertEquals(HttpStatusCode.Forbidden, proof(token).status)
        assertEquals("""{"error":"scope_denied"}""", proof(token).bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, proof(null).status)
    }

    @Test fun badPhotosAndMetaAre400() = withApi(providerFactory = reply("{}")) {
        val token = device("nutrition")
        assertEquals(HttpStatusCode.BadRequest, proof(token, photo = "not a jpeg at all".toByteArray()).status)
        assertEquals(HttpStatusCode.BadRequest, proof(token, photo = null).status)
        assertEquals(HttpStatusCode.BadRequest, proof(token, ProofRequest(kind = "SELFIE")).status)
    }

    @Test fun rateLimitedPerDevice() = withApi(limits = Limits(proofsPerHour = 2), providerFactory = reply("{}")) {
        val token = device("nutrition")
        repeat(2) { assertEquals(HttpStatusCode.OK, proof(token).status) }
        assertEquals(HttpStatusCode.TooManyRequests, proof(token).status)
        clock.advance(3_600_001)
        assertEquals(HttpStatusCode.OK, proof(token).status)
    }

    @Test fun theApiAliasAnswersToo() = withApi(providerFactory = reply("{}")) {
        assertEquals(HttpStatusCode.OK, proof(device("nutrition"), path = "/api/v1/coach/proof").status)
    }
}
