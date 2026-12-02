package dev.avijit.orbithealth.server

import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.data.MAX_WINS
import dev.avijit.orbithealth.data.SampleRepository
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.sync.BodySection
import dev.avijit.orbithealth.sync.BreathingSection
import dev.avijit.orbithealth.sync.CoachSection
import dev.avijit.orbithealth.sync.DeletionDto
import dev.avijit.orbithealth.sync.DeviceInfoDto
import dev.avijit.orbithealth.sync.FoodEntryDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.NutritionSection
import dev.avijit.orbithealth.sync.WaistDto
import dev.avijit.orbithealth.sync.WeighInDto
import dev.avijit.orbithealth.sync.SampleDto
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.sync.SegmentDto
import dev.avijit.orbithealth.sync.SleepDto
import dev.avijit.orbithealth.sync.scope
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicInteger

/** Keeps the latest push's outcome across restarts ("Last sync" on Agent & sync). */
interface SyncResultStore {
    suspend fun load(): ServerSyncResult?
    suspend fun save(result: ServerSyncResult?)
}

/** [SyncResultStore] in the app's settings (DataStore), as JSON. A result that no longer parses reads as none. */
class SettingsSyncResultStore(private val settings: dev.avijit.orbithealth.prefs.Settings) : SyncResultStore {
    override suspend fun load(): ServerSyncResult? = settings.serverSyncResult()?.let {
        try {
            ServerClient.json.decodeFromString(ServerSyncResult.serializer(), it)
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun save(result: ServerSyncResult?) =
        settings.setServerSyncResult(result?.let { ServerClient.json.encodeToString(ServerSyncResult.serializer(), it) }).let { }
}

/** Local data the server sync reads, oldest first. */
interface ServerSyncSource {
    suspend fun samplesAfter(metric: Metric, afterMs: Long, limit: Int): List<SampleDto>
    suspend fun sleepFrom(fromMs: Long, limit: Int): List<SleepDto>

    /** The newest local row id of [metric] (row ids follow insertion order); null with no rows, or untracked. */
    suspend fun maxRowId(metric: Metric): Long? = null

    /** (row id, sample) of [metric] with id in ([afterId], [upToId]] and time at or before [notAfterMs], by id. */
    suspend fun insertedLate(metric: Metric, afterId: Long, upToId: Long, notAfterMs: Long, limit: Int): List<Pair<Long, SampleDto>> =
        emptyList()

    // ---- protocol 2 (defaults: nothing to send) ----

    /** The newest weigh-in row id; null with none. */
    suspend fun weighInMaxRowId(): Long? = null
    /** The earliest time among weigh-ins stored after row [afterId] (the scale's late offline records). */
    suspend fun weighInEarliestAfterRow(afterId: Long): Long? = null
    /** Every weigh-in at or after [fromMs], oldest first, with the phone's estimates. */
    suspend fun weighInsFrom(fromMs: Long): List<WeighInDto> = emptyList()
    suspend fun waist(): WaistDto? = null
    suspend fun foodMaxRowId(): Long? = null
    suspend fun foodEarliestDayAfterRow(afterId: Long): LocalDate? = null
    /** Every food-log row from local day [from] on, by day then time. */
    suspend fun foodFrom(from: LocalDate): List<FoodEntryDto> = emptyList()
    /** Goals, streaks and the completions from [fromDay] on; null when untracked. */
    suspend fun coach(fromDay: LocalDate): CoachSection? = null
    suspend fun breathing(): BreathingSection? = null
    /** Deletions waiting for the server, oldest first. */
    suspend fun tombstones(limit: Int): List<Tombstone> = emptyList()
    /** Forgets tombstones the server acknowledged. */
    suspend fun clearTombstones(ids: List<Long>) {}
}

/**
 * The 0.9 coach platform's side of the push (training and coach_memory scopes): workouts, sets and the active
 * programme go up; proposals and memory come down by server sequence; proposal acks go up. Implemented by
 * [dev.avijit.orbithealth.coach.platform.RoomCoachPlatform].
 */
interface CoachSyncSource {
    suspend fun trainingChangedAfter(afterMs: Long, limit: Int): dev.avijit.orbithealth.coach.platform.TrainingChanges
    suspend fun activeProgramDto(): dev.avijit.orbithealth.sync.ProgramDto?
    suspend fun unpushedFacts(limit: Int): List<dev.avijit.orbithealth.sync.MemoryFactDto>
    suspend fun factsPushed(facts: List<dev.avijit.orbithealth.sync.MemoryFactDto>)
    suspend fun receiveProposals(remote: List<dev.avijit.orbithealth.sync.ProposalDto>)
    suspend fun receiveMemory(remote: List<dev.avijit.orbithealth.sync.MemoryFactDto>)
    suspend fun unackedProposals(limit: Int): List<Pair<String, String>>
    suspend fun proposalAcked(id: String, status: String)
    /** The server holds no memory (a reset or a new pairing): every fact the phone keeps goes up again. */
    suspend fun repushFacts() {}
    /** What the weekly review plans with (null: the server reviews from what it stores). */
    suspend fun reviewContext(): dev.avijit.orbithealth.sync.CoachContextDto? = null
}

/**
 * The behaviour record's side of the push (scope `insights`): events not yet on the server, oldest first, and marking
 * them sent. Implemented by [dev.avijit.orbithealth.coach.platform.RoomInsightLog].
 */
interface InsightSyncSource {
    suspend fun unsyncedInsights(limit: Int): List<dev.avijit.orbithealth.sync.InsightEventDto>
    suspend fun insightsSynced(uids: List<String>)
}

/** When the weekly coach review last ran (epoch ms), kept across restarts. */
interface ReviewTimes {
    suspend fun lastReviewMs(): Long?
    suspend fun reviewed(atMs: Long)

    class InMemory : ReviewTimes {
        @Volatile private var at: Long? = null
        override suspend fun lastReviewMs() = at
        override suspend fun reviewed(atMs: Long) { at = atMs }
    }
}

/** A deletion on the phone waiting to reach the server: [kind] a [dev.avijit.orbithealth.sync.DeletionDto] kind. */
data class Tombstone(val id: Long, val kind: String, val uid: String)

/** [ServerSyncSource] over the encrypted database; [lifestyle] adds the protocol-2 data. */
class RepositorySyncSource(private val repo: SampleRepository, private val lifestyle: LifestyleSync? = null) : ServerSyncSource {
    override suspend fun weighInMaxRowId() = lifestyle?.weighInMaxRowId()
    override suspend fun weighInEarliestAfterRow(afterId: Long) = lifestyle?.weighInEarliestAfterRow(afterId)
    override suspend fun weighInsFrom(fromMs: Long) = lifestyle?.weighInsFrom(fromMs).orEmpty()
    override suspend fun waist() = lifestyle?.waist()
    override suspend fun foodMaxRowId() = lifestyle?.foodMaxRowId()
    override suspend fun foodEarliestDayAfterRow(afterId: Long) = lifestyle?.foodEarliestDayAfterRow(afterId)
    override suspend fun foodFrom(from: LocalDate) = lifestyle?.foodFrom(from).orEmpty()
    override suspend fun coach(fromDay: LocalDate) = lifestyle?.coach(fromDay)
    override suspend fun breathing() = lifestyle?.breathing()
    override suspend fun tombstones(limit: Int) = lifestyle?.tombstones(limit).orEmpty()
    override suspend fun clearTombstones(ids: List<Long>) { lifestyle?.clearTombstones(ids) }

    override suspend fun samplesAfter(metric: Metric, afterMs: Long, limit: Int) =
        repo.samplesAfter(metric, afterMs, limit).map { SampleDto(it.metric.name, it.time.toEpochMilli(), it.value, it.source.name) }

    override suspend fun maxRowId(metric: Metric): Long? = repo.maxRowId(metric)

    override suspend fun insertedLate(metric: Metric, afterId: Long, upToId: Long, notAfterMs: Long, limit: Int) =
        repo.insertedLate(metric, afterId, upToId, notAfterMs, limit).map { (id, it) ->
            id to SampleDto(it.metric.name, it.time.toEpochMilli(), it.value, it.source.name)
        }

    override suspend fun sleepFrom(fromMs: Long, limit: Int) = repo.sleepFrom(fromMs, limit).map { s ->
        SleepDto(s.start.toEpochMilli(), s.end.toEpochMilli(), s.segments.map { SegmentDto(it.stage.name, it.start.toEpochMilli(), it.durationSec) })
    }
}

/**
 * Outcome of one push to the server. [needsRepair]: the server's identity changed or it revoked this phone, so
 * automatic syncs stop until the user pairs again. [kind] names the failure for the UI (see [kindOf]).
 */
@Serializable
data class ServerSyncResult(
    val atMs: Long,
    val ok: Boolean,
    val samplesSent: Int = 0,
    val samplesNew: Int = 0,
    val sleepSent: Int = 0,
    val sleepNew: Int = 0,
    /** Protocol 2: weigh-ins, food entries, completions and breathing nights sent. */
    val extrasSent: Int = 0,
    val error: String? = null,
    val needsRepair: Boolean = false,
    val kind: String? = null,
) {
    companion object {
        const val IDENTITY = "identity"
        const val UNAUTHORIZED = "unauthorized"
        const val UNREACHABLE = "unreachable"
        const val RATE_LIMITED = "rate_limited"
        const val OTHER = "other"

        fun kindOf(e: Throwable): String = when (e) {
            is ServerIdentityChanged -> IDENTITY
            is ServerUnauthorized -> UNAUTHORIZED
            is ServerUnreachable -> UNREACHABLE
            is RateLimited -> RATE_LIMITED
            else -> OTHER
        }
    }
}

/**
 * Pushes new local data to the paired server after each ring sync.
 *
 * One run: `GET /v1/state` (the server's newest timestamp per metric and newest sleep start) → for each metric the
 * phone's scopes allow, samples strictly newer than the server's watermark → sleep sessions starting at or after the
 * server's newest one (re-sent so a lengthened night or late segments arrive; the server extends, never duplicates)
 * → the ring's [deviceInfo] (profile scope) → `POST /v1/ingest` in chunks of at most [CHUNK_SAMPLES] samples /
 * [CHUNK_SLEEP] sessions. Activity metrics whose stored value only grows ([MAX_WINS]: the current 30-minute bucket,
 * the day's running total) are re-sent from [MAX_WINS_LOOKBACK_MS] before the watermark, since the server keeps the
 * larger value. Every batch carries the phone's IANA [zone].
 *
 * Late arrivals: a watermark is a time, but rows are not stored in time order. A Measure sheet reading is stored at
 * "now" while the ring's history up to now only lands at the next ring sync; a push in between moves the watermark past
 * that history. So each push also sends, per metric, the rows inserted since the previous successful push (row ids
 * above the stored [ServerStore.pushCursor], which follow insertion order) whose time is at or before the watermark.
 * The server dedups by (metric, time), so overlap is harmless. The cursor (the newest row id per metric when the push
 * began) is saved only when the whole push succeeded, and belongs to one pairing. [MAX_WINS] metrics keep their
 * look-back instead (their rows are raised in place, so a row id says nothing about a change).
 *
 * [afterRingSync] never blocks or fails the ring sync: it launches on [scope], skips while a push runs, during the
 * failure backoff (5 min doubling to 6 h) and once [ServerSyncResult.needsRepair]; exceptions are logged.
 *
 * Protocol 2, each only when its scope is in the effective set (which a protocol-1 server never grants):
 * - body: weigh-ins keyed by their uid. The first push of a pairing (no cursor) or to a server holding none sends every
 *   weigh-in additively (nothing is removed on the server). Later pushes re-send the last [EXTRAS_LOOKBACK_MS] (or from
 *   rows stored late, by row id) as replace windows clamped to [oldest local row sent, now]: never empty, never
 *   unbounded, and on the server they only ever touch this device's own rows.
 * - nutrition: the same by local day, from [EXTRAS_LOOKBACK_DAYS] back (or earlier for back-dated logs).
 * - deletions: tombstones (any age) go with the push for granted kinds and are cleared once the server answered.
 * - coach and breathing: small snapshots, re-sent only when they changed since the last successful push (a hash
 *   kept in the push cursor) or the server holds none.
 *
 * Each pairing is a generation ([reset]). A push still in flight from an earlier pairing finishes against the old
 * server, but its outcome is dropped (no backoff, no re-pair block, not shown), and it then starts the new pairing's
 * push, which it would otherwise have locked out. The latest outcome is kept in [results] across restarts.
 */
class ServerSync(
    private val store: ServerStore,
    private val client: (PairedServer) -> ServerClient,
    private val source: ServerSyncSource,
    private val deviceInfo: () -> DeviceInfoDto?,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val zone: () -> String = { ZoneId.systemDefault().id },
    private val log: (String) -> Unit = {},
    private val results: SyncResultStore? = null,
    /** The coach platform (0.9); null: training and memory are never sent or fetched. */
    private val coach: (() -> CoachSyncSource?)? = null,
    /** After each successful push (the content pack is refreshed then). Never throws into the sync. */
    private val onPushed: () -> Unit = {},
    /** When the weekly review last ran ([REVIEW_EVERY_MS] apart, training scope only). */
    private val reviewTimes: ReviewTimes = ReviewTimes.InMemory(),
    /** The behaviour record (0.9); null: never sent. */
    private val insights: (() -> InsightSyncSource?)? = null,
) {
    private val running = Mutex()
    private val _last = MutableStateFlow<ServerSyncResult?>(null)
    val lastResult: StateFlow<ServerSyncResult?> = _last.asStateFlow()

    @Volatile private var failures = 0
    @Volatile private var nextAttemptAtMs = 0L
    @Volatile private var blocked = false
    private val generation = AtomicInteger()
    /** Orders writes to [results]: a reset's clear always lands after any save from the generation it ended. */
    private val persistLock = Mutex()

    init {
        if (results != null) {
            scope.launch {
                try {
                    persistLock.withLock {
                        val gen = generation.get()
                        val loaded = results.load()
                        // Paired again while reading: the stored outcome belongs to the old pairing. A restored
                        // "needs re-pair" outcome keeps automatic pushes stopped, as it did before the restart.
                        if (loaded != null && gen == generation.get() && _last.compareAndSet(null, loaded)) {
                            blocked = loaded.needsRepair
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("could not read the last sync result: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /** Fire-and-forget push after the ring's batch is committed. Safe to call from anywhere; never throws. */
    fun afterRingSync() {
        if (blocked || clock.millis() < nextAttemptAtMs) return
        scope.launch {
            try {
                if (store.current() != null) syncNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("server sync crashed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Starts a new generation (a new pairing, or none): forgets backoff, the re-pair block and the last outcome. */
    suspend fun reset() {
        generation.incrementAndGet()
        failures = 0
        nextAttemptAtMs = 0
        blocked = false
        _last.value = null
        persist(null, generation.get())
    }

    /** One push now. Null if no server is paired or a push is already running. Never throws (except cancellation). */
    suspend fun syncNow(): ServerSyncResult? {
        if (!running.tryLock()) return null
        var stale = false
        try {
            val gen = generation.get()
            val server = store.current() ?: return null
            val result = try {
                push(server)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val repair = e is ServerIdentityChanged || e is ServerUnauthorized
                ServerSyncResult(
                    clock.millis(), ok = false, error = e.message ?: e.javaClass.simpleName, needsRepair = repair,
                    kind = ServerSyncResult.kindOf(e),
                )
            }
            if (gen != generation.get()) {
                stale = true // paired again (or unpaired) meanwhile: this outcome belongs to the old server
                log("dropped a push result from an earlier pairing")
                return null
            }
            record(result)
            persist(result, gen)
            if (result.ok) runCatching { onPushed() }
            return result
        } finally {
            running.unlock()
            if (stale) afterRingSync() // the new pairing's push was locked out by this one
        }
    }

    /** Saves [r] only while [gen] is still the current generation (checked under [persistLock]). */
    private suspend fun persist(r: ServerSyncResult?, gen: Int) {
        if (results == null) return
        try {
            persistLock.withLock { if (gen == generation.get()) results.save(r) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("could not save the last sync result: ${e.javaClass.simpleName}")
        }
    }

    private fun record(r: ServerSyncResult) {
        _last.value = r
        blocked = r.needsRepair
        if (r.ok) {
            failures = 0
            nextAttemptAtMs = 0
            log("server sync ok: ${r.samplesSent} samples, ${r.sleepSent} nights sent")
        } else {
            failures++
            val backoff = (BACKOFF_BASE_MS shl (failures - 1).coerceAtMost(10)).coerceAtMost(BACKOFF_MAX_MS)
            nextAttemptAtMs = clock.millis() + backoff
            log("server sync failed (${r.error}); next try in ${backoff / 60_000} min")
        }
    }

    private suspend fun push(server: PairedServer): ServerSyncResult {
        val api = client(server)
        // Always filtered by the user's own choice on this phone, never by the server's echo alone.
        val scopes = server.effectiveScopes.mapNotNull(Scope::fromWire).toSet()
        val state = api.state()
        try {
            store.setSupportedScopes(server.deviceId, state.supportedScopes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("could not record the server's scopes: ${e.javaClass.simpleName}")
        }
        val zoneId = zone()
        var device = deviceInfo()?.takeIf { Scope.PROFILE in scopes }
        var samplesSent = 0; var samplesNew = 0; var sleepSent = 0; var sleepNew = 0

        suspend fun send(samples: List<SampleDto>, sleep: List<SleepDto>) {
            val r = api.ingest(IngestBatch(samples, sleep, device, zoneId))
            device = null // once per push
            samplesSent += samples.size; samplesNew += r.samplesNew
            sleepSent += sleep.size; sleepNew += r.sleepNew
        }

        val known = store.pushCursor(server.deviceId)
        val covered = HashMap<String, Long>(known ?: emptyMap())
        val buf = ArrayList<SampleDto>(CHUNK_SAMPLES)
        for (metric in Metric.entries) {
            if (metric.scope() !in scopes) continue
            val watermark = state.lastEpochMsByMetric[metric.name]
            // Taken before reading: anything inserted later is newer than this push's cursor and goes next time.
            val top = if (metric in MAX_WINS) null else source.maxRowId(metric)
            var cursor = when {
                watermark == null -> 0L
                metric in MAX_WINS -> (watermark - MAX_WINS_LOOKBACK_MS - 1).coerceAtLeast(0L)
                else -> watermark
            }
            while (true) {
                val page = source.samplesAfter(metric, cursor, CHUNK_SAMPLES - buf.size)
                if (page.isEmpty()) break
                buf += page
                cursor = page.last().epochMs
                if (buf.size >= CHUNK_SAMPLES) {
                    send(buf.toList(), emptyList())
                    buf.clear()
                }
            }
            if (top == null) continue
            val from = known?.get(metric.name)
            // No server watermark: everything was just sent by time. No cursor (first push of this pairing, or before
            // this existed): the watermark alone, as before; the cursor starts at [top].
            if (watermark != null && from != null && from < top) {
                var after: Long = from
                while (true) {
                    val late = source.insertedLate(metric, after, top, watermark, CHUNK_SAMPLES - buf.size)
                    if (late.isEmpty()) break
                    late.mapTo(buf) { it.second }
                    after = late.last().first
                    if (buf.size >= CHUNK_SAMPLES) {
                        send(buf.toList(), emptyList())
                        buf.clear()
                    }
                }
            }
            covered[metric.name] = top
        }
        if (buf.isNotEmpty()) send(buf.toList(), emptyList())

        if (Scope.SLEEP in scopes) {
            var from = state.lastSleepStartMs ?: 0L
            while (true) {
                val page = source.sleepFrom(from, CHUNK_SLEEP)
                if (page.isEmpty()) break
                send(emptyList(), page)
                from = page.last().startMs + 1
            }
        }
        var extrasSent = 0
        suspend fun sendExtra(b: IngestBatch, items: Int) {
            api.ingest(b.copy(device = device, zone = zoneId))
            device = null
            extrasSent += items
        }
        val zoneObj = runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneId.systemDefault())
        val today = LocalDate.now(clock.withZone(zoneObj))
        val empty = IngestBatch(emptyList(), emptyList())

        if (Scope.BODY in scopes) {
            val top = source.weighInMaxRowId()
            val cursor = known?.get(BODY_KEY)
            val additive = state.lastWeighInMs == null || cursor == null
            val start = if (additive) 0L else minOf(
                clock.millis() - EXTRAS_LOOKBACK_MS, source.weighInEarliestAfterRow(cursor!!) ?: Long.MAX_VALUE,
            ).coerceAtLeast(0L)
            val rows = source.weighInsFrom(start)
            val waist = source.waist()
            val chunks = chunkByKey(rows, CHUNK_EXTRAS) { it.epochMs }
            if (chunks.isEmpty() && waist != null) {
                // Only the waist: an additive section that can remove nothing.
                val now = clock.millis()
                sendExtra(empty.copy(body = BodySection(now, now, emptyList(), waist, additive = true)), 0)
            }
            chunks.forEachIndexed { i, c ->
                val from = c.first().epochMs
                val to = if (i == chunks.lastIndex) maxOf(clock.millis(), c.last().epochMs) else chunks[i + 1].first().epochMs - 1
                sendExtra(empty.copy(body = BodySection(from, to, c, waist.takeIf { i == 0 }, additive)), c.size)
            }
            covered[BODY_KEY] = top ?: 0L
        }

        if (Scope.NUTRITION in scopes) {
            val top = source.foodMaxRowId()
            val cursor = known?.get(FOOD_KEY)
            val additive = state.lastFoodDate == null || cursor == null
            val start = if (additive) EPOCH_DAY else minOf(
                today.minusDays(EXTRAS_LOOKBACK_DAYS), source.foodEarliestDayAfterRow(cursor!!) ?: today,
            )
            val rows = source.foodFrom(start)
            val chunks = chunkByKey(rows, CHUNK_EXTRAS) { it.date }
            chunks.forEachIndexed { i, c ->
                val from = c.first().date
                val to = if (i == chunks.lastIndex) maxOf(today, LocalDate.parse(c.last().date)).toString()
                else LocalDate.parse(chunks[i + 1].first().date).minusDays(1).toString()
                sendExtra(empty.copy(nutrition = NutritionSection(from, to, c, additive)), c.size)
            }
            covered[FOOD_KEY] = top ?: 0L
        }

        // Deletions, whatever their age, for the kinds this pairing shares; cleared only after the server answered.
        val coachSource = coach?.invoke()
        if (coachSource != null) extrasSent += pushCoach(api, coachSource, scopes, state, known, covered, ::sendExtra)
        val kinds = buildSet {
            if (Scope.BODY in scopes) add(DeletionDto.WEIGH_IN)
            if (Scope.NUTRITION in scopes) add(DeletionDto.FOOD)
            if (Scope.TRAINING in scopes) { add(DeletionDto.WORKOUT_SESSION); add(DeletionDto.WORKOUT_SET) }
            if (Scope.COACH_MEMORY in scopes) add(DeletionDto.MEMORY_FACT)
        }
        if (kinds.isNotEmpty()) {
            val pending = source.tombstones(CHUNK_EXTRAS * 5).filter { it.kind in kinds }
            for (page in pending.chunked(CHUNK_EXTRAS)) {
                sendExtra(empty.copy(deletions = page.map { DeletionDto(it.kind, it.uid) }), 0)
                source.clearTombstones(page.map { it.id })
            }
        }

        // The behaviour record: only with INSIGHTS chosen and granted, and only once this server lists it (an older
        // server does not know the section).
        val insightSource = insights?.invoke()
        if (insightSource != null && Scope.INSIGHTS in scopes && Scope.INSIGHTS.wire in state.supportedScopes) {
            for (page in 0 until MAX_PAGES) {
                val events = insightSource.unsyncedInsights(dev.avijit.orbithealth.sync.InsightEventDto.MAX_PER_BATCH)
                if (events.isEmpty()) break
                sendExtra(empty.copy(insights = dev.avijit.orbithealth.sync.InsightsSection(events)), events.size)
                insightSource.insightsSynced(events.map { it.uid })
                if (events.size < dev.avijit.orbithealth.sync.InsightEventDto.MAX_PER_BATCH) break
            }
        }

        if (Scope.COACH in scopes) {
            val from = state.lastCompletionDate?.let { runCatching { LocalDate.parse(it).minusDays(1) }.getOrNull() } ?: EPOCH_DAY
            source.coach(from)?.let { c ->
                val hash = c.copy(updatedMs = 0).hashCode().toLong()
                if (hash != known?.get(COACH_HASH) || state.coachUpdatedMs == null) sendExtra(empty.copy(coach = c), c.completions.size)
                covered[COACH_HASH] = hash
            }
        }

        if (Scope.BREATHING in scopes) {
            source.breathing()?.let { b ->
                val hash = b.copy(computedMs = 0).hashCode().toLong()
                if (hash != known?.get(BREATHING_HASH) || state.breathingComputedMs == null) sendExtra(empty.copy(breathing = b), b.nights.size)
                covered[BREATHING_HASH] = hash
            }
        }

        if (device != null) send(emptyList(), emptyList()) // nothing new, but the battery / firmware may have changed
        if (covered != known) {
            try {
                store.setPushCursor(server.deviceId, covered)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("could not save the push cursor: ${e.javaClass.simpleName}") // the next push resends; harmless
            }
        }

        return ServerSyncResult(clock.millis(), ok = true, samplesSent, samplesNew, sleepSent, sleepNew, extrasSent)
    }

    /**
     * Training (scope `training`): workouts and sets changed since the cursor (from the start when the server holds
     * none), then the active programme when it changed; proposal acks, then new proposals since the stored server
     * sequence. Memory (scope `coach_memory`): facts added or edited here, then the server's changes since its
     * sequence. Returns the items sent. Cursors land in [covered] (saved only when the whole push succeeds).
     */
    private suspend fun pushCoach(
        api: ServerClient, coach: CoachSyncSource, scopes: Set<Scope>, state: dev.avijit.orbithealth.sync.StateResponse,
        known: Map<String, Long>?, covered: HashMap<String, Long>, sendExtra: suspend (IngestBatch, Int) -> Unit,
    ): Int {
        var sent = 0
        val empty = IngestBatch(emptyList(), emptyList())
        if (Scope.TRAINING in scopes) {
            var cursor = if (state.lastWorkoutMs == null) 0L else known?.get(TRAINING_KEY) ?: 0L
            while (true) {
                val c = coach.trainingChangedAfter(cursor, CHUNK_EXTRAS)
                if (c.sessions.isNotEmpty() || c.sets.isNotEmpty()) {
                    sendExtra(empty.copy(training = dev.avijit.orbithealth.sync.TrainingSection(c.sessions, c.sets)), c.sessions.size + c.sets.size)
                    sent += c.sessions.size + c.sets.size
                }
                val advanced = c.cursor > cursor
                cursor = maxOf(cursor, c.cursor)
                if (!c.more || !advanced) break
            }
            covered[TRAINING_KEY] = cursor
            coach.activeProgramDto()?.let { p ->
                val hash = p.hashCode().toLong()
                if (hash != known?.get(PROGRAM_HASH)) sendExtra(empty.copy(training = dev.avijit.orbithealth.sync.TrainingSection(program = p)), 1)
                covered[PROGRAM_HASH] = hash
            }
            suspend fun sendAcks() {
                for ((id, status) in coach.unackedProposals(CHUNK_ACKS)) {
                    try {
                        try {
                            api.ackProposal(id, status)
                        } catch (e: ServerHttpError) {
                            // Accepted then undone before a push: the server's copy is still PENDING, so it refuses
                            // PENDING -> UNDONE. Walk it through APPLIED first.
                            if (e.status != 409 || status != ProposalDto.UNDONE) throw e
                            api.ackProposal(id, ProposalDto.APPLIED)
                            api.ackProposal(id, ProposalDto.UNDONE)
                        }
                    } catch (e: ServerHttpError) {
                        // 409 bad_transition: the server's copy moved on (answered elsewhere); 404: it is gone. Either way done.
                        if (e.status != 409 && e.status != 404) throw e
                    } catch (e: IllegalArgumentException) {
                        // An id the client refuses to put in a path: nothing the server could match.
                    }
                    coach.proposalAcked(id, status)
                }
            }
            sendAcks()
            val reviewed = maybeReview(api, coach, scopes)
            var since = known?.get(PROPOSALS_SEQ) ?: 0L
            val serverSeq = state.proposalsSeq
            if (serverSeq != null && serverSeq < since) since = 0L // the server was reset: read everything again
            if (reviewed || serverSeq == null || serverSeq > since) {
                for (page in 0 until MAX_PAGES) {
                    val r = api.coachProposals(since)
                    coach.receiveProposals(r.proposals)
                    val next = maxOf(since, r.cursor)
                    val moved = next > since
                    since = next
                    if (!r.hasMore || !moved) break
                }
            }
            covered[PROPOSALS_SEQ] = since
            // Proposals just received may have applied on their own: tell the server now, not on the next push.
            sendAcks()
        }
        if (Scope.COACH_MEMORY in scopes) {
            // The server holds no memory: it reports memorySeq null (no rows; MAX(seq) of nothing) or 0. This branch
            // only runs with coach_memory granted, so null here means empty, not an older server.
            if (state.memorySeq == null || state.memorySeq == 0L) coach.repushFacts()
            val facts = coach.unpushedFacts(CHUNK_EXTRAS)
            if (facts.isNotEmpty()) {
                sendExtra(empty.copy(memory = dev.avijit.orbithealth.sync.MemorySection(facts)), facts.size)
                coach.factsPushed(facts)
                sent += facts.size
            }
            var since = known?.get(MEMORY_SEQ) ?: 0L
            val serverSeq = state.memorySeq
            if (serverSeq != null && serverSeq < since) since = 0L
            if (serverSeq == null || serverSeq > since) {
                for (page in 0 until MAX_PAGES) {
                    val r = api.coachMemory(since)
                    coach.receiveMemory(r.facts)
                    val next = maxOf(since, r.cursor)
                    val moved = next > since
                    since = next
                    if (!r.hasMore || !moved) break
                }
            }
            covered[MEMORY_SEQ] = since
        }
        return sent
    }

    /**
     * The weekly review: at most once every [REVIEW_EVERY_MS], training scope only, after the week's workouts went up.
     * Best effort: a failure waits for the next push. True when it ran (its proposals are then fetched at once).
     */
    private suspend fun maybeReview(api: ServerClient, coach: CoachSyncSource, scopes: Set<Scope>): Boolean {
        if (Scope.TRAINING !in scopes) return false
        val now = clock.millis()
        val last = reviewTimes.lastReviewMs()
        if (last != null && now - last in 0 until REVIEW_EVERY_MS) return false
        return try {
            val wire = scopes.map { it.wire }.toSet()
            val context = with(dev.avijit.orbithealth.coach.platform.CoachWire) { coach.reviewContext()?.withinScopes(wire) }
            api.review(dev.avijit.orbithealth.sync.CoachReviewRequest(context, zone()))
            reviewTimes.reviewed(now)
            log("weekly review ran")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("weekly review failed: ${e.javaClass.simpleName}")
            false
        }
    }

    companion object {
        const val REVIEW_EVERY_MS = 7 * 86_400_000L
        const val CHUNK_SAMPLES = 2_000
        const val CHUNK_SLEEP = 50
        const val MAX_WINS_LOOKBACK_MS = 24 * 3_600_000L
        const val CHUNK_EXTRAS = 2_000
        /** How far back weigh-ins and food are re-sent each push, so deletions on the phone reach the server. */
        const val EXTRAS_LOOKBACK_DAYS = 7L
        const val EXTRAS_LOOKBACK_MS = EXTRAS_LOOKBACK_DAYS * 24 * 3_600_000L
        // Push-cursor keys beside the metric names (row ids and content hashes; no health data).
        const val BODY_KEY = "~body"
        const val FOOD_KEY = "~food"
        const val COACH_HASH = "~coach#"
        const val BREATHING_HASH = "~breathing#"
        const val TRAINING_KEY = "~training"
        const val PROGRAM_HASH = "~program#"
        const val PROPOSALS_SEQ = "~proposals@"
        const val MEMORY_SEQ = "~memory@"
        private const val CHUNK_ACKS = 50
        /** Pages of proposals or memory read per push (200 each); the rest come next time. */
        private const val MAX_PAGES = 20
        private val EPOCH_DAY: LocalDate = LocalDate.of(1970, 1, 1)

        /** Splits [rows] (sorted by [key]) into chunks of at most about [max], never between two rows with the same key. */
        fun <T, K> chunkByKey(rows: List<T>, max: Int, key: (T) -> K): List<List<T>> {
            val out = ArrayList<List<T>>()
            var cur = ArrayList<T>()
            for ((i, r) in rows.withIndex()) {
                if (cur.size >= max && key(r) != key(rows[i - 1])) { out += cur; cur = ArrayList() }
                cur += r
            }
            if (cur.isNotEmpty()) out += cur
            return out
        }
        private const val BACKOFF_BASE_MS = 5 * 60_000L
        private const val BACKOFF_MAX_MS = 6 * 3_600_000L
    }
}
