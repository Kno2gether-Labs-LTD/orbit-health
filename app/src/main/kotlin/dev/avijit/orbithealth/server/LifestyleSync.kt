package dev.avijit.orbithealth.server

import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.data.BodyMeasurementDao
import dev.avijit.orbithealth.data.CoachDao
import dev.avijit.orbithealth.data.FoodDao
import dev.avijit.orbithealth.data.FoodEntryEntity
import dev.avijit.orbithealth.insights.NightBreathing
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.scale.BodyCompositionModel
import dev.avijit.orbithealth.scale.OpenBiaModel
import dev.avijit.orbithealth.sync.BodyEstimatesDto
import dev.avijit.orbithealth.sync.BreathingNightDto
import dev.avijit.orbithealth.sync.BreathingSection
import dev.avijit.orbithealth.sync.CoachGoalsDto
import dev.avijit.orbithealth.sync.CoachSection
import dev.avijit.orbithealth.sync.CompletionDto
import dev.avijit.orbithealth.sync.FoodEntryDto
import dev.avijit.orbithealth.sync.StreakDto
import dev.avijit.orbithealth.sync.WaistDto
import dev.avijit.orbithealth.sync.WeighInDto
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Reads the phone's protocol-2 data for [ServerSync]: weigh-ins with the phone's body-composition estimates (computed
 * now from the raw weight and impedance, as the Weight screen does), the waist check-in, the food log, the coach's goals,
 * completions and streaks, and the night-breathing summary. Everything is read from the encrypted database and
 * settings; nothing is sent unless [ServerSync] finds the matching scope granted.
 */
class LifestyleSync(
    private val body: BodyMeasurementDao,
    private val food: FoodDao,
    private val coach: CoachDao,
    private val tombstones: dev.avijit.orbithealth.data.TombstoneDao? = null,
    private val settings: suspend () -> SettingsSnapshot,
    /** The daily kcal guide the Food log shows, or null without a profile. */
    private val kcalTarget: suspend () -> Int?,
    /** The night-breathing result over the recent nights, or null when it can't be computed. */
    private val breathingResult: suspend () -> NightBreathing.Result?,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val model: BodyCompositionModel = OpenBiaModel,
) {
    suspend fun weighInMaxRowId(): Long? = body.maxId()
    suspend fun weighInEarliestAfterRow(afterId: Long): Long? = body.minTimeAfter(afterId)

    suspend fun weighInsFrom(fromMs: Long): List<WeighInDto> {
        val profile = BodyProfile.from(settings())
        return body.from(fromMs).filter { it.weightKg in 2.0..300.0 }.map { e ->
            val est = profile?.let { p ->
                runCatching {
                    val c = model.estimate(p.input(e.weightKg, e.impedanceOhm, Instant.ofEpochMilli(e.timestampMs).atZone(zone()).toLocalDate()))
                    BodyEstimatesDto(
                        model.id, c.fatMethod.name, c.bmi.value, c.fatPct.value, c.fatMassKg.value, c.fatFreeMassKg.value, c.waterPct.value,
                        c.muscleMassKg?.value, c.bmrKcal.value, c.waistToHeight?.ratio,
                    )
                }.getOrNull()
            }
            WeighInDto(e.timestampMs, e.weightKg, e.impedanceOhm, e.vendorBmi, e.vendorFatPct, e.source, e.isOffline, est, e.uid.ifEmpty { null }, e.id)
        }
    }

    suspend fun waist(): WaistDto? {
        val s = settings()
        val cm = s.waistCm ?: return null
        return WaistDto((s.waistUpdatedOn ?: LocalDate.now(clock.withZone(zone()))).toString(), cm)
    }

    suspend fun foodMaxRowId(): Long? = food.maxId()
    suspend fun foodEarliestDayAfterRow(afterId: Long): LocalDate? = food.minDayAfter(afterId)?.let(LocalDate::ofEpochDay)

    suspend fun foodFrom(from: LocalDate): List<FoodEntryDto> =
        food.daysNow(from.toEpochDay(), Long.MAX_VALUE / 2).sortedWith(compareBy({ it.day }, { it.atMs }, { it.id })).map { it.dto() }

    suspend fun coach(fromDay: LocalDate): CoachSection {
        val s = settings()
        val g = s.coachGoals
        val goals = CoachGoalsDto(
            goals = g.kinds.sortedBy { it.ordinal }.map { it.name }, targetWeightKg = g.targetWeightKg, kcalTarget = kcalTarget(),
            stepGoal = s.stepGoalBase, sleepGoalMin = s.sleepGoalMin, bedtime = s.bedtimeTarget.format(HM), wakeTime = g.wakeTime.format(HM),
        )
        val completions = coach.completionsFromNow(fromDay.toEpochDay()).map { CompletionDto(it.kind, LocalDate.ofEpochDay(it.day).toString(), it.atMs) }
        val streaks = coach.streaksNow().map { st ->
            StreakDto(st.kind, st.current, st.best, LocalDate.ofEpochDay(st.lastDay).toString(), ActionKind.entries.firstOrNull { it.name == st.kind }?.weekly ?: false)
        }
        return CoachSection(clock.millis(), goals, completions, streaks)
    }

    suspend fun breathing(): BreathingSection? = when (val r = breathingResult()) {
        null -> null
        is NightBreathing.Result.NotEnough -> BreathingSection(clock.millis(), r.nights, NightBreathing.MIN_NIGHTS)
        is NightBreathing.Result.Summary -> BreathingSection(
            computedMs = clock.millis(), nightsCounted = r.nights.size, nightsNeeded = NightBreathing.MIN_NIGHTS,
            usualMeanSpo2 = r.usualMean, lowestSpo2 = r.lowest, shareUnder90 = r.shareUnder90, lowerNights = r.lowerNights,
            lastNightLower = r.lastNightLower,
            nights = r.nights.map { BreathingNightDto(it.start.toEpochMilli(), it.mean, it.lowest, it.samples, it.belowUsual) },
        )
    }

    private fun FoodEntryEntity.dto() = FoodEntryDto(
        LocalDate.ofEpochDay(day).toString(), atMs, meal, name, portion, kcal, proteinG, carbsG, fatG, waterMl, source,
        grams, gramsBasis, estimatedGrams, uid.ifEmpty { null }, id,
    )

    /** The oldest pending deletions (tombstones older than [TOMBSTONE_TTL_MS] are dropped first). */
    suspend fun tombstones(limit: Int): List<Tombstone> {
        val t = tombstones ?: return emptyList()
        t.prune(clock.millis() - TOMBSTONE_TTL_MS)
        return t.oldest(limit).map { Tombstone(it.id, it.kind, it.uid) }
    }

    suspend fun clearTombstones(ids: List<Long>) { if (ids.isNotEmpty()) tombstones?.delete(ids) }

    companion object {
        const val TOMBSTONE_TTL_MS = 400L * 24 * 3_600_000
        private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
