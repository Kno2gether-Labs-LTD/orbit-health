package dev.avijit.orbithealth.coach

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * The local reminders, one notification channel each. [defaultOn]: the paved path (nothing fires unless its action
 * is in today's plan and not yet done, and never in quiet hours). [action]: what completes it.
 */
enum class ReminderKind(val label: String, val channelName: String, val action: ActionKind, val defaultOn: Boolean, val meal: Meal? = null) {
    WEIGH_IN("Morning weigh-in", "Weigh-in", ActionKind.WEIGH_IN, true),
    BREAKFAST("Breakfast", "Meal: breakfast", ActionKind.LOG_FOOD, false, Meal.BREAKFAST),
    LUNCH("Lunch", "Meal: lunch", ActionKind.LOG_FOOD, true, Meal.LUNCH),
    DINNER("Dinner", "Meal: dinner", ActionKind.LOG_FOOD, true, Meal.DINNER),
    WAIST("Weekly waist check-in", "Waist check-in", ActionKind.WAIST, true),
    WIND_DOWN("Wind-down", "Wind-down", ActionKind.WIND_DOWN, true),
    RING("Ring needs a sync", "Ring sync", ActionKind.RING, true),
    STEPS("Steps nudge", "Steps", ActionKind.STEPS, false),
    ;

    val channelId: String get() = "coach_${name.lowercase()}"
}

/** One reminder's choice: on or off, and a fixed [time] (null: follow the goals' wake time and the bedtime). */
data class ReminderSetting(val enabled: Boolean, val time: LocalTime? = null)

data class ReminderPrefs(
    val settings: Map<ReminderKind, ReminderSetting> = emptyMap(),
    /** Fixed quiet hours; null (the default) follows the bedtime → the goals' wake time. */
    val quietStart: LocalTime? = null,
    val quietEnd: LocalTime? = null,
) {
    fun of(k: ReminderKind): ReminderSetting = settings[k] ?: ReminderSetting(k.defaultOn)
    fun with(k: ReminderKind, s: ReminderSetting) = copy(settings = settings + (k to s))

    /** The quiet hours in force: the user's, or bedtime → wake time. */
    fun quiet(goals: CoachGoals, bedtime: LocalTime): Pair<LocalTime, LocalTime> =
        (quietStart ?: bedtime) to (quietEnd ?: goals.wakeTime)

    val quietFollowsSleep: Boolean get() = quietStart == null || quietEnd == null

    companion object {

        /** "WEIGH_IN=1@07:15;LUNCH=0" (no @: follows the goals). Unknown or broken parts are skipped. */
        fun encode(p: Map<ReminderKind, ReminderSetting>): String =
            p.entries.sortedBy { it.key.ordinal }.joinToString(";") { (k, s) -> "${k.name}=${if (s.enabled) 1 else 0}" + (s.time?.let { "@$it" } ?: "") }

        fun decode(s: String?): Map<ReminderKind, ReminderSetting> {
            if (s.isNullOrBlank()) return emptyMap()
            return s.split(';').mapNotNull { part ->
                val (name, rest) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                val kind = ReminderKind.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
                val on = rest.substringBefore('@') == "1"
                val time = rest.substringAfter('@', "").takeIf { it.isNotEmpty() }?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
                kind to ReminderSetting(on, time)
            }.toMap()
        }
    }
}

object ReminderSchedule {
    /** The weekly waist check-in comes on Sunday mornings. */
    val WAIST_DAY: DayOfWeek = DayOfWeek.SUNDAY

    /** When [k] fires by default: from the wake time, the bedtime or a fixed hour. */
    fun defaultTime(k: ReminderKind, goals: CoachGoals, bedtime: LocalTime): LocalTime = when (k) {
        ReminderKind.WEIGH_IN -> CoachPlan.weighInAt(goals)
        ReminderKind.BREAKFAST -> CoachPlan.breakfastAt(goals)
        ReminderKind.LUNCH -> LocalTime.of(12, 30)
        ReminderKind.DINNER -> LocalTime.of(19, 0)
        ReminderKind.WAIST -> goals.wakeTime.plusMinutes(90)
        ReminderKind.WIND_DOWN -> CoachPlan.windDownAt(bedtime)
        ReminderKind.RING -> LocalTime.of(20, 0)
        ReminderKind.STEPS -> LocalTime.of(17, 30)
    }

    fun timeFor(k: ReminderKind, prefs: ReminderPrefs, goals: CoachGoals, bedtime: LocalTime): LocalTime =
        prefs.of(k).time ?: defaultTime(k, goals, bedtime)

    /** Inside quiet hours [start, end) (which may wrap midnight); equal start and end means no quiet hours. */
    fun inQuietHours(t: LocalTime, start: LocalTime, end: LocalTime): Boolean = when {
        start == end -> false
        start < end -> t >= start && t < end
        else -> t >= start || t < end
    }

    /** [k]'s time falls inside the quiet hours in force, so it would never show (Me › Reminders says so). */
    fun conflictsWithQuiet(k: ReminderKind, prefs: ReminderPrefs, goals: CoachGoals, bedtime: LocalTime): Boolean {
        val (qs, qe) = prefs.quiet(goals, bedtime)
        return inQuietHours(timeFor(k, prefs, goals, bedtime), qs, qe)
    }

    /**
     * Every reminder's next fire after [now]; all null until the user has chosen goals ([goals] null: no coach
     * reminder is armed for someone who never answered "Your goals" or tapped "Not now").
     */
    fun nextFires(prefs: ReminderPrefs, goals: CoachGoals?, bedtime: LocalTime, now: ZonedDateTime): Map<ReminderKind, ZonedDateTime?> =
        ReminderKind.entries.associateWith { k -> goals?.let { nextFire(k, prefs, it, bedtime, now) } }

    /** The next time [k] should fire strictly after [now], or null when it is off. Weekly kinds land on [WAIST_DAY]. */
    fun nextFire(k: ReminderKind, prefs: ReminderPrefs, goals: CoachGoals, bedtime: LocalTime, now: ZonedDateTime): ZonedDateTime? {
        if (!prefs.of(k).enabled) return null
        val t = timeFor(k, prefs, goals, bedtime)
        var at = now.toLocalDate().atTime(t).atZone(now.zone)
        if (k == ReminderKind.WAIST) {
            at = now.toLocalDate().with(TemporalAdjusters.nextOrSame(WAIST_DAY)).atTime(t).atZone(now.zone)
            if (!at.isAfter(now)) at = at.plusWeeks(1)
        } else if (!at.isAfter(now)) at = at.plusDays(1)
        return at
    }

    /**
     * Whether a reminder firing now should show: it is on, outside quiet hours, its action is in today's plan, and that
     * action (for a meal reminder, that meal) is not done. Never nags about something already done.
     */
    fun shouldNotify(k: ReminderKind, prefs: ReminderPrefs, facts: DayFacts): Boolean {
        if (!facts.goalsChosen) return false
        if (!prefs.of(k).enabled) return false
        val (qs, qe) = prefs.quiet(facts.goals, facts.bedtime)
        if (inQuietHours(facts.now, qs, qe)) return false
        val plan = CoachPlan.build(facts)
        val a = plan.firstOrNull { it.kind == k.action } ?: return false
        if (k.meal != null) return k.meal !in facts.mealsToday
        return !a.done
    }

    /** Feeling-first copy (the "itch"): what the moment is like, not "we miss you". Varies by day. */
    fun message(k: ReminderKind, day: LocalDate, facts: DayFacts? = null): Pair<String, String> {
        val pick = { l: List<Pair<String, String>> -> l[Math.floorMod(day.toEpochDay().toInt(), l.size)] }
        return when (k) {
            ReminderKind.WEIGH_IN -> pick(listOf(
                "Morning weigh-in" to "Before breakfast is when your trend reads truest. Ten seconds, bare feet.",
                "Same time, same scale" to "Your trend likes routine. Step on before the kettle.",
            ))
            ReminderKind.BREAKFAST, ReminderKind.LUNCH, ReminderKind.DINNER -> {
                val m = k.meal!!.label.lowercase()
                pick(listOf(
                    "What was $m?" to "Log it while you still remember. One tap if it's a regular.",
                    "Quick $m log" to "A name and a portion is plenty. Numbers are optional.",
                ))
            }
            ReminderKind.WAIST -> "Weekly waist check-in" to "A tape at the navel says more than the scale about where weight sits."
            ReminderKind.WIND_DOWN -> pick(listOf(
                "Time to wind down" to "Lights low, screens down. Tomorrow's readiness starts now.",
                "45 minutes to bed" to "Your best nights start like this. Ease off for the evening.",
            ))
            ReminderKind.RING -> "Your ring has gone quiet" to "Put it on or open Orbit Health to sync, so tonight's sleep is counted."
            ReminderKind.STEPS -> {
                val left = facts?.let { (it.stepTarget - it.stepsToday).coerceAtLeast(0) }
                "A short walk?" to (left?.let { "About ${java.text.NumberFormat.getIntegerInstance(java.util.Locale.UK).format(it)} steps to your goal. Ten minutes outside helps." }
                    ?: "Ten minutes outside helps your steps and your evening.")
            }
        }
    }
}
