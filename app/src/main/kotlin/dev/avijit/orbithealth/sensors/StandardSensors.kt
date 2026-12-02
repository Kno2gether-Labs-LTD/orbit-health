package dev.avijit.orbithealth.sensors

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.avijit.orbithealth.ble.BleRingTransport
import dev.avijit.orbithealth.ble.bleAdvertisements
import dev.avijit.orbithealth.bleprofiles.BloodPressureCuffFamily
import dev.avijit.orbithealth.bleprofiles.HeartRateStrapFamily
import dev.avijit.orbithealth.bleprofiles.SensorKind
import dev.avijit.orbithealth.bleprofiles.SensorRegistry
import dev.avijit.orbithealth.data.ExternalMetric
import dev.avijit.orbithealth.data.ExternalSampleDao
import dev.avijit.orbithealth.data.ExternalSampleEntity
import dev.avijit.orbithealth.ring.RingAdvertisement
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withTimeoutOrNull

/** A standard sensor seen by the scan. */
data class FoundSensor(val name: String, val address: String, val rssi: Int, val familyId: String, val kind: SensorKind)

/** A sensor the user paired (Devices). */
data class PairedSensor(val familyId: String, val address: String, val name: String) {
    fun encode() = "$familyId|$address|${name.replace('|', ' ')}"

    companion object {
        fun decode(s: String): PairedSensor? = s.split('|', limit = 3).takeIf { it.size == 3 }?.let { PairedSensor(it[0], it[1], it[2]) }
    }
}

/** Turns advertisements into [FoundSensor]s (pure; the scan feeds it). */
class SensorScanFilter(private val registry: SensorRegistry) {
    fun accept(adv: RingAdvertisement): FoundSensor? {
        val id = registry.identify(adv) ?: return null
        return FoundSensor(adv.name?.trim()?.ifEmpty { null } ?: id.family.displayName, adv.address, adv.rssi, id.family.id, id.family.kind)
    }
}

/**
 * Standard Bluetooth heart-rate straps and blood-pressure cuffs (`:ble-profiles`), beside the ring and the scales
 * (a standard 0x181D scale pairs through Weigh in like any other scale). Pairing just remembers the device; a strap
 * is connected only while a workout reads [heartRate], a cuff only while [readCuff] runs. Cuff readings land in the
 * canonical store (`external_samples`, source `ble:ble_bps`), labelled as cuff readings, never a diagnosis.
 * Caller must hold BLUETOOTH_SCAN / BLUETOOTH_CONNECT.
 */
class StandardSensors(
    private val context: Context,
    private val external: ExternalSampleDao,
    private val clock: Clock,
    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.applicationContext.preferencesDataStoreFile("sensors") }),
    val registry: SensorRegistry = SensorRegistry.STANDARD,
) {
    val paired: Flow<List<PairedSensor>> = store.data.map { p -> p[PAIRED].orEmpty().mapNotNull(PairedSensor::decode).sortedBy { it.familyId } }

    /** Straps and cuffs advertising nearby. */
    fun scan(): Flow<FoundSensor> {
        val filter = SensorScanFilter(registry)
        return bleAdvertisements(context.applicationContext).mapNotNull { filter.accept(it) }
    }

    /** Remembers [found]; one device per kind (a second strap replaces the first). */
    suspend fun pair(found: FoundSensor) {
        store.edit { p ->
            val others = p[PAIRED].orEmpty().mapNotNull(PairedSensor::decode).filter { registry.family(it.familyId)?.kind != found.kind }
            p[PAIRED] = (others + PairedSensor(found.familyId, found.address, found.name)).map { it.encode() }.toSet()
        }
    }

    suspend fun unpair(address: String) {
        store.edit { p -> p[PAIRED] = p[PAIRED].orEmpty().filterNot { PairedSensor.decode(it)?.address.equals(address, ignoreCase = true) }.toSet() }
    }

    private suspend fun pairedOf(kind: SensorKind): PairedSensor? = paired.first().firstOrNull { registry.family(it.familyId)?.kind == kind }

    /** Live beats per minute from the paired strap (connects on collect, disconnects when cancelled); null without one. */
    suspend fun heartRate(): Flow<Int>? {
        val strap = pairedOf(SensorKind.HEART_RATE) ?: return null
        val transport = BleRingTransport(context.applicationContext, strap.address, HeartRateStrapFamily.gattProfile)
        return HeartRateStrapFamily.readings(transport).map { it.bpm }
            .onStart { transport.connect() }
            .onCompletion { transport.close() }
    }

    /**
     * Connects to the paired cuff for up to [windowMs] and stores every reading it sends (its memory, then a new
     * measurement); returns how many were new. 0 without a cuff.
     */
    suspend fun readCuff(windowMs: Long = 60_000): Int {
        val cuff = pairedOf(SensorKind.BLOOD_PRESSURE) ?: return 0
        val transport = BleRingTransport(context.applicationContext, cuff.address, BloodPressureCuffFamily.gattProfile)
        var stored = 0
        try {
            transport.connect()
            withTimeoutOrNull(windowMs) {
                BloodPressureCuffFamily.readings(transport).collect { m ->
                    val at = m.at?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: clock.millis()
                    val source = "ble:${BloodPressureCuffFamily.id}"
                    val rows = listOf(
                        ExternalSampleEntity(metric = ExternalMetric.BLOOD_PRESSURE_SYS.name, epochMs = at, endMs = null, minute = at / 60_000, value = Math.round(m.systolicMmHg).toDouble(), source = source),
                        ExternalSampleEntity(metric = ExternalMetric.BLOOD_PRESSURE_DIA.name, epochMs = at, endMs = null, minute = at / 60_000, value = Math.round(m.diastolicMmHg).toDouble(), source = source),
                    )
                    stored += external.insertAll(rows).count { it != -1L } / 2
                }
            }
        } finally {
            transport.close()
        }
        return stored
    }

    private companion object {
        val PAIRED = stringSetPreferencesKey("paired")
    }
}
