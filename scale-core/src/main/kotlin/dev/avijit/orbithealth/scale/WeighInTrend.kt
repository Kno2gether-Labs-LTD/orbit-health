package dev.avijit.orbithealth.scale

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/** One stored weigh-in as the trend needs it. */
data class RawWeighIn(val at: Instant, val kg: Double, val impedanceOhm: Int?)

/** A weigh-in with its 7-day medians and whether it was flagged as an outlier. */
data class SmoothedWeighIn(
    val raw: RawWeighIn,
    val kg: Double,
    /** Median impedance of the window; null when no reading in it had one. */
    val impedanceOhm: Double?,
    val outlier: Boolean,
)

/**
 * Noise handling for scale trends: foot-to-foot impedance swings with time of day, meals and foot position, so trends
 * are built on a rolling 7-day median of the raw weight and impedance (not of the derived metrics), outliers are left
 * out of the median, and a change is only called out above the noise floor.
 */
object WeighInTrend {
    val WINDOW: Duration = Duration.ofDays(7)

    /** A reading more than this far from the median of the readings before it is an outlier. */
    const val OUTLIER_FRACTION = 0.06

    /** Readings needed before the window can call anything an outlier. */
    const val MIN_FOR_OUTLIER = 3

    /** Body-fat changes smaller than these are noise: between two single readings, and between two 7-day means. */
    const val NOISE_SINGLE_FAT_PTS = 1.2
    const val NOISE_WEEKLY_FAT_PTS = 0.5

    /** The routine that keeps readings comparable (shown on the weigh-in screen). */
    const val ROUTINE_TIP = "Same time each morning: after the toilet, before food or drink, bare feet."

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** Whether [value] is more than [OUTLIER_FRACTION] away from [reference]. */
    fun isOutlier(value: Double, reference: Double): Boolean = reference > 0 && abs(value - reference) / reference > OUTLIER_FRACTION

    /**
     * Smooths [readings] (any order; returned oldest first). Each reading's median covers the readings in the 7 days up
     * to and including it, leaving out earlier outliers. A reading is an outlier when its weight or impedance is more
     * than 6% off the median of the (non-outlier) readings before it in the window, given at least [MIN_FOR_OUTLIER].
     */
    fun smooth(readings: List<RawWeighIn>): List<SmoothedWeighIn> {
        val sorted = readings.sortedBy { it.at }
        val out = ArrayList<SmoothedWeighIn>(sorted.size)
        for (r in sorted) {
            val since = r.at.minus(WINDOW)
            val prior = out.filter { !it.outlier && it.raw.at.isAfter(since) }.map { it.raw }
            val priorKg = median(prior.map { it.kg })
            val priorOhm = median(prior.mapNotNull { it.impedanceOhm?.toDouble() })
            val outlier = prior.size >= MIN_FOR_OUTLIER && (
                (priorKg != null && isOutlier(r.kg, priorKg)) ||
                    (priorOhm != null && r.impedanceOhm != null && isOutlier(r.impedanceOhm.toDouble(), priorOhm))
                )
            val window = if (outlier) prior else prior + r
            out += SmoothedWeighIn(
                raw = r,
                kg = median(window.map { it.kg }) ?: r.kg,
                impedanceOhm = median(window.mapNotNull { it.impedanceOhm?.toDouble() }),
                outlier = outlier,
            )
        }
        return out
    }

    /** Whether a body-fat change of [deltaPts] is above the noise floor ([weekly]: between 7-day means). */
    fun meaningfulFatChange(deltaPts: Double, weekly: Boolean): Boolean =
        abs(deltaPts) >= if (weekly) NOISE_WEEKLY_FAT_PTS else NOISE_SINGLE_FAT_PTS
}
