package dev.avijit.orbithealth.treadmill

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import dev.avijit.orbithealth.ble.GattOps
import dev.avijit.orbithealth.ble.GattQueue
import dev.avijit.orbithealth.ble.GattTarget
import dev.avijit.orbithealth.ble.cccdValueFor
import dev.avijit.orbithealth.ftms.FtmsUuids
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [FtmsGatt] on Android's BluetoothGatt, through the shared [GattQueue] (one op at a time, 5 s each). Only the FTMS
 * and Device Information services are looked up; the forbidden services are never touched, and the only write is
 * the Control Point. No bonding. Single use: [open] once, then [close]. Caller holds BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class AndroidFtmsGatt(private val context: Context, private val address: String) : FtmsGatt {
    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()
    private val _notifications = MutableSharedFlow<GattValue>(extraBufferCapacity = 128)
    override val notifications = _notifications.asSharedFlow()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var closed = false
    private val linkUp = CompletableDeferred<Unit>()
    private val servicesFound = CompletableDeferred<Unit>()
    private val mtuDone = CompletableDeferred<Unit>()

    private fun charOf(uuid: String): BluetoothGattCharacteristic? {
        val g = gatt ?: return null
        val service = if (uuid in DIS_CHARS) FtmsUuids.DEVICE_INFORMATION else FtmsUuids.SERVICE
        if (FtmsUuids.isForbiddenService(service)) return null
        return g.getService(UUID.fromString(service))?.getCharacteristic(UUID.fromString(uuid))
    }

    private val ops = object : GattOps {
        override fun writeCharacteristic(target: GattTarget, value: ByteArray, withResponse: Boolean): Boolean {
            val g = gatt ?: return false
            // The Control Point is the only characteristic Orbit ever writes on a fitness machine.
            if (!target.characteristic.toString().equals(FtmsUuids.CONTROL_POINT, ignoreCase = true)) return false
            val ch = charOf(FtmsUuids.CONTROL_POINT) ?: return false
            val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            return if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { ch.writeType = type; ch.value = value; g.writeCharacteristic(ch) }
            }
        }

        override fun readCharacteristic(target: GattTarget): Boolean {
            val g = gatt ?: return false
            val ch = charOf(target.characteristic.toString()) ?: return false
            return g.readCharacteristic(ch)
        }

        override fun writeDescriptor(target: GattTarget): Boolean {
            val g = gatt ?: return false
            val ch = charOf(target.characteristic.toString()) ?: return false
            val cccd = ch.getDescriptor(UUID.fromString(FtmsUuids.CCCD)) ?: return false
            g.setCharacteristicNotification(ch, true)
            val enable = cccdValueFor(ch.properties)
            return if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { cccd.value = enable; g.writeDescriptor(cccd) }
            }
        }
    }
    private val queue = GattQueue(ops)

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) linkUp.complete(Unit)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) drop(IOException("GATT disconnected (status=$status)"))
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) servicesFound.complete(Unit)
            else servicesFound.completeExceptionally(IOException("Service discovery failed, status=$status"))
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { mtuDone.complete(Unit) }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) = queue.onWriteComplete(status)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = queue.onDescriptorComplete(status)

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            _notifications.tryEmit(GattValue(ch.uuid.toString(), value.copyOf()))
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                ch.value?.let { _notifications.tryEmit(GattValue(ch.uuid.toString(), it.copyOf())) }
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            queue.onReadComplete(status, value)

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                queue.onReadComplete(status, ch.value)
            }
        }
    }

    override suspend fun open() {
        check(gatt == null && !closed) { "AndroidFtmsGatt is single-use" }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("Bluetooth unavailable")
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) ?: throw IOException("connectGatt returned null")
        gatt = g
        try {
            withTimeout(CONNECT_TIMEOUT_MS) { linkUp.await() }
            if (!g.discoverServices()) throw IOException("discoverServices not accepted")
            withTimeout(CONNECT_TIMEOUT_MS) { servicesFound.await() }
            if (g.getService(UUID.fromString(FtmsUuids.SERVICE)) == null) throw IOException("Not an FTMS machine")
            if (g.requestMtu(MTU)) withTimeoutOrNull(MTU_TIMEOUT_MS) { mtuDone.await() }
            _connected.value = true
        } catch (t: Throwable) {
            close()
            throw if (t is kotlinx.coroutines.TimeoutCancellationException) IOException("Treadmill connect timed out", t) else t
        }
    }

    override fun has(characteristic: String): Boolean = charOf(characteristic) != null

    override suspend fun read(characteristic: String): ByteArray = queue.read(target(characteristic))

    override suspend fun subscribe(characteristic: String) = queue.enableIndication(target(characteristic))

    override suspend fun writeControlPoint(value: ByteArray) {
        if (gatt == null || closed) throw IOException("Not connected")
        queue.write(target(FtmsUuids.CONTROL_POINT), value, withResponse = true)
    }

    private fun target(uuid: String): GattTarget {
        val service = if (uuid in DIS_CHARS) FtmsUuids.DEVICE_INFORMATION else FtmsUuids.SERVICE
        return GattTarget(UUID.fromString(service), UUID.fromString(uuid))
    }

    override fun close() = drop(IOException("closed"))

    private fun drop(error: IOException) {
        if (closed) return
        closed = true
        _connected.value = false
        queue.failAll(error)
        linkUp.completeExceptionally(error)
        servicesFound.completeExceptionally(error)
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
    }

    companion object {
        private const val MTU = 512
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val MTU_TIMEOUT_MS = 3_000L
        private val DIS_CHARS = setOf(
            FtmsUuids.MANUFACTURER, FtmsUuids.MODEL, FtmsUuids.HARDWARE_REVISION, FtmsUuids.FIRMWARE_REVISION, FtmsUuids.SOFTWARE_REVISION,
        )
    }
}
