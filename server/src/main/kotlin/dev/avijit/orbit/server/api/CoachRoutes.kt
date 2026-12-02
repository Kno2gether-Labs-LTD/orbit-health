package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.DeviceRow
import dev.avijit.orbit.server.ServerDeps
import dev.avijit.orbit.server.Store
import dev.avijit.orbit.server.coach.CoachBrain
import dev.avijit.orbit.server.coach.CoachError
import dev.avijit.orbithealth.sync.CoachProgramRequest
import dev.avijit.orbithealth.sync.CoachReviewRequest
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.MemoryFactUpsert
import dev.avijit.orbithealth.sync.MemoryFactsResponse
import dev.avijit.orbithealth.sync.ProposalAck
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.ProposalsResponse
import dev.avijit.orbithealth.sync.Scope
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * The coach brain (0.9), device-authenticated. Training endpoints need the `training` scope and memory ones
 * `coach_memory`; without it the answer is 403 `scope_denied`. Nothing here changes the user's plan: the phone owns it.
 *
 * - `POST /v1/coach/program` [CoachProgramRequest] → [dev.avijit.orbithealth.sync.ProgramDraftDto]. With a model: a
 *   structured draft limited to the eligible ids, validated (see [dev.avijit.orbit.server.coach.ProgramRules]); without
 *   one, or when it fails, times out or answers nonsense: the deterministic fallback. 422 `empty_program` (with a
 *   `hint` for the user) when nothing valid is left, `no_eligible_exercises` when the context lists none.
 * - `POST /v1/coach/review` [CoachReviewRequest] → [dev.avijit.orbithealth.sync.CoachReviewResponse]: new PENDING proposals.
 * - `GET /v1/coach/proposals?since=seq` → [ProposalsResponse] (cursor and hasMore; REMEMBER_FACT ones only for
 *   coach_memory devices). `POST /v1/coach/proposals/{id}/ack` [ProposalAck] → the [ProposalDto]: PENDING → APPLIED or
 *   DECLINED, APPLIED → UNDONE; repeating the current status is 200 and changes nothing; any other move 409
 *   `bad_transition`; 404 `unknown_proposal` (also for one this device may not see), 400 `bad_status`.
 * - `GET /v1/coach/memory?since=seq` → [MemoryFactsResponse] (tombstones included, cursor and hasMore);
 *   `POST /v1/coach/memory` [MemoryFactUpsert] → the stored [MemoryFactDto] (400 `bad_text`, 409 `forgotten`,
 *   409 `memory_full` past [Ingest.MAX_FACTS_PER_DEVICE] active facts from this phone); `DELETE /v1/coach/memory/{uid}`
 *   forgets one and answers 200 with its tombstone, also when it was already forgotten or never existed (idempotent;
 *   the tombstone then blocks a late re-send); `DELETE /v1/coach/memory` forgets all (204).
 *
 * Programme and review calls share a per-device limit ([dev.avijit.orbit.server.Limits.coachCallsPerMinute]); memory
 * edits, proposal reads and acks another ([dev.avijit.orbit.server.Limits.coachWritesPerMinute]); both 429. Calls leave
 * an access-log row with the outcome (never fact text or health values).
 */
fun Route.coachRoutes(deps: ServerDeps, limiter: RateLimiter) {
    val brain = CoachBrain(deps.store, deps.clock)
    val writes = RateLimiter(deps.limits.coachWritesPerMinute, 60_000, deps.clock)
    fun ApplicationCall.throttle(d: DeviceRow) { if (!writes.tryAcquire(d.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited") }

    post("/v1/coach/program") {
        val device = call.requireScope(Scope.TRAINING)
        if (!limiter.tryAcquire(device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
        val req = call.receiveLimited(CoachProgramRequest.serializer(), deps.limits.maxCoachBytes)
        val zone = deps.userZone(req.zone)
        val memory = memoryFor(deps, device)
        var detail = "outcome=error"
        try {
            val provider = deps.agentSettings.load()?.let(deps.providerFactory::create)
            val draft = try {
                withTimeoutOrNull(deps.limits.coachTimeoutMs) { brain.program(provider, req, zone, memory) } ?: brain.program(null, req, zone, memory)
            } catch (e: CoachError) {
                detail = "outcome=${e.code}"
                throw ApiError(HttpStatusCode.UnprocessableEntity, e.code, e.message)
            }
            detail = "outcome=ok source=${draft.source} model=${draft.model ?: "-"} dropped=${draft.dropped}"
            call.respond(draft)
        } finally {
            deps.accessLog.record(device.name, "coach_program", detail, 0)
        }
    }

    post("/v1/coach/review") {
        val device = call.requireScope(Scope.TRAINING)
        if (!limiter.tryAcquire(device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
        val req = call.receiveLimited(CoachReviewRequest.serializer(), deps.limits.maxCoachBytes)
        val zone = deps.userZone(req.zone)
        val memory = memoryFor(deps, device)
        var detail = "outcome=error"
        try {
            val provider = deps.agentSettings.load()?.let(deps.providerFactory::create)
            val remembers = Scope.COACH_MEMORY.wire in device.scopes
            val r = withTimeoutOrNull(deps.limits.coachTimeoutMs) { brain.review(provider, req, device.id, memory, zone, remembers) }
                ?: brain.review(null, req, device.id, memory, zone, remembers)
            detail = "outcome=ok source=${r.source} proposals=${r.proposals.size}"
            call.respond(r)
        } finally {
            deps.accessLog.record(device.name, "coach_review", detail, 0)
        }
    }

    get("/v1/coach/proposals") {
        val device = call.requireScope(Scope.TRAINING)
        call.throttle(device)
        val since = call.since()
        val now = deps.clock.millis()
        val rows = deps.store.proposals(since, PAGE + 1, hiddenKinds(device))
        val page = rows.take(PAGE)
        call.respond(ProposalsResponse(page, now, page.lastOrNull()?.seq ?: since, rows.size > PAGE))
    }

    post("/v1/coach/proposals/{id}/ack") {
        val device = call.requireScope(Scope.TRAINING)
        call.throttle(device)
        val id = call.parameters["id"].orEmpty().take(80)
        val req = call.receiveLimited(ProposalAck.serializer(), 1024)
        if (req.status !in ProposalDto.ACK_STATUSES) throw ApiError(HttpStatusCode.BadRequest, "bad_status")
        val current = deps.store.proposal(id)?.takeIf { it.kind !in hiddenKinds(device) } ?: throw ApiError(HttpStatusCode.NotFound, "unknown_proposal")
        when (deps.store.ackProposal(current.id, req.status, deps.clock.millis())) {
            Store.Ack.CHANGED -> deps.accessLog.record(device.name, "coach_proposal_ack", "status=${req.status}", 1)
            Store.Ack.UNCHANGED -> Unit
            Store.Ack.CONFLICT -> throw ApiError(HttpStatusCode.Conflict, "bad_transition")
            Store.Ack.UNKNOWN -> throw ApiError(HttpStatusCode.NotFound, "unknown_proposal")
        }
        call.respond(deps.store.proposal(id)!!)
    }

    get("/v1/coach/memory") {
        val device = call.requireScope(Scope.COACH_MEMORY)
        call.throttle(device)
        val since = call.since()
        val now = deps.clock.millis()
        val rows = deps.store.memoryFacts(since, PAGE + 1)
        val page = rows.take(PAGE)
        call.respond(MemoryFactsResponse(page, now, page.lastOrNull()?.seq ?: since, rows.size > PAGE))
    }

    post("/v1/coach/memory") {
        val device = call.requireScope(Scope.COACH_MEMORY)
        call.throttle(device)
        val req = call.receiveLimited(MemoryFactUpsert.serializer(), 4 * 1024)
        val text = Ingest.cleanFact(req.text) ?: throw ApiError(HttpStatusCode.BadRequest, "bad_text")
        val uid = req.uid?.takeIf { UID.matches(it) } ?: if (req.uid == null) "fact-" + UUID.randomUUID() else throw ApiError(HttpStatusCode.BadRequest, "bad_uid")
        val now = deps.clock.millis()
        val existing = deps.store.memoryFact(uid)
        if (existing?.forgotten == true) throw ApiError(HttpStatusCode.Conflict, "forgotten")
        if (existing == null && deps.store.activeMemoryCount(device.id) >= Ingest.MAX_FACTS_PER_DEVICE) throw ApiError(HttpStatusCode.Conflict, "memory_full")
        val fact = MemoryFactDto(
            uid, text, req.kind.takeIf { it in MemoryFactDto.KINDS } ?: MemoryFactDto.OTHER, MemoryFactDto.SOURCE_USER,
            createdAt = existing?.createdAt ?: now, updatedAt = maxOf(now, (existing?.updatedAt ?: 0) + 1),
        )
        if (!deps.store.upsertMemory(fact, device.id)) throw ApiError(HttpStatusCode.Conflict, "forgotten")
        deps.accessLog.record(device.name, if (existing == null) "coach_memory_add" else "coach_memory_edit", "", 1)
        call.respond(deps.store.memoryFact(uid) ?: fact)
    }

    delete("/v1/coach/memory/{uid}") {
        val device = call.requireScope(Scope.COACH_MEMORY)
        call.throttle(device)
        val uid = call.parameters["uid"].orEmpty().takeIf { UID.matches(it) } ?: throw ApiError(HttpStatusCode.BadRequest, "bad_uid")
        if (deps.store.forgetMemory(uid, deps.clock.millis(), device.id)) deps.accessLog.record(device.name, "coach_memory_forget", "", 1)
        call.respond(deps.store.memoryFact(uid)!!)
    }

    delete("/v1/coach/memory") {
        val device = call.requireScope(Scope.COACH_MEMORY)
        call.throttle(device)
        val n = deps.store.forgetAllMemory(deps.clock.millis())
        deps.accessLog.record(device.name, "coach_memory_forget_all", "", n)
        call.respond(HttpStatusCode.NoContent)
    }
}

private val UID = Regex("[A-Za-z0-9-]{8,64}")

/** Rows per page of `GET /v1/coach/proposals` and `/v1/coach/memory`. */
private const val PAGE = 200

/** Proposal kinds this device may not see: REMEMBER_FACT without coach_memory. */
private fun hiddenKinds(d: DeviceRow): Set<String> =
    if (Scope.COACH_MEMORY.wire in d.scopes) emptySet() else setOf(ProposalDto.REMEMBER_FACT)

/** The device, when it holds [scope]; otherwise 403 `scope_denied`. */
private fun ApplicationCall.requireScope(scope: Scope): DeviceRow {
    val d = device
    if (scope.wire !in d.scopes) throw ApiError(HttpStatusCode.Forbidden, "scope_denied")
    return d
}

/** `?since=` a change sequence (default 0); 400 `bad_since` otherwise. */
private fun ApplicationCall.since(): Long {
    val raw = request.queryParameters["since"] ?: return 0
    return raw.toLongOrNull()?.takeIf { it >= 0 } ?: throw ApiError(HttpStatusCode.BadRequest, "bad_since")
}

/** The remembered facts for prompts, only when this device shares coach memory. */
private fun memoryFor(deps: ServerDeps, device: DeviceRow): List<MemoryFactDto> =
    if (Scope.COACH_MEMORY.wire in device.scopes) deps.store.activeMemory(CoachBrain.MAX_MEMORY_IN_PROMPT) else emptyList()
