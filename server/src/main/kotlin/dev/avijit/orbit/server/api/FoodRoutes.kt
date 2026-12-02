package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.ServerDeps
import dev.avijit.orbit.server.agent.ProviderException
import dev.avijit.orbit.server.food.EstimateError
import dev.avijit.orbithealth.sync.FoodEstimateRequest
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodEstimateTextRequest
import dev.avijit.orbithealth.sync.FoodLookupRequest
import dev.avijit.orbithealth.sync.FoodLookupResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.avijit.orbit.server.api.Food")

/**
 * Device-authenticated food endpoints (each also answers under `/api/v1/...`):
 *
 * - `POST /v1/food/estimate {imageBase64, hint?, meal?}` → [dev.avijit.orbithealth.sync.FoodEstimateResponse]: one call
 *   to the vision model (the agent's provider, with the vision model when one is set). The image is never stored and
 *   neither request nor reply bodies are logged. Errors: 409 `no_model`; 422 `no_vision` (the model refused the image);
 *   504 `model_timeout`; 502 `model_error` / `bad_estimate`; 400 `bad_image` (not a JPEG, or over ~1.5 MB); 413 for a
 *   body over [dev.avijit.orbit.server.Limits.maxEstimateBytes]; 429 `rate_limited`.
 * - `POST /v1/food/estimate-text {description, meal?}` → the same response, estimated from words alone ("two eggs on
 *   toast with butter and a latte") by the chat model, with the same validation, USDA lookups and totals. Shares the
 *   photo's per-phone rate limit. Errors as for a photo, plus 400 `bad_description` (empty after cleaning); the
 *   description is never stored or logged.
 * - `POST /v1/food/lookup {name}` → [FoodLookupResponse]: USDA FoodData Central per-100 g values for a renamed or added
 *   item. 409 `no_lookup` when `USDA_FDC_API_KEY` is not set.
 *
 * Each estimate leaves an access-log row with its outcome (no food names, no values).
 */
fun Route.foodRoutes(deps: ServerDeps, estimates: RateLimiter, lookups: RateLimiter) {
    for (prefix in listOf("/v1", "/api/v1")) {
        post("$prefix/food/estimate") { estimate(deps, estimates) }
        post("$prefix/food/estimate-text") { estimateText(deps, estimates) }
        post("$prefix/food/lookup") { lookup(deps, lookups) }
    }
}

private suspend fun RoutingContext.estimate(deps: ServerDeps, limiter: RateLimiter) {
    if (!limiter.tryAcquire(call.device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
    val req = call.receiveLimited(FoodEstimateRequest.serializer(), deps.limits.maxEstimateBytes)
    runEstimate(deps, "food_estimate", deps.agentSettings.loadVision()) { provider -> deps.foodEstimator.estimate(provider, req) }
}

private suspend fun RoutingContext.estimateText(deps: ServerDeps, limiter: RateLimiter) {
    if (!limiter.tryAcquire(call.device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
    val req = call.receiveLimited(FoodEstimateTextRequest.serializer(), MAX_TEXT_ESTIMATE_BYTES)
    // Checked before the model is set up, so an empty description is a 400 whatever the configuration.
    try { deps.foodEstimator.description(req.description) } catch (e: EstimateError) { throw ApiError(HttpStatusCode.BadRequest, e.code) }
    runEstimate(deps, "food_estimate_text", deps.agentSettings.load()) { provider -> deps.foodEstimator.estimateText(provider, req) }
}

/** A text body: the description is capped at 300 characters, so a few KB is plenty. */
private const val MAX_TEXT_ESTIMATE_BYTES = 8 * 1024

/** One model call for an estimate, its error mapping and its access-log row (outcome, model, item count; no content). */
private suspend fun RoutingContext.runEstimate(
    deps: ServerDeps,
    action: String,
    config: dev.avijit.orbit.server.agent.ProviderConfig?,
    block: suspend (dev.avijit.orbit.server.agent.ModelProvider) -> FoodEstimateResponse,
) {
    val device = call.device
    var outcome = "error"
    var model = "-"
    var items = 0
    try {
        if (config == null) {
            outcome = "no_model"
            throw ApiError(HttpStatusCode.Conflict, "no_model")
        }
        model = config.model
        val provider = deps.providerFactory.create(config)
        val result = try {
            withTimeout(deps.limits.estimateTimeoutMs) { block(provider) }
        } catch (e: TimeoutCancellationException) {
            outcome = "timeout"
            throw ApiError(HttpStatusCode.GatewayTimeout, "model_timeout")
        } catch (e: EstimateError) {
            outcome = e.code
            throw ApiError(if (e.code == "bad_image" || e.code == "bad_description") HttpStatusCode.BadRequest else HttpStatusCode.BadGateway, e.code)
        } catch (e: ProviderException) {
            log.warn("Food estimate via {} failed: {}", config.kind.wire, e.message)
            when (e.kind) {
                ProviderException.Kind.TIMEOUT -> { outcome = "timeout"; throw ApiError(HttpStatusCode.GatewayTimeout, "model_timeout") }
                ProviderException.Kind.NO_VISION -> { outcome = "no_vision"; throw ApiError(HttpStatusCode.UnprocessableEntity, "no_vision") }
                ProviderException.Kind.OTHER -> {
                    outcome = "model_error"
                    throw ApiError(HttpStatusCode.BadGateway, "model_error", dev.avijit.orbit.server.agent.AgentSettings.ZDR_HINT.takeIf { config.zdr })
                }
            }
        }
        items = result.items.size
        outcome = "ok"
        call.respond(result)
    } finally {
        deps.accessLog.record(device.name, action, "outcome=$outcome model=$model items=$items", 0)
    }
}

private suspend fun RoutingContext.lookup(deps: ServerDeps, limiter: RateLimiter) {
    if (!limiter.tryAcquire(call.device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
    val req = call.receiveLimited(FoodLookupRequest.serializer(), 4 * 1024)
    val name = req.name.filterNot { it.isISOControl() }.trim().take(100)
    if (name.isEmpty()) throw ApiError(HttpStatusCode.BadRequest, "bad_request")
    val lookup = deps.nutrientLookup ?: throw ApiError(HttpStatusCode.Conflict, "no_lookup")
    val m = lookup.lookup(name)
    call.respond(if (m == null) FoodLookupResponse(found = false) else FoodLookupResponse(true, m.description.take(120), m.per100g))
}
