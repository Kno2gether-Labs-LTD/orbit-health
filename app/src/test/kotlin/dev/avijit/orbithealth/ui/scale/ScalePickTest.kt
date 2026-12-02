package dev.avijit.orbithealth.ui.scale

import dev.avijit.orbithealth.ble.FoundScale
import dev.avijit.orbithealth.qn.QnFamily
import dev.avijit.orbithealth.renpho55.Renpho55Family
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScalePickTest {
    private val gadget = FoundScale("QN-Scale", "00:00:00:00:00:09", -40, QnFamily.ID, "QN-Scale", 70, experimental = true)
    private val mine = FoundScale("ES-CS20M", "00:00:00:00:00:01", -70, Renpho55Family.ID, "ES-CS20M", 95)

    @Test fun theMostConfidentScaleInTheWindowWins() = runTest {
        // The QN-looking advert comes first and louder; the owner's ES-CS20M a second later still wins.
        val ads = flow { emit(gadget); delay(1_000); emit(mine); delay(10_000); emit(gadget) }
        assertEquals(mine, ScalePick.best(ads, 2_000))
    }

    @Test fun aScaleAfterTheWindowIsNotWaitedFor() = runTest {
        val ads = flow { emit(gadget); delay(5_000); emit(mine) }
        assertEquals(gadget, ScalePick.best(ads, 2_000))
        assertNull(ScalePick.best(emptyFlow(), 2_000))
    }

    @Test fun tiesGoToTheStrongerSignal() = runTest {
        val far = mine.copy(address = "00:00:00:00:00:02", rssi = -90)
        val ads = flow { emit(far); emit(mine) }
        assertEquals(mine, ScalePick.best(ads, 2_000))
    }
}
