package dev.avijit.orbithealth.scale

import dev.avijit.orbithealth.ring.GattProfile
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingTransport

/**
 * One scale family (one protocol), e.g. Renpho's "55 AA" scales. The scale counterpart of
 * [dev.avijit.orbithealth.ring.RingFamily]: each family lives in its own module and is registered once in the app's
 * [ScaleRegistry]. Scales reuse the ring GATT types, so the app's BLE transport serves both.
 */
interface ScaleFamily {
    /** Stable id stored with the paired scale (e.g. "renpho55"). Never change it once shipped. */
    val id: String
    /** Human name of the family, e.g. "Renpho scales". */
    val displayName: String
    /** How to talk to this family over GATT. Only [GattProfile.writes] may ever be written. */
    val gattProfile: GattProfile

    /**
     * Package names of the vendor's phone app(s). While one is installed it may connect to the scale first (a scale
     * takes one connection at a time). Each also needs a manifest `<queries>` line, like ring vendor apps.
     */
    val vendorAppPackages: Set<String>

    /** The vendor app's name as people know it ("Renpho Health"); null when unknown. */
    val vendorAppName: String? get() = null

    /**
     * True only once this family's [ScaleEvent.Battery] is known to be a real percentage that falls as the batteries
     * run down. Until then the app stores what the scale reports but never warns from it (it falls back to a "check
     * the batteries" hint after repeated failed connections).
     */
    val batteryIsPercent: Boolean get() = false

    /**
     * True while the family has only been built from protocol notes and synthetic frames, never tried on real
     * hardware. The pairing screen says so ("experimental · untested with real hardware").
     */
    val experimental: Boolean get() = false

    /** Whether [advertisement] is one of this family's scales; null = not ours. */
    fun match(advertisement: RingAdvertisement): ScaleMatch?

    /** A driver for a connected scale of this family (the transport is connected and subscribed). */
    fun createDriver(transport: RingTransport): ScaleDriver
}

/** A family's claim on an advertisement. Higher [confidence] wins when several families match. */
data class ScaleMatch(val modelName: String, val confidence: Int) {
    init {
        require(confidence in 0..100) { "confidence must be 0..100, was $confidence" }
    }
}

/** A registered family's claim on an advertisement, from [ScaleRegistry.identify]. */
data class ScaleIdentity(val family: ScaleFamily, val match: ScaleMatch)

/** Every scale family the app knows (built once by the app). Adding a scale adds one family to the list. */
class ScaleRegistry(val families: List<ScaleFamily>) {
    init {
        val dupes = families.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(dupes.isEmpty()) { "duplicate scale family ids: $dupes" }
    }

    /** The family with the most confident match ([families] order breaks ties), or null when none claims it. */
    fun identify(advertisement: RingAdvertisement): ScaleIdentity? {
        var best: ScaleIdentity? = null
        for (family in families) {
            val m = family.match(advertisement) ?: continue
            if (best == null || m.confidence > best.match.confidence) best = ScaleIdentity(family, m)
        }
        return best
    }

    /** The family with [id], to re-open a paired scale; null if this build doesn't have it. */
    fun family(id: String): ScaleFamily? = families.firstOrNull { it.id == id }

    /** Every family's vendor app packages (for the "may grab the scale first" note). */
    val vendorAppPackages: Set<String> get() = families.flatMapTo(mutableSetOf()) { it.vendorAppPackages }

    /** The [ScaleFamily.vendorAppName] of the family that owns vendor app [packageName]; null if unknown. */
    fun vendorAppName(packageName: String?): String? =
        packageName?.let { p -> families.firstOrNull { p in it.vendorAppPackages }?.vendorAppName }

    companion object {
        /** Minimum confidence for the weigh-in to pick a scale by itself (same rule as rings). */
        const val AUTO_PICK_CONFIDENCE = 50
    }
}
