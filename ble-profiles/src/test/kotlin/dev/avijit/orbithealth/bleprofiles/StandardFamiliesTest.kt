package dev.avijit.orbithealth.bleprofiles

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingPacket
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleUser
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class StandardFamiliesTest {
    private fun adv(vararg services: String, name: String? = "Sam's strap") =
        RingAdvertisement(name, "AA:BB:CC:DD:EE:FF", services.map { RingAdvertisement.sigUuid(it) }, emptyMap(), -60)

    private class FakeTransport : RingTransport {
        val flow = MutableSharedFlow<RingPacket>(extraBufferCapacity = 16)
        override val packets = flow
        override suspend fun write(bytes: ByteArray) = error("write-less")
        override suspend fun write(char: GattChar, bytes: ByteArray) = error("write-less")
        override suspend fun read(char: GattChar): ByteArray = error("not used")
        override val connected = kotlinx.coroutines.flow.MutableStateFlow(true)
    }

    @Test fun eachStandardServiceIsClaimedByItsFamily() {
        assertEquals(HeartRateStrapFamily, SensorRegistry.STANDARD.identify(adv("180d"))!!.family)
        assertEquals(BloodPressureCuffFamily, SensorRegistry.STANDARD.identify(adv("1810", "180a"))!!.family)
        assertNull(SensorRegistry.STANDARD.identify(adv("181d")))
        assertEquals("Sam's strap", StandardWeightScaleFamily.match(adv("181d"))!!.modelName)
        assertEquals("Bluetooth scale", StandardWeightScaleFamily.match(adv("181d", name = null))!!.modelName)
        assertNull(StandardWeightScaleFamily.match(adv("180d")))
    }

    @Test fun strapReadingsComeFromTheMeasurementCharacteristicOnly() = runTest {
        val t = FakeTransport()
        val got = mutableListOf<Int>()
        val job = launch { HeartRateStrapFamily.readings(t).take(2).collect { got += it.bpm } }
        yield()
        t.flow.emit(RingPacket(GattChar.sig("180f", "2a19"), byteArrayOf(80))) // battery: ignored
        t.flow.emit(RingPacket(HeartRateStrapFamily.MEASUREMENT, byteArrayOf(0x00, 72)))
        t.flow.emit(RingPacket(HeartRateStrapFamily.MEASUREMENT, byteArrayOf(0x00, 0))) // no reading: skipped
        t.flow.emit(RingPacket(HeartRateStrapFamily.MEASUREMENT, byteArrayOf(0x00, 75)))
        job.join()
        assertEquals(listOf(72, 75), got)
    }

    @Test fun cuffReadingsAreParsed() = runTest {
        val t = FakeTransport()
        val job = launch { assertEquals(121.0, BloodPressureCuffFamily.readings(t).first().systolicMmHg, 1e-9) }
        yield()
        t.flow.emit(RingPacket(BloodPressureCuffFamily.MEASUREMENT, byteArrayOf(0x00, 121, 0x00, 81, 0x00, 94, 0x00)))
        job.join()
    }

    @Test fun aStandardScaleSessionEmitsReadyThenWeightOnlyFinals() = runTest {
        val t = FakeTransport()
        val user = ScaleUser(Sex.MALE, LocalDate.of(1986, 3, 14), 180.0, 82.0)
        val events = mutableListOf<ScaleEvent>()
        val job = launch { StandardWeightScaleFamily.createDriver(t).session(user).take(2).toList(events) }
        yield()
        t.flow.emit(RingPacket(StandardWeightScaleFamily.MEASUREMENT, byteArrayOf(0x00, 0xFF.toByte(), 0xFF.toByte()))) // unsuccessful
        t.flow.emit(RingPacket(StandardWeightScaleFamily.MEASUREMENT, byteArrayOf(0x00, 0x60, 0x40)))
        job.join()
        assertEquals(ScaleEvent.Ready, events[0])
        assertEquals(ScaleEvent.Final(82.4, null), events[1])
    }

    @Test fun aStandardScaleRanksBelowVendorServiceClaims() {
        assertEquals(30, StandardWeightScaleFamily.match(adv("181d"))!!.confidence)
    }

    @Test fun storedFramesWithATimeOrUserAreStoredNotTodaysWeighIn() = runTest {
        val t = FakeTransport()
        val now = java.time.Instant.parse("2026-11-23T08:00:00Z")
        val driver = StandardWeightScaleDriver(t, java.time.Clock.fixed(now, java.time.ZoneOffset.UTC), { java.time.ZoneOffset.UTC })
        val events = mutableListOf<ScaleEvent>()
        val user = ScaleUser(Sex.MALE, LocalDate.of(1986, 3, 14), 180.0, 82.0)
        val job = launch { driver.session(user).take(4).toList(events) }
        yield()
        assertTrue(events.isEmpty()) // no Ready before a valid frame
        // Yesterday 07:00, user 1 (flags: time + user): 82.4 kg.
        t.flow.emit(RingPacket(StandardWeightScaleFamily.MEASUREMENT, byteArrayOf(0x06, 0x60, 0x40, 0xEA.toByte(), 0x07, 11, 22, 7, 0, 0, 1)))
        // User index only: stored at receipt.
        t.flow.emit(RingPacket(StandardWeightScaleFamily.MEASUREMENT, byteArrayOf(0x04, 0x60, 0x40, 2)))
        // Timed a minute ago: today's weigh-in.
        t.flow.emit(RingPacket(StandardWeightScaleFamily.MEASUREMENT, byteArrayOf(0x02, 0x60, 0x40, 0xEA.toByte(), 0x07, 11, 23, 7, 59, 0)))
        job.join()
        assertEquals(ScaleEvent.Ready, events[0])
        val yesterday = (events[1] as ScaleEvent.Stored).records.single()
        assertEquals(java.time.Instant.parse("2026-11-22T07:00:00Z"), yesterday.at)
        assertEquals(1, yesterday.slot)
        assertEquals(82.4, yesterday.kg, 0.001)
        assertEquals(now, (events[2] as ScaleEvent.Stored).records.single().at)
        assertEquals(ScaleEvent.Final(82.4, null), events[3])
    }
}
