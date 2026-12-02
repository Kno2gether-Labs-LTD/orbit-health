package dev.avijit.orbithealth.cycle

import java.time.LocalDate
import java.time.temporal.ChronoUnit.DAYS

private const val PREGNANCY_DAYS = 280
private const val MAX_DAYS_PAST_DUE = 21

/**
 * Week and day on one date. They keep counting after the due date, so when [pastDue] is true, don't show or share them:
 * there's no count-up.
 */
data class Gestation(val week: Int, val day: Int, val pastDue: Boolean)

/** An estimate until a scan gives a due date. Throws if [usualLength] isn't 21–35, as in setup. */
fun dueFromLmp(lmp: LocalDate, usualLength: Int = 28): LocalDate {
    require(usualLength in TYPICAL_LENGTHS) { "Usual length must be 21-35" }
    return lmp.plusDays(PREGNANCY_DAYS + (usualLength - 28L))
}

fun isValidDue(due: LocalDate, today: LocalDate): Boolean = DAYS.between(today, due) in -MAX_DAYS_PAST_DUE..PREGNANCY_DAYS

/** Null if the due date isn't valid. */
fun gestation(due: LocalDate, today: LocalDate): Gestation? {
    if (!isValidDue(due, today)) return null
    val days = PREGNANCY_DAYS - DAYS.between(today, due).toInt()
    return Gestation(week = days / 7, day = days % 7, pastDue = today > due)
}
