package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.ring.Sex
import org.junit.Assert.assertEquals
import org.junit.Test

class KcalGuideTest {
    @Test fun mifflinTimesActivityWithTheGoalAdjustment() {
        // Sam: 80 kg, 180 cm, 35, male: BMR 10*80 + 6.25*180 - 5*35 + 5 = 1755.
        val maintain = KcalGuide.daily(80.0, 180.0, 35, Sex.MALE, 8000, setOf(GoalKind.MAINTAIN))
        assertEquals(1755, maintain.bmr)
        assertEquals(1.55, maintain.factor, 0.0)
        assertEquals(0, maintain.adjustment)
        assertEquals(2720, maintain.kcal) // 1755 * 1.55 = 2720.25
        assertEquals(2320, KcalGuide.daily(80.0, 180.0, 35, Sex.MALE, 8000, setOf(GoalKind.LOSE_FAT)).kcal)
        assertEquals(2970, KcalGuide.daily(80.0, 180.0, 35, Sex.MALE, 8000, setOf(GoalKind.BUILD_MUSCLE)).kcal)
        assertEquals(0, KcalGuide.adjustment(setOf(GoalKind.LOSE_FAT, GoalKind.BUILD_MUSCLE)))
        assertEquals("BMR 1,755 × 1.55, −400 for fat loss", KcalGuide.daily(80.0, 180.0, 35, Sex.MALE, 8000, setOf(GoalKind.LOSE_FAT)).why)
    }

    @Test fun womenAndTheFloor() {
        // 60 kg, 165 cm, 30, female: 600 + 1031.25 - 150 - 161 = 1320.25.
        val g = KcalGuide.daily(60.0, 165.0, 30, Sex.FEMALE, 3000, setOf(GoalKind.LOSE_FAT))
        assertEquals(1320, g.bmr)
        assertEquals(1.2, g.factor, 0.0)
        assertEquals(KcalGuide.FLOOR, KcalGuide.daily(45.0, 150.0, 70, Sex.FEMALE, 1000, setOf(GoalKind.LOSE_FAT)).kcal)
    }

    @Test fun activityFactors() {
        assertEquals(1.375, KcalGuide.activityFactor(null), 0.0)
        assertEquals(1.2, KcalGuide.activityFactor(4999), 0.0)
        assertEquals(1.725, KcalGuide.activityFactor(12_000), 0.0)
        assertEquals(1.9, KcalGuide.activityFactor(20_000), 0.0)
    }
}
