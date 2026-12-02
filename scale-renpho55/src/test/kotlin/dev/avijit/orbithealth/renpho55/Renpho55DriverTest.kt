package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingPacket
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleUser
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Renpho55DriverTest {
    private val now = Instant.parse("2027-01-15T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val sam = ScaleUser(Sex.FEMALE, LocalDate.of(1985, 6, 15), 165.0, 60.0)

    /** A scripted transport: records writes, lets the test push notifications and drop the link. */
    private class ScriptedTransport : RingTransport {
        val sent = mutableListOf<Pair<GattChar, ByteArray>>()
        val pushes = MutableSharedFlow<RingPacket>(extraBufferCapacity = 64)
        override val packets = pushes
        override val connected = MutableStateFlow(true)
        var failWrites = false
        override suspend fun write(bytes: ByteArray) = error("driver must name the characteristic")
        override suspend fun write(char: GattChar, bytes: ByteArray) {
            if (failWrites) throw IOException("gone")
            sent += char to bytes
        }
        override suspend fun read(char: GattChar) = throw UnsupportedOperationException()
        fun push(bytes: ByteArray, char: GattChar = Renpho55Family.NOTIFY) { pushes.tryEmit(RingPacket(char, bytes)) }
    }

    @Test fun fullSyntheticSession() = runTest {
        val transport = SyntheticScaleTransport(backgroundScope)
        val driver = Renpho55Driver(transport, clock, { ZoneId.of("Europe/London") })
        val events = mutableListOf<ScaleEvent>()
        driver.session(sam).collect { e -> events += e; if (e is ScaleEvent.Stored) e.ack() }

        // Handshake in the verified order, then one ack per stored record; nothing else.
        val cmds = transport.writes.map { Frame55.command(it) }
        assertEquals(listOf(0x97, 0x96, 0x90, 0x99, 0x99), cmds)
        assertArrayEquals(Commands55.time(now.epochSecond, 0), transport.writes[0])
        assertArrayEquals(Commands55.user(sam), transport.writes[1])
        assertArrayEquals(Commands55.unitKg(), transport.writes[2])
        transport.writes.forEach { assertTrue(WriteAllowlist.isAllowed(it)) }

        assertTrue(ScaleEvent.Ready in events)
        assertEquals(ScaleEvent.Battery(86), events.filterIsInstance<ScaleEvent.Battery>().single())
        val stored = events.filterIsInstance<ScaleEvent.Stored>().flatMap { it.records }
        assertEquals(listOf(72.9, 72.6), stored.map { it.kg })
        assertEquals(now.minusSeconds(86_400L * 2), stored[0].at)
        assertEquals(now.minusSeconds(86_400L), stored[1].at)
        val live = events.filterIsInstance<ScaleEvent.Live>()
        assertTrue(live.size >= 10)
        assertTrue(live.last().stable)
        assertTrue(live.first().kg < live.last().kg)
        val final = events.filterIsInstance<ScaleEvent.Final>().single()
        assertEquals(72.4, final.kg, 1e-9)
        assertEquals(512, final.impedanceOhm)
        assertEquals(23.6, final.vendorBmi!!, 1e-9)
        assertEquals(9, final.slot)
        assertTrue(events.indexOf(final) > events.indexOf(live.last()))
    }

    @Test fun timeSyncUsesTheLocalOffset() = runTest {
        val transport = SyntheticScaleTransport(backgroundScope)
        Renpho55Driver(transport, clock, { ZoneId.of("America/New_York") }).session(sam).collect { }
        assertArrayEquals(Commands55.time(now.epochSecond, -5 * 3600), transport.writes[0])
    }

    @Test fun realFinalFrameAndSplitOfflineRecordOverAScriptedLink() = runTest {
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { Renpho55Driver(t, clock).session(sam).collect { e -> events += e; if (e is ScaleEvent.Stored) e.ack() } }
        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, t.sent.size)
        t.sent.forEach { (char, _) -> assertEquals(Renpho55Family.WRITE, char) }

        Fragments55.split(0, SyntheticFrames.offline(68.0, 560, secondsAgo = 600)).forEach { t.push(it) }
        t.push(hexBytes("55aa18000d01010900001b76021900ee00a972"))
        t.push(SyntheticFrames.live(1.0), char = GattChar.sig("fff0", "fff1")) // other services are ignored
        advanceTimeBy(1_000); runCurrent()

        assertArrayEquals(Commands55.offlineAck(), t.sent.last().second)
        assertEquals(4, t.sent.size)
        val rec = events.filterIsInstance<ScaleEvent.Stored>().single().records.single()
        assertEquals(now.minusSeconds(600), rec.at)
        assertEquals(560, rec.impedanceOhm)
        assertNull(rec.vendorFatPct)
        val final = events.filterIsInstance<ScaleEvent.Final>().single()
        assertEquals(70.30, final.kg, 1e-9)
        assertEquals(537, final.impedanceOhm)
        assertEquals(16.9, final.vendorFatPct!!, 1e-9)
        assertTrue(events.none { it is ScaleEvent.Live })

        t.connected.value = false
        advanceTimeBy(100); runCurrent()
        assertTrue(job.isCompleted)
    }

    @Test fun storedRecordsAreAckedOnlyAfterTheCollectorSavesThem() = runTest {
        val t = ScriptedTransport()
        val pending = mutableListOf<ScaleEvent.Stored>()
        val job = launch { Renpho55Driver(t, clock).session(sam).collect { if (it is ScaleEvent.Stored) pending += it } }
        advanceTimeBy(1_000); runCurrent()
        Fragments55.split(0, SyntheticFrames.offline(68.0, 560, secondsAgo = 600)).forEach { t.push(it) }
        advanceTimeBy(1_000); runCurrent()
        assertEquals(1, pending.size)
        assertEquals(3, t.sent.size) // not acked: the save hasn't happened
        pending.single().ack()
        advanceTimeBy(500); runCurrent()
        assertEquals(4, t.sent.size)
        assertArrayEquals(Commands55.offlineAck(), t.sent.last().second)
        job.cancel()
    }

    @Test fun aDisconnectBeforeTheHandshakeEndsStillEndsTheSession() = runTest {
        val t = ScriptedTransport()
        t.connected.value = false
        val job = launch { Renpho55Driver(t, clock).session(sam).collect { } }
        advanceTimeBy(5_000); runCurrent()
        assertTrue(job.isCompleted)
    }

    @Test fun badFramesAreIgnored() = runTest {
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { Renpho55Driver(t, clock).session(sam).collect { events += it } }
        advanceTimeBy(1_000); runCurrent()
        val broken = hexBytes("55aa18000d01010900001b76021900ee00a973")
        t.push(broken)
        advanceTimeBy(100); runCurrent()
        assertTrue(events.none { it is ScaleEvent.Final })
        job.cancel()
    }

    @Test fun ackFailureAfterDisconnectIsSwallowed() = runTest {
        val t = ScriptedTransport()
        val job = launch { Renpho55Driver(t, clock).session(sam).collect { e -> if (e is ScaleEvent.Stored) e.ack() } }
        advanceTimeBy(1_000); runCurrent()
        t.failWrites = true
        Fragments55.split(0, SyntheticFrames.offline(68.0, 560, secondsAgo = 5)).forEach { t.push(it) }
        advanceTimeBy(500); runCurrent()
        t.connected.value = false
        advanceTimeBy(100); runCurrent()
        assertTrue(job.isCompleted)
        assertTrue(!job.isCancelled)
    }

    @Test fun matchesTheEsCs20mAdvertisement() {
        // Synthetic manufacturer data: maker 0004, type 0031, a placeholder MAC, firmware 0109.
        val data = hexBytes("0004" + "0031" + "000000000000" + "0109")
        val adv = RingAdvertisement("ES-CS20M", "00:00:00:00:00:01", manufacturerData = mapOf(0x1A10 to data), rssi = -55)
        val m = Renpho55Family.match(adv)!!
        assertEquals(95, m.confidence)
        assertEquals("ES-CS20M", m.modelName)
        assertEquals(0x31, Renpho55Family.deviceType(adv))
        // Another 55AA type: still ours, less sure.
        val other = adv.copy(manufacturerData = mapOf(0x1A10 to hexBytes("00040030000000000000")))
        assertEquals(40, Renpho55Family.match(other)!!.confidence) // unverified type: never auto-picked
        // TFT-display types use other frames.
        assertNull(Renpho55Family.match(adv.copy(manufacturerData = mapOf(0x1A10 to hexBytes("00040033000000000000")))))
        // Service only.
        val svc = RingAdvertisement(null, "x", serviceUuids = listOf("00001A10-0000-1000-8000-00805F9B34FB"), rssi = -70)
        assertEquals(30, Renpho55Family.match(svc)!!.confidence)
        assertNull(Renpho55Family.match(RingAdvertisement("TK5 1A2B", "y", rssi = -60)))
    }
}
