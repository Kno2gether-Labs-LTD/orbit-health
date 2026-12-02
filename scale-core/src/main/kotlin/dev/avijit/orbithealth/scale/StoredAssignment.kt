package dev.avijit.orbithealth.scale

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Whose is a weigh-in the scale stored while no phone was connected? The scale's user slot can't say (other people
 * share it, and Orbit uses the guest slot), so a stored record counts as the phone owner's only when its weight fits
 * the owner's own history:
 * - within [TOLERANCE_KG] of the owner's recent smoothed weight (the 7-day median of the latest weigh-ins), or
 * - within [TOLERANCE_KG] of the owner's 7-day trend around the record's own time (the median of their weigh-ins in
 *   the 7 days either side), so an older record still fits after the owner's weight has moved.
 * With no history at all the profile weight stands in. Anything else waits for the owner to say "This was me" or
 * "Not me". Live weigh-ins (app open, someone on the scale) never go through this: they are always the owner's.
 */
object StoredAssignment {
    const val TOLERANCE_KG = 3.0
    val TREND_WINDOW: Duration = Duration.ofDays(7)

    enum class Decision { OWNER, UNASSIGNED }

    /** The owner's recent smoothed weight from [history] (any order); null with no history. */
    fun recentSmoothedKg(history: List<RawWeighIn>): Double? = WeighInTrend.smooth(history).lastOrNull { !it.outlier }?.kg

    /** The median of the owner's weigh-ins within [TREND_WINDOW] either side of [at]; null when none. */
    fun trendKgAround(history: List<RawWeighIn>, at: Instant): Double? {
        val from = at.minus(TREND_WINDOW)
        val to = at.plus(TREND_WINDOW)
        return WeighInTrend.median(history.filter { !it.at.isBefore(from) && !it.at.isAfter(to) }.map { it.kg })
    }

    /**
     * [kg] stored at [at]: [Decision.OWNER] when it fits the owner's recent smoothed weight or 7-day trend from
     * [history] (the owner's weigh-ins), else, with no history, [profileKg]; [Decision.UNASSIGNED] otherwise.
     */
    fun decide(at: Instant, kg: Double, history: List<RawWeighIn>, profileKg: Double?): Decision {
        val references = if (history.isEmpty()) listOfNotNull(profileKg) else listOfNotNull(recentSmoothedKg(history), trendKgAround(history, at))
        return if (references.any { abs(kg - it) <= TOLERANCE_KG + 1e-9 }) Decision.OWNER else Decision.UNASSIGNED
    }
}
