package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.FtmsFeatures
import dev.avijit.orbithealth.ftms.InclineRange
import dev.avijit.orbithealth.ftms.MachineStatus
import dev.avijit.orbithealth.ftms.SpeedRange
import dev.avijit.orbithealth.ftms.TrainingStatus
import dev.avijit.orbithealth.ftms.TreadmillData
import dev.avijit.orbithealth.ftms.VendorError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** What start-up read from the machine. [speed] is the machine's range (a safe default when it has none). */
data class MachineInfo(
    val speed: SpeedRange,
    val incline: InclineRange? = null,
    val features: FtmsFeatures? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    val firmware: String? = null,
    /** The machine has Training Status (0x2AD3): its countdown and running states are trusted over the belt speed. */
    val hasTrainingStatus: Boolean = false,
    /** Training Status as read when the link opened (a reconnect refreshes the phase from it); null when unknown. */
    val initialTraining: TrainingStatus? = null,
)

/** Something the machine told us. [atMs] is the link's monotonic clock. */
sealed interface TreadmillEvent {
    data class Data(val atMs: Long, val data: TreadmillData) : TreadmillEvent
    data class Training(val status: TrainingStatus) : TreadmillEvent
    data class Machine(val status: MachineStatus) : TreadmillEvent
    data class Error(val error: VendorError) : TreadmillEvent
}

/**
 * One connected treadmill (FTMS over Bluetooth in the app; a fake in tests). Single use: after [connected] drops,
 * make a new one through [TreadmillConnector]. Each command returns true only when the machine answered "success".
 * The link itself never sends anything on its own: every command comes from [TreadmillSession], which only sends them
 * while a session is active on the phone and for a user action.
 */
interface TreadmillLink {
    val info: MachineInfo
    val connected: StateFlow<Boolean>
    val events: Flow<TreadmillEvent>
    /**
     * What this link knows about the belt. Each message updates it before its event is sent, so it's up to date even
     * while whoever collects [events] is busy.
     */
    val belt: BeltRecord

    /** `00`. */
    suspend fun requestControl(): Boolean
    /** `07`: start, or resume after a pause. [guard] is checked inside the write lock right before `07` goes out. */
    suspend fun start(guard: () -> Boolean = { true }): Boolean
    /**
     * `00` then `07` as one command: a Stop at any point in between drops the `07` (checked inside the write lock,
     * with [guard]), so the write order can never be 00, 08 01, 07.
     */
    suspend fun startWithControl(guard: () -> Boolean = { true }): Boolean
    /**
     * `02`, clamped to the machine's range. [guard] gets the exact speed being written, after clamping and rounding. It's
     * checked inside the write lock right before each write, including each retry.
     */
    suspend fun setSpeed(kmh: Double, guard: (Double) -> Boolean = { true }): Boolean
    /** `08 02`. */
    suspend fun pause(): Boolean
    /** `08 01`: goes ahead of any queued command, cancels queued speed changes, and retries. */
    suspend fun stop(): Boolean
    fun close()
}

/** Opens a link to the paired treadmill (connected, subscribed, not yet in control). Throws when it can't. */
fun interface TreadmillConnector {
    suspend fun connect(address: String): TreadmillLink
}

/** One notification from the GATT server. */
class GattValue(val characteristic: String, val value: ByteArray)

/**
 * The slice of a GATT client the FTMS link needs. The only write is to the Control Point: nothing else on a fitness
 * machine is ever written, and the forbidden services (FtmsUuids.isForbiddenService) are never touched.
 */
interface FtmsGatt {
    val connected: StateFlow<Boolean>
    /** Hot: values that arrive while nobody collects are dropped, so collect before subscribing. */
    val notifications: Flow<GattValue>
    /** Connects, discovers services and asks for MTU 512. */
    suspend fun open()
    fun has(characteristic: String): Boolean
    suspend fun read(characteristic: String): ByteArray
    /** Enables notifications or indications (whichever the characteristic offers). */
    suspend fun subscribe(characteristic: String)
    /** Writes [value] to 0x2AD9 with response. */
    suspend fun writeControlPoint(value: ByteArray)
    fun close()
}
