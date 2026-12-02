package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.FtmsUuids
import dev.avijit.orbithealth.ftms.hexBytes
import dev.avijit.orbithealth.ftms.toHex
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A walking pad's GATT server, from the 21 Nov probe (synthetic values; no address or name). Answers every Control
 * Point write with `80 <op> <result>`, the result from [resultFor] (success by default), or not at all when null.
 */
class FakeFtmsGatt(
    private val values: Map<String, String> = PAD_VALUES,
    extra: Set<String> = setOf(FtmsUuids.VENDOR_ERROR),
) : FtmsGatt {
    val log = mutableListOf<String>()
    var resultFor: (ByteArray) -> Int? = { 0x01 }
    /** A write this matches fails as the link dies: the link drops and the write throws. */
    var failWrite: (ByteArray) -> Boolean = { false }
    /** Answers to writes this matches are held back until [release] (a slow machine). */
    var hold: (ByteArray) -> Boolean = { false }
    private val held = ArrayDeque<String>()

    /** Sends the held answers, oldest first. */
    fun release() { while (held.isNotEmpty()) notify(FtmsUuids.CONTROL_POINT, held.removeFirst()) }

    private val chars = values.keys + extra + setOf(FtmsUuids.TREADMILL_DATA, FtmsUuids.MACHINE_STATUS, FtmsUuids.CONTROL_POINT)
    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()
    private val _notifications = MutableSharedFlow<GattValue>(extraBufferCapacity = 64)
    override val notifications = _notifications.asSharedFlow()

    override suspend fun open() { log += "open"; _connected.value = true }
    override fun has(characteristic: String) = characteristic in chars
    override suspend fun read(characteristic: String): ByteArray {
        log += "read ${FtmsUuids.short(characteristic)}"
        return values[characteristic]?.let { if (it.startsWith("txt:")) it.drop(4).toByteArray() else it.hexBytes() }
            ?: throw java.io.IOException("no such characteristic")
    }
    override suspend fun subscribe(characteristic: String) {
        if (characteristic !in chars) throw java.io.IOException("no such characteristic")
        log += "sub ${FtmsUuids.short(characteristic)}"
    }
    override suspend fun writeControlPoint(value: ByteArray) {
        log += "write ${value.toHex()}"
        if (failWrite(value)) { drop(); throw java.io.IOException("link lost mid-write") }
        resultFor(value)?.let { r ->
            val answer = byteArrayOf(0x80.toByte(), value[0], r.toByte()).toHex()
            if (hold(value)) held.addLast(answer) else notify(FtmsUuids.CONTROL_POINT, answer)
        }
    }
    override fun close() { log += "close"; _connected.value = false }

    fun notify(characteristic: String, hex: String) { check(_notifications.tryEmit(GattValue(characteristic, hex.hexBytes()))) }

    fun drop() { _connected.value = false }

    val writes: List<String> get() = log.filter { it.startsWith("write ") }.map { it.removePrefix("write ") }

    companion object {
        val PAD_VALUES = mapOf(
            FtmsUuids.TRAINING_STATUS to "0001",
            FtmsUuids.FEATURE to "4d56000007000000",
            FtmsUuids.SPEED_RANGE to "640058023200",
            FtmsUuids.INCLINE_RANGE to "000000000a00",
            FtmsUuids.MANUFACTURER to "txt:0x26",
            FtmsUuids.MODEL to "txt:0x8D",
            FtmsUuids.FIRMWARE_REVISION to "txt:2.00.54",
        )
    }
}
