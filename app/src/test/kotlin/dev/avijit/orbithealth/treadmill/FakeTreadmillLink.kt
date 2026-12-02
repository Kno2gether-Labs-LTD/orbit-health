package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.SessionTotals
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.ftms.TrainingStatus
import dev.avijit.orbithealth.ftms.TreadmillDataParser
import dev.avijit.orbithealth.ftms.VendorError
import dev.avijit.orbithealth.ftms.hexBytes
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** A treadmill link that records every command and lets the test play the machine's side. */
class FakeTreadmillLink(
    override val info: MachineInfo = MachineInfo(SpeedRange(1.0, 6.0, 0.5)),
    now: () -> Long = { 0L },
) : TreadmillLink {
    val commands = mutableListOf<String>()
    var answer = true
    override val connected = MutableStateFlow(true)
    override val events = MutableSharedFlow<TreadmillEvent>(extraBufferCapacity = 256)

    override val belt = BeltRecord(now).also { b -> if (info.hasTrainingStatus) b.hasTrainingStatus(); info.initialTraining?.let(b::training) }
    /** Runs while a start or speed waits for the write lock, just before its guard. */
    var beforeWrite: suspend () -> Unit = {}

    private fun cmd(c: String): Boolean { check(connected.value) { "command on a dropped link: $c" }; commands += c; return answer }
    override suspend fun requestControl() = cmd("control")
    override suspend fun start(guard: () -> Boolean): Boolean { beforeWrite(); return guard() && cmd("start") }
    override suspend fun startWithControl(guard: () -> Boolean): Boolean {
        if (!cmd("control")) return false
        beforeWrite()
        return guard() && cmd("start")
    }
    override suspend fun setSpeed(kmh: Double, guard: (Double) -> Boolean): Boolean {
        val sent = info.speed.clamp(kmh)
        beforeWrite()
        if (!guard(sent)) return false
        belt.speedSent(sent)
        return cmd("speed $sent").also { if (it) belt.speedAccepted(sent) }
    }
    override suspend fun pause(): Boolean { belt.pauseSent(); return cmd("pause") }
    override suspend fun stop(): Boolean { val id = belt.stopSent(); return cmd("stop").also { if (it) belt.stopConfirmed(id) } }
    override fun close() { connected.value = false }

    fun training(code: Int) { belt.training(TrainingStatus(code)); check(events.tryEmit(TreadmillEvent.Training(TrainingStatus(code)))) }
    fun machine(hex: String) {
        val status = MachineStatus.parse(hex.hexBytes())!!
        belt.machine(status)
        check(events.tryEmit(TreadmillEvent.Machine(status)))
    }
    fun error(code: Int) = check(events.tryEmit(TreadmillEvent.Error(VendorError(code))))

    /** A walking-pad frame (flags 0x2584) at [kmh] with the counters at 0. */
    fun speed(atMs: Long, kmh: Double) {
        val v = Math.round(kmh * 100).toInt()
        val hex = "8425%02x%02x0000000000000000000000000000".format(v and 0xFF, v shr 8)
        belt.reading(kmh)
        check(events.tryEmit(TreadmillEvent.Data(atMs, TreadmillDataParser.parse(hex.hexBytes())!!)))
    }
}

class FakeConnector(vararg links: FakeTreadmillLink) : TreadmillConnector {
    private val queue = ArrayDeque(links.toList())
    var attempts = 0
    var fail = false
    override suspend fun connect(address: String): TreadmillLink {
        attempts++
        if (fail || queue.isEmpty()) throw java.io.IOException("unreachable")
        return queue.removeFirst()
    }
}

class FakeRecorder : SessionRecorder {
    val started = mutableListOf<TreadmillMode>()
    val checkpoints = mutableListOf<Pair<String, SessionTotals>>()
    override suspend fun checkpoint(uid: String, mode: TreadmillMode, totals: SessionTotals) { checkpoints += uid to totals }
    val finished = mutableListOf<Triple<String, SessionTotals, EndReason>>()
    override suspend fun started(mode: TreadmillMode): String { started += mode; return "s${started.size}" }
    override suspend fun finished(uid: String, mode: TreadmillMode, totals: SessionTotals, reason: EndReason) { finished += Triple(uid, totals, reason) }
}
