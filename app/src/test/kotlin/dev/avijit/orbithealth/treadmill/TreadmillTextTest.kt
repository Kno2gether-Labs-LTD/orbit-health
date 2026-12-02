package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.SessionTotals
import dev.avijit.orbithealth.ftms.Source
import dev.avijit.orbithealth.ftms.hexBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreadmillTextTest {
    private val totals = SessionTotals(3725, Source.INTEGRATED, 2468.0, Source.INTEGRATED, 3210, Source.ESTIMATED, 150.0, Source.MACHINE, 100.0, 2.0, 2.5)

    @Test fun clock() {
        assertEquals("0:00", TreadmillText.clock(0))
        assertEquals("9:05", TreadmillText.clock(545))
        assertEquals("1:02:05", TreadmillText.clock(3725))
    }

    @Test fun notificationShowsTimeDistanceStepsAndSpeed() {
        val s = TreadmillState(phase = Phase.RUNNING, mode = TreadmillMode.Desk(2.0), linkUp = true, beltKmh = 2.0, totals = totals)
        assertEquals("1:02:05 · 2.47 km · 3,210 steps (est.) · 2.0 km/h", TreadmillText.notificationLine(s))
        assertEquals("150 kcal", TreadmillText.kcal(s))
        assertEquals(TreadmillText.LINK_LOST, TreadmillText.notificationLine(s.copy(linkLost = true)))
        assertEquals("Desk walk", TreadmillText.title(s))
    }

    @Test fun notificationStopWorksLockedButFasterNeedsAnUnlock() {
        val running = TreadmillService.notificationActions(TreadmillState(phase = Phase.RUNNING, linkUp = true, beltKmh = 2.0))
        assertEquals(listOf("Stop" to false, "−0.5" to false, "+0.5" to true), running.map { it.label to it.needsUnlock })
        val ended = TreadmillService.notificationActions(TreadmillState(phase = Phase.ENDED, linkUp = true, beltKmh = 1.5))
        assertEquals("only Stop while the belt runs down", listOf("Stop"), ended.map { it.label })
        assertEquals(listOf("Stop"), TreadmillService.notificationActions(TreadmillState(phase = Phase.RUNNING, linkUp = true, stopping = true)).map { it.label })
    }

    @Test fun suggestionCard() {
        assertEquals("Next: 4.5 km/h · Brisk", TreadmillText.suggestion(Suggestion(1, 4.5, "Brisk")))
    }

    @Test fun scanKeepsTreadmillsOnly() {
        assertEquals(FoundTreadmill("Sam's walking pad", "treadmill-1", -60), TreadmillScanFilter.accept(FtmsAdvert("Sam's walking pad", "treadmill-1", -60, null)))
        assertEquals("Treadmill", TreadmillScanFilter.accept(FtmsAdvert(" ", "treadmill-1", -60, "010100".hexBytes()))!!.name)
        assertNull("an indoor bike", TreadmillScanFilter.accept(FtmsAdvert("Bike", "bike-1", -60, "012000".hexBytes())))
    }

    @Test fun unreachableIsSaidHonestly() {
        val stuck = TreadmillState(phase = Phase.ENDED, mode = TreadmillMode.Desk(2.0), beltKmh = 2.0, targetKmh = 2.0, mayBeMoving = true, totals = totals)
        assertEquals(TreadmillText.UNREACHABLE, TreadmillText.notificationLine(stuck))
        assertEquals("no old walk at a stale speed", "Treadmill", TreadmillText.notificationTitle(stuck))
        val actions = TreadmillService.notificationActions(stuck).map { it.action }
        assertEquals(listOf(TreadmillService.ACTION_STOP, TreadmillService.ACTION_CLEAR_ASK), actions)
        val live = TreadmillState(phase = Phase.RUNNING, mode = TreadmillMode.Desk(2.0), linkUp = true, beltKmh = 2.0, targetKmh = 2.0, totals = totals)
        assertEquals("Desk walk · 2.0 km/h", TreadmillText.notificationTitle(live))
        assertTrue(TreadmillService.notificationActions(live).none { it.action == TreadmillService.ACTION_CLEAR_ASK })
    }
}
