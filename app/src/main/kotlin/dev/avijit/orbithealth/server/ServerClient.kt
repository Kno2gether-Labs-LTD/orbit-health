package dev.avijit.orbithealth.server

import dev.avijit.orbithealth.data.NetworkLogEntity
import dev.avijit.orbithealth.sync.AccessLogEntry
import dev.avijit.orbithealth.sync.AskRequest
import dev.avijit.orbithealth.sync.AskResponse
import dev.avijit.orbithealth.sync.FoodEstimateRequest
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodLookupRequest
import dev.avijit.orbithealth.sync.FoodLookupResponse
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.IngestResult
import dev.avijit.orbithealth.sync.PairRequest
import dev.avijit.orbithealth.sync.PairResponse
import dev.avijit.orbithealth.sync.PairingUri
import dev.avijit.orbithealth.sync.ScopesUpdate
import dev.avijit.orbithealth.sync.StateResponse
import dev.avijit.orbithealth.sync.TrustMode
import java.io.IOException
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** What the phone keeps about its paired server. Stored only encrypted ([ServerStore]); [toString] hides the token. */
@Serializable
data class PairedServer(
    val url: String,
    /** The pinned leaf's SHA-256 in [ServerTrustMode.PIN]; null (not stored) in [ServerTrustMode.PUBLIC_CA]. */
    val fingerprint: String?,
    val deviceToken: String,
    val deviceId: String,
    val serverName: String,
    /** Scope wire names the server grants this phone ("heart", "sleep", ...), as it last reported them. */
    val scopes: Set<String>,
    /**
     * Scopes the user chose on this phone. The phone never sends anything outside them, whatever the server echoes:
     * the effective set is [effectiveScopes].
     */
    val wantedScopes: Set<String> = scopes,
    /** Absent in records stored before public-CA pairing existed: those are pin-mode. */
    val trustMode: ServerTrustMode = ServerTrustMode.PIN,
    /**
     * The scopes the server said it understands (`/v1/state` `supportedScopes`), refreshed by each push; null until
     * the first. The 0.9 coach groups are offered only when listed here.
     */
    val supportedScopes: Set<String>? = null,
) {
    init {
        require(trustMode != ServerTrustMode.PIN || fingerprint != null) { "a pinned pairing needs a fingerprint" }
        require(trustMode != ServerTrustMode.PUBLIC_CA || fingerprint == null) { "a public-CA pairing keeps no fingerprint" }
    }

    /** What the phone may send and show: granted by the server AND chosen by the user. */
    val effectiveScopes: Set<String> get() = scopes intersect wantedScopes

    override fun toString() =
        "PairedServer(url=$url, trustMode=$trustMode, fingerprint=$fingerprint, deviceId=$deviceId, serverName=$serverName, scopes=$scopes, wanted=$wantedScopes)"
}

/** Records one row per server request (Data & privacy: "Sent to the internet"). Must not throw. */
fun interface NetworkRecorder {
    suspend fun record(entry: NetworkLogEntity)
}

/**
 * HTTP client for the paired Orbit Server. [http] must match [server]'s trust mode: pinned to its fingerprint
 * ([PinnedTls.client]) or, for [ServerTrustMode.PUBLIC_CA], bound to its host over the system trust store
 * ([PublicCaTls.client]).
 * Every request, successful or not, is written to [netLog] (host, purpose, bytes up/down, ok). Byte counts are the
 * HTTP headers and bodies as this client sees them; TLS and TCP overhead are not included. A request that never got
 * as far as writing its headers (refused connection, failed or mismatched TLS) counts 0 bytes up.
 */
class ServerClient(
    private val server: PairedServer,
    http: OkHttpClient,
    netLog: NetworkRecorder,
    clock: Clock = Clock.systemUTC(),
) {
    private val api = Http(server.url, server.fingerprint, http, netLog, clock)
    private val token = server.deviceToken

    suspend fun state(): StateResponse = api.call("state", "GET", "v1/state", token, null, StateResponse.serializer())

    suspend fun ingest(batch: IngestBatch): IngestResult =
        api.call("ingest", "POST", "v1/ingest", token, json.encodeToString(IngestBatch.serializer(), batch), IngestResult.serializer())

    /** The agent can take a while (several model calls): a longer timeout than other requests. */
    suspend fun ask(req: AskRequest): AskResponse =
        api.call("ask", "POST", "v1/agent/ask", token, json.encodeToString(AskRequest.serializer(), req), AskResponse.serializer(), ASK_TIMEOUT_S)

    /**
     * `POST /v1/coach/moment`: the server words a coach moment the phone decided on. Null on a 204 (no model, or the
     * server chose not to): the phone uses its template.
     */
    suspend fun moment(req: dev.avijit.orbithealth.sync.MomentRequest): dev.avijit.orbithealth.sync.MomentResponse? =
        api.call(
            "coach_moment", "POST", "v1/coach/moment", token, json.encodeToString(dev.avijit.orbithealth.sync.MomentRequest.serializer(), req),
            dev.avijit.orbithealth.sync.MomentResponse.serializer(), MOMENT_TIMEOUT_S, noContent = NO_MOMENT,
        ).takeIf { it !== NO_MOMENT }

    /** A meal photo (downscaled JPEG, no EXIF) for the server's vision model; nothing is stored on the server. */
    suspend fun estimateFood(req: FoodEstimateRequest): FoodEstimateResponse =
        api.call("food_estimate", "POST", "v1/food/estimate", token, json.encodeToString(FoodEstimateRequest.serializer(), req), FoodEstimateResponse.serializer(), ESTIMATE_TIMEOUT_S)

    /** A meal described in words; the same reply as a photo. [ServerOutdated] from a server before 0.3. */
    suspend fun estimateFoodText(req: dev.avijit.orbithealth.sync.FoodEstimateTextRequest): FoodEstimateResponse =
        api.call(
            "food_estimate_text", "POST", "v1/food/estimate-text", token,
            json.encodeToString(dev.avijit.orbithealth.sync.FoodEstimateTextRequest.serializer(), req), FoodEstimateResponse.serializer(), ESTIMATE_TIMEOUT_S,
        )

    /** Per-100 g values for a renamed or added food (USDA on the server). [NoLookup] when the server has none. */
    suspend fun lookupFood(name: String): FoodLookupResponse =
        api.call("food_lookup", "POST", "v1/food/lookup", token, json.encodeToString(FoodLookupRequest.serializer(), FoodLookupRequest(name)), FoodLookupResponse.serializer())

    suspend fun accessLog(limit: Int = 100): List<AccessLogEntry> =
        api.call("access_log", "GET", "v1/access-log?limit=${limit.coerceIn(1, 500)}", token, null, ListSerializer(AccessLogEntry.serializer()))

    /** Replaces this phone's scopes on the server; returns the scopes the server now grants. */
    suspend fun setScopes(scopes: Set<String>): Set<String> =
        api.call("scopes", "PATCH", "v1/devices/me/scopes", token, json.encodeToString(ScopesUpdate.serializer(), ScopesUpdate(scopes)), ScopesUpdate.serializer()).scopes

    /**
     * The content pack manifest (`GET /v1/content/manifest`), conditional on [etag]. 304 → [ManifestResult.NotModified];
     * 404 → [ManifestResult.NoContent] (no pack installed, or a server before content packs).
     */
    suspend fun contentManifest(etag: String?): dev.avijit.orbithealth.content.ManifestResult =
        api.stream("content_manifest", "v1/content/manifest", token, etag?.let { mapOf("If-None-Match" to it) }.orEmpty()) { r ->
            when (r.code) {
                304 -> dev.avijit.orbithealth.content.ManifestResult.NotModified
                404 -> dev.avijit.orbithealth.content.ManifestResult.NoContent
                in 200..299 -> dev.avijit.orbithealth.content.ManifestResult.Fresh(r.readCapped(), r.header("ETag"))
                else -> throw ServerHttpError(r.code, null)
            }
        }

    /**
     * Streams the pack file at manifest path [path] (`media/x.mp4`, fetched as `/v1/content/media/x.mp4`) into [out].
     * Unsafe paths are refused before any request. Throws [ServerHttpError] on a non-2xx answer and stops (throwing
     * [ServerHttpError] `too_large`) before writing more than [maxBytes].
     */
    suspend fun contentMedia(path: String, out: java.io.File, maxBytes: Long) {
        val rel = path.removePrefix("media/")
        val segments = rel.split('/')
        require(path.startsWith("media/") && segments.none { it.isEmpty() || it == "." || it == ".." || '\\' in it }) { "unsafe media path" }
        api.stream("content_media", "v1/content/media", token, emptyMap(), segments) { r ->
            if (r.code !in 200..299) throw ServerHttpError(r.code, null)
            val body = r.body ?: throw ServerHttpError(r.code, "empty")
            if (body.contentLength() > maxBytes) throw ServerHttpError(r.code, "too_large")
            withContext(Dispatchers.IO) {
                out.outputStream().use { o ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > maxBytes) throw ServerHttpError(r.code, "too_large")
                            o.write(buf, 0, n)
                        }
                    }
                }
            }
            out.length()
        }
    }

    // ---- 0.9 coach brain (training and coach_memory scopes) ----

    /** `POST /v1/coach/program`: a programme draft (validated on the server; the phone validates it again). */
    suspend fun coachProgram(req: dev.avijit.orbithealth.sync.CoachProgramRequest): dev.avijit.orbithealth.sync.ProgramDraftDto =
        api.call(
            "coach_program", "POST", "v1/coach/program", token, json.encodeToString(dev.avijit.orbithealth.sync.CoachProgramRequest.serializer(), req),
            dev.avijit.orbithealth.sync.ProgramDraftDto.serializer(), ASK_TIMEOUT_S,
        )

    /** `GET /v1/coach/proposals?since=` (server change sequence). */
    /** `POST /v1/coach/review`: the weekly review; new proposals come down with the next `coachProposals`. */
    suspend fun review(req: dev.avijit.orbithealth.sync.CoachReviewRequest): dev.avijit.orbithealth.sync.CoachReviewResponse =
        api.call(
            "coach_review", "POST", "v1/coach/review", token, json.encodeToString(dev.avijit.orbithealth.sync.CoachReviewRequest.serializer(), req),
            dev.avijit.orbithealth.sync.CoachReviewResponse.serializer(), ASK_TIMEOUT_S,
        )

    suspend fun coachProposals(since: Long): dev.avijit.orbithealth.sync.ProposalsResponse =
        api.call("coach_proposals", "GET", "v1/coach/proposals?since=${since.coerceAtLeast(0)}", token, null, dev.avijit.orbithealth.sync.ProposalsResponse.serializer())

    /** `POST /v1/coach/proposals/{id}/ack`. A 409 (`bad_transition`) or 404 is a [ServerHttpError] with that status. */
    suspend fun ackProposal(id: String, status: String): dev.avijit.orbithealth.sync.ProposalDto {
        require(Regex("[A-Za-z0-9_.:-]{1,80}").matches(id)) { "unsafe proposal id" }
        return api.call(
            "coach_ack", "POST", "v1/coach/proposals/$id/ack", token,
            json.encodeToString(dev.avijit.orbithealth.sync.ProposalAck.serializer(), dev.avijit.orbithealth.sync.ProposalAck(status)),
            dev.avijit.orbithealth.sync.ProposalDto.serializer(),
        )
    }

    /** `GET /v1/coach/memory?since=` (server change sequence; tombstones included). */
    suspend fun coachMemory(since: Long): dev.avijit.orbithealth.sync.MemoryFactsResponse =
        api.call("coach_memory", "GET", "v1/coach/memory?since=${since.coerceAtLeast(0)}", token, null, dev.avijit.orbithealth.sync.MemoryFactsResponse.serializer())

    /**
     * `POST /v1/coach/proof` (0.9 modes): a proof photo ([photo]: a downscaled JPEG, no EXIF, at most
     * [MAX_PROOF_BYTES]) as multipart `photo` plus `meta` ([req] as JSON). Judged and not kept on the server.
     * Throws like every call; the caller stores the proof unjudged on any failure.
     */
    suspend fun proof(photo: ByteArray, req: dev.avijit.orbithealth.sync.ProofRequest): dev.avijit.orbithealth.sync.ProofResponse {
        require(photo.isNotEmpty() && photo.size <= MAX_PROOF_BYTES) { "proof photo too large" }
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("meta", null, json.encodeToString(dev.avijit.orbithealth.sync.ProofRequest.serializer(), req).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addFormDataPart("photo", "proof.jpg", photo.toRequestBody("image/jpeg".toMediaType()))
            .build()
        return api.callWith("coach_proof", "POST", "v1/coach/proof", token, body, dev.avijit.orbithealth.sync.ProofResponse.serializer(), ESTIMATE_TIMEOUT_S)
    }

    /** Revokes this phone's device token on the server (`DELETE /v1/devices/me`). */
    suspend fun revoke() {
        api.call<Unit>("revoke", "DELETE", "v1/devices/me", token, null, null)
    }

    companion object {
        internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
        private const val ASK_TIMEOUT_S = 180L
        /** A moment is worth waiting for only briefly: the template is fine. */
        private const val MOMENT_TIMEOUT_S = 20L
        private val NO_MOMENT = dev.avijit.orbithealth.sync.MomentResponse("")
        private const val ESTIMATE_TIMEOUT_S = 120L
        const val MAX_PROOF_BYTES = 4 * 1024 * 1024

        /**
         * Redeems [link] for a device token over the link's trust mode. For a pin-mode link [http] must be pinned to
         * `link.fingerprint`; for a ca-mode link it must be [PublicCaTls.client] for `link.url` (any `fp` in a ca
         * link is ignored and not kept). Either way the token is only ever sent to the server the QR code named.
         */
        suspend fun pair(link: PairingUri, deviceName: String, http: OkHttpClient, netLog: NetworkRecorder, clock: Clock = Clock.systemUTC()): PairedServer {
            val (mode, pin) = when (link.mode) {
                TrustMode.PIN -> ServerTrustMode.PIN to requireNotNull(link.fingerprint) { "a pin-mode link needs a fingerprint" }
                TrustMode.CA -> ServerTrustMode.PUBLIC_CA to null
            }
            val api = Http(link.url, pin, http, netLog, clock)
            val body = json.encodeToString(PairRequest.serializer(), PairRequest(link.token, deviceName))
            val r = api.call("pair", "POST", "v1/pair", null, body, PairResponse.serializer())
            return PairedServer(link.url, pin, r.deviceToken, r.deviceId, r.serverName, r.scopes, trustMode = mode)
        }
    }
}

@Serializable private class ErrorBody(val error: String? = null, val hint: String? = null)

/** One server base URL: builds requests, runs them, maps failures to [ServerException]s and logs every call. */
private class Http(
    baseUrl: String,
    /** The pinned fingerprint, or null in public-CA mode (where a TLS failure is just [ServerUnreachable]). */
    private val pin: String?,
    private val http: OkHttpClient,
    private val netLog: NetworkRecorder,
    private val clock: Clock,
) {
    private val base: HttpUrl = baseUrl.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw InvalidPairingLink()

    suspend fun <T> call(
        purpose: String, method: String, path: String, token: String?, body: String?, out: KSerializer<T>?, timeoutS: Long? = null,
        noContent: T? = null,
    ): T = callWith(purpose, method, path, token, body?.toByteArray(Charsets.UTF_8)?.toRequestBody(JSON), out, timeoutS, noContent)

    /** [call] with any request body (a multipart upload); bytes up count its declared length. */
    suspend fun <T> callWith(
        purpose: String, method: String, path: String, token: String?, requestBody: okhttp3.RequestBody?, out: KSerializer<T>?, timeoutS: Long? = null,
        /** Returned for a 204 (no content) when given; otherwise a 204's empty body is a bad response. */
        noContent: T? = null,
    ): T {
        val url = base.newBuilder().addEncodedPathSegments(path.substringBefore('?')).apply {
            path.substringAfter('?', "").takeIf { it.isNotEmpty() }?.let { encodedQuery(it) }
        }.build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .method(method, requestBody)
            .build()
        // Notes whether any of the request was written: a connect or TLS failure (wrong pin) sends nothing.
        val sent = SentListener()
        val client = http.newBuilder().eventListener(sent)
            .apply { timeoutS?.let { readTimeout(it, TimeUnit.SECONDS).callTimeout(it, TimeUnit.SECONDS) } }
            .build()
        val up = request.headers.byteCount() + (requestBody?.contentLength()?.coerceAtLeast(0L) ?: 0L)
        var down = 0L
        var ok = false
        try {
            val (status, text, headerBytes) = try {
                client.newCall(request).await().use { r -> Triple(r.code, r.readCapped(), r.headers.byteCount()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerException) {
                throw e
            } catch (e: IOException) {
                throw pin?.let { PinnedTls.identityError(e, it) } ?: ServerUnreachable(e)
            }
            down = headerBytes + text.toByteArray(Charsets.UTF_8).size
            if (status !in 200..299) throw errorFor(purpose, status, text)
            if (status == 204 && noContent != null) { ok = true; return noContent }
            @Suppress("UNCHECKED_CAST")
            val result = if (out == null) Unit as T else try {
                ServerClient.json.decodeFromString(out, text)
            } catch (e: Exception) {
                throw ServerHttpError(status, "bad_response")
            }
            ok = true
            return result
        } finally {
            val entry = NetworkLogEntity(
                atMs = clock.millis(), host = base.host, purpose = purpose, bytesUp = if (sent.started) up else 0L, bytesDown = down, ok = ok,
            )
            try {
                withContext(kotlinx.coroutines.NonCancellable) { netLog.record(entry) }
            } catch (_: Exception) {
                // The log is best effort; it never turns a server answer into a failure.
            }
        }
    }

    /**
     * A GET whose response [handle] reads itself (any status; content endpoints need 304, 404 and binary bodies).
     * [extraSegments] are appended path-encoded. Logged like [call]; bytes down count the headers plus what was read
     * (a [Long] result counts as body bytes, a [String] result by its UTF-8 size).
     */
    suspend fun <T> stream(
        purpose: String, path: String, token: String, headers: Map<String, String>, extraSegments: List<String> = emptyList(),
        handle: suspend (Response) -> T,
    ): T {
        val url = base.newBuilder().addEncodedPathSegments(path).apply { extraSegments.forEach { addPathSegment(it) } }.build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()
        val sent = SentListener()
        val client = http.newBuilder().eventListener(sent).build()
        var down = 0L
        var ok = false
        try {
            val response = try {
                client.newCall(request).await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                throw pin?.let { PinnedTls.identityError(e, it) } ?: ServerUnreachable(e)
            }
            return response.use { r ->
                if (r.code == 401) throw ServerUnauthorized()
                down = r.headers.byteCount()
                val result = handle(r)
                down += when (result) {
                    is Long -> result
                    is String -> result.toByteArray(Charsets.UTF_8).size.toLong()
                    else -> 0L
                }
                ok = true
                result
            }
        } finally {
            val entry = NetworkLogEntity(
                atMs = clock.millis(), host = base.host, purpose = purpose,
                bytesUp = if (sent.started) request.headers.byteCount() else 0L, bytesDown = down, ok = ok,
            )
            try {
                withContext(kotlinx.coroutines.NonCancellable) { netLog.record(entry) }
            } catch (_: Exception) {
            }
        }
    }

    private fun errorFor(purpose: String, status: Int, text: String): ServerException {
        val body = try {
            ServerClient.json.decodeFromString(ErrorBody.serializer(), text)
        } catch (e: Exception) {
            null
        }
        val code = body?.error
        return when {
            status == 401 && purpose == "pair" -> PairingRejected()
            status == 401 -> ServerUnauthorized()
            status == 409 && code == "no_model" -> NoModel()
            status == 409 && code == "no_lookup" -> NoLookup()
            status == 422 && code == "no_vision" -> NoVision()
            status == 504 && code == "model_timeout" -> ModelTimeout()
            status == 400 && code == "unknown_scope" -> ScopeUnsupported()
            status == 502 && (code == "model_error" || code == "bad_estimate") -> ModelError(body?.hint?.take(300))
            status == 413 && purpose == "ask" -> AskTooLarge()
            status == 404 && purpose == "food_estimate_text" -> ServerOutdated()
            status == 429 -> RateLimited()
            else -> ServerHttpError(status, code)
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

private const val MAX_RESPONSE_BYTES = 4L * 1024 * 1024

/** Reads the body as UTF-8, refusing anything over [MAX_RESPONSE_BYTES] (no server answer is that large). */
private suspend fun Response.readCapped(): String = withContext(Dispatchers.IO) {
    val source = body?.source() ?: return@withContext ""
    if (source.request(MAX_RESPONSE_BYTES + 1)) throw ServerHttpError(code, "response_too_large")
    source.buffer.readUtf8()
}

/** Records whether the request's headers started going out on the connection. */
private class SentListener : EventListener() {
    @Volatile var started = false
        private set

    override fun requestHeadersStart(call: Call) {
        started = true
    }
}

/** Runs the call on OkHttp's dispatcher; cancelling the coroutine cancels the call. */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { response.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}
