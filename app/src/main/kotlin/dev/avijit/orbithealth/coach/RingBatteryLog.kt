package dev.avijit.orbithealth.coach

import android.util.Log
import dev.avijit.orbithealth.data.RingBatteryDao
import dev.avijit.orbithealth.data.RingBatteryEntity
import dev.avijit.orbithealth.prefs.Settings
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The ring's battery readings on the phone. Each reading is stored with its time (Settings), added to the history
 * (`ring_battery`: at most one row per 15 minutes unless the % changed, 30 days kept, see [RingBatteryHistory]) and
 * then checked for the low alert. Forgetting or replacing the ring clears the history, the alarms and the notice.
 * Never synced, exported, sent to the coach or logged.
 */
class RingBatteryLog(
    private val settings: Settings,
    private val dao: () -> RingBatteryDao,
    private val notifier: BatteryNotifier,
) {
    /** One reading from the ring (a handshake's, or a sync over a held link). */
    suspend fun record(pct: Int, now: ZonedDateTime = ZonedDateTime.now()) {
        val at = now.toInstant()
        settings.setRingBattery(pct, at)
        try {
            val d = dao()
            val last = d.latest()
            val nowMs = at.toEpochMilli()
            if (RingBatteryHistory.shouldStore(last?.atMs, last?.pct, pct, nowMs)) d.insert(RingBatteryEntity(nowMs, pct))
            d.deleteBefore(RingBatteryHistory.keepFromMs(nowMs))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "history not saved: ${e.javaClass.simpleName}") // never values
        }
        runCatching { notifier.onRingReading(now) }
    }

    /**
     * Follows the paired ring's address until cancelled: when a paired ring is forgotten or replaced (Settings has
     * already dropped its battery and alert state), its alarms, notice and history go too.
     */
    suspend fun followPairedRing(addresses: Flow<String?>) {
        var previous: String? = null
        addresses.distinctUntilChanged().collect { address ->
            if (previous != null && address != previous) forget()
            previous = address
        }
    }

    /** Never stops the watcher: a ring forgotten later must still be cleared, whatever went wrong this time. */
    private suspend fun forget() {
        runCatching { notifier.forgetRing() }
        try {
            dao().clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) { // the database may fail to open (an Error, not an Exception)
            Log.w(TAG, "history not cleared: ${e.javaClass.simpleName}") // never values
        }
    }

    private companion object {
        const val TAG = "OrbitBattery"
    }
}
