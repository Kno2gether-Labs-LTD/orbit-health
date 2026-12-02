package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.RingPacket
import dev.avijit.orbithealth.ring.RingTransport
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

/** Builds scale-to-app frames with made-up values (tests and the developer-tools simulator; never real captures). */
object SyntheticFrames {
    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun u32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun centi(kg: Double) = (kg * 100).roundToLong()

    fun status(batteryPct: Int, offlineRecords: Int = 0): ByteArray =
        Frame55.build(Frame55.CMD_STATUS, byteArrayOf(1, 1, 1, offlineRecords.toByte(), 0, batteryPct.toByte(), 0, 0, 0, 0))

    fun live(kg: Double, status: Int = 0, impedanceOhm: Int = 0): ByteArray =
        Frame55.build(Frame55.CMD_LIVE, byteArrayOf(status.toByte()) + u32(centi(kg)) + u16(impedanceOhm))

    fun final(kg: Double, impedanceOhm: Int, bmi: Double? = null, fatPct: Double? = null, slot: Int = 9): ByteArray =
        Frame55.build(
            Frame55.CMD_FINAL,
            byteArrayOf(1, 1, slot.toByte()) + u32(centi(kg)) + u16(impedanceOhm) +
                u16(((bmi ?: 0.0) * 10).toInt()) + u16(((fatPct ?: 0.0) * 10).toInt()),
        )

    fun offline(kg: Double, impedanceOhm: Int, secondsAgo: Long, slot: Int = 0): ByteArray =
        Frame55.build(
            Frame55.CMD_OFFLINE,
            byteArrayOf(1, 2, 2, slot.toByte()) + u32(centi(kg)) + u16(impedanceOhm) + u16(0) + u16(0) + u16(0) + u32(secondsAgo),
        )

    fun reply(cmd: Int, result: Int): ByteArray = Frame55.build(cmd, byteArrayOf(result.toByte()))
}

/** A made-up weigh-in for the simulator: where the number settles, and any records the "scale" kept offline. */
data class SyntheticWeighIn(
    val kg: Double = 72.4,
    val impedanceOhm: Int = 512,
    val vendorBmi: Double? = 23.6,
    val vendorFatPct: Double? = 18.2,
    val batteryPct: Int = 86,
    /** (seconds ago, kg) for each stored record. */
    val offline: List<Pair<Long, Double>> = listOf(86_400L * 2 to 72.9, 86_400L to 72.6),
)

/**
 * A pretend 55AA scale behind the [RingTransport] interface, so the real [Renpho55Driver] (and the whole weigh-in
 * screen) can run on an emulator without Bluetooth. After the driver's user-info frame it plays: status, stored
 * records (split into AD/AF fragments as the real scale does), a live weight that climbs and wobbles, a few stable
 * readings, the final result, then it disconnects. Every write must pass [WriteAllowlist] and go to 2A11.
 */
class SyntheticScaleTransport(
    private val scope: CoroutineScope,
    private val weighIn: SyntheticWeighIn = SyntheticWeighIn(),
    private val stepMs: Long = 220,
) : RingTransport {
    private val _packets = MutableSharedFlow<RingPacket>(extraBufferCapacity = 256)
    override val packets: Flow<RingPacket> = _packets.asSharedFlow()
    private val _connected = MutableStateFlow(true)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    /** Every frame the driver wrote, in order. */
    val writes: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
    @Volatile private var started = false

    override suspend fun write(bytes: ByteArray) = write(Renpho55Family.WRITE, bytes)

    override suspend fun write(char: GattChar, bytes: ByteArray) {
        require(char == Renpho55Family.WRITE) { "synthetic scale: write to $char refused" }
        WriteAllowlist.require(bytes)
        writes += bytes
        when (Frame55.command(bytes)) {
            Frame55.CMD_SETTING -> emit(SyntheticFrames.reply(Frame55.CMD_SETTING_REPLY, 1))
            Frame55.CMD_USER_INFO -> {
                emit(SyntheticFrames.reply(Frame55.CMD_USER_REPLY, 9))
                if (!started) { started = true; scope.launch { play() } }
            }
            Frame55.CMD_SET_UNIT -> emit(SyntheticFrames.reply(Frame55.CMD_UNIT_REPLY, 0))
        }
    }

    override suspend fun read(char: GattChar): ByteArray = throw UnsupportedOperationException("synthetic scale")

    fun close() { _connected.value = false }

    private fun emit(bytes: ByteArray) { _packets.tryEmit(RingPacket(Renpho55Family.NOTIFY, bytes)) }

    private suspend fun play() {
        val w = weighIn
        emit(SyntheticFrames.status(w.batteryPct, w.offline.size))
        w.offline.forEachIndexed { i, (ago, kg) ->
            Fragments55.split(i, SyntheticFrames.offline(kg, w.impedanceOhm + 6 * i, ago)).forEach(::emit)
        }
        val ramp = listOf(0.18, 0.46, 0.71, 0.88, 0.97, 1.012, 0.995, 1.004, 0.998, 1.001)
        for (f in ramp) { delay(stepMs); emit(SyntheticFrames.live(w.kg * f)) }
        repeat(3) { delay(stepMs); emit(SyntheticFrames.live(w.kg, status = 1)) }
        delay(stepMs * 3)
        emit(SyntheticFrames.final(w.kg, w.impedanceOhm, w.vendorBmi, w.vendorFatPct))
        delay(stepMs * 6)
        close()
    }
}
