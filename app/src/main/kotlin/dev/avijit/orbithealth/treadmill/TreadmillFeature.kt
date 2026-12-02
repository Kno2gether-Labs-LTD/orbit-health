package dev.avijit.orbithealth.treadmill

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.avijit.orbithealth.coach.platform.InsightLog
import dev.avijit.orbithealth.coach.platform.TrainingStore
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.ftms.BodyStats
import dev.avijit.orbithealth.ftms.SessionTotals
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The treadmill for the process (AppGraph.treadmill): the paired machine and settings, the one [session] the screen,
 * the Devices hub and the foreground service share, and the scan. The session runs on the main thread; the store and
 * the training record are resolved lazily (the database opens on first use).
 */
class TreadmillFeature(
    private val context: Context,
    training: () -> TrainingStore,
    insights: () -> InsightLog?,
    body: suspend () -> BodyStats,
    care: CareGate,
    /** Today's walk: one accepted from the coach, else the engine's suggestion (planTreadmill); null: none. */
    val todayWalk: suspend () -> TodayWalk? = { null },
    /** After a session is saved: its summary (the day's steps, the Health Connect export). */
    private val onSaved: suspend (CardioSummary) -> Unit = {},
    /** The link to a treadmill (Bluetooth FTMS; a fake in tests). */
    connector: TreadmillConnector? = null,
    /** Where the session runs (the main thread; a test dispatcher in tests). */
    dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Main.immediate,
    now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val store = TreadmillStore(app)

    private val real by lazy { AppSessionRecorder(training(), insights(), store, Clock.systemUTC(), zone = { ZoneId.systemDefault() }) }

    private val recorder = object : SessionRecorder {
        override suspend fun started(mode: TreadmillMode) = kotlinx.coroutines.withContext(Dispatchers.IO) { real.started(mode) }
        override suspend fun checkpoint(uid: String, mode: TreadmillMode, totals: SessionTotals) =
            kotlinx.coroutines.withContext(Dispatchers.IO) { real.checkpoint(uid, mode, totals) }
        override suspend fun finished(uid: String, mode: TreadmillMode, totals: SessionTotals, reason: EndReason) {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                real.finished(uid, mode, totals, reason)
                store.get(uid)?.let { runCatching { onSaved(it) } }
            }
            Log.i(TAG, "session saved: ${reason.name.lowercase()}") // no values
        }
    }

    val session = TreadmillSession(
        connector = connector ?: TreadmillConnector { address -> FtmsTreadmillLink.open(AndroidFtmsGatt(app, address), scope, now = now) },
        recorder = recorder,
        scope = scope,
        now = now,
        body = body,
        stretchEveryMin = { store.current().stretchEveryMin },
        care = care,
    )

    val prefs: Flow<TreadmillPrefs> get() = store.prefs

    init {
        // The user's top speed follows the setting.
        scope.launch { store.prefs.map { it.topSpeedKmh }.distinctUntilChanged().collect { session.setTopSpeed(it) } }
    }

    fun scan(): Flow<FoundTreadmill> = treadmillScan(app)

    suspend fun pair(found: FoundTreadmill) { store.pair(PairedTreadmill(found.address, found.name)) }

    /** Forgets the treadmill: never while a session runs, a Stop is pending, or the belt may be moving. */
    suspend fun forget(): Boolean {
        if (!session.state.value.canForget) return false
        session.disconnect()
        store.forget()
        return true
    }

    /**
     * Closes walks the app never finished (killed mid-walk) from their last checkpoint. At launch, before any walk;
     * a no-op when there are none. Never throws.
     */
    suspend fun recoverOrphans() {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                if (store.openSessions().isEmpty()) return@runCatching
                for (uid in real.recoverOrphans()) store.get(uid)?.let { runCatching { onSaved(it) } }
                Log.i(TAG, "interrupted walks closed")
            }
        }
    }

    /** The user confirmed they stopped the belt at the console while the treadmill can't be reached. */
    fun clearStuck() = session.clearStuck()

    /** Leaving the treadmill screen: release the link unless a session runs or the belt may still be moving. */
    fun releaseIfIdle() = session.disconnect()

    /** Connects to the paired treadmill (the treadmill screen opened). Sends nothing. */
    fun connectPaired() {
        scope.launch { store.current().paired?.let { session.connect(it.address) } }
    }

    /** Start belt for a desk walk at [kmh] (a tap), and keep it running in the foreground service. */
    fun startDesk(kmh: Double) {
        scope.launch { store.setDeskSpeed(kmh) }
        session.startDesk(kmh)
        TreadmillService.start(app)
    }

    fun startGuided(p: CardioProgramme) {
        session.startGuided(p)
        TreadmillService.start(app)
    }

    fun setTopSpeed(kmh: Double?) { scope.launch { store.setTopSpeed(kmh) } }

    fun setDeskSpeed(kmh: Double) { scope.launch { store.setDeskSpeed(kmh) } }

    fun setStretchEvery(min: Int) { scope.launch { store.setStretchEvery(min) } }

    companion object {
        private const val TAG = "OrbitTreadmill"
        /** The external steps source for treadmill sessions. */
        const val STEPS_SOURCE = "ble:treadmill"
    }
}
