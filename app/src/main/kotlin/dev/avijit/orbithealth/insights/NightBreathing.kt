package dev.avijit.orbithealth.insights

import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SleepSession
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * Night breathing, read honestly from what a ring that checks SpO₂ every ~30 minutes can see: per night, the mean
 * and the lowest sampled value; over the window, the share of all samples under 90% and the nights whose mean fell
 * below the user's own usual. Sparse sampling cannot count desaturation events, so this never produces an ODI, an
 * AHI, a severity or any diagnosis, and says nothing at all before [MIN_NIGHTS] nights.
 */
object NightBreathing {
    /** Fewer nights than this and the card only says how many more it needs. */
    const val MIN_NIGHTS = 10
    /** The most recent nights pooled (14–30 is the defensible window). */
    const val WINDOW_NIGHTS = 30
    /** A night needs this many in-session samples to count. */
    const val MIN_SAMPLES_PER_NIGHT = 3
    /** Readings under this are counted for the pooled share. */
    const val LOW_SPO2 = 90.0
    /**
     * A night is "lower than usual" when its mean is more than [MAD_K] robust SDs (MAD × [MAD_SCALE]) below the usual,
     * and at least [MIN_DROP] points: ordinary night-to-night variation in a healthy user is not flagged by chance.
     */
    const val MIN_DROP = 1.0
    const val MAD_SCALE = 1.4826
    const val MAD_K = 3.0

    data class Night(val start: Instant, val mean: Double, val lowest: Double, val samples: Int, val belowUsual: Boolean = false)

    sealed interface Result {
        /** Not enough nights yet: [nights] counted so far of [MIN_NIGHTS]. */
        data class NotEnough(val nights: Int) : Result
        data class Summary(
            val nights: List<Night>,
            /** Median of the nightly means: the user's own usual. */
            val usualMean: Double,
            /** Lowest single sample across the window. */
            val lowest: Double,
            /** Share (0..1) of all in-session samples under [LOW_SPO2]. */
            val shareUnder90: Double,
            /** Nights whose mean fell below the usual. */
            val lowerNights: Int,
            /** The newest night is one of them. */
            val lastNightLower: Boolean,
        ) : Result
    }

    /** One night from [session] and the SpO₂ [samples] inside it; null with too few. Values outside 50..100 are ignored. */
    fun night(session: SleepSession, samples: List<Sample>): Night? = night(listOf(session), samples)

    fun median(xs: List<Double>): Double {
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** A daytime nap: starts between 10:00 and 18:00 local and lasts under 3 h. Never part of a night. */
    fun isNap(s: SleepSession, zone: ZoneId): Boolean {
        val t = s.start.atZone(zone).toLocalTime()
        return t >= LocalTime.of(10, 0) && t < LocalTime.of(18, 0) && Duration.between(s.start, s.end) < Duration.ofHours(3)
    }

    /**
     * Sessions as nights: naps dropped, the rest grouped by wake date (the local date each ends), so a night the ring
     * split in two is one night. Oldest first.
     */
    fun nightsOf(sessions: List<SleepSession>, zone: ZoneId): List<List<SleepSession>> =
        sessions.filterNot { isNap(it, zone) }.groupBy { it.end.atZone(zone).toLocalDate() }.toSortedMap().values.map { g -> g.sortedBy { it.start } }

    /** One night from its sessions (pooled samples inside any of them); null with too few. */
    fun night(parts: List<SleepSession>, samples: List<Sample>): Night? {
        val inside = inside(parts, samples)
        if (inside.size < MIN_SAMPLES_PER_NIGHT) return null
        return Night(parts.first().start, inside.map { it.value }.average(), inside.minOf { it.value }, inside.size)
    }

    private fun inside(parts: List<SleepSession>, samples: List<Sample>) =
        samples.filter { x -> x.value in 50.0..100.0 && parts.any { x.time >= it.start && x.time <= it.end } }

    /** The summary over the latest [WINDOW_NIGHTS] nights (by wake date) with enough readings. */
    fun summarise(sessions: List<SleepSession>, spo2: List<Sample>, zone: ZoneId = ZoneId.systemDefault()): Result {
        val nights = nightsOf(sessions, zone).mapNotNull { g -> night(g, spo2)?.let { g to it } }.takeLast(WINDOW_NIGHTS)
        if (nights.size < MIN_NIGHTS) return Result.NotEnough(nights.size)
        val means = nights.map { it.second.mean }
        val usual = median(means)
        val sd = MAD_SCALE * median(means.map { abs(it - usual) })
        val threshold = usual - maxOf(MIN_DROP, MAD_K * sd)
        val flagged = nights.map { (_, n) -> n.copy(belowUsual = n.mean < threshold) }
        val pooled = nights.flatMap { (g, _) -> inside(g, spo2) }
        return Result.Summary(
            nights = flagged,
            usualMean = usual,
            lowest = flagged.minOf { it.lowest },
            shareUnder90 = pooled.count { it.value < LOW_SPO2 }.toDouble() / pooled.size,
            lowerNights = flagged.count { it.belowUsual },
            lastNightLower = flagged.last().belowUsual,
        )
    }

    /** The doctor advice, always shown with a summary (never a result in itself). */
    const val DOCTOR_ADVICE =
        "If you also snore loudly, feel sleepy in the day, or someone has seen your breathing pause, consider speaking to a doctor."

    const val NOT_A_DIAGNOSIS =
        "This is not a diagnosis and cannot rule sleep apnoea in or out. A ring that checks every 30 minutes can't see short pauses in breathing."

    /** The card's main sentence, in non-diagnostic words. */
    fun headline(r: Result): String = when (r) {
        is Result.NotEnough -> "Orbit needs $MIN_NIGHTS nights of overnight readings before it says anything here. ${r.nights} so far."
        is Result.Summary -> if (r.lowerNights == 0) {
            "Your overnight blood-oxygen readings have stayed close to your usual over the last ${r.nights.size} nights."
        } else {
            "Your overnight blood-oxygen readings were lower than your usual on ${r.lowerNights} of the last ${r.nights.size} nights. " +
                "This can happen for many reasons, including ring fit, cold hands, altitude or a cold, as well as breathing disturbances during sleep."
        }
    }
}
