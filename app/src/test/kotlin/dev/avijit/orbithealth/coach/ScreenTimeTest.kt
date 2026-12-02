package dev.avijit.orbithealth.coach

import org.junit.Test

class ScreenTimeTotalsTest {
    @Test fun perAppTotalsAddUpToWholeMinutes() {
        org.junit.Assert.assertEquals(95, ScreenTime.totalMinutes(mapOf("a" to 60 * 60_000L, "b" to 35 * 60_000L + 59_000L, "c" to -5L)))
        org.junit.Assert.assertEquals(0, ScreenTime.totalMinutes(emptyMap()))
    }
}
