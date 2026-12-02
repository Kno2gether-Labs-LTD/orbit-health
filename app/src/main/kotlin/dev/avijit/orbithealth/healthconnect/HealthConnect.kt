package dev.avijit.orbithealth.healthconnect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * Health Connect for the rest of the app: the switches, the permission state, and an export that runs a few seconds
 * after anything changes (a weigh-in, a food entry, a ring sync), coalesced. Nothing runs until a type is switched on.
 */
class HealthConnect(
    val gateway: HealthConnectGateway,
    private val prefsStore: HcPrefsStore,
    val exporter: HealthConnectExporter,
    private val scope: CoroutineScope,
    debounceMs: Long = DEBOUNCE_MS,
) {
    val prefs: Flow<HcPrefs> get() = prefsStore.values
    private val kicks = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        @OptIn(FlowPreview::class)
        scope.launch { kicks.debounce(debounceMs).collect { exporter.export() } }
    }

    fun availability(): HcAvailability = gateway.availability()

    suspend fun granted(): Set<String> = runCatching { gateway.granted() }.getOrDefault(emptySet())

    /** Asks for an export soon (coalesced with other changes). Cheap; safe to call often. */
    fun exportSoon() { kicks.tryEmit(Unit) }

    suspend fun exportNow(): HcExportResult = exporter.export()

    suspend fun setEnabled(types: Set<HcType>) {
        exporter.setEnabled(types)
        exportSoon()
    }

    /** The developer seeder loaded synthetic data: never export it. */
    suspend fun pause() = exporter.pause()

    /** The developer reset: remove Orbit's records from Health Connect (where permitted) and forget every choice. */
    suspend fun forgetEverything() = exporter.forgetEverything()

    fun weighInDeleted(uid: String) { scope.launch { exporter.weighInDeleted(uid); exportSoon() } }

    fun foodDeleted(uid: String) { scope.launch { exporter.foodDeleted(uid); exportSoon() } }

    companion object {
        const val DEBOUNCE_MS = 5_000L
    }
}
