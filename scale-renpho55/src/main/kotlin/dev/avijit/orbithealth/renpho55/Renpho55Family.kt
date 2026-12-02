package dev.avijit.orbithealth.renpho55

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.GattProfile
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleFamily
import dev.avijit.orbithealth.scale.ScaleMatch

/**
 * Renpho scales that speak the "55 AA" protocol (Lefu-made hardware, e.g. the ES-CS20M with device type 00049).
 *
 * Advertisement: manufacturer data under company id 0x1A10: `[maker u16] [device type u16] [MAC] [firmware]`.
 * GATT: service 1A10 with notify 2A10 and write 2A11. The scale also exposes FFF0/FFF1–FFF3, its firmware-update
 * service: this family never subscribes or writes there ([gattProfile] lists 2A10/2A11 only).
 */
object Renpho55Family : ScaleFamily {
    const val ID = "renpho55"

    /**
     * Not yet: the 0x11 status byte at 10 has only ever read 0x64 (100) in real sessions, with no low-battery flag
     * found, so whether it is a falling percentage is unproven. Treated as unknown until a capture shows it drop.
     */
    override val batteryIsPercent: Boolean get() = false
    const val COMPANY_ID = 0x1A10
    /** Device type 0x0031 = "00049", the ES-CS20M variant the driver was verified on. */
    const val TYPE_ES_CS20M = 0x0031
    /** Types 00051 / 00054 are TFT-display scales with different time and unit frames: not supported. */
    val UNSUPPORTED_TYPES = setOf(51, 54)

    val SERVICE: String = RingAdvertisement.sigUuid("1a10")
    val NOTIFY = GattChar.sig("1a10", "2a10")
    val WRITE = GattChar.sig("1a10", "2a11")

    override val id = ID
    override val displayName = "Renpho scales"
    override val gattProfile = GattProfile(writes = listOf(WRITE), notifies = listOf(NOTIFY), writeWithResponse = true)
    override val vendorAppPackages = setOf("com.renpho.health")
    override val vendorAppName = "Renpho Health"

    /** The device type from the 0x1A10 manufacturer data, or null when absent. */
    fun deviceType(advertisement: RingAdvertisement): Int? {
        val data = advertisement.manufacturerData[COMPANY_ID] ?: return null
        if (data.size < 4) return null
        return data.u16(2)
    }

    override fun match(advertisement: RingAdvertisement): ScaleMatch? {
        val type = deviceType(advertisement)
        val name = advertisement.name?.trim().orEmpty()
        val label = name.ifEmpty { "Renpho scale" }
        return when {
            type == TYPE_ES_CS20M -> ScaleMatch(if (name.isEmpty()) "ES-CS20M" else name, 95)
            type != null && type in UNSUPPORTED_TYPES -> null
            // Other 55AA types are unverified: listed, never picked by themselves.
            type != null -> ScaleMatch(label, 40)
            advertisement.hasService(SERVICE) -> ScaleMatch(label, 30)
            else -> null
        }
    }

    override fun createDriver(transport: RingTransport): ScaleDriver = Renpho55Driver(transport)
}
