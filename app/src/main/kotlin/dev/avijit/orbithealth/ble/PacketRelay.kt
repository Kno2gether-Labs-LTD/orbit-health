package dev.avijit.orbithealth.ble

import dev.avijit.orbithealth.ring.RingPacket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription

/**
 * The transport's hot packet stream. With [bufferEarly] off (rings) it is a plain SharedFlow: packets nobody is
 * collecting are dropped, as before. With it on (a device that speaks first, e.g. a QN scale's 0x12 right after
 * notifications are enabled), packets that arrive before the first collector are kept (up to [EARLY_CAP]) and handed
 * to that collector first, in order, ahead of anything newer. Later collectors see only live packets.
 */
internal class PacketRelay(bufferEarly: Boolean) {
    private val shared = MutableSharedFlow<RingPacket>(extraBufferCapacity = 256)
    private val lock = Any()
    private val early = ArrayDeque<RingPacket>()
    @Volatile private var drained = !bufferEarly

    /** Called from the GATT callback thread. */
    fun emit(p: RingPacket) {
        if (!drained) {
            synchronized(lock) {
                if (!drained) {
                    if (early.size == EARLY_CAP) early.removeFirst()
                    early.addLast(p)
                    return
                }
            }
        }
        shared.tryEmit(p)
    }

    /**
     * Subscription registers on the SharedFlow before [onSubscription] runs, so once the early packets are taken (and
     * [drained] set, under the lock) every newer packet goes to the SharedFlow and reaches this collector after them.
     */
    val packets: Flow<RingPacket> = shared.onSubscription {
        if (drained) return@onSubscription
        val first = synchronized(lock) {
            val l = early.toList()
            early.clear()
            drained = true
            l
        }
        for (p in first) this@onSubscription.emit(p)
    }

    companion object {
        const val EARLY_CAP = 64
    }
}
