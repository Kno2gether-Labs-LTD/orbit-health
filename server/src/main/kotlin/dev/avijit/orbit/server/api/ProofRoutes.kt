package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.ProofJudgementRow
import dev.avijit.orbit.server.ServerDeps
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbithealth.sync.ProofRequest
import dev.avijit.orbithealth.sync.ProofResponse
import dev.avijit.orbithealth.sync.Scope
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.avijit.orbit.server.api.Proof")

/**
 * `POST /v1/coach/proof` (also `/api/v1/coach/proof`), device token with the `nutrition` scope (else 403
 * `scope_denied`): multipart `photo` (JPEG ≤ [dev.avijit.orbit.server.Limits.maxProofPhotoBytes]) and `meta`
 * ([ProofRequest] JSON) → [ProofResponse].
 *
 * One call to the vision model ([dev.avijit.orbit.server.food.ProofJudge]). With no model configured, a provider
 * failure, an unreadable reply or past [dev.avijit.orbit.server.Limits.proofTimeoutMs], the answer is still 200 with
 * `judged=false, verdict=UNCLEAR`: the phone stores the proof as submitted, unjudged, which is never a miss.
 *
 * The photo is never stored or logged; only a `proof_judgements` row (device, time, kind, verdict, confidence, model)
 * and an access-log row with the outcome. Errors: 413 `payload_too_large`; 400 `bad_image` (missing or not a JPEG),
 * `bad_request` (missing or bad meta, unknown kind); 429 `rate_limited` past
 * [dev.avijit.orbit.server.Limits.proofsPerHour] per device.
 */
fun Route.proofRoutes(deps: ServerDeps, limiter: RateLimiter) {
    for (prefix in listOf("/v1", "/api/v1")) post("$prefix/coach/proof") { proof(deps, limiter) }
}

private suspend fun RoutingContext.proof(deps: ServerDeps, limiter: RateLimiter) {
    val device = call.device
    if (Scope.NUTRITION.wire !in device.scopes) throw ApiError(HttpStatusCode.Forbidden, "scope_denied")
    if (!limiter.tryAcquire(device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
    val maxPhoto = deps.limits.maxProofPhotoBytes
    call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let {
        if (it > maxPhoto + MAX_META_BYTES + MULTIPART_SLACK) throw ApiError(HttpStatusCode.PayloadTooLarge, "payload_too_large")
    }
    val (meta, photo) = readParts(maxPhoto)
    try {
        if (meta.kind != ProofRequest.MEAL && meta.kind != ProofRequest.PORTION) throw ApiError(HttpStatusCode.BadRequest, "bad_request")
        if (photo == null || !deps.proofJudge.isJpeg(photo, maxPhoto)) throw ApiError(HttpStatusCode.BadRequest, "bad_image")
        val config = deps.agentSettings.loadVision()
        var outcome = "error"
        val judged: ProofResponse? = if (config == null) {
            outcome = "no_model"; null
        } else try {
            val provider = deps.providerFactory.create(config)
            withTimeout(deps.limits.proofTimeoutMs) { deps.proofJudge.judge(provider, photo, meta) }
                .also { outcome = if (it == null) "bad_reply" else "ok" }
        } catch (e: TimeoutCancellationException) {
            outcome = "timeout"; null
        } catch (e: ProviderException) {
            log.warn("Proof judging via {} failed: {}", config.kind.wire, e.message)
            outcome = if (e.kind == ProviderException.Kind.TIMEOUT) "timeout" else if (e.kind == ProviderException.Kind.NO_VISION) "no_vision" else "model_error"
            null
        }
        val result = judged ?: ProofResponse(judged = false, verdict = ProofResponse.UNCLEAR, confidence = 0.0, note = UNJUDGED_NOTE)
        deps.store.insertProofJudgement(
            ProofJudgementRow(device.id, deps.clock.millis(), meta.kind, result.judged, result.verdict, result.confidence, result.model),
        )
        deps.accessLog.record(device.name, "coach_proof", "kind=${meta.kind} outcome=$outcome verdict=${result.verdict} model=${result.model ?: "-"}", 0)
        call.respond(result)
    } finally {
        photo?.fill(0)
    }
}

/**
 * The `meta` and `photo` parts. The body is read here, at most [maxPhoto] plus room for the meta part and the
 * multipart framing (413 past it), and parsed from memory ([SmallMultipart]); a photo over [maxPhoto] is 413 too.
 * The raw body is zeroed once parsed.
 */
private suspend fun RoutingContext.readParts(maxPhoto: Int): Pair<ProofRequest, ByteArray?> {
    val boundary = call.request.headers[HttpHeaders.ContentType]?.let(SmallMultipart::boundary) ?: throw ApiError(HttpStatusCode.BadRequest, "bad_request")
    val maxBody = maxPhoto + MAX_META_BYTES + MULTIPART_SLACK
    val body = call.receiveChannel().readRemaining(maxBody + 1L).readByteArray()
    try {
        if (body.size > maxBody) throw ApiError(HttpStatusCode.PayloadTooLarge, "payload_too_large")
        val parts = SmallMultipart.parse(body, boundary) ?: throw ApiError(HttpStatusCode.BadRequest, "bad_request")
        val photo = parts["photo"]
        val metaBytes = parts["meta"]
        try {
            if (photo != null && photo.size > maxPhoto) throw ApiError(HttpStatusCode.PayloadTooLarge, "payload_too_large")
            if (metaBytes == null) throw ApiError(HttpStatusCode.BadRequest, "bad_request")
            if (metaBytes.size > MAX_META_BYTES) throw ApiError(HttpStatusCode.PayloadTooLarge, "payload_too_large")
            return decodeMeta(metaBytes.toString(Charsets.UTF_8)) to photo
        } catch (e: ApiError) {
            photo?.fill(0)
            throw e
        }
    } finally {
        body.fill(0)
    }
}

private fun decodeMeta(text: String): ProofRequest = try {
    apiJson.decodeFromString(ProofRequest.serializer(), text)
} catch (e: SerializationException) {
    throw ApiError(HttpStatusCode.BadRequest, "bad_request")
} catch (e: IllegalArgumentException) {
    throw ApiError(HttpStatusCode.BadRequest, "bad_request")
}

private const val MAX_META_BYTES = 4 * 1024
/** Multipart boundaries and part headers. */
private const val MULTIPART_SLACK = 16 * 1024
private const val UNJUDGED_NOTE = "Saved — couldn't check it this time."
