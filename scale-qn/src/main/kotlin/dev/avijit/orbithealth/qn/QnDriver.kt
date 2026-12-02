package dev.avijit.orbithealth.qn

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleUser
import dev.avijit.orbithealth.scale.StoredWeighIn
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * One session with a QN scale, in the vendor SDK's order: the scale speaks first with 0x12 (scale info: protocol byte
 * and weight divisor) on whichever notify set it has; the app answers 0x13 (unit kg, height, age, sex) then, 300 ms
 * later, 0x20 (time). The scale acks the time with 0x21 and the app asks for stored records with 0x22. From then on the
 * scale streams 0x10 measurements (each final one acked with 0x1F) and 0x23 stored records.
 *
 * The scale keeps no users and has no per-record ack: each stored record is handed over as its own [ScaleEvent.Stored]
 * the moment it arrives (so leaving Weigh in early loses none already received), and its [ScaleEvent.Stored.ack] does
 * nothing. A stored record dated in
 * the future or more than a year back is dropped, as the vendor SDK does.
 *
 * Every write goes through [QnWriteAllowlist] and only to the characteristic set the scale's 0x12 arrived on.
 */
class QnDriver(
    private val transport: RingTransport,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val timeGapMs: Long = TIME_GAP_MS,
) : ScaleDriver {

    /** Where each kind of frame goes on the set in use. */
    private data class Writes(val config: GattChar, val time: GattChar)

    override fun session(user: ScaleUser): Flow<ScaleEvent> = channelFlow {
        val outbox = Channel<Pair<GattChar, ByteArray>>(Channel.UNLIMITED)
        var writes: Writes? = null
        var protocol = 0
        var divisor = DecoderQn.DEFAULT_DIVISOR
        var lastFinalKg: Double? = null

        // One writer, so frames go out in order and spaced as the scale expects.
        val writer = launch {
            for ((char, frame) in outbox) {
                try {
                    QnWriteAllowlist.require(frame)
                    transport.write(char, frame)
                } catch (e: IOException) {
                    // The scale went away; the session ends on the disconnect.
                }
                if (frame[0].toInt() and 0xFF == FrameQn.CMD_USER_UNIT) delay(timeGapMs)
            }
        }

        val reader = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.packets.collect { packet ->
                val set = setFor(packet.char) ?: return@collect
                // Once a set is chosen, the other set's characteristics (e.g. an FFF0 update service) are ignored.
                if (writes != null && set != writes) return@collect
                val m = DecoderQn.decode(packet.bytes, divisor) ?: return@collect
                when (m) {
                    is MessageQn.ScaleInfo -> {
                        if (writes == null) {
                            writes = set
                            protocol = m.protocol
                            divisor = m.divisor
                            val today = clock.instant().atZone(zone()).toLocalDate()
                            outbox.send(set.config to CommandsQn.userAndUnit(protocol, user.sex, user.heightCm, user.birthDate, today))
                            outbox.send(set.time to CommandsQn.time(protocol, clock.instant()))
                            send(ScaleEvent.Ready)
                        }
                    }
                    is MessageQn.TimeAck -> writes?.let { outbox.send(it.time to CommandsQn.requestStored(protocol)) }
                    is MessageQn.Measurement -> {
                        if (writes == null || m.kg <= 0) return@collect
                        if (!m.final) {
                            send(ScaleEvent.Live(m.kg, stable = false))
                        } else {
                            // The scale repeats its final frame until acked; only the first becomes a result.
                            if (m.state == 2) outbox.send(writes!!.config to CommandsQn.finalAck(protocol))
                            if (lastFinalKg != m.kg) {
                                lastFinalKg = m.kg
                                send(ScaleEvent.Live(m.kg, stable = true))
                                send(ScaleEvent.Final(m.kg, m.impedanceOhm))
                            }
                        }
                    }
                    is MessageQn.Stored -> {
                        if (writes == null) return@collect
                        val now = clock.instant()
                        val plausible = m.kg > 0 && !m.at.isAfter(now.plusSeconds(60)) && Duration.between(m.at, now) <= MAX_STORED_AGE
                        if (plausible) send(ScaleEvent.Stored(listOf(StoredWeighIn(m.at, m.kg, m.impedanceOhm))))
                    }
                    is MessageQn.Other -> Unit
                }
            }
        }

        transport.connected.first { !it }
        reader.cancel()
        reader.join()
        outbox.close()
        writer.cancel()
    }

    /** The write set for a frame that arrived on [char]; null for characteristics this family never reads. */
    private fun setFor(char: GattChar): Writes? = when (char) {
        QnFamily.NOTIFY, QnFamily.INDICATE -> Writes(QnFamily.WRITE_CONFIG, QnFamily.WRITE_TIME)
        QnFamily.ALT_NOTIFY -> Writes(QnFamily.ALT_WRITE, QnFamily.ALT_WRITE)
        else -> null
    }

    companion object {
        /** The vendor SDK sends the time 300 ms after user and unit. */
        const val TIME_GAP_MS = 300L
        val MAX_STORED_AGE: Duration = Duration.ofDays(365)
    }
}
