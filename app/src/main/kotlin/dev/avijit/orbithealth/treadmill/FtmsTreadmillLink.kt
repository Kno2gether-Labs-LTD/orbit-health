package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.ControlResponse
import dev.avijit.orbithealth.ftms.FtmsCommand
import dev.avijit.orbithealth.ftms.FtmsFeatures
import dev.avijit.orbithealth.ftms.FtmsUuids
import dev.avijit.orbithealth.ftms.InclineRange
import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.ResultCode
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.ftms.TrainingStatus
import dev.avijit.orbithealth.ftms.FtmsOp
import dev.avijit.orbithealth.ftms.TreadmillDataParser
import dev.avijit.orbithealth.ftms.VendorError
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The FTMS treadmill link over [FtmsGatt], following FINDINGS §2.7 and the design's start-up exactly:
 * 1. read Training Status, Feature, the speed and incline ranges and Device Information;
 * 2. subscribe to Machine Status, Training Status, Treadmill Data and the vendor error characteristic when present;
 * 3. enable indications on the Control Point.
 * Request Control (`00`) is left to the session (sent at Start, never at connect). Each command waits up to
 * [RESPONSE_TIMEOUT_MS] for `80 <op> <result>`; on `05` (not permitted) control is requested again, at most twice.
 */
class FtmsTreadmillLink private constructor(
    private val gatt: FtmsGatt,
    private val now: () -> Long,
) : TreadmillLink {
    override lateinit var info: MachineInfo
        private set
    /** A new one for each link, so nothing carries over from an old connection. */
    override val belt = BeltRecord(now)
    override val connected: StateFlow<Boolean> get() = gatt.connected

    private val _events = MutableSharedFlow<TreadmillEvent>(extraBufferCapacity = 64)
    override val events: Flow<TreadmillEvent> = _events.asSharedFlow()

    /** One high-level command at a time (its control re-requests included); Stop doesn't queue here. */
    private val commandLock = Mutex()
    /** Every Control Point write, Stop's too, goes out one at a time (fair, so Stop is next after the write in hand). */
    private val writeLock = Mutex()

    /**
     * A write waiting for its `80 <op> <result>`. Answers are matched first in, first out per op code (FTMS answers in
     * order and carries no sequence number). A write that timed out stays as a tombstone for [STALE_MS], so its late
     * answer is swallowed instead of being taken for the next write's.
     */
    private class Expect(val answer: CompletableDeferred<ControlResponse>, val isStop: Boolean = false) {
        @Volatile var staleUntil: Long = Long.MAX_VALUE
    }
    private val expects = HashMap<Int, ArrayDeque<Expect>>()

    /** Raised by every Stop: a command queued (or retrying) from before it is dropped. */
    @Volatile private var stopEpoch = 0
    /** Completed by Machine Status "stopped" (02 01) while a Stop is being sent: that counts as the Stop's success. */
    @Volatile private var stoppedSeen: CompletableDeferred<ResultCode>? = null
    private var router: Job? = null

    private fun route(v: GattValue) {
        val c = v.characteristic.lowercase()
        val event = when (c) {
            FtmsUuids.TREADMILL_DATA -> TreadmillDataParser.parse(v.value)?.takeIf { !it.truncated }?.let {
                it.speedKmh?.let(belt::reading)
                TreadmillEvent.Data(now(), it)
            }
            FtmsUuids.TRAINING_STATUS -> TrainingStatus.parse(v.value)?.let {
                belt.training(it)
                TreadmillEvent.Training(it)
            }
            FtmsUuids.MACHINE_STATUS -> MachineStatus.parse(v.value)?.let {
                belt.machine(it)
                if (it == MachineStatus.Stopped) stoppedSeen?.complete(ResultCode.SUCCESS)
                TreadmillEvent.Machine(it)
            }
            FtmsUuids.VENDOR_ERROR -> VendorError.parse(v.value)?.let { TreadmillEvent.Error(it) }
            FtmsUuids.CONTROL_POINT -> {
                ControlResponse.parse(v.value)?.let { r -> takeExpect(r.requestCode)?.answer?.complete(r) }
                null
            }
            else -> null
        }
        if (event != null) _events.tryEmit(event)
    }

    private suspend fun startUp(scope: CoroutineScope) {
        router = scope.launch(start = CoroutineStart.UNDISPATCHED) { gatt.notifications.collect { route(it) } }
        gatt.open()
        suspend fun readOrNull(c: String): ByteArray? = if (!gatt.has(c)) null else try { gatt.read(c) } catch (e: IOException) { null }
        if (gatt.has(FtmsUuids.TRAINING_STATUS)) belt.hasTrainingStatus()
        // Before subscribing, so any later change comes after it.
        val training = readOrNull(FtmsUuids.TRAINING_STATUS)?.let { TrainingStatus.parse(it) }?.also(belt::training)
        val features = readOrNull(FtmsUuids.FEATURE)?.let { FtmsFeatures.parse(it) }
        // A range no real treadmill reports (faulty or spoofed) is replaced by the walking pad's.
        val speed = readOrNull(FtmsUuids.SPEED_RANGE)?.let { SpeedRange.parse(it) }?.takeIf { it.isPlausible } ?: DEFAULT_SPEED
        val incline = readOrNull(FtmsUuids.INCLINE_RANGE)?.let { InclineRange.parse(it) }
        fun text(b: ByteArray?) = b?.toString(Charsets.UTF_8)?.trim { it <= ' ' }?.take(40)?.ifEmpty { null }
        info = MachineInfo(
            speed = speed, incline = incline, features = features,
            manufacturer = text(readOrNull(FtmsUuids.MANUFACTURER)),
            model = text(readOrNull(FtmsUuids.MODEL)),
            firmware = text(readOrNull(FtmsUuids.FIRMWARE_REVISION)),
            hasTrainingStatus = gatt.has(FtmsUuids.TRAINING_STATUS),
            // Machine Status (0x2ADA) is notify-only on FTMS machines: its next notification refreshes the target.
            initialTraining = training,
        )
        for (c in listOf(FtmsUuids.MACHINE_STATUS, FtmsUuids.TRAINING_STATUS, FtmsUuids.TREADMILL_DATA)) {
            if (gatt.has(c)) gatt.subscribe(c)
        }
        if (gatt.has(FtmsUuids.VENDOR_ERROR)) runCatching { gatt.subscribe(FtmsUuids.VENDOR_ERROR) }
        if (!gatt.has(FtmsUuids.CONTROL_POINT)) throw IOException("This machine has no FTMS control point")
        gatt.subscribe(FtmsUuids.CONTROL_POINT)
    }

    override suspend fun requestControl(): Boolean {
        val epoch = stopEpoch
        return commandLock.withLock { send(FtmsCommand.requestControl(), epoch) == ResultCode.SUCCESS }
    }

    override suspend fun start(guard: () -> Boolean): Boolean = command(FtmsCommand.startOrResume(), guard)

    override suspend fun startWithControl(guard: () -> Boolean): Boolean {
        val epoch = stopEpoch
        return commandLock.withLock {
            if (send(FtmsCommand.requestControl(), epoch) != ResultCode.SUCCESS) return@withLock false
            // The same epoch as the 00: a Stop since then drops the 07 inside the write lock.
            commandLocked(FtmsCommand.startOrResume(), epoch, guard)
        }
    }

    override suspend fun setSpeed(kmh: Double, guard: (Double) -> Boolean): Boolean {
        val bytes = FtmsCommand.setTargetSpeed(info.speed.clamp(kmh))
        val sent = speedIn(bytes)!!
        return command(bytes, guard = { guard(sent) })
    }

    override suspend fun pause(): Boolean = command(FtmsCommand.pause())

    /**
     * Stop never waits behind other commands: it skips the command queue, drops every command queued before it, and
     * is sent up to [STOP_ATTEMPTS] times (requesting control again on "not permitted").
     */
    override suspend fun stop(): Boolean {
        // Every non-Stop write queued from here on is dropped, so Stop takes the write lock next.
        stopEpoch++
        val seen = CompletableDeferred<ResultCode>()
        stoppedSeen = seen
        try {
            repeat(STOP_ATTEMPTS) {
                if (seen.isCompleted) return true
                // Each attempt gets a fresh marker: a lost answer to an earlier Stop can't swallow this one's. Only Stop
                // markers are dropped: a Pause still waiting keeps its place, so its "80 08" (which doesn't echo 01 / 02)
                // is never taken for Stop's success.
                synchronized(expects) { expects[FtmsOp.STOP_OR_PAUSE.code]?.removeAll { it.isStop } }
                when (send(FtmsCommand.stop(), alsoDone = seen)) {
                    ResultCode.SUCCESS -> return true
                    ResultCode.CONTROL_NOT_PERMITTED -> send(FtmsCommand.requestControl())
                    else -> Unit
                }
            }
            return seen.isCompleted
        } finally {
            stoppedSeen = null
        }
    }

    /** Sends [bytes]; on "not permitted" requests control and tries again, at most [CONTROL_RETRIES] times. */
    private suspend fun command(bytes: ByteArray, guard: () -> Boolean = { true }): Boolean {
        val epoch = stopEpoch
        return commandLock.withLock { commandLocked(bytes, epoch, guard) }
    }

    /** [command]'s body, under [commandLock], for a command that began at [epoch]. */
    private suspend fun commandLocked(bytes: ByteArray, epoch: Int, guard: () -> Boolean): Boolean {
        fun cancelled() = epoch != stopEpoch
        if (cancelled()) return false
        var result = send(bytes, epoch, guard)
        var retries = 0
        // The control re-request takes the same serialised path, at most twice.
        while (result == ResultCode.CONTROL_NOT_PERMITTED && retries < CONTROL_RETRIES && !cancelled() && guard()) {
            retries++
            if (send(FtmsCommand.requestControl(), epoch) != ResultCode.SUCCESS || cancelled()) return false
            result = send(bytes, epoch, guard)
        }
        return result == ResultCode.SUCCESS && !cancelled()
    }

    /**
     * One write and its response; null on a timeout, a failed write, a dropped link, or (with [epoch], every non-Stop
     * write) a Stop since the command began. The write is serialised by [writeLock]; the answer is awaited outside it.
     */
    private suspend fun send(
        bytes: ByteArray, epoch: Int? = null, guard: () -> Boolean = { true }, alsoDone: CompletableDeferred<ResultCode>? = null,
    ): ResultCode? {
        if (!gatt.connected.value) return null
        val op = bytes[0].toInt() and 0xFF
        val e = Expect(CompletableDeferred(), isStop = bytes.contentEquals(FtmsCommand.stop()))
        val speed = speedIn(bytes)
        var stopId = 0
        writeLock.withLock {
            // Checked inside the lock, immediately before the write: a Stop (or the caller's own state) since the
            // command began drops it.
            if (epoch != null && epoch != stopEpoch) return null
            if (!guard()) return null
            synchronized(expects) { expects.getOrPut(op) { ArrayDeque() }.addLast(e) }
            // Before the write, because it may arrive even if it seems to fail.
            speed?.let(belt::speedSent)
            if (bytes.contentEquals(FtmsCommand.pause())) belt.pauseSent()
            try {
                gatt.writeControlPoint(bytes)
                // After the write, so only a later reading can prove this Stop worked.
                if (e.isStop) stopId = belt.stopSent()
            } catch (x: IOException) {
                synchronized(expects) { expects[op]?.remove(e) }
                return null
            }
        }
        var answer: ControlResponse? = null
        try {
            val r = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) {
                if (alsoDone == null) e.answer.await().result
                else kotlinx.coroutines.selects.select<ResultCode> {
                    e.answer.onAwait { it.result }
                    alsoDone.onAwait { it }
                }
            }
            if (r != null) answer = ControlResponse(op, r)
        } finally {
            // Unanswered (timed out or cancelled): a tombstone for a while, so a late answer isn't taken for the next.
            if (answer == null || !e.answer.isCompleted) synchronized(expects) { e.staleUntil = now() + STALE_MS }
        }
        if (answer?.result == ResultCode.SUCCESS) {
            if (e.isStop) belt.stopConfirmed(stopId)
            speed?.let(belt::speedAccepted)
        }
        return answer?.result
    }

    /** The speed in a `02` command, exactly as written; null for any other. */
    private fun speedIn(bytes: ByteArray): Double? =
        if (bytes[0].toInt() == FtmsOp.SET_TARGET_SPEED.code) ((bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)) / 100.0 else null

    /** The oldest write waiting for [op]'s answer, skipping tombstones that are past their time. */
    private fun takeExpect(op: Int): Expect? = synchronized(expects) {
        val q = expects[op] ?: return null
        val t = now()
        while (q.isNotEmpty() && q.first().staleUntil < t) q.removeFirst()
        q.removeFirstOrNull()
    }

    override fun close() {
        router?.cancel()
        gatt.close()
    }

    companion object {
        const val RESPONSE_TIMEOUT_MS = 2_000L
        const val CONTROL_RETRIES = 2
        const val STOP_ATTEMPTS = 3
        /** How long a timed-out write's late answer is still expected (and swallowed). */
        const val STALE_MS = 5_000L
        /** A walking pad's range (FINDINGS §9), used when a machine doesn't report one. */
        val DEFAULT_SPEED = SpeedRange(1.0, 6.0, 0.5)

        /** Opens [gatt] and runs the start-up; closes it again if any step fails. */
        suspend fun open(gatt: FtmsGatt, scope: CoroutineScope, now: () -> Long): FtmsTreadmillLink {
            val link = FtmsTreadmillLink(gatt, now)
            try {
                link.startUp(scope)
            } catch (t: Throwable) {
                link.close()
                throw t
            }
            return link
        }
    }
}
