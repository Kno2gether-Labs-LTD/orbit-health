package dev.avijit.orbithealth.renpho55

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Reassembler55Test {
    private val offline = SyntheticFrames.offline(66.4, 548, secondsAgo = 1_200)
    private val live = SyntheticFrames.live(66.1)

    @Test fun wholeFramesPassThrough() {
        val r = Reassembler55()
        assertArrayEquals(live, r.feed(live).single())
    }

    @Test fun adAfFragmentsAreJoined() {
        val parts = Fragments55.split(3, offline)
        assertEquals(2, parts.size)
        assertEquals(0xAD, parts[0][0].toInt() and 0xFF)
        assertEquals(0xAF, parts[1][0].toInt() and 0xFF)
        val r = Reassembler55()
        assertTrue(r.feed(parts[0]).isEmpty())
        assertArrayEquals(offline, r.feed(parts[1]).single())
    }

    @Test fun threeFragmentsOutOfOrder() {
        val long = Frame55.build(0x19, ByteArray(40) { it.toByte() })
        val parts = Fragments55.split(7, long)
        assertEquals(listOf(0xAD, 0xAE, 0xAF), parts.map { it[0].toInt() and 0xFF })
        val r = Reassembler55()
        assertTrue(r.feed(parts[0]).isEmpty())
        assertTrue(r.feed(parts[2]).isEmpty())
        assertArrayEquals(long, r.feed(parts[1]).single())
    }

    @Test fun aLiveFrameBetweenFragmentsStillArrives() {
        // Seen on the real scale: a live weight lands between a record's AD and AF parts.
        val (first, last) = Fragments55.split(2, offline)
        val r = Reassembler55()
        assertTrue(r.feed(first).isEmpty())
        assertArrayEquals(live, r.feed(live).single())
        assertArrayEquals(offline, r.feed(last).single())
    }

    @Test fun interleavedGroups() {
        val other = SyntheticFrames.offline(70.0, 501, secondsAgo = 60)
        val a = Fragments55.split(0, offline)
        val b = Fragments55.split(1, other)
        val r = Reassembler55()
        assertTrue(r.feed(a[0]).isEmpty())
        assertTrue(r.feed(b[0]).isEmpty())
        assertArrayEquals(other, r.feed(b[1]).single())
        assertArrayEquals(offline, r.feed(a[1]).single())
    }

    @Test fun frameCutAcrossNotificationsByLength() {
        val r = Reassembler55()
        assertTrue(r.feed(offline.copyOfRange(0, 4)).isEmpty())   // not even the length yet
        assertTrue(r.feed(offline.copyOfRange(4, 15)).isEmpty())
        assertArrayEquals(offline, r.feed(offline.copyOfRange(15, offline.size)).single())
    }

    @Test fun aContinuationStartingWithAFragmentMarkerIsNotMistakenForOne() {
        // The second half of a cut frame happens to start with 0xAD.
        val frame = Frame55.build(0x42, byteArrayOf(1, 2, 3, 0xAD.toByte(), 0, 1, 5))
        val r = Reassembler55()
        assertTrue(r.feed(frame.copyOfRange(0, 8)).isEmpty())
        assertArrayEquals(frame, r.feed(frame.copyOfRange(8, frame.size)).single())
    }

    @Test fun twoFramesInOneNotification() {
        val r = Reassembler55()
        val out = r.feed(live + Commands55.offlineAck())
        assertEquals(2, out.size)
    }

    @Test fun garbageBeforeAHeaderIsSkipped() {
        val r = Reassembler55()
        assertArrayEquals(live, r.feed(byteArrayOf(0x01, 0x55, 0x02) + live).single())
        // A lone trailing 0x55 may be half a header.
        assertTrue(r.feed(byteArrayOf(0x55)).isEmpty())
        assertArrayEquals(live, r.feed(live.copyOfRange(1, live.size)).single())
    }

    @Test fun badChecksumIsDroppedAndTheNextFrameSurvives() {
        val broken = live.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val r = Reassembler55()
        assertArrayEquals(live, r.feed(broken + live).single())
        assertEquals(1, r.badChecksums)
    }

    @Test fun orphanFragmentsAreDropped() {
        val (first, last) = Fragments55.split(4, offline)
        val r = Reassembler55()
        // AE / AF with no AD for their group never open one.
        repeat(1_000) { assertTrue(r.feed(last).isEmpty()) }
        assertTrue(r.feed(byteArrayOf(0xAE.toByte(), 9, 1) + ByteArray(17)).isEmpty())
        assertEquals(0, r.openGroups)
        assertEquals(1_001, r.droppedFragments)
        // A proper AD → AF pair afterwards still works.
        assertTrue(r.feed(first).isEmpty())
        assertArrayEquals(offline, r.feed(last).single())
    }

    @Test fun oversizedGroupIsDropped() {
        val r = Reassembler55(maxPayload = 32)
        // An AD announcing far more parts than a 32-byte payload needs is refused outright.
        assertTrue(r.feed(byteArrayOf(0xAD.toByte(), 1, 200.toByte()) + ByteArray(17)).isEmpty())
        assertEquals(0, r.openGroups)
        // A plausible AD followed by a flood of oversized middle parts is dropped once it passes the frame size.
        assertTrue(r.feed(byteArrayOf(0xAD.toByte(), 2, 2) + ByteArray(17)).isEmpty())
        assertTrue(r.feed(byteArrayOf(0xAE.toByte(), 2, 1) + ByteArray(200)).isEmpty())
        assertEquals(0, r.openGroups)
        // Parts beyond the announced count drop the group too.
        val r2 = Reassembler55()
        assertTrue(r2.feed(byteArrayOf(0xAD.toByte(), 3, 2) + ByteArray(5)).isEmpty())
        repeat(3) { r2.feed(byteArrayOf(0xAE.toByte(), 3, 1) + ByteArray(5)) }
        assertEquals(0, r2.openGroups)
    }

    @Test fun openGroupCapHolds() {
        val r = Reassembler55()
        for (g in 0 until 50) assertTrue(r.feed(Fragments55.split(g, offline)[0]).isEmpty())
        assertEquals(Reassembler55.MAX_OPEN_GROUPS, r.openGroups)
        // The newest groups survive and still complete.
        assertArrayEquals(offline, r.feed(Fragments55.split(49, offline)[1]).single())
        // The oldest were evicted: their last part is now an orphan.
        assertTrue(r.feed(Fragments55.split(0, offline)[1]).isEmpty())
    }

    @Test fun resetClearsEverything() {
        val r = Reassembler55()
        r.feed(Fragments55.split(1, offline)[0])
        r.feed(offline.copyOfRange(0, 8))
        r.reset()
        assertEquals(0, r.openGroups)
        assertArrayEquals(live, r.feed(live).single())
    }

    @Test fun absurdLengthResyncs() {
        val r = Reassembler55()
        assertArrayEquals(live, r.feed(byteArrayOf(0x55, 0xAA.toByte(), 0x14, 0x7F, 0x7F) + live).single())
    }
}
