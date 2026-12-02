package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.sync.InsightEventDto
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.first

/**
 * "How do you feel?" and "Not feeling right?" on one path: the day's check-in is updated (other answers kept) and the
 * behaviour record notes it. Unwell or pain marks the day unwell (UNWELL): its misses are excused and no make-up is
 * added (the mode rules read [CheckIn.unwell]).
 */
class Wellbeing(
    private val checkIns: CheckInStore,
    private val insights: InsightLog,
    private val clock: Clock,
    /** Read each time, so a time-zone change moves "today" at once. */
    private val zone: () -> java.time.ZoneId = { clock.zone },
) {
    private fun today() = LocalDate.now(clock.withZone(zone()))

    /** The check-in's feeling ([CheckIn.FEELINGS]) and pain toggle. Returns true when the day is now unwell. */
    suspend fun feel(feeling: String?, pain: Boolean, mood: String? = null, date: LocalDate = today()): Boolean {
        val old = checkIns.forDate(date).first()
        val next = CheckIn(
            date, mood ?: old?.mood, old?.soreness, old?.note,
            feeling = feeling?.takeIf { it in CheckIn.FEELINGS } ?: old?.feeling, pain = pain,
        )
        checkIns.save(next)
        insights.log(InsightEventDto.CHECK_IN, mapOf("feeling" to next.feeling, "pain" to next.pain))
        if (next.unwell && old?.unwell != true) insights.log(InsightEventDto.UNWELL, mapOf("source" to "check_in", "pain" to next.pain))
        return next.unwell
    }

    /**
     * A coach moment's check-in (EVENING_CHECK): it only adds. A stored pain or unwell answer (from Today, the player or
     * Stop for today) is never cleared by a later "Great": the day stays excused. Returns true when the day is unwell.
     */
    suspend fun checkIn(feeling: String?, pain: Boolean, date: LocalDate = today()): Boolean {
        val old = checkIns.forDate(date).first()
        val keepUnwell = old?.feeling == CheckIn.FEEL_UNWELL
        return feel(if (keepUnwell) CheckIn.FEEL_UNWELL else feeling, pain || old?.pain == true, date = date)
    }

    /** "Stop for today": marks today unwell, whatever the check-in said. */
    suspend fun stopForToday(date: LocalDate = today()) {
        val old = checkIns.forDate(date).first()
        checkIns.save(CheckIn(date, old?.mood, old?.soreness, old?.note, feeling = CheckIn.FEEL_UNWELL, pain = old?.pain ?: false))
        if (old?.unwell != true) insights.log(InsightEventDto.UNWELL, mapOf("source" to "stop_for_today"))
    }

    /** The soreness chips (0..10); tapping the chosen one again clears it. */
    suspend fun soreness(value: Int?, date: LocalDate = today()) {
        val old = checkIns.forDate(date).first()
        val v = value?.coerceIn(0, 10)?.takeIf { it != old?.soreness }
        checkIns.save(CheckIn(date, old?.mood, v, old?.note, old?.feeling, old?.pain ?: false))
        insights.log(InsightEventDto.CHECK_IN, mapOf("soreness" to v))
    }
}
