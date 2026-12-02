package dev.avijit.orbithealth.bleprofiles

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.GattProfile
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleFamily
import dev.avijit.orbithealth.scale.ScaleMatch
import dev.avijit.orbithealth.scale.ScaleUser
import dev.avijit.orbithealth.scale.StoredWeighIn
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull

/** What a standard sensor measures. */
enum class SensorKind { HEART_RATE, BLOOD_PRESSURE }

/**
 * A family of standard Bluetooth sensors (not rings or scales): which advertisements it claims and how to read it.
 * Same plug-in shape as RingFamily / ScaleFamily, registered in a [SensorRegistry] beside them.
 */
interface SensorFamily {
    val id: String
    val displayName: String
    val kind: SensorKind
    val gattProfile: GattProfile
    /** 0..100 confidence that [advertisement] is one of ours, or null. */
    fun match(advertisement: RingAdvertisement): Int?
}

data class SensorIdentity(val family: SensorFamily, val confidence: Int)

class SensorRegistry(val families: List<SensorFamily>) {
    init {
        require(families.map { it.id }.toSet().size == families.size) { "duplicate sensor family ids" }
    }

    fun identify(advertisement: RingAdvertisement): SensorIdentity? =
        families.mapNotNull { f -> f.match(advertisement)?.let { SensorIdentity(f, it) } }.maxByOrNull { it.confidence }

    fun family(id: String): SensorFamily? = families.firstOrNull { it.id == id }

    companion object {
        val STANDARD = SensorRegistry(listOf(HeartRateStrapFamily, BloodPressureCuffFamily))
    }
}

/** Any strap or band with the Heart Rate service: notifications on 0x2A37. Live heart rate for workouts. */
object HeartRateStrapFamily : SensorFamily {
    val MEASUREMENT: GattChar = GattChar.sig(HeartRateProfile.SERVICE, HeartRateProfile.MEASUREMENT)
    override val id = "ble_hrs"
    override val displayName = "Heart rate straps (Bluetooth standard)"
    override val kind = SensorKind.HEART_RATE
    override val gattProfile = GattProfile(writes = emptyList(), notifies = listOf(MEASUREMENT), writeWithResponse = true)

    override fun match(advertisement: RingAdvertisement): Int? =
        if (advertisement.hasService(RingAdvertisement.sigUuid(HeartRateProfile.SERVICE))) 60 else null

    /** Every reading the strap sends while connected (hot when the transport is). */
    fun readings(transport: RingTransport): Flow<HeartRateMeasurement> =
        transport.packets.filter { it.char == MEASUREMENT }.mapNotNull { HeartRateProfile.parse(it.bytes) }
}

/** Any cuff with the Blood Pressure service: indications on 0x2A35, usually the stored readings then the new one. */
object BloodPressureCuffFamily : SensorFamily {
    val MEASUREMENT: GattChar = GattChar.sig(BloodPressureProfile.SERVICE, BloodPressureProfile.MEASUREMENT)
    override val id = "ble_bps"
    override val displayName = "Blood pressure cuffs (Bluetooth standard)"
    override val kind = SensorKind.BLOOD_PRESSURE
    override val gattProfile = GattProfile(
        writes = emptyList(), notifies = listOf(MEASUREMENT), writeWithResponse = true,
        // A cuff sends its stored readings as soon as the indication is enabled.
        bufferEarlyNotifications = true,
    )

    override fun match(advertisement: RingAdvertisement): Int? =
        if (advertisement.hasService(RingAdvertisement.sigUuid(BloodPressureProfile.SERVICE))) 60 else null

    fun readings(transport: RingTransport): Flow<BloodPressureMeasurement> =
        transport.packets.filter { it.char == MEASUREMENT }.mapNotNull { BloodPressureProfile.parse(it.bytes) }
}

/**
 * Scales with the standard Weight Scale service (0x181D): weight only (no impedance). Claimed at 30, below the vendor
 * families' service claims (a Renpho or QN scale that also lists 0x181D stays with its own driver).
 */
object StandardWeightScaleFamily : ScaleFamily {
    const val ID = "ble_wss"
    const val MATCH = 30
    val MEASUREMENT: GattChar = GattChar.sig(WeightScaleProfile.SERVICE, WeightScaleProfile.MEASUREMENT)
    override val id = ID
    override val displayName = "Bluetooth scales (standard weight)"
    override val gattProfile = GattProfile(writes = emptyList(), notifies = listOf(MEASUREMENT), writeWithResponse = true, bufferEarlyNotifications = true)
    override val vendorAppPackages: Set<String> = emptySet()

    override fun match(advertisement: RingAdvertisement): ScaleMatch? =
        if (advertisement.hasService(RingAdvertisement.sigUuid(WeightScaleProfile.SERVICE))) ScaleMatch(advertisement.name?.trim()?.ifEmpty { null } ?: "Bluetooth scale", MATCH) else null

    override fun createDriver(transport: RingTransport): ScaleDriver = StandardWeightScaleDriver(transport)
}

/**
 * Weigh-ins from a standard scale. Ready once the first valid frame arrives (the scale is talking, not just connected).
 * A frame with no time and no user is the weigh-in happening now (Final). One that carries a time or a user index is
 * a reading the scale kept (its memory, sent on connect): Stored at its own time (or when received, with no time), so
 * yesterday's reading never becomes today's weigh-in. A timed frame within [FRESH_MS] of now is today's (Final).
 */
class StandardWeightScaleDriver(
    private val transport: RingTransport,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : ScaleDriver {
    override fun session(user: ScaleUser): Flow<ScaleEvent> = flow {
        var ready = false
        transport.packets.filter { it.char == StandardWeightScaleFamily.MEASUREMENT }.collect { p ->
            val m = WeightScaleProfile.parse(p.bytes) ?: return@collect
            if (m.kg !in 2.0..300.0) return@collect
            if (!ready) { ready = true; emit(ScaleEvent.Ready) }
            val kg = Math.round(m.kg * 100) / 100.0
            val now = clock.instant()
            val at = m.at?.atZone(zone())?.toInstant()
            val fresh = at != null && kotlin.math.abs(Duration.between(at, now).toMillis()) <= FRESH_MS
            if (fresh || (at == null && m.userId == null)) {
                emit(ScaleEvent.Final(kg, impedanceOhm = null, vendorBmi = m.bmi, slot = m.userId))
            } else {
                emit(ScaleEvent.Stored(listOf(StoredWeighIn(at ?: now, kg, impedanceOhm = null, vendorBmi = m.bmi, slot = m.userId))))
            }
        }
    }

    companion object {
        const val FRESH_MS = 2 * 60_000L
    }
}
