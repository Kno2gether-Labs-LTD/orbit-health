package dev.avijit.orbithealth.healthconnect

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import dev.avijit.orbithealth.data.ExternalMetric
import dev.avijit.orbithealth.data.ExternalSampleDao
import dev.avijit.orbithealth.data.ExternalSampleEntity
import java.time.Clock
import java.time.Instant
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Data Orbit can read from Health Connect (0.9, opt-in per type, the read permission asked for when the switch goes
 * on). Read records become canonical samples (`external_samples`, source `hc:<package>`); Orbit's own records are
 * skipped, and the ring wins wherever it measured the same thing (Review Focus 5, [RingWins]).
 */
enum class HcReadType(val key: String, val label: String, val caption: String, val record: KClass<out Record>, val metric: ExternalMetric) {
    STEPS("steps", "Steps", "From your phone or watch, where the ring didn't count them", StepsRecord::class, ExternalMetric.STEPS),
    HEART_RATE("heart_rate", "Heart rate", "From a watch or strap, where the ring has no reading", HeartRateRecord::class, ExternalMetric.HEART_RATE),
    RESTING_HR("resting_hr", "Resting heart rate", "As your watch worked it out", RestingHeartRateRecord::class, ExternalMetric.RESTING_HR),
    SLEEP("sleep", "Sleep", "Nights another app recorded and the ring didn't", SleepSessionRecord::class, ExternalMetric.SLEEP_MIN),
    WEIGHT("weight", "Weight", "From another scale's app", WeightRecord::class, ExternalMetric.WEIGHT_KG),
    BODY_FAT("body_fat", "Body fat", "From another scale's app (an estimate)", BodyFatRecord::class, ExternalMetric.BODY_FAT_PCT),
    EXERCISE("exercise", "Workouts", "Sessions you recorded elsewhere", ExerciseSessionRecord::class, ExternalMetric.EXERCISE),
    ;

    /** The Health Connect read permission for this type (declared in the manifest). */
    val permission: String get() = HealthPermission.getReadPermission(record)

    companion object {
        fun fromKey(key: String): HcReadType? = entries.firstOrNull { it.key == key }
    }
}

/** One record read from Health Connect, in canonical form. [endMs]: for interval records. [pkg]: the app that wrote it. */
data class HcRead(val metric: ExternalMetric, val startMs: Long, val endMs: Long?, val value: Double, val pkg: String)

/** Health Connect records → [HcRead]s (pure; the gateway passes each record's data origin). */
object HcRecordMapper {
    fun map(record: Record, pkg: String): List<HcRead> = when (record) {
        is StepsRecord -> listOf(HcRead(ExternalMetric.STEPS, record.startTime.toEpochMilli(), record.endTime.toEpochMilli(), record.count.toDouble(), pkg))
        is HeartRateRecord -> record.samples.map { HcRead(ExternalMetric.HEART_RATE, it.time.toEpochMilli(), null, it.beatsPerMinute.toDouble(), pkg) }
        is RestingHeartRateRecord -> listOf(HcRead(ExternalMetric.RESTING_HR, record.time.toEpochMilli(), null, record.beatsPerMinute.toDouble(), pkg))
        is SleepSessionRecord -> {
            val asleep = record.stages.filter { it.stage != SleepSessionRecord.STAGE_TYPE_AWAKE && it.stage != SleepSessionRecord.STAGE_TYPE_OUT_OF_BED && it.stage != SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED }
            val minutes = if (asleep.isEmpty()) java.time.Duration.between(record.startTime, record.endTime).toMinutes()
            else asleep.sumOf { java.time.Duration.between(it.startTime, it.endTime).toMinutes() }
            listOf(HcRead(ExternalMetric.SLEEP_MIN, record.startTime.toEpochMilli(), record.endTime.toEpochMilli(), minutes.toDouble(), pkg))
        }
        is WeightRecord -> listOf(HcRead(ExternalMetric.WEIGHT_KG, record.time.toEpochMilli(), null, record.weight.inKilograms, pkg))
        is BodyFatRecord -> listOf(HcRead(ExternalMetric.BODY_FAT_PCT, record.time.toEpochMilli(), null, record.percentage.value, pkg))
        is ExerciseSessionRecord -> listOf(HcRead(ExternalMetric.EXERCISE, record.startTime.toEpochMilli(), record.endTime.toEpochMilli(), record.exerciseType.toDouble(), pkg))
        else -> emptyList()
    }.filter { it.value.isFinite() && it.value >= 0 && plausible(it) }

    private fun plausible(r: HcRead): Boolean = when (r.metric) {
        ExternalMetric.HEART_RATE, ExternalMetric.RESTING_HR -> r.value in 25.0..250.0
        ExternalMetric.WEIGHT_KG -> r.value in 2.0..300.0
        ExternalMetric.BODY_FAT_PCT -> r.value in 2.0..75.0
        ExternalMetric.STEPS -> r.value <= 100_000
        else -> true
    }
}

/**
 * The ring wins (Review Focus 5): a reading from another source is dropped when the ring measured the same metric
 * over any of the same minutes. The ring's own coverage: a heart-rate sample covers its minute, a step bucket its 30
 * minutes, a night its whole span. Comparison is by whole minutes: [start, end) rounded out to minute edges.
 */
object RingWins {
    const val MINUTE_MS = 60_000L
    const val STEP_BUCKET_MS = 30 * MINUTE_MS

    /** A span of ring coverage, [fromMs, toMs). */
    data class Span(val fromMs: Long, val toMs: Long)

    fun keep(candidates: List<HcRead>, ring: List<Span>): List<HcRead> {
        if (ring.isEmpty()) return candidates
        val spans = ring.map { Span(floorMinute(it.fromMs), ceilMinute(it.toMs)) }.sortedBy { it.fromMs }
        val maxLen = spans.maxOf { it.toMs - it.fromMs }
        return candidates.filter { c ->
            val from = floorMinute(c.startMs)
            val to = ceilMinute(maxOf(c.endMs ?: (c.startMs + 1), c.startMs + 1))
            !overlapsAny(spans, maxLen, from, to)
        }
    }

    private fun overlapsAny(spans: List<Span>, maxLen: Long, from: Long, to: Long): Boolean {
        // Spans are sorted by start; only those starting in [from - maxLen, to) can overlap.
        var lo = 0
        var hi = spans.size
        val earliest = from - maxLen
        while (lo < hi) { val mid = (lo + hi) / 2; if (spans[mid].fromMs < earliest) lo = mid + 1 else hi = mid }
        for (i in lo until spans.size) {
            val s = spans[i]
            if (s.fromMs >= to) break
            if (s.toMs > from) return true
        }
        return false
    }

    fun floorMinute(ms: Long) = Math.floorDiv(ms, MINUTE_MS) * MINUTE_MS
    fun ceilMinute(ms: Long) = -Math.floorDiv(-ms, MINUTE_MS) * MINUTE_MS
}

/** One time-range read: [complete] false when the page cap stopped it ([lastStartMs]: the newest record read). */
data class HcPage(val reads: List<HcRead>, val complete: Boolean = true, val lastStartMs: Long? = reads.maxOfOrNull { it.startMs })

/** One page of Health Connect changes since a token, or [Expired] (tokens last about 30 days). */
sealed interface HcChanges {
    data class Page(val reads: List<HcRead>, val nextToken: String, val more: Boolean) : HcChanges
    data object Expired : HcChanges
}

/** The slice of Health Connect the reader needs (faked in tests). */
interface HcReadGateway {
    /** Permissions held now. */
    suspend fun granted(): Set<String>

    /** Records of [type] in [from]..[to], oldest first, written by apps other than [ownPackage], mapped to [HcRead]s. */
    suspend fun read(type: HcReadType, from: Instant, to: Instant, ownPackage: String): HcPage

    /** A changes token for [type] from now on. */
    suspend fun changesToken(type: HcReadType): String

    /** Records of [type] inserted or updated since [token] (not by [ownPackage]). */
    suspend fun changes(type: HcReadType, token: String, ownPackage: String): HcChanges
}

class AndroidHcReadGateway(private val context: Context) : HcReadGateway {
    private val client: HealthConnectClient by lazy { HealthConnectClient.getOrCreate(context) }

    private fun available() = try {
        HealthConnectClient.getSdkStatus(context, AndroidHealthConnect.PROVIDER) == HealthConnectClient.SDK_AVAILABLE
    } catch (e: Exception) {
        false
    }

    override suspend fun granted(): Set<String> = if (!available()) emptySet() else client.permissionController.getGrantedPermissions()

    override suspend fun read(type: HcReadType, from: Instant, to: Instant, ownPackage: String): HcPage {
        if (!available()) return HcPage(emptyList())
        val out = ArrayList<HcRead>()
        var token: String? = null
        var pages = 0
        var last: Long? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest(type.record, TimeRangeFilter.between(from, to), ascendingOrder = true, pageSize = PAGE, pageToken = token),
            )
            for (r in response.records) {
                val mapped = HcRecordMapper.map(r, r.metadata.dataOrigin.packageName)
                mapped.maxOfOrNull { it.startMs }?.let { last = maxOf(last ?: it, it) }
                if (r.metadata.dataOrigin.packageName == ownPackage) continue // Orbit's own exports never come back as another source
                out += mapped
            }
            token = response.pageToken
            pages++
        } while (token != null && pages < MAX_PAGES)
        return HcPage(out, complete = token == null, lastStartMs = last)
    }

    override suspend fun changesToken(type: HcReadType): String = client.getChangesToken(ChangesTokenRequest(setOf(type.record)))

    override suspend fun changes(type: HcReadType, token: String, ownPackage: String): HcChanges {
        if (!available()) return HcChanges.Page(emptyList(), token, more = false)
        val r = client.getChanges(token)
        if (r.changesTokenExpired) return HcChanges.Expired
        val reads = r.changes.filterIsInstance<UpsertionChange>().map { it.record }
            .filter { it.metadata.dataOrigin.packageName != ownPackage }
            .flatMap { HcRecordMapper.map(it, it.metadata.dataOrigin.packageName) }
        return HcChanges.Page(reads, r.nextChangesToken, r.hasMore)
    }

    private companion object {
        const val PAGE = 1000
        const val MAX_PAGES = 20
    }
}

/**
 * Which types Orbit reads, how far each has been read by time ([cursors], epoch ms: the next read starts there minus
 * an overlap) and each type's Health Connect changes token ([tokens]). Its own file (health_connect_read).
 */
data class HcReadPrefs(
    val enabled: Set<HcReadType> = emptySet(),
    val cursors: Map<HcReadType, Long> = emptyMap(),
    val lastResult: String? = null,
    val tokens: Map<HcReadType, String> = emptyMap(),
)

interface HcReadPrefsStore {
    val values: Flow<HcReadPrefs>
    suspend fun update(f: (HcReadPrefs) -> HcReadPrefs)
}

class DataStoreHcReadPrefs(private val store: DataStore<Preferences>) : HcReadPrefsStore {
    constructor(context: Context) : this(PreferenceDataStoreFactory.create(produceFile = { context.applicationContext.preferencesDataStoreFile("health_connect_read") }))

    private fun read(p: Preferences) = HcReadPrefs(
        enabled = p[ENABLED].orEmpty().mapNotNull(HcReadType::fromKey).toSet(),
        cursors = HcReadType.entries.mapNotNull { t -> p[cursorKey(t)]?.let { t to it } }.toMap(),
        lastResult = p[LAST],
        tokens = HcReadType.entries.mapNotNull { t -> p[tokenKey(t)]?.let { t to it } }.toMap(),
    )

    override val values: Flow<HcReadPrefs> = store.data.map(::read)

    override suspend fun update(f: (HcReadPrefs) -> HcReadPrefs) {
        store.edit { p ->
            val next = f(read(p))
            p[ENABLED] = next.enabled.map { it.key }.toSet()
            for (t in HcReadType.entries) next.cursors[t]?.let { p[cursorKey(t)] = it } ?: p.remove(cursorKey(t))
            for (t in HcReadType.entries) next.tokens[t]?.let { p[tokenKey(t)] = it } ?: p.remove(tokenKey(t))
            next.lastResult?.let { p[LAST] = it } ?: p.remove(LAST)
        }
    }

    private companion object {
        val ENABLED = stringSetPreferencesKey("enabled")
        val LAST = stringPreferencesKey("last_result")
        fun cursorKey(t: HcReadType) = longPreferencesKey("cursor_${t.key}")
        fun tokenKey(t: HcReadType) = stringPreferencesKey("token_${t.key}")
    }
}

data class HcReadResult(val stored: Int, val skippedForRing: Int, val typesRead: Int)

/**
 * Reads the switched-on types from Health Connect into the canonical store.
 * - With a changes token: every record inserted or updated since (updates replace the stored value), token kept.
 * - Without one (first run, or after the token expired): a time-range read from the cursor minus an overlap
 *   ([OVERLAP_MS]; [EXPIRED_OVERLAP_MS] after an expiry; the first run [FIRST_LOOKBACK_MS] back), with a token taken
 *   before reading. When the page cap stops the read, the cursor moves only to the newest record read and no token is
 *   kept, so the next run carries on from there.
 * A type whose permission was removed is skipped. Never throws (except cancellation).
 */
class HealthConnectReader(
    private val gateway: HcReadGateway,
    val prefs: HcReadPrefsStore,
    private val external: ExternalSampleDao,
    /** The ring's coverage of [metric] in [fromMs]..[toMs] (see [RingWins]); empty for metrics the ring lacks. */
    private val ringCoverage: suspend (ExternalMetric, Long, Long) -> List<RingWins.Span>,
    private val ownPackage: String,
    private val clock: Clock,
    private val log: (String) -> Unit = {},
) {
    suspend fun setEnabled(types: Set<HcReadType>) = prefs.update { p ->
        // A type switched off forgets its cursor and token, so switching it on again reads the recent past again.
        p.copy(enabled = types, cursors = p.cursors.filterKeys { it in types }, tokens = p.tokens.filterKeys { it in types })
    }

    private class Tally(var stored: Int = 0, var skipped: Int = 0)

    /** Ring-wins, then insert new rows and update changed values (same metric, time and source). */
    private suspend fun keep(type: HcReadType, reads: List<HcRead>, tally: Tally) {
        if (reads.isEmpty()) return
        val lo = reads.minOf { it.startMs } - RingWins.STEP_BUCKET_MS
        val hi = reads.maxOf { it.endMs ?: it.startMs } + RingWins.MINUTE_MS
        val kept = RingWins.keep(reads, ringCoverage(type.metric, lo, hi))
        tally.skipped += reads.size - kept.size
        val rows = kept.map { it.toEntity() }
        val ids = external.insertAll(rows)
        tally.stored += ids.count { it != -1L }
        rows.filterIndexed { i, _ -> ids[i] == -1L }.forEach { external.updateValue(it.metric, it.epochMs, it.source, it.value, it.endMs) }
    }

    suspend fun readNow(): HcReadResult {
        val p = prefs.values.first()
        if (p.enabled.isEmpty()) return HcReadResult(0, 0, 0)
        val granted = try { gateway.granted() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptySet() }
        val now = clock.millis()
        val tally = Tally()
        var types = 0
        val cursors = HashMap(p.cursors)
        val tokens = HashMap(p.tokens)
        for (type in HcReadType.entries.filter { it in p.enabled }) {
            if (type.permission !in granted) continue
            try {
                var overlap = OVERLAP_MS
                val token = tokens[type]
                if (token != null) {
                    var t: String = token
                    var expired = false
                    for (page in 0 until MAX_CHANGE_PAGES) {
                        when (val c = gateway.changes(type, t, ownPackage)) {
                            HcChanges.Expired -> expired = true
                            is HcChanges.Page -> { keep(type, c.reads, tally); t = c.nextToken; if (c.more) continue }
                        }
                        break
                    }
                    if (!expired) {
                        tokens[type] = t
                        cursors[type] = now
                        types++
                        continue
                    }
                    log("health connect token expired for ${type.key}: reading the last week again")
                    tokens.remove(type)
                    overlap = EXPIRED_OVERLAP_MS
                }
                val from = ((cursors[type] ?: (now - FIRST_LOOKBACK_MS)) - overlap).coerceAtLeast(0)
                val fresh = gateway.changesToken(type) // before reading: nothing written meanwhile is missed
                val page = gateway.read(type, Instant.ofEpochMilli(from), Instant.ofEpochMilli(now), ownPackage)
                keep(type, page.reads, tally)
                if (page.complete) {
                    cursors[type] = now
                    tokens[type] = fresh
                } else {
                    // Cut short: carry on from the newest record read (the next read subtracts the overlap again).
                    cursors[type] = (page.lastStartMs ?: from) + OVERLAP_MS
                }
                types++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("health connect read failed for ${type.key}: ${e.javaClass.simpleName}")
            }
        }
        prefs.update {
            it.copy(
                cursors = cursors.filterKeys { t -> t in it.enabled }, tokens = tokens.filterKeys { t -> t in it.enabled },
                lastResult = "Read ${tally.stored} new, ${tally.skipped} already from your ring",
            )
        }
        return HcReadResult(tally.stored, tally.skipped, types)
    }

    companion object {
        const val FIRST_LOOKBACK_MS = 30 * 86_400_000L
        const val OVERLAP_MS = 6 * 3_600_000L
        const val EXPIRED_OVERLAP_MS = 7 * 86_400_000L
        const val MAX_CHANGE_PAGES = 20

        fun HcRead.toEntity() = ExternalSampleEntity(
            metric = metric.name, epochMs = startMs, endMs = endMs, minute = Math.floorDiv(startMs, RingWins.MINUTE_MS), value = value,
            source = "hc:" + pkg.take(120),
        )
    }
}
