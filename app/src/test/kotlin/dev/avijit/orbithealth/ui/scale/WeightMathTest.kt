package dev.avijit.orbithealth.ui.scale

import dev.avijit.orbithealth.data.BodyMeasurement
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.ring.UserProfile
import dev.avijit.orbithealth.scale.OpenBiaModel
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeightMathTest {
    private val now = Instant.parse("2027-01-15T08:00:00Z")
    private val profile = BodyProfile(Sex.MALE, LocalDate.of(1987, 1, 1), 180.0, 80.0)
    private var id = 0L
    private fun m(daysAgo: Long, kg: Double, ohm: Int? = 500) =
        BodyMeasurement(++id, now.minus(Duration.ofDays(daysAgo)), kg, ohm, null, null, "LIVE", "d", 9, false)

    @Test fun trendSmoothsAndComputesWeeklyChange() {
        val ms = (13L downTo 0L).map { d -> m(d, 80.0 - (13 - d) * 0.1) }
        val t = WeightMath.trend(ms, profile, OpenBiaModel, ZoneOffset.UTC, now)
        assertEquals(14, t.points.size)
        assertTrue(t.points.all { it.fatPct != null })
        // Smoothed weight fell about 0.7 kg week on week.
        assertEquals(-0.7, t.weightChange!!, 0.05)
        assertTrue(t.fatChange!! < 0)
    }

    @Test fun smallFatChangesAreSteady() {
        val ms = (13L downTo 0L).map { d -> m(d, 80.0, 500 + (d % 2).toInt()) }
        val t = WeightMath.trend(ms, profile, OpenBiaModel, ZoneOffset.UTC, now)
        assertFalse(t.fatChangeMeaningful)
    }

    @Test fun outliersAreMarked() {
        val ms = listOf(m(4, 80.0), m(3, 80.1), m(2, 79.9), m(1, 90.0), m(0, 80.0))
        val t = WeightMath.trend(ms, profile, OpenBiaModel, ZoneOffset.UTC, now)
        assertTrue(t.points[3].outlier)
    }

    @Test fun withoutAProfileThereIsNoFat() {
        val t = WeightMath.trend(listOf(m(1, 80.0), m(0, 80.2)), null, OpenBiaModel, ZoneOffset.UTC, now)
        assertNull(t.points.first().fatPct)
        assertNull(t.weightChange)
    }

    @Test fun signed() {
        assertEquals("+0.4", WeightMath.signed(0.41))
        assertEquals("−1.2", WeightMath.signed(-1.24))
        assertEquals("0.0", WeightMath.signed(0.01))
    }

    @Test fun profileNeedsHeightAndBirthday() {
        assertNull(BodyProfile.from(SettingsSnapshot(profile = UserProfile(180, 80, Sex.MALE, 40))))
        assertEquals(setOf(BodyProfile.Missing.HEIGHT, BodyProfile.Missing.BIRTHDAY), BodyProfile.missing(SettingsSnapshot()))
        val p = BodyProfile.from(SettingsSnapshot(profile = UserProfile(180, 80, Sex.MALE, 40), birthDate = LocalDate.of(1987, 6, 1), waistCm = 85.0))!!
        assertEquals(39, p.age(LocalDate.of(2027, 1, 15)))
        assertEquals(85.0, p.input(80.0, 500, LocalDate.of(2027, 1, 15)).waistCm!!, 0.0)
        assertEquals(9, p.scaleUser(null).slot)
    }
}
