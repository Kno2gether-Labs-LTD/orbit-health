package dev.avijit.orbithealth.ble

import dev.avijit.orbithealth.qn.QnFamily
import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.RingPacket
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A QN scale's 0x12 can arrive before the driver collects: kept for it. Rings keep dropping uncollected packets. */
class PacketRelayTest {
    private val c = GattChar.sig("ffe0", "ffe1")
    private fun p(b: Int) = RingPacket(c, byteArrayOf(b.toByte()))

    @Test fun earlyPacketsReachTheFirstCollectorInOrder() = runTest {
        val r = PacketRelay(bufferEarly = true)
        r.emit(p(1)); r.emit(p(2))
        val got = mutableListOf<Int>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { r.packets.collect { got += it.bytes[0].toInt() } }
        r.emit(p(3))
        runCurrent()
        assertEquals(listOf(1, 2, 3), got)
        // A second collector sees only what is new.
        val later = mutableListOf<Int>()
        val job2 = launch(start = CoroutineStart.UNDISPATCHED) { r.packets.collect { later += it.bytes[0].toInt() } }
        r.emit(p(4)); runCurrent()
        assertEquals(listOf(4), later)
        assertEquals(listOf(1, 2, 3, 4), got)
        job.cancel(); job2.cancel()
    }

    @Test fun theEarlyBufferIsBounded() = runTest {
        val r = PacketRelay(bufferEarly = true)
        repeat(PacketRelay.EARLY_CAP + 10) { r.emit(p(it)) }
        val got = mutableListOf<Int>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { r.packets.collect { got += it.bytes[0].toInt() } }
        runCurrent()
        assertEquals(PacketRelay.EARLY_CAP, got.size)
        assertEquals(10, got.first())
        job.cancel()
    }

    @Test fun ringBehaviourIsUnchanged() = runTest {
        val r = PacketRelay(bufferEarly = false)
        r.emit(p(1)) // nobody collecting: dropped, as before
        val got = mutableListOf<Int>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { r.packets.collect { got += it.bytes[0].toInt() } }
        r.emit(p(2)); runCurrent()
        assertEquals(listOf(2), got)
        job.cancel()
    }

    @Test fun onlyTheQnProfileBuffers() {
        assertTrue(QnFamily.gattProfile.bufferEarlyNotifications)
        assertTrue(!dev.avijit.orbithealth.renpho55.Renpho55Family.gattProfile.bufferEarlyNotifications)
        assertTrue(!dev.avijit.orbithealth.ycbt.YcbtFamily.gattProfile.bufferEarlyNotifications)
    }
}
