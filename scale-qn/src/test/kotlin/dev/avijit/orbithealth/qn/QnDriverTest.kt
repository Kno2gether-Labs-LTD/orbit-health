package dev.avijit.orbithealth.qn

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingPacket
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleRegistry
import dev.avijit.orbithealth.scale.ScaleUser
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QnDriverTest {
    private val now = Instant.parse("2027-01-15T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val sam = ScaleUser(Sex.FEMALE, LocalDate.of(1990, 3, 1), 165.0, 62.0)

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
        fun push(bytes: ByteArray, char: GattChar = QnFamily.NOTIFY) { pushes.tryEmit(RingPacket(char, bytes)) }
    }

    @Test fun fullSessionOnTheMainSet() = runTest {
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { QnDriver(t, clock).session(sam).collect { events += it } }
        runCurrent()
        assertTrue("nothing is written before the scale speaks", t.sent.isEmpty())

        t.push(SyntheticQn.scaleInfo())
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(QnFamily.WRITE_CONFIG, QnFamily.WRITE_TIME), t.sent.map { it.first })
        assertArrayEquals(CommandsQn.userAndUnit(0x21, Sex.FEMALE, 165.0, sam.birthDate, LocalDate.of(2027, 1, 15)), t.sent[0].second)
        assertArrayEquals(CommandsQn.time(0x21, now), t.sent[1].second)
        assertTrue(ScaleEvent.Ready in events)

        t.push(SyntheticQn.timeAck())
        advanceTimeBy(100); runCurrent()
        assertEquals(QnFamily.WRITE_TIME, t.sent[2].first)
        assertArrayEquals(CommandsQn.requestStored(0x21), t.sent[2].second)

        for (kg in listOf(20.0, 55.5, 69.9, 70.4)) t.push(SyntheticQn.measurement(kg, 0))
        repeat(3) { t.push(SyntheticQn.measurement(70.3, 2, imp1 = 512)) } // repeated until acked
        advanceTimeBy(100); runCurrent()

        val live = events.filterIsInstance<ScaleEvent.Live>()
        assertEquals(listOf(20.0, 55.5, 69.9, 70.4, 70.3), live.map { it.kg })
        assertTrue(live.last().stable)
        val final = events.filterIsInstance<ScaleEvent.Final>().single()
        assertEquals(70.3, final.kg, 1e-9)
        assertEquals(512, final.impedanceOhm)
        val acks = t.sent.filter { FrameQn.command(it.second) == FrameQn.CMD_FINAL_ACK }
        assertEquals(3, acks.size)
        acks.forEach { assertEquals(QnFamily.WRITE_CONFIG, it.first) }
        t.sent.forEach { assertTrue(QnWriteAllowlist.isAllowed(it.second)) }

        t.connected.value = false
        advanceTimeBy(100); runCurrent()
        assertTrue(job.isCompleted)
    }

    @Test fun altSetWritesEverythingToFff2() = runTest {
        val t = ScriptedTransport()
        val job = launch { QnDriver(t, clock).session(sam).collect { } }
        runCurrent()
        t.push(SyntheticQn.scaleInfo(), QnFamily.ALT_NOTIFY)
        advanceTimeBy(1_000); runCurrent()
        t.push(SyntheticQn.timeAck(), QnFamily.ALT_NOTIFY)
        // A frame on the other set is ignored once the alt set is chosen.
        t.push(SyntheticQn.measurement(70.0, 2, imp1 = 500), QnFamily.NOTIFY)
        advanceTimeBy(100); runCurrent()
        assertEquals(3, t.sent.size)
        t.sent.forEach { assertEquals(QnFamily.ALT_WRITE, it.first) }
        job.cancel()
    }

    @Test fun storedRecordsArriveOneByOneAndOldOrFutureOnesAreDropped() = runTest {
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { QnDriver(t, clock).session(sam).collect { events += it } }
        runCurrent()
        t.push(SyntheticQn.scaleInfo())
        advanceTimeBy(1_000); runCurrent()
        val day = 86_400L
        t.push(SyntheticQn.stored(1, 4, now.minusSeconds(2 * day), 71.2, 541))
        t.push(SyntheticQn.stored(2, 4, now.minusSeconds(day), 71.0, 0, 60_000))
        t.push(SyntheticQn.stored(3, 4, now.minusSeconds(400 * day), 71.1, 544)) // over a year old
        t.push(SyntheticQn.stored(4, 4, now.plusSeconds(day), 71.3, 545)) // in the future
        advanceTimeBy(100); runCurrent()
        val stored = events.filterIsInstance<ScaleEvent.Stored>()
        assertEquals("one event per record, as each arrives", listOf(1, 1), stored.map { it.records.size })
        val batch = stored.flatMap { it.records }
        assertEquals(listOf(71.2, 71.0), batch.map { it.kg })
        assertEquals(now.minusSeconds(2 * day), batch[0].at)
        assertEquals(541, batch[0].impedanceOhm)
        assertNull(batch[1].impedanceOhm)
        assertTrue(batch.all { it.slot == null })
        job.cancel()
    }

    @Test fun aStoredRecordIsHandedOverBeforeTheBatchEnds() = runTest {
        // Leaving Weigh in after the first of three records keeps that record.
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { QnDriver(t, clock).session(sam).collect { events += it } }
        runCurrent()
        t.push(SyntheticQn.scaleInfo())
        advanceTimeBy(1_000); runCurrent()
        t.push(SyntheticQn.stored(1, 3, now.minusSeconds(3600), 70.8, 530))
        advanceTimeBy(100); runCurrent()
        assertEquals(70.8, events.filterIsInstance<ScaleEvent.Stored>().single().records.single().kg, 1e-9)
        job.cancel()
    }

    @Test fun measurementsBeforeScaleInfoAndOtherCharacteristicsAreIgnored() = runTest {
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { QnDriver(t, clock).session(sam).collect { events += it } }
        runCurrent()
        t.push(SyntheticQn.measurement(70.0, 2, imp1 = 500))
        t.push(SyntheticQn.scaleInfo(), GattChar.sig("1a10", "2a10"))
        advanceTimeBy(500); runCurrent()
        assertTrue(events.isEmpty())
        assertTrue(t.sent.isEmpty())
        job.cancel()
    }

    @Test fun divisorTenFromScaleInfo() = runTest {
        val t = ScriptedTransport()
        val events = mutableListOf<ScaleEvent>()
        val job = launch { QnDriver(t, clock).session(sam).collect { events += it } }
        runCurrent()
        t.push(SyntheticQn.scaleInfo(divisor100 = false))
        advanceTimeBy(1_000); runCurrent()
        t.push(SyntheticQn.measurement(70.3, 1, imp1 = 520, divisor = 10))
        advanceTimeBy(100); runCurrent()
        assertEquals(70.3, events.filterIsInstance<ScaleEvent.Final>().single().kg, 1e-9)
        // State 1 is final but not acked (only state 2 is, as the vendor SDK does).
        assertTrue(t.sent.none { FrameQn.command(it.second) == FrameQn.CMD_FINAL_ACK })
        job.cancel()
    }

    @Test fun writeFailuresEndQuietlyOnDisconnect() = runTest {
        val t = ScriptedTransport()
        t.failWrites = true
        val job = launch { QnDriver(t, clock).session(sam).collect { } }
        runCurrent()
        t.push(SyntheticQn.scaleInfo())
        advanceTimeBy(1_000); runCurrent()
        t.connected.value = false
        advanceTimeBy(100); runCurrent()
        assertTrue(job.isCompleted)
        assertFalse(job.isCancelled)
    }

    @Test fun familyMatchesQnAdvertsBelowRenpho55() {
        val info = qnHex("1234" + "000000000000000000" + "31")
        val qn = RingAdvertisement("QN-Scale", "00:00:00:00:00:02", serviceUuids = listOf(QnFamily.SERVICE_MAIN.uppercase()), manufacturerData = mapOf(0xFFFF to info), rssi = -60)
        assertEquals(70, QnFamily.match(qn)!!.confidence)
        // Company 0xFFFF/0x01A8 plus FFE0/FFF0 but no QN-like name: a generic gadget as far as we know, never offered.
        val anon = qn.copy(name = null, serviceUuids = listOf(QnFamily.SERVICE_ALT), manufacturerData = mapOf(0x01A8 to info))
        assertTrue(QnFamily.match(anon)!!.confidence < ScaleRegistry.AUTO_PICK_CONFIDENCE)
        assertEquals("QN scale", QnFamily.match(anon)!!.modelName)
        for (gadget in listOf("LED Strip", "BT-Remote", "Smart Bulb", "QNAPish")) {
            val c = QnFamily.match(qn.copy(name = gadget))!!.confidence
            if (gadget.startsWith("QN")) assertEquals(70, c) else assertTrue(gadget, c < ScaleRegistry.AUTO_PICK_CONFIDENCE)
        }
        // Renpho's 55AA data on the same advert: never QN, so the owner's ES-CS20M always goes to 55AA.
        assertNull(QnFamily.match(qn.copy(manufacturerData = mapOf(0xFFFF to info, 0x1A10 to info))), "55AA wins")
        assertTrue(QnFamily.gattProfile.bufferEarlyNotifications)
        assertTrue(QnFamily.match(qn.copy(serviceUuids = emptyList()))!!.confidence < ScaleRegistry.AUTO_PICK_CONFIDENCE)
        assertNull(QnFamily.match(qn.copy(manufacturerData = emptyMap())), "a service alone is not enough")
        assertNull(QnFamily.match(RingAdvertisement("ES-CS20M", "x", manufacturerData = mapOf(0x1A10 to info), rssi = -50)))
        assertTrue(QnFamily.experimental)
        assertTrue(QnFamily.gattProfile.notifies.isEmpty())
        assertEquals(3, QnFamily.gattProfile.optionalNotifies.size)
        assertTrue(QnFamily.gattProfile.writes.none { it.service.startsWith("00001a10") })
    }

    private fun assertNull(value: Any?, why: String) = org.junit.Assert.assertNull(why, value)
}
