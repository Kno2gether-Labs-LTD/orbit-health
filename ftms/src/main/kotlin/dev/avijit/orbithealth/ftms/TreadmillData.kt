package dev.avijit.orbithealth.ftms

/** Expended energy (bit 7). Each part is null when the machine reports "not available" (0xFFFF / 0xFF). */
data class Energy(val totalKcal: Int?, val perHourKcal: Int?, val perMinuteKcal: Int?)

data class Incline(val inclinePct: Double, val rampDeg: Double)

data class ElevationGain(val positiveM: Double, val negativeM: Double)

/**
 * One Treadmill Data (0x2ACD) notification. Every field but [flags] is null when this frame doesn't carry it; with
 * "More Data" (bit 0) set, the speed is absent and arrives in another frame. [steps] is the vendor field at bit 13
 * (walking pads; not in the SIG spec).
 */
data class TreadmillData(
    override val flags: Int,
    val speedKmh: Double?,
    val averageSpeedKmh: Double? = null,
    val distanceM: Int? = null,
    val incline: Incline? = null,
    val elevation: ElevationGain? = null,
    val paceKmPerMin: Double? = null,
    val averagePaceKmPerMin: Double? = null,
    val energy: Energy? = null,
    val heartRate: Int? = null,
    val met: Double? = null,
    val elapsedSec: Int? = null,
    val remainingSec: Int? = null,
    val forceOnBeltN: Int? = null,
    val powerW: Int? = null,
    val steps: Int? = null,
    override val truncated: Boolean = false,
) : MachineData

/** Treadmill Data 0x2ACD (FINDINGS §2.3). */
object TreadmillDataParser : MachineDataParser<TreadmillData> {
    override val kind = MachineKind.TREADMILL
    override val characteristic = FtmsUuids.TREADMILL_DATA

    override fun parse(bytes: ByteArray): TreadmillData? {
        val f = FlagFields(bytes)
        if (!f.valid) return null
        val speed = f.field(0, inverted = true) { u16() }?.let { it / 100.0 }
        val avg = f.field(1) { u16() }?.let { it / 100.0 }
        val distance = f.field(2) { u24() }
        val incline = f.field(3) { s16()?.let { i -> s16()?.let { a -> Incline(i / 10.0, a / 10.0) } } }
        val elevation = f.field(4) { u16()?.let { p -> u16()?.let { n -> ElevationGain(p / 10.0, n / 10.0) } } }
        val pace = f.field(5) { u8() }?.let { it / 10.0 }
        val avgPace = f.field(6) { u8() }?.let { it / 10.0 }
        val energy = f.field(7) {
            val total = u16(); val hour = u16(); val minute = u8()
            if (minute == null) null else Energy(total.orNa(0xFFFF), hour.orNa(0xFFFF), minute.orNa(0xFF))
        }
        val hr = f.field(8) { u8() }
        val met = f.field(9) { u8() }?.let { it / 10.0 }
        val elapsed = f.field(10) { u16() }
        val remaining = f.field(11) { u16() }
        val forcePower = f.field(12) { s16()?.let { force -> s16()?.let { power -> force to power } } }
        val steps = f.field(13) { u24() }
        return TreadmillData(
            flags = f.flags, speedKmh = speed, averageSpeedKmh = avg, distanceM = distance, incline = incline,
            elevation = elevation, paceKmPerMin = pace, averagePaceKmPerMin = avgPace, energy = energy,
            heartRate = hr?.takeIf { it > 0 }, met = met, elapsedSec = elapsed, remainingSec = remaining,
            forceOnBeltN = forcePower?.first, powerW = forcePower?.second, steps = steps, truncated = f.truncated,
        )
    }

    private fun Int?.orNa(na: Int): Int? = this?.takeIf { it != na }
}
