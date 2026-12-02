package dev.avijit.orbithealth.ble

import android.content.Context
import dev.avijit.orbithealth.prefs.PairedScale
import dev.avijit.orbithealth.renpho55.Renpho55Driver
import dev.avijit.orbithealth.renpho55.Renpho55Family
import dev.avijit.orbithealth.renpho55.SyntheticScaleTransport
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleRegistry
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull

/** A scale seen by the scan, claimed by a registered family. */
data class FoundScale(
    val name: String,
    val address: String,
    val rssi: Int,
    val familyId: String,
    val modelName: String,
    val confidence: Int,
    /** The family has never been tried on real hardware (the pairing step says so). */
    val experimental: Boolean = false,
)

/**
 * Turns advertisements into [FoundScale]s: only scales a family claims with at least
 * [ScaleRegistry.AUTO_PICK_CONFIDENCE], and, once a scale is paired, only that one. Pure logic (no Android).
 */
class ScaleScanFilter(private val registry: ScaleRegistry, private val paired: PairedScale?) {
    fun accept(adv: RingAdvertisement): FoundScale? {
        if (paired != null && !adv.address.equals(paired.address, ignoreCase = true)) return null
        val id = registry.identify(adv) ?: return null
        if (paired == null && id.match.confidence < ScaleRegistry.AUTO_PICK_CONFIDENCE) return null
        return FoundScale(
            adv.name ?: id.match.modelName, adv.address, adv.rssi, id.family.id, id.match.modelName, id.match.confidence,
            experimental = id.family.experimental,
        )
    }
}

/** An open link to a scale: its driver, and how to let go of it. */
class ScaleConnection(val driver: ScaleDriver, val close: () -> Unit)

/** Where a weigh-in finds and opens its scale: real Bluetooth, or the developer-tools simulator. */
interface ScaleSource {
    val simulated: Boolean
    /** Scales nearby (a scale advertises only while someone is on it or just stepped off). */
    fun find(paired: PairedScale?): Flow<FoundScale>
    suspend fun open(found: FoundScale): ScaleConnection
}

/**
 * Bluetooth scales. A scale accepts one phone at a time and goes to sleep a few seconds after someone steps off, so the
 * link is opened only while the Weigh in screen is up and is retried once (a fresh scale often refuses the first
 * connect with GATT 133). Caller must hold BLUETOOTH_SCAN and BLUETOOTH_CONNECT.
 */
class BleScaleSource(private val context: Context, private val registry: ScaleRegistry) : ScaleSource {
    override val simulated = false

    override fun find(paired: PairedScale?): Flow<FoundScale> {
        val filter = ScaleScanFilter(registry, paired)
        return bleAdvertisements(context.applicationContext).mapNotNull { filter.accept(it) }
    }

    override suspend fun open(found: FoundScale): ScaleConnection {
        val family = registry.family(found.familyId) ?: throw IOException("This build doesn't support that scale")
        var last: Throwable? = null
        repeat(2) { attempt ->
            val transport = BleRingTransport(context.applicationContext, found.address, family.gattProfile)
            try {
                transport.connect()
                return ScaleConnection(family.createDriver(transport), transport::close)
            } catch (e: CancellationException) {
                transport.close()
                throw e
            } catch (e: Exception) {
                transport.close()
                last = e
                if (attempt == 0) delay(RETRY_DELAY_MS)
            }
        }
        throw (last as? IOException) ?: IOException("Couldn't connect to the scale", last)
    }

    companion object {
        private const val RETRY_DELAY_MS = 600L
    }
}

/**
 * The developer-tools scale: a made-up weigh-in played through the real [Renpho55Driver] by a
 * [SyntheticScaleTransport], so the whole Weigh in screen works on an emulator. Nothing is paired.
 */
class SimulatedScaleSource(private val scope: CoroutineScope) : ScaleSource {
    override val simulated = true

    override fun find(paired: PairedScale?): Flow<FoundScale> =
        flowOf(FoundScale("Simulated scale", ADDRESS, -50, Renpho55Family.ID, "Simulated scale", 100))

    override suspend fun open(found: FoundScale): ScaleConnection {
        delay(600) // feels like a connect
        val transport = SyntheticScaleTransport(scope)
        return ScaleConnection(Renpho55Driver(transport), transport::close)
    }

    companion object {
        const val ADDRESS = "SIMULATED"
    }
}
