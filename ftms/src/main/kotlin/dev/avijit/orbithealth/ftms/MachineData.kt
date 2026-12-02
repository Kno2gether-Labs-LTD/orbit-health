package dev.avijit.orbithealth.ftms

/** The FTMS machine types (the advert's Fitness Machine Type bits, in order). */
enum class MachineKind(val advertBit: Int) {
    TREADMILL(0), CROSS_TRAINER(1), STEP_CLIMBER(2), STAIR_CLIMBER(3), ROWER(4), INDOOR_BIKE(5),
}

/** One parsed machine-data notification. Each machine type has its own data class. */
sealed interface MachineData {
    val flags: Int
    /** The frame ended inside a field its flags announced (what came before is kept). */
    val truncated: Boolean
}

/**
 * A data characteristic's parser. To add a machine (indoor bike 0x2AD2, cross-trainer 0x2ACE, rower 0x2AD1): add its
 * data class implementing [MachineData], an object implementing this with a [FlagFields] walk, and list it in
 * [MachineDataParsers.ALL].
 */
interface MachineDataParser<T : MachineData> {
    val kind: MachineKind
    val characteristic: String
    fun parse(bytes: ByteArray): T?
}

object MachineDataParsers {
    val ALL: List<MachineDataParser<*>> = listOf(TreadmillDataParser)

    fun forCharacteristic(uuid: String): MachineDataParser<*>? = ALL.firstOrNull { it.characteristic.equals(uuid, ignoreCase = true) }
}

/**
 * Walks an FTMS data frame: u16 flags, then each present field in bit order. [field] reads a field only when its bit
 * says it is present ([inverted]: present when the bit is clear, as for bit 0 "More Data" and the speed).
 */
class FlagFields(bytes: ByteArray) {
    private val r = LeReader(bytes)
    val flags: Int = r.u16() ?: -1
    val valid: Boolean get() = flags >= 0
    val truncated: Boolean get() = r.overran

    fun has(bit: Int) = flags >= 0 && (flags shr bit) and 1 == 1

    fun <T> field(bit: Int, inverted: Boolean = false, read: LeReader.() -> T?): T? {
        if (!valid || r.overran) return null
        val present = if (inverted) !has(bit) else has(bit)
        if (!present) return null
        val v = r.read()
        return if (r.overran) null else v
    }
}
