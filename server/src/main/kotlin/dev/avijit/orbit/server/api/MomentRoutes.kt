package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.ServerDeps
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbit.server.coach.MomentWriter
import dev.avijit.orbithealth.sync.MomentRequest
import dev.avijit.orbithealth.sync.MomentResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.avijit.orbit.server.api.Moment")

/**
 * `POST /v1/coach/moment` (also `/api/v1/coach/moment`), any paired device: [MomentRequest] → [MomentResponse], the
 * moment worded by the configured agent model ([MomentWriter]) in at most [MomentRequest.MAX_TEXT] characters.
 *
 * - 204 (no body) when no model is configured, the provider fails, the reply is unusable or the call takes over
 *   [dev.avijit.orbit.server.Limits.momentTimeoutMs]: the phone then uses its own template.
 * - 400 `bad_kind`, `bad_topic`, `bad_facts` (over [MomentRequest.MAX_FACTS], a blank key, a key over
 *   [MomentWriter.MAX_KEY] or a value over [MomentWriter.MAX_VALUE] characters).
 * - 429 `rate_limited` past [dev.avijit.orbit.server.Limits.momentsPerDay] per device.
 *
 * Nothing is stored except one access-log row with the kind (never the facts or the text).
 */
fun Route.momentRoutes(deps: ServerDeps, limiter: RateLimiter) {
    for (prefix in listOf("/v1", "/api/v1")) post("$prefix/coach/moment") { moment(deps, limiter) }
}

private suspend fun RoutingContext.moment(deps: ServerDeps, limiter: RateLimiter) {
    val device = call.device
    if (!limiter.tryAcquire(device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
    val req = call.receiveLimited(MomentRequest.serializer(), deps.limits.maxCoachBytes)
    MomentWriter.invalid(req)?.let { throw ApiError(HttpStatusCode.BadRequest, it) }
    try {
        val config = deps.agentSettings.load()
        val text = if (config == null) null else try {
            val provider = deps.providerFactory.create(config)
            withTimeoutOrNull(deps.limits.momentTimeoutMs) { MomentWriter.write(provider, req) }?.let { it to provider.model }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderException) {
            log.warn("Moment wording via {} failed: {}", config.kind.wire, e.message)
            null
        } catch (e: Exception) {
            log.warn("Moment wording via {} failed: {}", config.kind.wire, e::class.java.simpleName)
            null
        }
        if (text == null) call.respond(HttpStatusCode.NoContent) else call.respond(MomentResponse(text.first, text.second))
    } finally {
        deps.accessLog.record(device.name, "coach_moment", "kind=${req.kind}", 0)
    }
}
