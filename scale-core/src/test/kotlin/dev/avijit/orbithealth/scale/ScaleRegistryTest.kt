package dev.avijit.orbithealth.scale

import dev.avijit.orbithealth.ring.GattProfile
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.ring.Sex
import java.time.LocalDate
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ScaleRegistryTest {
    private class Fam(override val id: String, private val prefix: String, private val confidence: Int) : ScaleFamily {
        override val displayName = id
        override val gattProfile = GattProfile(emptyList(), emptyList(), true)
        override val vendorAppPackages = setOf("com.example.$id")
        override val vendorAppName = "App $id"
        override fun match(advertisement: RingAdvertisement) =
            if (advertisement.name.orEmpty().startsWith(prefix)) ScaleMatch("$id model", confidence) else null
        override fun createDriver(transport: RingTransport) = object : ScaleDriver {
            override fun session(user: ScaleUser) = emptyFlow<ScaleEvent>()
        }
    }

    private fun adv(name: String?) = RingAdvertisement(name, "00:11:22:33:44:55", rssi = -60)

    @Test fun mostConfidentFamilyWins() {
        val r = ScaleRegistry(listOf(Fam("a", "SC", 40), Fam("b", "SCALE", 90)))
        assertEquals("b", r.identify(adv("SCALE-1"))!!.family.id)
        assertEquals("a", r.identify(adv("SC-2"))!!.family.id)
        assertNull(r.identify(adv("Phone")))
        assertNull(r.identify(adv(null)))
    }

    @Test fun duplicateIdsAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { ScaleRegistry(listOf(Fam("a", "x", 1), Fam("a", "y", 2))) }
    }

    @Test fun vendorAppsAndNames() {
        val r = ScaleRegistry(listOf(Fam("a", "x", 1), Fam("b", "y", 2)))
        assertEquals(setOf("com.example.a", "com.example.b"), r.vendorAppPackages)
        assertEquals("App b", r.vendorAppName("com.example.b"))
        assertNull(r.vendorAppName("com.other"))
        assertNull(r.vendorAppName(null))
        assertEquals("a", r.family("a")!!.id)
        assertNull(r.family("zzz"))
    }

    @Test fun matchConfidenceIsBounded() {
        assertThrows(IllegalArgumentException::class.java) { ScaleMatch("x", 101) }
    }

    @Test fun scaleUserValidatesSlotAndBody() {
        val bday = LocalDate.of(1990, 1, 1)
        assertEquals(ScaleUser.GUEST_SLOT, ScaleUser(Sex.FEMALE, bday, 165.0, 60.0).slot)
        assertThrows(IllegalArgumentException::class.java) { ScaleUser(Sex.FEMALE, bday, 165.0, 60.0, slot = 10) }
        assertThrows(IllegalArgumentException::class.java) { ScaleUser(Sex.FEMALE, bday, 0.0, 60.0) }
    }
}
