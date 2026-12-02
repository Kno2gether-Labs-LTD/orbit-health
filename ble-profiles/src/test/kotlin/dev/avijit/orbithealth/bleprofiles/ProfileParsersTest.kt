package dev.avijit.orbithealth.bleprofiles

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Byte vectors built from the Bluetooth SIG GATT specification layouts (HRS 1.0, WSS 1.0, BLS 1.1). */
class ProfileParsersTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    // ---- 0x2A37 Heart Rate Measurement ----

    @Test fun heartRateUint8WithoutExtras() {
        val m = HeartRateProfile.parse(bytes(0x00, 72))!!
        assertEquals(72, m.bpm)
        assertNull(m.contact)
        assertNull(m.energyKj)
        assertTrue(m.rrMs.isEmpty())
    }

    @Test fun heartRateUint16WithContactEnergyAndRrIntervals() {
        // flags: uint16 (bit0) | contact supported (bit2) + detected (bit1) | energy (bit3) | RR (bit4) = 0x1F
        // HR 0x0096 = 150; energy 0x0102 = 258 kJ; RR 0x0200 = 512/1024 s = 500 ms, 0x0190 = 400/1024 s = 390.625 ms.
        val m = HeartRateProfile.parse(bytes(0x1F, 0x96, 0x00, 0x02, 0x01, 0x00, 0x02, 0x90, 0x01))!!
        assertEquals(150, m.bpm)
        assertEquals(true, m.contact)
        assertEquals(258, m.energyKj)
        assertEquals(listOf(500.0, 390.625), m.rrMs)
    }

    @Test fun heartRateContactSupportedButLost() {
        // bit2 set, bit1 clear: the strap is not touching skin.
        assertEquals(false, HeartRateProfile.parse(bytes(0x04, 60))!!.contact)
    }

    @Test fun heartRateTruncatedOrImplausibleIsNull() {
        assertNull(HeartRateProfile.parse(bytes()))
        assertNull(HeartRateProfile.parse(bytes(0x01, 0x50))) // says uint16, one byte
        assertNull(HeartRateProfile.parse(bytes(0x00, 0))) // 0 bpm: no reading
        // An odd trailing RR byte is ignored, not fatal.
        assertEquals(listOf(500.0), HeartRateProfile.parse(bytes(0x10, 70, 0x00, 0x02, 0x55))!!.rrMs)
    }

    // ---- 0x2A9D Weight Measurement ----

    @Test fun weightSiResolutionIsFiveGrams() {
        // 82.4 kg = 16480 * 0.005 = 0x4060.
        val m = WeightScaleProfile.parse(bytes(0x00, 0x60, 0x40))!!
        assertEquals(82.4, m.kg, 1e-9)
        assertNull(m.at)
        assertNull(m.userId)
    }

    @Test fun weightImperialIsConvertedFromHundredthsOfAPound() {
        // 181.60 lb = 18160 * 0.01 = 0x46F0 → 82.372 kg.
        val m = WeightScaleProfile.parse(bytes(0x01, 0xF0, 0x46))!!
        assertEquals(181.60 * 0.45359237, m.kg, 1e-9)
        assertEquals(181.6, m.lb!!, 1e-9)
    }

    @Test fun weightWithTimestampUserAndBmi() {
        // flags: timestamp (bit1) | user id (bit2) | BMI + height (bit3) = 0x0E; SI.
        // 70.0 kg = 14000 = 0x36B0; 2026-11-23 07:30:05 (year 0x07EA); user 1; BMI 22.9 = 229 = 0x00E5; height 1.750 m = 1750 = 0x06D6.
        val m = WeightScaleProfile.parse(bytes(0x0E, 0xB0, 0x36, 0xEA, 0x07, 11, 23, 7, 30, 5, 0x01, 0xE5, 0x00, 0xD6, 0x06))!!
        assertEquals(70.0, m.kg, 1e-9)
        assertEquals(LocalDateTime.of(2026, 11, 23, 7, 30, 5), m.at)
        assertEquals(1, m.userId)
        assertEquals(22.9, m.bmi!!, 1e-9)
        assertEquals(1.75, m.heightM!!, 1e-9)
    }

    @Test fun weightUnsuccessfulOrTruncatedIsNull() {
        assertNull(WeightScaleProfile.parse(bytes(0x00, 0xFF, 0xFF))) // 0xFFFF: measurement unsuccessful
        assertNull(WeightScaleProfile.parse(bytes(0x02, 0x60, 0x40, 0xEA))) // timestamp promised, cut short
        assertNull(WeightScaleProfile.parse(bytes(0x00, 0x60)))
        // A zero date (year 0) means "unknown": the weight still counts.
        assertNull(WeightScaleProfile.parse(bytes(0x02, 0x60, 0x40, 0, 0, 0, 0, 0, 0, 0))!!.at)
    }

    // ---- 0x2A35 Blood Pressure Measurement (SFLOAT values) ----

    @Test fun bloodPressureMmHgWithPulse() {
        // flags: pulse (bit2) = 0x04; 121 / 81 / 94 mmHg; pulse 72 (SFLOAT exponent 0).
        val m = BloodPressureProfile.parse(bytes(0x04, 121, 0x00, 81, 0x00, 94, 0x00, 72, 0x00))!!
        assertEquals(121.0, m.systolicMmHg, 1e-9)
        assertEquals(81.0, m.diastolicMmHg, 1e-9)
        assertEquals(94.0, m.meanArterialMmHg!!, 1e-9)
        assertEquals(72.0, m.pulseBpm!!, 1e-9)
    }

    @Test fun bloodPressureInKpaIsConvertedToMmHg() {
        // flags: kPa (bit0) | timestamp (bit1) | user (bit3) | status (bit4) = 0x1B.
        // 16.0 kPa = mantissa 160, exponent -1 = 0xF0A0; 10.7 kPa = 107e-1 = 0xF06B; MAP 12.4 kPa = 124e-1 = 0xF07C.
        val m = BloodPressureProfile.parse(
            bytes(0x1B, 0xA0, 0xF0, 0x6B, 0xF0, 0x7C, 0xF0, 0xEA, 0x07, 11, 23, 8, 0, 0, 0x02, 0x00, 0x00),
        )!!
        assertEquals(16.0 * BloodPressureProfile.MMHG_PER_KPA, m.systolicMmHg, 1e-9)
        assertEquals(10.7 * BloodPressureProfile.MMHG_PER_KPA, m.diastolicMmHg, 1e-6)
        assertEquals(LocalDateTime.of(2026, 11, 23, 8, 0, 0), m.at)
        assertEquals(2, m.userId)
        assertNull(m.pulseBpm)
    }

    @Test fun bloodPressureSpecialValuesAndTruncation() {
        // MAP 0x07FF = NaN (not measured) is allowed; systolic NaN is no reading.
        assertNull(BloodPressureProfile.parse(bytes(0x00, 121, 0x00, 81, 0x00, 0xFF, 0x07))!!.meanArterialMmHg)
        assertNull(BloodPressureProfile.parse(bytes(0x00, 0xFF, 0x07, 81, 0x00, 94, 0x00)))
        assertNull(BloodPressureProfile.parse(bytes(0x00, 121, 0x00, 81)))
        assertNull(BloodPressureProfile.parse(bytes(0x04, 121, 0x00, 81, 0x00, 94, 0x00, 72))) // pulse promised, cut short
    }

    @Test fun sfloatDecodesExponentsAndReservedValues() {
        assertEquals(121.0, Sfloat.decode(0x0079)!!, 1e-9)
        assertEquals(16.0, Sfloat.decode(0xF0A0)!!, 1e-9)
        assertEquals(-1.0, Sfloat.decode(0x0FFF)!!, 1e-9) // mantissa -1, exponent 0
        assertEquals(1200.0, Sfloat.decode(0x200C)!!, 1e-9) // 12e2
        for (special in listOf(0x07FF, 0x0800, 0x07FE, 0x0802, 0x0801)) assertNull(Sfloat.decode(special))
    }
}
