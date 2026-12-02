package dev.avijit.orbithealth.ble

import dev.avijit.orbithealth.data.SyntheticAdverts
import dev.avijit.orbithealth.qn.QnFamily
import dev.avijit.orbithealth.renpho55.Renpho55Family
import dev.avijit.orbithealth.ring.GattProfile
import dev.avijit.orbithealth.scale.ScaleRegistry
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** QN scales have one of two characteristic sets: the link subscribes to whichever exists. */
class OptionalNotifiesTest {
    private class PartialGatt(private val present: Set<GattTarget>) : GattOps {
        lateinit var queue: GattQueue
        val subscribed = mutableListOf<GattTarget>()
        override fun writeCharacteristic(target: GattTarget, value: ByteArray, withResponse: Boolean) = false
        override fun readCharacteristic(target: GattTarget) = false
        override fun writeDescriptor(target: GattTarget): Boolean {
            if (target !in present) return false
            subscribed += target
            queue.onDescriptorComplete(0)
            return true
        }
    }

    private fun link(profile: GattProfile, present: Set<GattTarget>): Pair<GattProfileLink, PartialGatt> {
        val g = PartialGatt(present)
        val q = GattQueue(g).also { g.queue = it }
        return GattProfileLink(profile, q) to g
    }

    @Test fun subscribesToTheSetThatExists() = runTest {
        val alt = GattTarget.of(QnFamily.ALT_NOTIFY)
        val (l, g) = link(QnFamily.gattProfile, setOf(alt))
        l.subscribe()
        assertEquals(listOf(alt), g.subscribed)
        val main = setOf(GattTarget.of(QnFamily.NOTIFY), GattTarget.of(QnFamily.INDICATE))
        val (l2, g2) = link(QnFamily.gattProfile, main)
        l2.subscribe()
        assertEquals(main.toList(), g2.subscribed)
    }

    @Test fun failsWhenNoneExists() = runTest {
        val (l, _) = link(QnFamily.gattProfile, emptySet())
        try { l.subscribe(); fail("expected IOException") } catch (e: IOException) { }
    }

    @Test fun requiredNotifiesStillFailHard() = runTest {
        val (l, _) = link(Renpho55Family.gattProfile, emptySet())
        try { l.subscribe(); fail("expected IOException") } catch (e: IOException) { }
    }

    @Test fun registryPrefersRenpho55AndMarksQnExperimental() {
        val registry = ScaleRegistry(listOf(Renpho55Family, QnFamily))
        val filter = ScaleScanFilter(registry, null)
        val qn = filter.accept(SyntheticAdverts.qn())!!
        assertEquals(QnFamily.ID, qn.familyId)
        assertTrue(qn.experimental)
        val r55 = filter.accept(SyntheticAdverts.renpho55())!!
        assertEquals(Renpho55Family.ID, r55.familyId)
        assertTrue(!r55.experimental)
        // An advert carrying both markers goes to 55AA.
        assertEquals(Renpho55Family.ID, filter.accept(SyntheticAdverts.both())!!.familyId)
    }
}
