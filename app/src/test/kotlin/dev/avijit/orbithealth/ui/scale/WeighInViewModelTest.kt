package dev.avijit.orbithealth.ui.scale

import dev.avijit.orbithealth.ble.FoundScale
import dev.avijit.orbithealth.ble.ScaleConnection
import dev.avijit.orbithealth.ble.ScaleScanFilter
import dev.avijit.orbithealth.ble.ScaleSource
import dev.avijit.orbithealth.ble.SimulatedScaleSource
import dev.avijit.orbithealth.prefs.PairedScale
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.renpho55.Renpho55Driver
import dev.avijit.orbithealth.renpho55.Renpho55Family
import dev.avijit.orbithealth.renpho55.SyntheticScaleTransport
import dev.avijit.orbithealth.renpho55.hexBytes
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.ring.UserProfile
import dev.avijit.orbithealth.scale.FatMethod
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.ScaleRegistry
import dev.avijit.orbithealth.scale.ScaleUser
import dev.avijit.orbithealth.scale.StoredWeighIn
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeighInViewModelTest {
    private val clock = Clock.fixed(Instant.parse("2027-01-15T07:30:00Z"), ZoneOffset.UTC)
    private val sam = SettingsSnapshot(profile = UserProfile(165, 61, Sex.FEMALE, 41), birthDate = LocalDate.of(1985, 6, 15))

    private inner class Harness(scope: CoroutineScope, initial: SettingsSnapshot, val source: ScaleSource, vendor: String? = null) {
        val settings = MutableStateFlow(initial)
        val finals = mutableListOf<ScaleEvent.Final>()
        var failSave = false
        val stored = mutableListOf<StoredWeighIn>()
        val paired = mutableListOf<PairedScale>()
        val weights = mutableListOf<Double>()
        val about = mutableListOf<AboutYou>()
        val vm = WeighInViewModel(
            WeighInDeps(
                settings = settings,
                source = { source },
                saveFinal = { f, _ -> finals += f; 1L },
                saveStored = { r, _ -> if (failSave) throw android.database.sqlite.SQLiteException("disk full"); stored += r; dev.avijit.orbithealth.data.StoredSaveResult(r.size, 0) },
                pairScale = { paired += it; settings.value = settings.value.copy(pairedScale = it) },
                saveBattery = {},
                saveAboutYou = { a ->
                    about += a
                    settings.value = settings.value.copy(profile = UserProfile(a.heightCm, 70, a.sex, 40), birthDate = a.birthDate)
                },
                saveWeight = { weights += it },
                latestKg = { null },
                vendorApp = { vendor },
                clock = clock,
                zone = ZoneOffset.UTC,
                lingerMs = 1_000,
            ),
            scope,
        )
    }

    /** A Bluetooth-like source over the synthetic scale (not flagged simulated). */
    private class FakeBle(private val scope: CoroutineScope, private val found: Flow<FoundScale>, private val fail: Boolean = false) : ScaleSource {
        override val simulated = false
        var opened = 0
        override fun find(paired: PairedScale?) = found
        override suspend fun open(found: FoundScale): ScaleConnection {
            opened++
            if (fail) throw IOException("133")
            val t = SyntheticScaleTransport(scope)
            return ScaleConnection(Renpho55Driver(t), t::close)
        }
    }

    private val paired = PairedScale(Renpho55Family.ID, "00:00:00:00:00:01", "ES-CS20M")
    private val scale = FoundScale("ES-CS20M", "00:00:00:00:00:01", -60, Renpho55Family.ID, "ES-CS20M", 95)

    /** backgroundScope work is not run by advanceUntilIdle: advance the clock past every timeout instead. */
    private fun TestScope.settle() { advanceTimeBy(200_000); runCurrent() }

    private fun TestScope.finish(h: Harness) { h.vm.open(); settle() }

    @Test fun simulatedSessionEndsWithAResultAndStoredRecords() = runTest {
        val h = Harness(backgroundScope, sam, SimulatedScaleSource(backgroundScope))
        finish(h)
        val done = h.vm.state.value.phase as WeighInPhase.Done
        assertEquals(72.4, done.result.kg, 1e-9)
        assertTrue(done.result.simulated)
        assertEquals(FatMethod.IMPEDANCE, done.result.composition.fatMethod)
        assertEquals(23.6, done.result.vendorBmi!!, 1e-9)
        assertEquals(2, h.vm.state.value.imported)
        assertEquals(86, h.vm.state.value.batteryPct)
        // The simulator is never stored, never pairs and never changes the profile's weight.
        assertTrue(h.finals.isEmpty())
        assertTrue(h.stored.isEmpty())
        assertTrue(h.paired.isEmpty())
        assertTrue(h.weights.isEmpty())
    }

    @Test fun reopeningDuringOrAfterAWeighInChangesNothing() = runTest {
        // A rotation or unfold recreates the screen, which calls open() again.
        val src = FakeBle(backgroundScope, flowOf(scale))
        val h = Harness(backgroundScope, sam.copy(pairedScale = paired), src)
        h.vm.open()
        advanceTimeBy(2_000); runCurrent()
        h.vm.open()
        settle()
        val done = h.vm.state.value.phase as WeighInPhase.Done
        h.vm.open()
        settle()
        assertEquals(done, h.vm.state.value.phase)
        assertEquals(1, src.opened)
        assertEquals(1, h.finals.size)
    }

    @Test fun firstScaleNeedsATapBeforeAnythingIsSent() = runTest {
        val src = FakeBle(backgroundScope, flowOf(scale))
        val h = Harness(backgroundScope, sam, src)
        finish(h)
        assertEquals(WeighInPhase.Confirm("ES-CS20M"), h.vm.state.value.phase)
        assertEquals(0, src.opened)
        h.vm.confirmPair(false)
        settle()
        assertEquals(WeighInCopy.NOT_MINE, (h.vm.state.value.phase as WeighInPhase.Failed).message)
        assertEquals(0, src.opened)
        assertTrue(h.paired.isEmpty())
    }

    @Test fun storedRecordsAreAckedOnlyAfterTheyAreSaved() = runTest {
        val order = mutableListOf<String>()
        val rec = StoredWeighIn(clock.instant().minusSeconds(600), 68.0, 560, slot = 0)
        val src = object : ScaleSource {
            override val simulated = false
            override fun find(paired: PairedScale?) = flowOf(scale)
            override suspend fun open(found: FoundScale) = ScaleConnection(object : ScaleDriver {
                override fun session(user: ScaleUser) = flowOf(ScaleEvent.Ready, ScaleEvent.Stored(listOf(rec)) { order += "ack" })
            }) {}
        }
        val h = Harness(backgroundScope, sam.copy(pairedScale = paired), src)
        val saving = h.vm
        finish(h)
        assertEquals(listOf(rec), h.stored)
        assertEquals(listOf("ack"), order)

        // A failing save (e.g. SQLite) shows an error instead of crashing, and never acks.
        order.clear()
        h.failSave = true
        saving.start(); settle()
        assertEquals(WeighInCopy.SAVE_FAILED, (h.vm.state.value.phase as WeighInPhase.Failed).message)
        assertTrue(order.isEmpty())
    }

    @Test fun aScaleIsPairedOnlyOnceItAnswersInItsProtocol() = runTest {
        // Something that looked like a scale but never spoke the protocol (no Ready, no reading) is never remembered.
        val silent = object : ScaleSource {
            override val simulated = false
            override fun find(paired: PairedScale?) = flowOf(scale)
            override suspend fun open(found: FoundScale) = ScaleConnection(object : ScaleDriver {
                override fun session(user: ScaleUser) = emptyFlow<ScaleEvent>()
            }) {}
        }
        val h = Harness(backgroundScope, sam, silent)
        finish(h)
        h.vm.confirmPair(true)
        settle()
        assertTrue(h.vm.state.value.phase is WeighInPhase.Failed)
        assertTrue(h.paired.isEmpty())
        // A real answer (Ready after a valid 0x12 / the handshake) pairs it.
        val talking = object : ScaleSource {
            override val simulated = false
            override fun find(paired: PairedScale?) = flowOf(scale)
            override suspend fun open(found: FoundScale) = ScaleConnection(object : ScaleDriver {
                override fun session(user: ScaleUser) = flowOf(ScaleEvent.Ready)
            }) {}
        }
        val h2 = Harness(backgroundScope, sam, talking)
        finish(h2)
        h2.vm.confirmPair(true)
        settle()
        assertEquals(listOf(PairedScale(Renpho55Family.ID, "00:00:00:00:00:01", "ES-CS20M")), h2.paired)
    }

    @Test fun liveWeightShowsWhileWeighing() = runTest {
        val h = Harness(backgroundScope, sam, SimulatedScaleSource(backgroundScope))
        h.vm.open()
        advanceTimeBy(2_000); runCurrent()
        val p = h.vm.state.value.phase
        assertTrue("$p", p is WeighInPhase.Weighing)
        assertNotNull((p as WeighInPhase.Weighing).kg)
        h.vm.stop()
    }

    @Test fun firstRealScaleIsPairedAndTheWeightGoesToTheProfile() = runTest {
        val src = FakeBle(backgroundScope, flowOf(scale))
        val h = Harness(backgroundScope, sam, src)
        finish(h)
        assertTrue(h.vm.state.value.phase is WeighInPhase.Confirm)
        h.vm.confirmPair(true)
        settle()
        assertTrue(h.vm.state.value.phase is WeighInPhase.Done)
        assertEquals(listOf(PairedScale(Renpho55Family.ID, scale.address, "ES-CS20M")), h.paired)
        assertEquals(listOf(72.4), h.weights)
        assertEquals(listOf(72.4), h.finals.map { it.kg })
        assertEquals(2, h.stored.size)
        // Weighing again does not pair twice.
        h.vm.start(); settle()
        assertEquals(1, h.paired.size)
    }

    @Test fun missingProfileAsksFirstThenRuns() = runTest {
        val h = Harness(backgroundScope, SettingsSnapshot(profile = UserProfile(170, 70, Sex.MALE, 37)), SimulatedScaleSource(backgroundScope))
        h.vm.open(); runCurrent()
        assertEquals(WeighInPhase.NeedsProfile, h.vm.state.value.phase)
        val form = h.vm.state.value.form
        assertEquals("170", form.height)
        assertEquals("1990", form.year)   // guessed from the age
        assertEquals(Sex.MALE, form.sex)

        h.vm.setForm(form.copy(height = "40"))
        h.vm.saveAboutYou()
        assertNotNull(h.vm.state.value.form.error)
        h.vm.setForm(form.copy(month = "2", day = "30"))
        h.vm.saveAboutYou()
        assertEquals("That date doesn't exist.", h.vm.state.value.form.error)

        h.vm.setForm(form.copy(year = "1989", month = "3", day = "12"))
        h.vm.saveAboutYou()
        settle()
        assertEquals(AboutYou(170, LocalDate.of(1989, 3, 12), Sex.MALE), h.about.single())
        assertTrue(h.vm.state.value.phase is WeighInPhase.Done)
    }

    @Test fun noScaleFound() = runTest {
        val h = Harness(backgroundScope, sam, FakeBle(backgroundScope, flow { kotlinx.coroutines.awaitCancellation() }), vendor = "Renpho Health")
        finish(h)
        val f = h.vm.state.value.phase as WeighInPhase.Failed
        assertEquals(WeighInCopy.notFound("Renpho Health"), f.message)
        assertEquals(WeighInCopy.vendorNote("Renpho Health"), h.vm.state.value.vendorNote)
        // An empty scan fails too (no NoSuchElementException escapes).
        val h2 = Harness(backgroundScope, sam, FakeBle(backgroundScope, emptyFlow()))
        finish(h2)
        assertTrue(h2.vm.state.value.phase is WeighInPhase.Failed)
    }

    @Test fun connectFailure() = runTest {
        val src = FakeBle(backgroundScope, flowOf(scale), fail = true)
        val h = Harness(backgroundScope, sam.copy(pairedScale = paired), src)
        finish(h)
        assertEquals(WeighInCopy.connectFailed(null), (h.vm.state.value.phase as WeighInPhase.Failed).message)
        assertTrue(h.paired.isEmpty())
    }

    @Test fun scaleSleepsBeforeAResult() = runTest {
        val src = object : ScaleSource {
            override val simulated = false
            override fun find(paired: PairedScale?) = flowOf(scale)
            override suspend fun open(found: FoundScale) = ScaleConnection(object : ScaleDriver {
                override fun session(user: ScaleUser) = flowOf(ScaleEvent.Ready, ScaleEvent.Live(30.0, false))
            }) {}
        }
        val h = Harness(backgroundScope, sam.copy(pairedScale = paired), src)
        finish(h)
        assertEquals(WeighInCopy.NO_RESULT, (h.vm.state.value.phase as WeighInPhase.Failed).message)
        assertTrue(h.finals.isEmpty())
    }

    @Test fun phaseLines() {
        assertEquals("Hold still…", phaseLine(WeighInPhase.Weighing(70.0, false), false))
        assertEquals("Settled", phaseLine(WeighInPhase.Weighing(70.0, true), false))
        assertEquals("Bluetooth is needed", phaseLine(WeighInPhase.Searching(null), true))
    }

    @Test fun scanFilterPicksSupportedScalesAndThePairedOneOnly() {
        val reg = ScaleRegistry(listOf(Renpho55Family))
        val adv = RingAdvertisement("ES-CS20M", "00:00:00:00:00:01", manufacturerData = mapOf(0x1A10 to hexBytes("00040031000000000000")), rssi = -60)
        val found = ScaleScanFilter(reg, null).accept(adv)!!
        assertEquals(Renpho55Family.ID, found.familyId)
        assertNull(ScaleScanFilter(reg, null).accept(RingAdvertisement("TK5", "x", rssi = -50)))
        val paired = PairedScale(Renpho55Family.ID, "00:00:00:00:00:02")
        assertNull(ScaleScanFilter(reg, paired).accept(adv))
        assertNotNull(ScaleScanFilter(reg, paired).accept(adv.copy(address = "00:00:00:00:00:02")))
    }
}
