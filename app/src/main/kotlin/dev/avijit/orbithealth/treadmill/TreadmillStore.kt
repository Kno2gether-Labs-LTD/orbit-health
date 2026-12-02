package dev.avijit.orbithealth.treadmill

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** The treadmill the user paired (Devices). The address stays on the phone. */
data class PairedTreadmill(val address: String, val name: String)

/** The user's treadmill settings. [topSpeedKmh] null: the starting limit (TreadmillSession.DEFAULT_TOP_KMH, 6 km/h). */
data class TreadmillPrefs(
    val paired: PairedTreadmill? = null,
    val topSpeedKmh: Double? = null,
    val deskSpeedKmh: Double = DEFAULT_DESK_KMH,
    /** "Time for a stretch?" every this many minutes of desk walking; 0 is off. */
    val stretchEveryMin: Int = DEFAULT_STRETCH_MIN,
) {
    companion object {
        const val DEFAULT_DESK_KMH = 2.0
        const val DEFAULT_STRETCH_MIN = 60
    }
}

/**
 * A finished session's numbers that have no column yet (phase 1: no Room change). Kept on the phone in DataStore,
 * keyed by the workout session's uid; phase 2 moves them into a v10 cardio summary.
 */
@Serializable
data class CardioSummary(
    val sessionUid: String,
    /** "desk" or "programme". */
    val kind: String,
    val programmeId: String?,
    val distanceM: Int,
    val distanceFromMachine: Boolean,
    val steps: Int,
    val stepsEstimated: Boolean,
    val kcal: Int?,
    val kcalEstimated: Boolean,
    val elapsedSec: Int,
    val averageKmh: Double,
    val maxKmh: Double,
    /** EndReason, lower case. */
    val reason: String,
    val endedAtMs: Long,
    /** When the belt started (null in summaries from before it was kept: the end minus the time). */
    val startedAtMs: Long? = null,
    /** "Desk walk" or the programme's name. */
    val name: String? = null,
    /** Energy without the resting part (the Health Connect export's active calories). */
    val activeKcal: Int? = null,
)

interface CardioSummaryStore {
    suspend fun save(summary: CardioSummary)
    suspend fun get(sessionUid: String): CardioSummary?
    /** A running walk's latest checkpoint (replaces the last one), so a crash loses at most a minute. */
    suspend fun saveOpen(summary: CardioSummary) {}
    /** Walks that were checkpointed but never finished (the app stopped mid-walk). */
    suspend fun openSessions(): List<CardioSummary> = emptyList()
    suspend fun clearOpen(sessionUid: String) {}
}

/** The summaries as one JSON list, the newest [KEEP] kept. */
object CardioSummaryCodec {
    const val KEEP = 200
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(CardioSummary.serializer())

    fun decode(text: String?): Map<String, CardioSummary> =
        if (text.isNullOrBlank()) emptyMap()
        else runCatching { json.decodeFromString(list, text) }.getOrDefault(emptyList()).associateBy { it.sessionUid }

    fun put(text: String?, s: CardioSummary): String {
        val all = decode(text).values.filter { it.sessionUid != s.sessionUid } + s
        return json.encodeToString(list, all.sortedBy { it.endedAtMs }.takeLast(KEEP))
    }
}

/** Treadmill settings and summaries in their own DataStore file ("treadmill"). */
class TreadmillStore(
    context: Context,
    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.applicationContext.preferencesDataStoreFile("treadmill") }),
) : CardioSummaryStore {
    val prefs: Flow<TreadmillPrefs> = store.data.map { p ->
        val address = p[ADDRESS]
        TreadmillPrefs(
            paired = address?.let { PairedTreadmill(it, p[NAME] ?: "Treadmill") },
            topSpeedKmh = p[TOP_SPEED],
            deskSpeedKmh = p[DESK_SPEED] ?: TreadmillPrefs.DEFAULT_DESK_KMH,
            stretchEveryMin = p[STRETCH_MIN] ?: TreadmillPrefs.DEFAULT_STRETCH_MIN,
        )
    }

    suspend fun current(): TreadmillPrefs = prefs.first()

    suspend fun pair(t: PairedTreadmill) = store.edit { it[ADDRESS] = t.address; it[NAME] = t.name.take(60) }

    /** Forgets the treadmill and its top speed (another machine has its own range). */
    suspend fun forget() = store.edit { it.remove(ADDRESS); it.remove(NAME); it.remove(TOP_SPEED) }

    suspend fun setTopSpeed(kmh: Double?) = store.edit {
        if (kmh == null || !kmh.isFinite()) it.remove(TOP_SPEED) else it[TOP_SPEED] = kmh.coerceIn(0.5, TreadmillSession.HARD_MAX_KMH)
    }

    suspend fun setDeskSpeed(kmh: Double) = store.edit { it[DESK_SPEED] = kmh }

    suspend fun setStretchEvery(minutes: Int) = store.edit { it[STRETCH_MIN] = minutes.coerceIn(0, 240) }

    override suspend fun save(summary: CardioSummary) { store.edit { it[SUMMARIES] = CardioSummaryCodec.put(it[SUMMARIES], summary) } }

    override suspend fun get(sessionUid: String): CardioSummary? = CardioSummaryCodec.decode(store.data.first()[SUMMARIES])[sessionUid]

    override suspend fun saveOpen(summary: CardioSummary) { store.edit { it[OPEN] = CardioSummaryCodec.put(it[OPEN], summary) } }

    override suspend fun openSessions(): List<CardioSummary> = CardioSummaryCodec.decode(store.data.first()[OPEN]).values.sortedBy { it.endedAtMs }

    override suspend fun clearOpen(sessionUid: String) {
        store.edit { p ->
            val left = CardioSummaryCodec.decode(p[OPEN]).values.filter { it.sessionUid != sessionUid }
            if (left.isEmpty()) p.remove(OPEN) else p[OPEN] = left.fold(null as String?) { acc, s -> CardioSummaryCodec.put(acc, s) }!!
        }
    }

    /** Summaries that ended after [afterMs], oldest first (the Health Connect export's cursor). */
    suspend fun endedAfter(afterMs: Long, limit: Int): List<CardioSummary> =
        CardioSummaryCodec.decode(store.data.first()[SUMMARIES]).values.filter { it.endedAtMs > afterMs }.sortedBy { it.endedAtMs }.take(limit)

    private companion object {
        val ADDRESS = stringPreferencesKey("address")
        val NAME = stringPreferencesKey("name")
        val TOP_SPEED = doublePreferencesKey("top_speed_kmh")
        val DESK_SPEED = doublePreferencesKey("desk_speed_kmh")
        val STRETCH_MIN = intPreferencesKey("stretch_every_min")
        val SUMMARIES = stringPreferencesKey("summaries")
        val OPEN = stringPreferencesKey("open_sessions")
    }
}
