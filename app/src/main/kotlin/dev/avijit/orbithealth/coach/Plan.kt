package dev.avijit.orbithealth.coach

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.text.NumberFormat
import java.util.Locale

/** A main meal or a snack; WATER is a drink (Food log). */
enum class Meal(val label: String) {
    BREAKFAST("Breakfast"), LUNCH("Lunch"), DINNER("Dinner"), SNACK("Snack"), WATER("Water");

    companion object {
        val MAINS = listOf(BREAKFAST, LUNCH, DINNER)
        fun of(name: String?): Meal? = entries.firstOrNull { it.name == name }

        /** The meal a log made at [t] most likely is (the Food log's default choice). */
        fun around(t: LocalTime, wake: LocalTime): Meal = when {
            t < wake.plusHours(3).coerceAtMost(LocalTime.of(11, 0)) -> BREAKFAST
            t < LocalTime.of(11, 0) -> SNACK
            t < LocalTime.of(14, 30) -> LUNCH
            t < LocalTime.of(17, 30) -> SNACK
            t < LocalTime.of(21, 30) -> DINNER
            else -> SNACK
        }
    }
}

private fun LocalTime.coerceAtMost(o: LocalTime) = if (this > o) o else this

/** The kinds of action Today's plan can hold. [weekly] streaks count weeks, not days. */
enum class ActionKind(val weekly: Boolean = false, val streaks: Boolean = true) {
    WEIGH_IN, LOG_FOOD, WAIST(weekly = true), WIND_DOWN, RING(streaks = false), STEPS,
    /** While the ring's battery is low (a fresh reading at or below the threshold), or it may be flat (rule 4). */
    CHARGE_RING(streaks = false),
    /** Not a plan item: the primary button's "all done" quick add. */
    WATER(streaks = false),
    /** 0.9: today's training session from the coach programme (TrainingStore.today). */
    WORKOUT(streaks = false),
}

/**
 * Today's session from the coach programme, for the plan: [name] and how many exercises, [done] once a workout of it
 * was finished today, [reason] the engine's plain-words note (readiness swap, deload). Null on a rest day.
 */
data class WorkoutFact(val sessionId: String, val name: String, val exercises: Int, val done: Boolean, val reason: String? = null)

/** Everything the plan needs to know about today, loaded by [CoachRepository] (pure data, easy to fake). */
data class DayFacts(
    val today: LocalDate,
    val now: LocalTime,
    val goals: CoachGoals,
    val bedtime: LocalTime,
    val scalePaired: Boolean,
    val ringPaired: Boolean,
    val weighedToday: Boolean,
    val mealsToday: Set<Meal>,
    val waterMlToday: Int = 0,
    val lastWaistDay: LocalDate? = null,
    val lastSyncedAt: Instant? = null,
    val nowInstant: Instant = Instant.EPOCH,
    val stepsToday: Int = 0,
    val stepTarget: Int = 8000,
    /** Days each kind was done (data and recorded completions), for streaks. */
    val doneDays: Map<ActionKind, Set<LocalDate>> = emptyMap(),
    /** Fixed meal times (from Me › Reminders) for the meal nudges. */
    val lunchAt: LocalTime = LocalTime.of(12, 30),
    val dinnerAt: LocalTime = LocalTime.of(19, 0),
    /** The user has chosen goals (not just the pre-filled defaults); reminders wait for this. */
    val goalsChosen: Boolean = true,
    val ringBatteryPct: Int? = null,
    val ringBatteryAt: Instant? = null,
    val ringLowThreshold: Int = BatteryAlerts.RING_DEFAULT_THRESHOLD,
    /** SyncEngine holds a link to the ring now: only then can a level be "now" (RingBatteryStatus.isCurrent). */
    val ringLinked: Boolean = false,
    /** Unlinked for 30 minutes after a low reading, with reconnects failing (BatteryAlerts.mayBeFlat). */
    val ringMayBeFlat: Boolean = false,
    /** Today's training session (null: rest day, or no programme yet). */
    val workout: WorkoutFact? = null,
    /** Steps come from somewhere other than a ring (Health Connect or the phone's step counter). */
    val otherStepsSource: Boolean = false,
) {
    /** Something counts steps: the ring, Health Connect or the phone. */
    val stepsTracked: Boolean get() = ringPaired || otherStepsSource

    val ringBatteryLow: Boolean get() = ringPaired && BatteryAlerts.ringLow(ringBatteryPct, ringBatteryAt, nowInstant, ringLowThreshold)

    /** Today's "Charge your ring": a fresh low reading, or the ring may be flat. */
    val chargeRing: Boolean get() = ringBatteryLow || (ringPaired && ringMayBeFlat && ringBatteryPct != null)

    /** The ring hasn't synced for [CoachPlan.RING_STALE_HOURS] (or ever, once paired). */
    val ringStale: Boolean
        get() = ringPaired && (lastSyncedAt == null || java.time.Duration.between(lastSyncedAt, nowInstant).toHours() >= CoachPlan.RING_STALE_HOURS)

    val waistDoneThisWeek: Boolean get() = lastWaistDay != null && !lastWaistDay.isBefore(today.minusDays(6))
}

/** One row of Today's plan. [due]: when it is best done (null: any time today / this week). */
data class PlanAction(
    val kind: ActionKind,
    val title: String,
    val detail: String,
    val done: Boolean,
    val due: LocalTime?,
    val streak: Int,
    /** The meal to open the Food log on (LOG_FOOD). */
    val meal: Meal? = null,
    /** Ticked by hand (a wind-down without a ring to see it): a tap marks it done instead of opening a screen. */
    val manual: Boolean = false,
)

object CoachPlan {
    const val RING_STALE_HOURS = 6L
    const val MIN_ACTIONS = 3
    const val MAX_ACTIONS = 6
    private val HHmm = DateTimeFormatter.ofPattern("HH:mm")

    /** "At 21% · …" only for a current level; otherwise when it was last seen, or rule 4's words. */
    private fun chargeDetail(f: DayFacts): String {
        val pct = f.ringBatteryPct
        val at = f.ringBatteryAt
        val age = if (at != null && BatteryAlerts.age(at, f.nowInstant) != null) RingBatteryStatus.ago(at, f.nowInstant) else null
        if (f.ringMayBeFlat && pct != null) return BatteryAlerts.flatMessage(pct, age).removeSuffix(".")
        val why = if (BatteryAlerts.nearBedtime(f.now, f.bedtime)) "bedtime is close, charge it now" else "so tonight's sleep is recorded"
        val level = if (RingBatteryStatus.isCurrent(f.ringLinked, f.ringBatteryAt, f.nowInstant)) "At $pct%" else "Last seen at $pct%" + (age?.let { ", $it" } ?: "")
        return "$level · $why"
    }

    fun weighInAt(goals: CoachGoals): LocalTime = goals.wakeTime.plusMinutes(15)
    fun breakfastAt(goals: CoachGoals): LocalTime = goals.wakeTime.plusMinutes(60)
    fun windDownAt(bedtime: LocalTime): LocalTime = bedtime.minusMinutes(45)

    /** The 3–6 actions for today, ordered by when they are due (any-time ones last); done ones stay, ticked. */
    fun build(f: DayFacts): List<PlanAction> {
        val g = f.goals
        val kinds = linkedSetOf<ActionKind>()
        if (f.ringStale) kinds += ActionKind.RING
        if (f.chargeRing) kinds += ActionKind.CHARGE_RING
        if (f.workout != null) kinds += ActionKind.WORKOUT
        if (f.scalePaired) kinds += ActionKind.WEIGH_IN
        if (g.hasWeightGoal) kinds += ActionKind.LOG_FOOD
        if (g.hasWeightGoal && (!f.waistDoneThisWeek || f.lastWaistDay == f.today)) kinds += ActionKind.WAIST
        if (GoalKind.SLEEP_BETTER in g.kinds) kinds += ActionKind.WIND_DOWN
        if (GoalKind.MOVE_MORE in g.kinds && f.stepsTracked) kinds += ActionKind.STEPS
        // Fewer than three: fill from the actions that suit anyone.
        for (filler in listOf(ActionKind.STEPS, ActionKind.WIND_DOWN, ActionKind.LOG_FOOD)) {
            if (kinds.size >= MIN_ACTIONS) break
            if (filler == ActionKind.STEPS && !f.stepsTracked) continue
            kinds += filler
        }
        return kinds.take(MAX_ACTIONS).map { action(it, f) }
            .sortedWith(compareBy<PlanAction> { it.kind != ActionKind.RING }.thenBy { it.kind != ActionKind.CHARGE_RING }.thenBy { it.due ?: LocalTime.MAX })
    }

    private fun action(k: ActionKind, f: DayFacts): PlanAction {
        val streak = Streaks.current(f.doneDays[k].orEmpty(), f.today, k.weekly)
        return when (k) {
            ActionKind.WEIGH_IN -> PlanAction(
                k, if (f.weighedToday) "Weighed in" else "Morning weigh-in",
                "After the loo, before breakfast, bare feet", f.weighedToday, weighInAt(f.goals), streak,
            )
            ActionKind.LOG_FOOD -> {
                val mains = listOf(Meal.BREAKFAST to breakfastAt(f.goals), Meal.LUNCH to f.lunchAt, Meal.DINNER to f.dinnerAt)
                val missing = mains.filter { it.first !in f.mealsToday }
                val logged = mains.size - missing.size
                // The next meal to log: the earliest missing one (a past one first, so a forgotten breakfast still asks).
                val next = missing.firstOrNull()
                PlanAction(
                    k, next?.let { "Log ${it.first.label.lowercase()}" } ?: "Meals logged",
                    if (next == null) "All three today" else "$logged of 3 meals · any log keeps the streak",
                    done = next == null, due = next?.second, streak = streak, meal = next?.first,
                )
            }
            ActionKind.WAIST -> {
                val done = f.lastWaistDay == f.today
                PlanAction(k, if (done) "Waist checked" else "Weekly waist check-in", "Tape at the navel, breathing out", done, null, streak)
            }
            ActionKind.WIND_DOWN -> {
                val at = windDownAt(f.bedtime)
                val done = f.today in f.doneDays[k].orEmpty()
                PlanAction(
                    k, if (done && !f.ringPaired) "Winding down" else "Wind down at ${at.format(HHmm)}",
                    // Without a ring nothing can see the wind-down, so the user ticks it.
                    if (f.ringPaired) "Screens down, lights low · in bed by ${f.bedtime.format(HHmm)}"
                    else "Tap when screens are down · in bed by ${f.bedtime.format(HHmm)}",
                    done = done, due = at, streak = streak, manual = !f.ringPaired,
                )
            }
            ActionKind.RING -> PlanAction(
                k, "Wear or sync your ring",
                f.lastSyncedAt?.let { "No new readings for ${java.time.Duration.between(it, f.nowInstant).toHours()} h" } ?: "No readings yet",
                done = false, due = null, streak = 0,
            )
            ActionKind.STEPS -> {
                val nf = NumberFormat.getIntegerInstance(Locale.UK)
                val done = f.stepsToday >= f.stepTarget
                PlanAction(
                    k, "Walk ${nf.format(f.stepTarget)} steps",
                    if (done) "${nf.format(f.stepsToday)} today" else "${nf.format(f.stepsToday)} so far · ${nf.format(f.stepTarget - f.stepsToday)} to go",
                    done, null, streak,
                )
            }
            ActionKind.CHARGE_RING -> PlanAction(k, "Charge your ring", chargeDetail(f), done = false, due = null, streak = 0)
            ActionKind.WATER -> PlanAction(k, "Add a glass of water", "${f.waterMlToday} ml today", false, null, 0)
            ActionKind.WORKOUT -> {
                val w = f.workout!!
                PlanAction(
                    k, if (w.done) "${w.name} done" else w.name,
                    w.reason ?: "${w.exercises} exercise${if (w.exercises == 1) "" else "s"} · your programme",
                    w.done, null, 0,
                )
            }
        }
    }

    /**
     * The single most relevant next action for the big bottom button: a stale ring first (it unblocks everything),
     * then what is due now (within the half hour, earliest first), then the next due, then any-time ones; with
     * everything done, a glass of water (there is always one more good thing to do).
     */
    fun primary(plan: List<PlanAction>, now: LocalTime, facts: DayFacts? = null): PlanAction {
        val open = plan.filter { !it.done }
        open.firstOrNull { it.kind == ActionKind.RING }?.let { return it }
        open.firstOrNull { it.kind == ActionKind.CHARGE_RING }?.let { return it }
        val soon = now.plusMinutes(30).let { if (it < now) LocalTime.MAX else it }
        open.filter { it.due != null && it.due <= soon }.minByOrNull { it.due!! }?.let { return it }
        open.filter { it.due == null }.firstOrNull()?.let { return it }
        open.minByOrNull { it.due!! }?.let { return it }
        return PlanAction(ActionKind.WATER, "Add a glass of water", "${facts?.waterMlToday ?: 0} ml today", false, null, 0)
    }

    /** The button's label for [a]. */
    fun buttonLabel(a: PlanAction): String = when (a.kind) {
        ActionKind.WEIGH_IN -> "Weigh in now"
        ActionKind.LOG_FOOD -> a.meal?.let { "Log ${it.label.lowercase()}" } ?: "Log food"
        ActionKind.WAIST -> "Check your waist"
        ActionKind.WIND_DOWN -> if (a.manual) "Done: I'm winding down" else "Start winding down"
        ActionKind.RING -> "Sync your ring"
        ActionKind.CHARGE_RING -> "Charge your ring"
        ActionKind.STEPS -> "Head out for a walk"
        ActionKind.WATER -> "Add a glass of water"
        ActionKind.WORKOUT -> "Start your workout"
    }

    /** Midnight-safe "now" helper for callers holding a zoned time. */
    fun facts(base: DayFacts, now: ZonedDateTime): DayFacts = base.copy(today = now.toLocalDate(), now = now.toLocalTime(), nowInstant = now.toInstant())
}
