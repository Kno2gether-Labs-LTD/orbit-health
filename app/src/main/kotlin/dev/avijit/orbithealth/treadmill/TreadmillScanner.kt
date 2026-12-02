package dev.avijit.orbithealth.treadmill

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import dev.avijit.orbithealth.ftms.FtmsAdvertisement
import dev.avijit.orbithealth.ftms.FtmsUuids
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.mapNotNull

/** An 0x1826 advert, as the scan saw it. */
data class FtmsAdvert(val name: String?, val address: String, val rssi: Int, val serviceData: ByteArray?)

/** A treadmill the scan found. */
data class FoundTreadmill(val name: String, val address: String, val rssi: Int)

/** Keeps adverts that may be treadmills (FINDINGS §1: no service data counts as one); named by the advert. */
object TreadmillScanFilter {
    fun accept(a: FtmsAdvert): FoundTreadmill? {
        if (!FtmsAdvertisement.mayBeTreadmill(a.serviceData)) return null
        return FoundTreadmill(a.name?.trim()?.ifEmpty { null } ?: "Treadmill", a.address, a.rssi)
    }
}

/** Scans for FTMS service 0x1826 while collected. Caller holds BLUETOOTH_SCAN. */
@SuppressLint("MissingPermission")
fun treadmillScan(context: Context): Flow<FoundTreadmill> = callbackFlow {
    val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
    if (scanner == null) {
        close(IllegalStateException("Bluetooth LE scanner unavailable (Bluetooth off?)"))
        return@callbackFlow
    }
    val service = ParcelUuid.fromString(FtmsUuids.SERVICE)
    fun advert(r: ScanResult) = FtmsAdvert(r.scanRecord?.deviceName ?: r.device.name, r.device.address, r.rssi, r.scanRecord?.getServiceData(service))
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) { trySend(advert(result)) }
        override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { trySend(advert(it)) } }
        override fun onScanFailed(errorCode: Int) { close(IllegalStateException("BLE scan failed, error=$errorCode")) }
    }
    scanner.startScan(
        listOf(ScanFilter.Builder().setServiceUuid(service).build()),
        ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
        callback,
    )
    awaitClose { runCatching { scanner.stopScan(callback) } }
}.mapNotNull { TreadmillScanFilter.accept(it) }
