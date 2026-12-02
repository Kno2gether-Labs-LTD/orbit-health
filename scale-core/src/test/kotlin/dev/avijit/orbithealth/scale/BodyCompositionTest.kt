package dev.avijit.orbithealth.scale

import dev.avijit.orbithealth.ring.Sex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every formula of [OpenBiaModel] against the research's test vectors and hand-worked values (synthetic people). */
class BodyCompositionTest {
    private val m = OpenBiaModel
    private val eps = 1e-6

    @Test fun bmiIsWeightOverHeightSquared() {
        assertEquals(24.691358, m.bmi(80.0, 180.0), eps)
        assertEquals(22.038567, m.bmi(60.0, 165.0), eps)
    }

    @Test fun jebbTestVectors() {
        // Height in metres: male 180 cm / 80 kg / 40 y / 500 Ω → 20.8 %; female 165 / 60 / 40 / 550 → 27.8 %.
        assertEquals(20.8, m.jebbFatPct(180.0, 80.0, 40, 500.0, female = 0.0), 0.1)
        assertEquals(27.8, m.jebbFatPct(165.0, 60.0, 40, 550.0, female = 1.0), 0.1)
    }

    @Test fun wuFatFreeMass() {
        // 13.055 + 0.204·80 + 0.394·(32400/500) − 0.136·40 + 8.125
        assertEquals(57.5912, m.wuFfm(180.0, 80.0, 40, 500.0, male = 1.0), eps)
    }

    @Test fun woolcottFromWaist() {
        assertEquals(34.75, m.woolcottFatPct(165.0, 80.0, female = 1.0), eps)
        assertEquals(24.0, m.woolcottFatPct(180.0, 90.0, female = 0.0), eps)
    }

    @Test fun deurenbergFromBmi() {
        assertEquals(20.329630, m.deurenbergFatPct(m.bmi(80.0, 180.0), 30, male = 1.0), 1e-5)
        assertEquals(1.2 * 22.038567 + 0.23 * 40 - 5.4, m.deurenbergFatPct(m.bmi(60.0, 165.0), 40, male = 0.0), 1e-5)
    }

    @Test fun skeletalMuscle() {
        // Lee: 0.244·80 + 7.80·1.8 + 6.6 − 0.098·40 − 3.3
        assertEquals(32.94, m.leeMuscle(180.0, 80.0, 40, male = 1.0), eps)
        assertEquals(32.94 - 1.2, m.leeMuscle(180.0, 80.0, 40, male = 1.0, race = -1.2), eps)
        // Janssen: 0.401·64.8 + 3.825 − 0.071·30 + 5.102
        assertEquals(32.7818, m.janssenMuscle(180.0, 500.0, male = 1.0, age = 30), eps)
    }

    @Test fun bmrEquations() {
        assertEquals(1730.0, m.mifflin(80.0, 180.0, 40, male = 1.0), eps)
        assertEquals(1270.25, m.mifflin(60.0, 165.0, 40, male = 0.0), eps)
        assertEquals(1714.384, m.cunningham(62.24), eps)
    }

    @Test fun waistBands() {
        assertEquals(WaistBand.LOW, m.waistBand(0.39))
        assertEquals(WaistBand.HEALTHY, m.waistBand(0.40))
        assertEquals(WaistBand.HEALTHY, m.waistBand(0.499))
        assertEquals(WaistBand.INCREASED, m.waistBand(0.50))
        assertEquals(WaistBand.HIGH, m.waistBand(0.60))
    }

    @Test fun defaultEstimateUsesJebbMifflinAndLee() {
        val c = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 80.0, 500))
        assertEquals(FatMethod.IMPEDANCE, c.fatMethod)
        assertTrue(c.usedImpedance)
        val fat = m.jebbFatPct(180.0, 80.0, 40, 500.0, 0.0)
        assertEquals(fat, c.fatPct.value, eps)
        assertEquals(80 * (1 - fat / 100), c.fatFreeMassKg.value, eps)
        assertEquals(80 * fat / 100, c.fatMassKg.value, eps)
        assertEquals(80 * (1 - fat / 100) * 0.73 / 80 * 100, c.waterPct.value, eps)
        assertEquals(32.94, c.muscleMassKg!!.value, eps)           // BMI < 30 → Lee
        assertTrue(c.muscleMassKg!!.source.startsWith("Lee"))
        assertEquals(1730.0, c.bmrKcal.value, eps)
        assertNull(c.waistToHeight)
        assertTrue(c.fatPct.source.contains("10.1017/S0007114500000155"))
        assertEquals(OpenBiaModel.ACC_JEBB, c.fatPct.accuracy)
    }

    @Test fun massesCarryAKgAccuracy() {
        // Jebb's 4.1-point SD at 72 kg is about ±3 kg; a kg row never says "points".
        val c = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 72.0, 500))
        assertEquals("about ±3.0 kg (SD)", c.fatMassKg.accuracy)
        assertEquals("about ±3.0 kg (SD)", c.fatFreeMassKg.accuracy)
        assertEquals("about ±3.3 kg (SD)", m.estimate(BodyInput(Sex.MALE, 40, 180.0, 80.0, 500)).fatMassKg.accuracy)
        val wu = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 72.0, 500, fatEquation = FatEquation.WU_2015_EAST_ASIAN))
        assertEquals("about ±3.2 kg (SEE)", wu.fatFreeMassKg.accuracy)
        val bmi = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 72.0, null))
        assertTrue(bmi.fatMassKg.accuracy!!.endsWith("kg (SEE)"))
        listOf(c, wu, bmi).forEach { x -> listOf(x.fatMassKg, x.fatFreeMassKg).forEach { assertFalse(it.accuracy.orEmpty().contains("points")) } }
    }

    @Test fun eastAsianEquationIsOptIn() {
        val c = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 80.0, 500, fatEquation = FatEquation.WU_2015_EAST_ASIAN))
        assertEquals(57.5912, c.fatFreeMassKg.value, 1e-6)
        assertTrue(c.fatPct.source.startsWith("Wu"))
    }

    @Test fun athleticBmrUsesFatFreeMass() {
        val c = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 80.0, 500, bmrEquation = BmrEquation.CUNNINGHAM_ATHLETIC))
        assertEquals(370 + 21.6 * c.fatFreeMassKg.value, c.bmrKcal.value, eps)
    }

    @Test fun janssenOnlyWhenBmiIs30OrMore() {
        val c = m.estimate(BodyInput(Sex.MALE, 30, 170.0, 95.0, 450))
        assertTrue(c.bmi.value >= 30)
        assertEquals(m.janssenMuscle(170.0, 450.0, 1.0, 30), c.muscleMassKg!!.value, eps)
        assertTrue(c.muscleMassKg!!.source.contains("hand-to-foot"))
        assertNull(m.estimate(BodyInput(Sex.MALE, 30, 170.0, 95.0, null)).muscleMassKg)
    }

    @Test fun withoutImpedanceUsesWaistThenBmi() {
        val waist = m.estimate(BodyInput(Sex.FEMALE, 40, 165.0, 60.0, null, waistCm = 80.0))
        assertEquals(FatMethod.WAIST, waist.fatMethod)
        assertEquals(34.75, waist.fatPct.value, eps)
        assertEquals(80.0 / 165.0, waist.waistToHeight!!.ratio, eps)
        assertEquals(WaistBand.HEALTHY, waist.waistToHeight!!.band)
        val bmi = m.estimate(BodyInput(Sex.MALE, 30, 180.0, 80.0, null))
        assertEquals(FatMethod.BMI, bmi.fatMethod)
        assertFalse(bmi.usedImpedance)
        assertEquals(20.329630, bmi.fatPct.value, 1e-5)
        assertTrue(bmi.fatPct.source.startsWith("Deurenberg"))
    }

    @Test fun waistDoesNotOverrideImpedanceButStillGivesTheRatio() {
        val c = m.estimate(BodyInput(Sex.FEMALE, 40, 165.0, 60.0, 550, waistCm = 90.0))
        assertEquals(FatMethod.IMPEDANCE, c.fatMethod)
        assertEquals(WaistBand.INCREASED, c.waistToHeight!!.band)
    }

    @Test fun implausibleImpedanceIsTreatedAsNone() {
        assertFalse(m.estimate(BodyInput(Sex.FEMALE, 40, 165.0, 60.0, 0)).usedImpedance)
        assertFalse(m.estimate(BodyInput(Sex.FEMALE, 40, 165.0, 60.0, 65_000)).usedImpedance)
    }

    @Test fun unspecifiedSexAveragesTheSexTerms() {
        val c = m.estimate(BodyInput(Sex.UNSPECIFIED, 40, 170.0, 70.0, 520))
        assertEquals(m.jebbFatPct(170.0, 70.0, 40, 520.0, 0.5), c.fatPct.value, eps)
        assertEquals(m.mifflin(70.0, 170.0, 40, 0.5), c.bmrKcal.value, eps)
        assertNotNull(c.muscleMassKg)
    }

    @Test fun calibrationOffsetShiftsFatAndFatFreeMass() {
        val base = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 80.0, 500))
        val shifted = m.estimate(BodyInput(Sex.MALE, 40, 180.0, 80.0, 500, fatOffsetPct = -2.0))
        assertEquals(base.fatPct.value - 2.0, shifted.fatPct.value, eps)
        assertEquals(base.fatFreeMassKg.value + 1.6, shifted.fatFreeMassKg.value, eps)
        assertTrue(shifted.fatPct.source.contains("calibration"))
        assertEquals(base.muscleMassKg!!.value, shifted.muscleMassKg!!.value, eps)
    }

    @Test fun fatIsClampedToAPhysiologicalRange() {
        val lean = m.estimate(BodyInput(Sex.MALE, 20, 190.0, 60.0, 150))
        assertEquals(OpenBiaModel.MIN_FAT_PCT, lean.fatPct.value, eps)
        val high = m.estimate(BodyInput(Sex.FEMALE, 60, 150.0, 140.0, null, fatOffsetPct = 40.0))
        assertEquals(OpenBiaModel.MAX_FAT_PCT, high.fatPct.value, eps)
    }

    @Test fun everyEstimateCitesItsSource() {
        val c = m.estimate(BodyInput(Sex.FEMALE, 40, 165.0, 60.0, 600, waistCm = 75.0))
        listOfNotNull(c.fatPct, c.fatMassKg, c.fatFreeMassKg, c.waterPct, c.muscleMassKg, c.bmrKcal)
            .forEach { assertTrue(it.source, it.source.contains("doi:")) }
        assertTrue(c.waistToHeight!!.source.contains("doi:"))
        assertTrue(c.bmi.source.isNotBlank())
    }
}
