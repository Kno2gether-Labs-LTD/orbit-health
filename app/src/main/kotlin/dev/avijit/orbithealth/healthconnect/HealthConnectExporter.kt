package dev.avijit.orbithealth.healthconnect

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.avijit.orbithealth.data.BodyMeasurementEntity
import dev.avijit.orbithealth.data.FoodEntryEntity
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SleepSession
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Health Connect choices: which types are on, deletions still to send, and the export cursors. [pending] entries are
 * `typeKey|clientRecordId`. [cursors]: the last row id exported per source (`weigh_in`, `food`, `hr`, `spo2`), so a row
 * that arrives late (a stored scale record, a "This was me", a ring catching up) is still exported. [exportedTypes]:
 * what the last run wrote, so a type switched on or permitted again starts from the beginning. [paused]: the developer
 * seeder filled the database with synthetic data, which is never exported (cleared by the developer reset).
 */
data class HcPrefs(
    val enabled: Set<HcType> = emptySet(),
    val pending: Set<String> = emptySet(),
    val lastExportMs: Long? = null,
    /** One line about the last run ("12 written"), for Me › Health Connect. */
    val lastResult: String? = null,
    val cursors: Map<String, Long> = emptyMap(),
    val exportedTypes: Set<HcType> = emptySet(),
    val paused: Boolean = false,
)

interface HcPrefsStore {
    val values: Flow<HcPrefs>
    suspend fun update(f: (HcPrefs) -> HcPrefs)
}

/** Its own small preferences file (health_connect.preferences_pb), apart from the app's main settings. */
class DataStoreHcPrefs(context: Context) : HcPrefsStore {
    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.applicationContext.preferencesDataStoreFile("health_connect") })

    private fun read(p: Preferences) = HcPrefs(
        enabled = p[ENABLED].orEmpty().mapNotNull(HcType::fromKey).toSet(),
        pending = p[PENDING].orEmpty(),
        lastExportMs = p[LAST_EXPORT],
        lastResult = p[LAST_RESULT],
        cursors = p[CURSORS].orEmpty().mapNotNull { e -> e.substringAfter('=').toLongOrNull()?.let { e.substringBefore('=') to it } }.toMap(),
        exportedTypes = p[EXPORTED].orEmpty().mapNotNull(HcType::fromKey).toSet(),
        paused = p[PAUSED] ?: false,
    )

    override val values: Flow<HcPrefs> = store.data.map(::read)

    override suspend fun update(f: (HcPrefs) -> HcPrefs) {
        store.edit { p ->
            val next = f(read(p))
            p.clear()
            p[ENABLED] = next.enabled.map { it.key }.toSet()
            p[PENDING] = next.pending
            next.lastExportMs?.let { p[LAST_EXPORT] = it }
            next.lastResult?.let { p[LAST_RESULT] = it }
            p[CURSORS] = next.cursors.map { (k, v) -> "$k=$v" }.toSet()
            p[EXPORTED] = next.exportedTypes.map { it.key }.toSet()
            if (next.paused) p[PAUSED] = true
        }
    }

    private companion object {
        val ENABLED = stringSetPreferencesKey("enabled")
        val PENDING = stringSetPreferencesKey("pending_deletes")
        val LAST_EXPORT = longPreferencesKey("last_export_ms")
        val LAST_RESULT = stringPreferencesKey("last_result")
        val CURSORS = stringSetPreferencesKey("cursors")
        val EXPORTED = stringSetPreferencesKey("exported_types")
        val PAUSED = booleanPreferencesKey("paused_synthetic")
    }
}

/** In memory (tests). */
class MemoryHcPrefs(initial: HcPrefs = HcPrefs()) : HcPrefsStore {
    private val state = MutableStateFlow(initial)
    override val values: Flow<HcPrefs> = state
    override suspend fun update(f: (HcPrefs) -> HcPrefs) = state.update(f)
}

/** A ring reading with its row id (insertion order). */
data class IdSample(val id: Long, val sample: Sample)

/** What the exporter reads from the phone's own database (Orbit rows only). */
interface HcSource {
    /** Up to [limit] weigh-ins inserted after row [afterId], in insertion order. */
    suspend fun weighInsAfter(afterId: Long, limit: Int): List<BodyMeasurementEntity>
    suspend fun profile(): BodyProfile?
    /** Up to [limit] food-log rows inserted after row [afterId], in insertion order. */
    suspend fun foodAfter(afterId: Long, limit: Int): List<FoodEntryEntity>
    /** The ring's own sleep sessions (never the phone's estimates). */
    suspend fun sleep(from: Instant, to: Instant): List<SleepSession>
    /** Up to [limit] readings of [metric] inserted after row [afterId], in insertion order. */
    suspend fun samplesAfter(metric: Metric, afterId: Long, limit: Int): List<IdSample>
    /** Every reading of [metric] in [from]..[to] (a whole hour of heart rate). */
    suspend fun samples(metric: Metric, from: Instant, to: Instant): List<Sample>
    /** Up to [limit] finished treadmill sessions that ended after [afterMs], oldest first. */
    suspend fun treadmillAfter(afterMs: Long, limit: Int): List<dev.avijit.orbithealth.treadmill.CardioSummary> = emptyList()
}

/** How the last export went. */
sealed interface HcExportResult {
    data object Unavailable : HcExportResult
    data object NothingOn : HcExportResult
    /** The database holds the developer seeder's synthetic data: nothing is exported. */
    data object Paused : HcExportResult
    data class Written(val records: Int, val deleted: Int) : HcExportResult
    data class Failed(val reason: String) : HcExportResult
}

/**
 * Writes the switched-on types to Health Connect, and removes the copies of rows deleted on the phone.
 *
 * Weigh-ins, food and ring readings are read by row id from a cursor (as the server push does), not by time, so rows
 * that arrive late are exported too. Idempotent: every record has a clientRecordId per Orbit row ([HcIds]), so writing
 * a row again updates its record. Heart rate is rewritten a whole clock hour at a time (one series per hour). Sleep is
 * re-sent for the last [WINDOW] each run (a handful of sessions). A type switched on, or permitted again in Health
 * Connect, starts from the first row. Only types whose permission is granted are written. Never throws.
 */
class HealthConnectExporter(
    private val gateway: HealthConnectGateway,
    private val prefs: HcPrefsStore,
    private val source: HcSource,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val log: (String) -> Unit = {},
) {
    private val lock = Mutex()

    /** Turns [types] on or off. A type turned on is exported from the first row next run. */
    suspend fun setEnabled(types: Set<HcType>) = prefs.update { p -> p.copy(enabled = types) }

    /** The developer seeder loaded synthetic data: stop exporting until the developer reset. */
    suspend fun pause() = prefs.update { it.copy(paused = true, lastResult = "Paused: this phone holds sample data") }

    suspend fun export(): HcExportResult = lock.withLock {
        try {
            val p = prefs.values.first()
            // Checked before Health Connect is touched at all (this runs after every ring sync).
            if (p.paused) return@withLock HcExportResult.Paused
            if (p.enabled.isEmpty() && p.pending.isEmpty()) return@withLock HcExportResult.NothingOn
            if (gateway.availability() != HcAvailability.AVAILABLE) return@withLock HcExportResult.Unavailable
            val granted = gateway.granted()
            val deleted = flushDeletes(p.pending, granted)
            val types = p.enabled.filter { it.permission in granted }.toSet()
            if (types.isEmpty()) {
                if (deleted > 0) prefs.update { it.copy(lastResult = "$deleted removed") }
                return@withLock HcExportResult.NothingOn
            }
            // A type that is new since the last run (switched on, or permitted again) starts its source from row 0.
            val fresh = types - p.exportedTypes
            val cursors = p.cursors.toMutableMap()
            for (t in fresh) cursors.remove(cursorKey(t))
            val now = clock.instant()
            // Health Connect only replaces a record with a higher version: always above the last run's, even within a ms.
            val version = maxOf(now.toEpochMilli(), (p.lastExportMs ?: 0L) + 1)
            val mapper = HealthConnectMapper(zone(), version = version)
            var written = 0
            suspend fun write(records: List<HcRecord>) {
                for (chunk in records.chunked(BATCH)) gateway.upsert(chunk.map { it.record })
                written += records.size
            }
            suspend fun save() = prefs.update { it.copy(cursors = cursors.toMap()) }

            if (types.any { it.group == HcGroup.SCALE }) {
                val profile = source.profile()
                page(cursors, WEIGH_IN, { a -> source.weighInsAfter(a, PAGE) }, { it.id }) { rows -> write(mapper.weighIns(rows, profile, types)); save() }
            }
            if (types.any { it.group == HcGroup.FOOD }) {
                page(cursors, FOOD, { a -> source.foodAfter(a, PAGE) }, { it.id }) { rows -> write(mapper.food(rows, types)); save() }
            }
            if (HcType.HEART_RATE in types) {
                page(cursors, HR, { a -> source.samplesAfter(Metric.HEART_RATE, a, PAGE) }, { it.id }) { rows ->
                    // Every hour these readings touch is rewritten whole, from all of that hour's readings.
                    val hours = rows.map { it.sample.time.toEpochMilli() / HealthConnectMapper.HOUR_MS }.toSortedSet()
                    for (h in hours) {
                        val from = Instant.ofEpochMilli(h * HealthConnectMapper.HOUR_MS)
                        write(mapper.heartRate(source.samples(Metric.HEART_RATE, from, from.plusMillis(HealthConnectMapper.HOUR_MS - 1)), types))
                    }
                    save()
                }
            }
            if (HcType.SPO2 in types) {
                page(cursors, SPO2, { a -> source.samplesAfter(Metric.SPO2, a, PAGE) }, { it.id }) { rows -> write(mapper.spo2(rows.map { it.sample }, types)); save() }
            }
            if (HcType.SLEEP in types) write(mapper.sleep(source.sleep(now.minus(WINDOW), now), types))
            if (types.any { it.group == HcGroup.TREADMILL }) {
                page(cursors, TREADMILL, { a -> source.treadmillAfter(a, PAGE) }, { it.endedAtMs }) { rows -> write(mapper.treadmill(rows, types)); save() }
            }

            val line = "$written written" + if (deleted > 0) " · $deleted removed" else ""
            prefs.update { it.copy(lastExportMs = version, lastResult = line, cursors = cursors.toMap(), exportedTypes = types) }
            log("health connect: $written records, $deleted deletions") // counts only
            HcExportResult.Written(written, deleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // SecurityException (a permission revoked mid-run), RemoteException, IllegalArgumentException from a record.
            log("health connect export failed: ${e.javaClass.simpleName}")
            runCatching { prefs.update { it.copy(lastResult = "Couldn't write: try again later") } }
            HcExportResult.Failed(e.javaClass.simpleName)
        }
    }

    /** Pages a source by row id from its cursor, moving the cursor after each page is handled. */
    private suspend fun <T> page(cursors: MutableMap<String, Long>, key: String, next: suspend (Long) -> List<T>, id: (T) -> Long, handle: suspend (List<T>) -> Unit) {
        while (true) {
            val rows = next(cursors[key] ?: 0L)
            if (rows.isEmpty()) return
            cursors[key] = id(rows.last())
            handle(rows)
            if (rows.size < PAGE) return
        }
    }

    /** A weigh-in was deleted on the phone: its Health Connect copies go too (now, or on the next run). */
    suspend fun weighInDeleted(uid: String) = queue(HcIds.forWeighIn(uid))

    /** A food-log row was deleted on the phone. */
    suspend fun foodDeleted(uid: String) = queue(HcIds.forFood(uid))

    /**
     * The developer reset ("Delete everything"): removes every record Orbit wrote to Health Connect, for each type
     * still permitted, then forgets the switches, cursors and pending deletions. Never throws.
     */
    suspend fun forgetEverything() = lock.withLock {
        try {
            if (gateway.availability() == HcAvailability.AVAILABLE) {
                val granted = gateway.granted()
                for (t in HcType.entries) {
                    if (t.permission !in granted) continue
                    try { gateway.deleteAll(t.record) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        log("health connect delete-all failed: ${e.javaClass.simpleName}")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("health connect reset failed: ${e.javaClass.simpleName}")
        }
        prefs.update { HcPrefs() }
    }

    private suspend fun queue(ids: Map<HcType, String>) {
        val p = prefs.values.first()
        // Nothing was ever written: nothing to remove.
        if (p.lastExportMs == null && p.enabled.isEmpty()) return
        prefs.update { it.copy(pending = it.pending + ids.map { (t, id) -> "${t.key}|$id" }) }
    }

    /**
     * Sends pending deletions for every type that is permitted; the others stay pending until the permission returns.
     * A batch that fails (e.g. an id Health Connect refuses) is dropped so it can never block later exports; a
     * permission error keeps it for next time.
     */
    private suspend fun flushDeletes(pending: Set<String>, granted: Set<String>): Int {
        if (pending.isEmpty()) return 0
        val byType = pending.mapNotNull { e ->
            val t = HcType.fromKey(e.substringBefore('|')) ?: return@mapNotNull null
            t to e
        }.groupBy({ it.first }, { it.second })
        val done = mutableSetOf<String>()
        done += pending.filter { HcType.fromKey(it.substringBefore('|')) == null } // unknown type: nothing to do
        var deleted = 0
        for ((type, entries) in byType) {
            if (type.permission !in granted) continue
            for (chunk in entries.chunked(BATCH)) {
                try {
                    gateway.delete(type.record, chunk.map { it.substringAfter('|') })
                    deleted += chunk.size
                    done += chunk
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    log("health connect delete refused: permission") // kept for next time
                } catch (e: Exception) {
                    log("health connect delete failed: ${e.javaClass.simpleName}")
                    done += chunk
                }
            }
        }
        if (done.isNotEmpty()) prefs.update { it.copy(pending = it.pending - done) }
        return deleted
    }

    companion object {
        val WINDOW: Duration = Duration.ofDays(30)
        const val BATCH = 200
        const val PAGE = 500
        const val WEIGH_IN = "weigh_in"
        const val FOOD = "food"
        const val HR = "hr"
        const val SPO2 = "spo2"
        /** Treadmill sessions, by end time (they live in the treadmill store, not a table). */
        const val TREADMILL = "treadmill"

        /** The cursor a type's records come from (null: sleep, re-sent over a window). */
        fun cursorKey(t: HcType): String = when (t.group) {
            HcGroup.SCALE -> WEIGH_IN
            HcGroup.FOOD -> FOOD
            HcGroup.RING -> if (t == HcType.SPO2) SPO2 else HR
            HcGroup.TREADMILL -> TREADMILL
        }
    }
}
