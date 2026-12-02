package dev.avijit.orbithealth.treadmill

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.ftms.BodyStats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** TreadmillFeature.forget() itself (not only the hub card's button) refuses while the belt may be moving. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
// A plain Application: OrbitApp would build its own TreadmillFeature (and DataStore) on the same file.
@org.robolectric.annotation.Config(application = android.app.Application::class)
class TreadmillFeatureForgetTest {
    @Test fun forgetRefusesWhileTheBeltMayMoveOrAStopIsLatched() = runTest {
        val link = FakeTreadmillLink()
        val connector = FakeConnector(link)
        val feature = TreadmillFeature(
            ApplicationProvider.getApplicationContext<Context>(),
            training = { error("not used") }, insights = { null }, body = { BodyStats(null, null, null) }, care = FakeCareGate(),
            connector = connector, dispatcher = StandardTestDispatcher(testScheduler), now = { testScheduler.currentTime },
        )
        feature.store.pair(PairedTreadmill("treadmill-1", "Sam's walking pad"))
        feature.session.connect("treadmill-1"); runCurrent()

        // The belt is moving.
        link.speed(0, 1.5); runCurrent()
        assertFalse(feature.forget())
        assertNotNull("still paired", feature.store.current().paired)

        // Out of reach with a Stop latched (and the belt's state unknown).
        connector.fail = true
        link.connected.value = false; runCurrent()
        feature.session.stop(); runCurrent()
        assertTrue(feature.session.state.value.stopLatched)
        assertFalse(feature.forget())
        assertNotNull(feature.store.current().paired)

        // The user confirms they stopped it at the console: now Forget works.
        feature.clearStuck(); runCurrent()
        assertTrue(feature.forget())
        assertNull(feature.store.current().paired)
    }
}
