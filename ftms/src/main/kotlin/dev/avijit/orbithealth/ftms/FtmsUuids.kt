package dev.avijit.orbithealth.ftms

/**
 * The FTMS service and characteristics we use (full lower-case UUID strings), the vendor ones seen on walking pads,
 * and the services Orbit must never touch (FINDINGS §2.1: OTA, the vendor "fff0"/"ae00"/"f8c0" and "MERACH").
 */
object FtmsUuids {
    private fun sig(short: String) = "0000$short-0000-1000-8000-00805f9b34fb"

    val SERVICE = sig("1826")
    val FEATURE = sig("2acc")
    val TREADMILL_DATA = sig("2acd")
    val CROSS_TRAINER_DATA = sig("2ace")
    val STEP_CLIMBER_DATA = sig("2acf")
    val STAIR_CLIMBER_DATA = sig("2ad0")
    val ROWER_DATA = sig("2ad1")
    val INDOOR_BIKE_DATA = sig("2ad2")
    val TRAINING_STATUS = sig("2ad3")
    val SPEED_RANGE = sig("2ad4")
    val INCLINE_RANGE = sig("2ad5")
    val RESISTANCE_RANGE = sig("2ad6")
    val HEART_RATE_RANGE = sig("2ad7")
    val POWER_RANGE = sig("2ad8")
    val CONTROL_POINT = sig("2ad9")
    val MACHINE_STATUS = sig("2ada")

    /** Vendor error codes (an LE integer; 7 = safety key, 15 = overheating), inside 0x1826 on some pads. */
    const val VENDOR_ERROR = "c4208999-8d92-bee1-4456-2068528eccf6"

    val DEVICE_INFORMATION = sig("180a")
    val MANUFACTURER = sig("2a29")
    val MODEL = sig("2a24")
    val HARDWARE_REVISION = sig("2a27")
    val FIRMWARE_REVISION = sig("2a26")
    val SOFTWARE_REVISION = sig("2a28")

    val CCCD = sig("2902")

    /** Services we never read, subscribe to or write: OTA and vendor channels. */
    private val FORBIDDEN_SERVICES = setOf(sig("fff0"), sig("ae00"), sig("f8c0"), "00010203-0405-0607-0809-0a0b0c0d1912")
    private const val MERACH_PREFIX = "59554c55"

    fun isForbiddenService(uuid: String): Boolean {
        val u = uuid.lowercase()
        return u in FORBIDDEN_SERVICES || u.startsWith(MERACH_PREFIX)
    }

    /** "2ad9" for a SIG UUID, else the UUID itself. */
    fun short(uuid: String): String {
        val u = uuid.lowercase()
        return if (u.startsWith("0000") && u.endsWith("-0000-1000-8000-00805f9b34fb")) u.substring(4, 8) else u
    }
}
