package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleUser
import dev.avijit.orbithealth.scale.StoredWeighIn
import java.io.IOException
import java.time.Clock
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One session with a Renpho 55AA scale, the order the vendor app uses (verified on an ES-CS20M, type 00049):
 * notifications on 1A10/2A10 are already on (the transport subscribed), then time (0x97 01), user info (0x96, the
 * guest slot by default), unit (0x90, kg), each about 100 ms apart. From then on the scale streams live weights
 * (0x14), one final result (0x18) and any stored records (0x19), each acked with 0x99 01 once the app saved it.
 *
 * Every write goes through [WriteAllowlist] and only to [Renpho55Family.WRITE]; nothing else can reach the scale.
 */
class Renpho55Driver(
    private val transport: RingTransport,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val writeGapMs: Long = WRITE_GAP_MS,
) : ScaleDriver {

    override fun session(user: ScaleUser): Flow<ScaleEvent> = channelFlow {
        val reassembler = Reassembler55()
        val writeLock = Mutex()
        val acks = Channel<Unit>(Channel.UNLIMITED)
        // Acks wait for the handshake, so the scale always sees time, user and unit first.
        val handshakeDone = CompletableDeferred<Unit>()

        suspend fun write(frame: ByteArray) = writeLock.withLock {
            WriteAllowlist.require(frame)
            transport.write(Renpho55Family.WRITE, frame)
            delay(writeGapMs)
        }

        // Subscribe before the first write: the scale answers (and streams live weights) right away.
        val reader = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.packets.collect { packet ->
                if (packet.char != Renpho55Family.NOTIFY) return@collect
                for (frame in reassembler.feed(packet.bytes)) {
                    when (val m = Decoder55.decode(frame)) {
                        is Message55.Live -> send(ScaleEvent.Live(m.kg, m.stable))
                        is Message55.Final -> send(ScaleEvent.Final(m.kg, m.impedanceOhm, m.bmi, m.fatPct, m.slot))
                        is Message55.Offline -> {
                            val at = clock.instant().minusSeconds(m.secondsAgo ?: 0)
                            // Acked only when the collector has saved it (ack below), never before.
                            send(ScaleEvent.Stored(listOf(StoredWeighIn(at, m.kg, m.impedanceOhm, m.bmi, m.fatPct, m.slot))) { acks.trySend(Unit) })
                        }
                        is Message55.Status -> m.batteryPct?.let { send(ScaleEvent.Battery(it)) }
                        else -> Unit
                    }
                }
            }
        }
        val acker = launch {
            handshakeDone.await()
            for (ack in acks) {
                try {
                    write(Commands55.offlineAck())
                } catch (e: IOException) {
                    // The scale went away: it keeps the record and sends it again next time.
                }
            }
        }

        delay(writeGapMs)
        val now = clock.instant()
        write(Commands55.time(now.epochSecond, zone().rules.getOffset(now).totalSeconds))
        write(Commands55.user(user))
        write(Commands55.unitKg())
        handshakeDone.complete(Unit)
        send(ScaleEvent.Ready)

        // The scale ends the session by disconnecting (it sleeps a few seconds after someone steps off).
        transport.connected.first { !it }
        reader.cancel()
        reader.join()
        reassembler.reset()
        acks.close()
        acker.cancel()
    }

    companion object {
        /** The vendor app's write queue spaces frames at least 80 ms apart; 100 ms is what was verified. */
        const val WRITE_GAP_MS = 100L
    }
}
