package dev.avijit.orbithealth.sensors

import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveHeartRateTest {
    @Test fun theStrapWinsWhileItSendsThenTheRingTakesOver() = runTest {
        val strap = flow { emit(120); emit(0); emit(122); throw IOException("strap out of range") }
        val ring = flowOf(118, 119)
        assertEquals(listOf(null, 120, 122, null, 118, 119, null), LiveHeartRate.of(listOf({ strap }, { ring })).toList())
    }

    @Test fun aStrapThatGoesQuietIsDroppedForTheRing() = runTest {
        val strap = flow { emit(130); delay(60_000); emit(131) }
        val ring = flowOf(125)
        assertEquals(listOf(null, 130, null, 125, null), LiveHeartRate.of(listOf({ strap }, { ring }), staleMs = 15_000).toList())
    }

    @Test fun noSourceMeansNoReading() = runTest {
        assertEquals(listOf<Int?>(null), LiveHeartRate.of(listOf({ null }, { null })).toList())
        // A source that can't start (the ring is busy) is skipped.
        assertEquals(listOf(null, 90, null), LiveHeartRate.of(listOf({ throw IOException("busy") }, { flowOf(90) })).toList())
        // Implausible numbers never show.
        assertEquals(listOf<Int?>(null, null), LiveHeartRate.of(listOf({ flowOf(5, 400) })).toList())
        // A quiet source that never sent anything is not waited on forever either.
        assertEquals(listOf<Int?>(null, null), LiveHeartRate.of(listOf({ flow<Int> { awaitCancellation() } }), staleMs = 1_000).toList())
    }
}
