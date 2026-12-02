package dev.avijit.orbithealth.qn

import dev.avijit.orbithealth.ring.GattChar
import dev.avijit.orbithealth.ring.GattProfile
import dev.avijit.orbithealth.ring.RingAdvertisement
import dev.avijit.orbithealth.ring.RingTransport
import dev.avijit.orbithealth.scale.ScaleDriver
import dev.avijit.orbithealth.scale.ScaleFamily
import dev.avijit.orbithealth.scale.ScaleMatch

/**
 * Scales on the QN ("Qingniu"/Yolanda) connected protocol: the original QN-chip ES-CS20M (device type 00062) and many
 * other Renpho and QN-chip scales. Experimental: built from protocol notes and synthetic frames only.
 *
 * Advertisement: manufacturer data under company id 0xFFFF (or 0x01A8), with service FFE0 or FFF0.
 * GATT, one of two sets: notify FFE1, indicate FFE2, write FFE3 (user/unit, final ack) and FFE4 (time, stored-record
 * request); or notify FFF1 and write FFF2 for everything. Both notify sets are optional: the driver uses whichever set
 * the scale's first frame (0x12) arrives on.
 */
object QnFamily : ScaleFamily {
    const val ID = "qn"

    const val COMPANY_ID = 0xFFFF
    const val COMPANY_ID_ALT = 0x01A8

    val SERVICE_MAIN: String = RingAdvertisement.sigUuid("ffe0")
    val SERVICE_ALT: String = RingAdvertisement.sigUuid("fff0")

    val NOTIFY = GattChar.sig("ffe0", "ffe1")
    val INDICATE = GattChar.sig("ffe0", "ffe2")
    val WRITE_CONFIG = GattChar.sig("ffe0", "ffe3")
    val WRITE_TIME = GattChar.sig("ffe0", "ffe4")
    val ALT_NOTIFY = GattChar.sig("fff0", "fff1")
    val ALT_WRITE = GattChar.sig("fff0", "fff2")

    /** Names QN scales advertise ("QN-Scale", "Renpho…"): a stronger match than the company id alone. */
    private val NAME_HINTS = listOf("renpho", "scale", "yolanda")

    private fun qnName(name: String) = name.startsWith("QN", ignoreCase = true) || NAME_HINTS.any { name.contains(it, ignoreCase = true) }

    override val id = ID
    override val displayName = "QN scales (Renpho and others)"
    override val gattProfile = GattProfile(
        writes = listOf(WRITE_CONFIG, WRITE_TIME, ALT_WRITE),
        notifies = emptyList(),
        writeWithResponse = true,
        optionalNotifies = listOf(NOTIFY, INDICATE, ALT_NOTIFY),
        // The scale speaks first (0x12) as soon as notifications are on, possibly before the driver collects.
        bufferEarlyNotifications = true,
    )
    override val vendorAppPackages = setOf("com.renpho.health")
    override val vendorAppName = "Renpho Health"
    override val experimental: Boolean get() = true

    /**
     * Company id 0xFFFF is shared by countless cheap gadgets and FFE0/FFF0 are generic services, so only a QN-like name
     * on top of both is enough to be listed on its own (70). Without the name it is at most 40: shown for a scale that
     * is already paired, never offered by itself. An advertisement carrying Renpho's 0x1A10 data is never QN, so the
     * owner's 55AA ES-CS20M always goes to the 55AA family (95).
     */
    override fun match(advertisement: RingAdvertisement): ScaleMatch? {
        if (advertisement.manufacturerData.containsKey(RENPHO_55AA_COMPANY)) return null
        val company = advertisement.manufacturerData.keys.any { it == COMPANY_ID || it == COMPANY_ID_ALT }
        if (!company) return null
        val service = advertisement.hasService(SERVICE_MAIN) || advertisement.hasService(SERVICE_ALT)
        val name = advertisement.name?.trim().orEmpty()
        val label = name.ifEmpty { "QN scale" }
        val named = qnName(name)
        return when {
            service && named -> ScaleMatch(label, 70)
            service || named -> ScaleMatch(label, 40)
            else -> ScaleMatch(label, 20)
        }
    }

    /** Renpho's 55AA manufacturer data (Renpho55Family.COMPANY_ID), checked here without depending on that module. */
    const val RENPHO_55AA_COMPANY = 0x1A10

    override fun createDriver(transport: RingTransport): ScaleDriver = QnDriver(transport)
}
