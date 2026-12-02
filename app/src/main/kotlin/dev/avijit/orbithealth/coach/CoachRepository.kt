package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.data.ActionCompletionEntity
import dev.avijit.orbithealth.data.BodyMeasurementDao
import dev.avijit.orbithealth.data.CoachDao
import dev.avijit.orbithealth.data.FoodRepository
import dev.avijit.orbithealth.data.StreakEntity
import dev.avijit.orbithealth.insights.DailySteps
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.Sample
import dev.avijit.orbithealth.ring.SleepSession
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Loads [DayFacts] for Today's plan and the reminders from the encrypted database and settings, and records
 * completions (with their streaks) as the data arrives. Everything is read and written on the phone.
 */
class CoachRepository(
    private val settings: suspend () -> SettingsSnapshot,
    private val coach: CoachDao,
    private val body: BodyMeasurementDao,
    private val food: FoodRepository,
    private val samples: (Metric, Instant, Instant) -> Flow<List<Sample>>,
    private val sleepSessions: (Instant, Instant) -> Flow<List<SleepSession>>,
    /** Estimated sleep (Today's readiness can use a confirmed estimate). */
    private val estimates: (Instant, Instant) -> Flow<List<dev.avijit.orbithealth.insights.SleepEstimate>> = { _, _ -> kotlinx.coroutines.flow.flowOf(emptyList()) },
    /** 0.9: today's training session from the coach programme (null: rest day or none). */
    private val workout: suspend (LocalDate) -> WorkoutFact? = { null },
    /** Steps arrive from Health Connect or the phone's step counter. */
    private val otherStepsSource: suspend () -> Boolean = { false },
    /** SyncEngine holds a link to the ring now. */
    private val ringLinked: () -> Boolean = { false },
    /** The ring may be flat or out of range (BatteryAlerts.mayBeFlat). */
    private val ringMayBeFlat: suspend () -> Boolean = { false },
) {
    /** Today's facts at [now]. [steps]/[stepTarget]: Today's own figures when known (its readiness-tuned goal). */
    suspend fun facts(now: ZonedDateTime, steps: Int? = null, stepTarget: Int? = null): DayFacts {
        val s = settings()
        val zone = now.zone
        val today = now.toLocalDate()
        val from = today.minusDays(HISTORY_DAYS)
        val dayStart = today.atStartOfDay(zone).toInstant()
        val dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant()

        val weighDays = body.timesSince(from.atStartOfDay(zone).toInstant().toEpochMilli())
            .map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.toSet()
        val foodDays = food.loggedDays(from)
        val todayFood = food.dayNow(today)
        // Daily step counts for the streak window, from the stored buckets and running totals (one read each).
        val stepFrom = today.minusDays(STEP_HISTORY_DAYS)
        val stepFromI = stepFrom.atStartOfDay(zone).toInstant()
        val buckets = samples(Metric.STEPS, stepFromI, dayEnd).first()
        val totals = samples(Metric.STEPS_DAY_TOTAL, stepFromI, dayEnd.plus(DailySteps.CarryOver)).first()
        val daily = dailySteps(buckets, totals, stepFrom, today, zone)
        val stepsToday = steps ?: daily[today] ?: 0
        // One target everywhere: Today's readiness-tuned goal (the plan passes it; reminders compute the same one).
        val target = stepTarget ?: tunedStepTarget(s, today, zone, buckets, totals)
        val sessions = sleepSessions(from.atStartOfDay(zone).toInstant(), dayEnd).first()
        val goals = s.coachGoals

        val done = HashMap<ActionKind, Set<LocalDate>>()
        for (k in ActionKind.entries.filter { it.streaks }) {
            done[k] = coach.daysDone(k.name, from.toEpochDay()).map(LocalDate::ofEpochDay).toSet()
        }
        done[ActionKind.WEIGH_IN] = done[ActionKind.WEIGH_IN].orEmpty() + weighDays
        done[ActionKind.LOG_FOOD] = done[ActionKind.LOG_FOOD].orEmpty() + foodDays
        done[ActionKind.WAIST] = done[ActionKind.WAIST].orEmpty() + listOfNotNull(s.waistUpdatedOn.takeIf { s.waistCm != null })
        done[ActionKind.WIND_DOWN] = done[ActionKind.WIND_DOWN].orEmpty() + windDownDays(sessions, s.bedtimeTarget, zone)
        // Past days: the day's stored step count against the base goal (that day's tuned goal wasn't kept; a day
        // recorded at the time with its tuned goal is already in the completions). Today: the tuned target.
        val pastStepDays = daily.filter { (d, n) -> d != today && n >= s.stepGoalBase }.keys
        done[ActionKind.STEPS] = done[ActionKind.STEPS].orEmpty() + pastStepDays + listOfNotNull(today.takeIf { stepsToday >= target })

        val prefs = s.reminders
        return DayFacts(
            today = today, now = now.toLocalTime(), goals = goals, bedtime = s.bedtimeTarget,
            scalePaired = s.pairedScale != null, ringPaired = s.ringAddress != null,
            weighedToday = today in weighDays,
            mealsToday = todayFood.map { it.meal }.toSet() - Meal.WATER,
            waterMlToday = todayFood.sumOf { it.waterMl ?: 0 },
            lastWaistDay = s.waistUpdatedOn.takeIf { s.waistCm != null },
            lastSyncedAt = s.lastSyncedAt, nowInstant = now.toInstant(),
            stepsToday = stepsToday, stepTarget = target,
            doneDays = done,
            lunchAt = ReminderSchedule.timeFor(ReminderKind.LUNCH, prefs, goals, s.bedtimeTarget),
            dinnerAt = ReminderSchedule.timeFor(ReminderKind.DINNER, prefs, goals, s.bedtimeTarget),
            goalsChosen = s.coachGoalsStored != null,
            ringBatteryPct = s.ringBatteryPct, ringBatteryAt = s.ringBatteryAt, ringLowThreshold = s.ringLowThreshold,
            ringLinked = ringLinked(), ringMayBeFlat = runCatching { ringMayBeFlat() }.getOrDefault(false),
            workout = runCatching { workout(today) }.getOrNull(),
            otherStepsSource = runCatching { otherStepsSource() }.getOrDefault(false),
        )
    }

    /** Today's readiness-tuned step goal, computed exactly as Today does (TodayMath over the last two weeks). */
    private suspend fun tunedStepTarget(s: SettingsSnapshot, today: LocalDate, zone: ZoneId, steps: List<Sample>, totals: List<Sample>): Int {
        val from = today.minusDays(dev.avijit.orbithealth.ui.today.TodayMath.BASELINE_DAYS + 1).atStartOfDay(zone).toInstant()
        val to = today.plusDays(1).atStartOfDay(zone).toInstant()
        val input = dev.avijit.orbithealth.ui.today.DayInput(
            day = today, zone = zone,
            hr = samples(Metric.HEART_RATE, from, to).first(),
            hrv = samples(Metric.HRV, from, to).first(),
            spo2 = emptyList(), stress = emptyList(),
            steps = steps.filter { it.time >= from }, stepTotals = totals.filter { it.time >= from },
            sessions = sleepSessions(from.minus(java.time.Duration.ofHours(12)), to).first(),
            goals = dev.avijit.orbithealth.ui.today.GoalSettings(s.stepGoalBase, s.sleepGoalMin, s.bedtimeTarget),
            estimates = estimates(from, to).first(),
        )
        return dev.avijit.orbithealth.ui.today.TodayMath.compute(input).goals.firstOrNull()?.target?.takeIf { it > 0 } ?: s.stepGoalBase
    }

    /**
     * Records what [facts] shows as done today (and last night's wind-down), keeping the streak table's current and
     * best up to date. Idempotent: a completion already recorded is left alone.
     */
    suspend fun record(facts: DayFacts) {
        for (k in ActionKind.entries.filter { it.streaks }) {
            val days = facts.doneDays[k].orEmpty()
            val toRecord = listOf(facts.today, facts.today.minusDays(1)).filter { it in days }
            for (d in toRecord) {
                val id = coach.insertCompletion(ActionCompletionEntity(kind = k.name, day = d.toEpochDay(), atMs = facts.nowInstant.toEpochMilli()))
                if (id > 0) updateStreak(k, days, facts.today)
            }
        }
    }

    /** A completion the user made directly (the waist check-in), recorded at once. */
    suspend fun complete(kind: ActionKind, day: LocalDate, at: Instant) {
        if (coach.insertCompletion(ActionCompletionEntity(kind = kind.name, day = day.toEpochDay(), atMs = at.toEpochMilli())) > 0) {
            val days = coach.daysDone(kind.name, day.minusDays(HISTORY_DAYS).toEpochDay()).map(LocalDate::ofEpochDay).toSet()
            updateStreak(kind, days, day)
        }
    }

    private suspend fun updateStreak(k: ActionKind, days: Set<LocalDate>, today: LocalDate) {
        val cur = Streaks.current(days, today, k.weekly)
        val best = maxOf(coach.streak(k.name)?.best ?: 0, Streaks.best(days, k.weekly), cur)
        coach.upsertStreak(StreakEntity(k.name, cur, best, today.toEpochDay()))
    }

    companion object {
        /** How far back streaks look. */
        const val HISTORY_DAYS = 400L
        /** How far back steps are read for the steps streak. */
        const val STEP_HISTORY_DAYS = 60L

        /** Each local day's steps in [from]..[to] (DailySteps: the larger of the buckets' sum and the day's total). */
        fun dailySteps(buckets: List<Sample>, totals: List<Sample>, from: LocalDate, to: LocalDate, zone: ZoneId): Map<LocalDate, Int> {
            val byDay = buckets.groupBy { it.time.atZone(zone).toLocalDate() }
            val totalsByDay = totals.groupBy { DailySteps.dayOfTotal(it, zone) }
            return generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }
                .associateWith { d -> DailySteps.of(byDay[d].orEmpty(), totalsByDay[d].orEmpty()) }
                .filterValues { it > 0 }
        }

        /**
         * Evenings (the local day a night began) when the ring's sleep started no later than 30 minutes after the
         * bedtime target: the wind-down worked. Times are compared from noon, so 00:10 is after a 23:15 bedtime.
         */
        fun windDownDays(sessions: List<SleepSession>, bedtime: LocalTime, zone: ZoneId): Set<LocalDate> {
            fun fromNoon(t: LocalTime) = Math.floorMod(t.hour * 60 + t.minute - 12 * 60, 24 * 60)
            val limit = fromNoon(bedtime) + 30
            return sessions.filter { java.time.Duration.between(it.start, it.end).toHours() >= 3 }.mapNotNull { s ->
                val z = s.start.atZone(zone)
                val evening = if (z.toLocalTime() < LocalTime.NOON) z.toLocalDate().minusDays(1) else z.toLocalDate()
                evening.takeIf { fromNoon(z.toLocalTime()) <= limit }
            }.toSet()
        }
    }
}
