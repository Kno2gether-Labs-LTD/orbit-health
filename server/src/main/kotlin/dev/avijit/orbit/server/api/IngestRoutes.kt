package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.DeviceRow
import dev.avijit.orbit.server.Limits
import dev.avijit.orbit.server.PhoneZone
import dev.avijit.orbit.server.Store
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ring.SampleSource
import dev.avijit.orbithealth.ring.SleepStage
import dev.avijit.orbithealth.sync.BodyEstimatesDto
import dev.avijit.orbithealth.sync.BodySection
import dev.avijit.orbithealth.sync.BreathingNightDto
import dev.avijit.orbithealth.sync.BreathingSection
import dev.avijit.orbithealth.sync.CoachGoalsDto
import dev.avijit.orbithealth.sync.CoachSection
import dev.avijit.orbithealth.sync.CompletionDto
import dev.avijit.orbithealth.sync.DeletionDto
import dev.avijit.orbithealth.sync.DeviceInfoDto
import dev.avijit.orbithealth.sync.FoodEntryDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.InsightsSection
import dev.avijit.orbithealth.sync.NutritionSection
import dev.avijit.orbithealth.sync.StreakDto
import dev.avijit.orbithealth.sync.WeighInDto
import dev.avijit.orbit.server.coach.ProgramRules
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.MemorySection
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.TrainingSection
import dev.avijit.orbithealth.sync.WorkoutSessionDto
import dev.avijit.orbithealth.sync.WorkoutSetDto
import dev.avijit.orbithealth.sync.IngestResult
import dev.avijit.orbithealth.sync.SampleDto
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.sync.SleepDto
import dev.avijit.orbithealth.sync.scope
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.Json

/**
 * Idempotent ingest of one batch from a device.
 *
 * Policy (documented in the S3 report):
 * - Batches over [Limits.maxSamples] samples, [Limits.maxSleepSessions] sessions or [Limits.maxSegments] segments,
 *   or bodies over [Limits.maxIngestBytes], are refused whole with 413; the phone should send smaller chunks.
 * - Individual items that cannot be stored are skipped, not fatal, and counted in `samplesSkipped`/`sleepSkipped`:
 *   unknown metric/source names (exact enum names), values outside 0..1e9, timestamps before 1970 or more than a day
 *   in the future (they would poison the watermark), sleep sessions that end before they start or last over 24 h,
 *   and anything outside the device's scopes. Invalid segments are dropped from an otherwise valid session.
 * - A valid IANA `zone` is remembered on the device row as the user's zone; an invalid one is ignored.
 * - Device info needs the `profile` scope and sane values, otherwise it is silently ignored.
 * - Duplicates are ignored, except activity metrics where the larger value wins ([Store.insertSamples]).
 *
 * Protocol 2 sections, each only with its scope (otherwise dropped whole and counted in `extrasSkipped`):
 * - `body`: weigh-ins are upserted by (device, uid); unless the section is additive, this device's own other rows in its
 *   time range are removed (a deletion on the phone). Other devices' rows are never touched.
 *   Invalid weigh-ins (weight outside 2..300 kg, a time outside the range or in the future) are skipped; implausible
 *   estimates are dropped but the raw weigh-in is kept. The waist check-in (30..250 cm) is stored for its day.
 * - `nutrition`: the same for the food log, by local day. Names and portions are cleaned and capped;
 *   nutrition values are clamped to sane ranges; unknown meals are skipped.
 * - `coach`: goals and streaks replace the stored snapshot; completions are added (never removed).
 * - `breathing`: the summary replaces the stored one; nights are stored by start.
 * - `deletions`: tombstones remove this device's own row with that uid (weigh_in needs body, food needs nutrition,
 *   workout_session and workout_set need training; memory_fact needs coach_memory and forgets that shared fact).
 *
 * 0.9 coach-platform sections, each only with its scope:
 * - `training`: workouts and sets are upserted by (device, uid); a workout must start within the last
 *   [MAX_FUTURE_MS] ahead and last 0..24 h; sets need a known exercise-id shape and 0..[MAX_SET_REPS] reps, while an
 *   implausible load (over [ProgramRules.MAX_LOAD_KG] kg), RPE or duration is cleared, not fatal. The active programme
 *   ([TrainingSection.program]) is cleaned by [ProgramRules] and replaces the stored copy (snapshot `program`).
 * - `memory`: facts are upserted by uid (shared memory; the newest edit wins, but a tombstone always wins, whatever the
 *   timestamps); at most [MAX_FACTS_PER_DEVICE] active facts per phone; text is
 *   cleaned and capped at [MemoryFactDto.MAX_TEXT]; unknown kinds become OTHER and unknown sources USER.
 * - `insights` (0.9 modes): behaviour-record events stored by uid, append-only and idempotent; see [insights]. More
 *   than [InsightEventDto.MAX_PER_BATCH] events refuse the batch whole with 413.
 * Items over [Limits.maxExtraItems] in one batch are refused whole with 413.
 */
class Ingest(private val store: Store, private val clock: Clock, private val limits: Limits) {

    fun ingest(device: DeviceRow, batch: IngestBatch): IngestResult {
        val extraItems = (batch.body?.weighIns?.size ?: 0) + (batch.nutrition?.entries?.size ?: 0) +
            (batch.coach?.let { it.completions.size + it.streaks.size } ?: 0) + (batch.breathing?.nights?.size ?: 0) +
            (batch.deletions?.size ?: 0) +
            (batch.training?.let { it.sessions.size + it.sets.size } ?: 0) + (batch.memory?.facts?.size ?: 0) +
            (batch.insights?.events?.size ?: 0)
        if ((batch.insights?.events?.size ?: 0) > InsightEventDto.MAX_PER_BATCH ||
            batch.samples.size > limits.maxSamples || batch.sleep.size > limits.maxSleepSessions ||
            batch.sleep.sumOf { it.segments.size.toLong() } > limits.maxSegments || extraItems > limits.maxExtraItems
        ) {
            throw ApiError(HttpStatusCode.PayloadTooLarge, "batch_too_large")
        }
        val now = clock.millis()
        val latestAllowed = now + MAX_FUTURE_MS
        val scopes = device.scopes.mapNotNull(Scope::fromWire).toSet()

        val samples = batch.samples.filter { it.isValid(latestAllowed) && METRICS.getValue(it.metric).scope() in scopes }
        val sleep = if (Scope.SLEEP in scopes) batch.sleep.filter { it.isValid(latestAllowed) }.map { s ->
            s.copy(segments = s.segments.filter { g -> g.stage in STAGES && g.startMs > 0 && g.durationSec in 0..MAX_SESSION_SEC })
        } else emptyList()

        val s = if (samples.isEmpty()) null else store.insertSamples(samples, device.id)
        val z = if (sleep.isEmpty()) null else store.insertSleep(sleep, device.id)
        batch.device?.takeIf { Scope.PROFILE in scopes && it.isValid() }?.let { info ->
            store.upsertDeviceInfo(device.id, info.copy(firmware = info.firmware.trim()), now)
        }
        val extras = Extras()
        batch.body?.let { if (Scope.BODY in scopes) body(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.weighIns.size }
        batch.nutrition?.let { if (Scope.NUTRITION in scopes) nutrition(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.entries.size }
        batch.coach?.let { if (Scope.COACH in scopes) coach(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.completions.size }
        batch.breathing?.let { if (Scope.BREATHING in scopes) breathing(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.nights.size }
        batch.training?.let { if (Scope.TRAINING in scopes) training(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.sessions.size + it.sets.size }
        batch.memory?.let { if (Scope.COACH_MEMORY in scopes) memory(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.facts.size }
        batch.insights?.let { if (Scope.INSIGHTS in scopes) insights(device.id, it, latestAllowed, extras) else extras.skipped += 1 + it.events.size }
        batch.deletions?.forEach { d -> deletion(device.id, d, scopes, extras) }
        // Remember the phone's zone on its device row, so asks without one, MCP, the data API and the dashboard all
        // use the user's local days.
        PhoneZone.parse(batch.zone)?.let { z -> store.setDeviceZone(device.id, z.id, now) }
        store.touchDevice(device.id, now)
        return IngestResult(
            samplesNew = s?.new ?: 0, samplesDup = s?.dup ?: 0,
            sleepNew = z?.new ?: 0, sleepDup = z?.dup ?: 0,
            samplesSkipped = batch.samples.size - samples.size,
            sleepSkipped = batch.sleep.size - sleep.size,
            weighInsStored = extras.weighIns, foodStored = extras.food, completionsNew = extras.completions,
            breathingNights = extras.nights, extrasSkipped = extras.skipped, deletionsApplied = extras.deleted,
            workoutSessionsStored = extras.workouts, workoutSetsStored = extras.sets, memoryStored = extras.facts,
            insightsStored = extras.insights,
        )
    }

    private class Extras {
        var weighIns = 0; var food = 0; var completions = 0; var nights = 0; var skipped = 0; var deleted = 0
        var workouts = 0; var sets = 0; var facts = 0; var insights = 0
    }

    // ---- protocol 2 ----

    private fun body(deviceId: String, b: BodySection, latestAllowed: Long, x: Extras) {
        b.waist?.let { w ->
            val day = parseDate(w.date)
            if (day != null && w.cm.isFinite() && w.cm in 30.0..250.0) store.upsertWaist(day, w.cm, deviceId) else x.skipped++
        }
        if (b.fromMs < 0 || b.toMs < b.fromMs) { x.skipped += 1 + b.weighIns.size; return }
        val ok = b.weighIns.filter { it.epochMs in maxOf(1, b.fromMs)..minOf(b.toMs, latestAllowed) && it.isValid() }.map { it.clean() }
        x.skipped += b.weighIns.size - ok.size
        x.weighIns += store.syncWeighIns(deviceId, b.fromMs, b.toMs, ok, replace = !b.additive)
    }

    private fun WeighInDto.isValid() = weightKg.isFinite() && weightKg in 2.0..300.0 && (impedanceOhm == null || impedanceOhm in 0..5_000)

    private fun WeighInDto.clean() = copy(
        vendorBmi = vendorBmi?.takeIf { it.isFinite() && it in 5.0..100.0 },
        vendorFatPct = vendorFatPct?.takeIf { it.isFinite() && it in 0.0..80.0 },
        source = source.takeIf { CODE.matches(it) } ?: "LIVE",
        uid = uid?.takeIf { UID.matches(it) }, localId = localId?.takeIf { it > 0 },
        estimates = estimates?.takeIf { it.isPlausible() }?.let { it.copy(model = it.model.trim().take(40), fatMethod = it.fatMethod.takeIf { m -> CODE.matches(m) } ?: "") },
    )

    private fun BodyEstimatesDto.isPlausible(): Boolean {
        val all = listOfNotNull(bmi, fatPct, fatMassKg, fatFreeMassKg, waterPct, muscleMassKg, bmrKcal, waistToHeight)
        return all.all { it.isFinite() } && model.isNotBlank() && model.none { it.isISOControl() } &&
            bmi in 5.0..100.0 && fatPct in 0.0..80.0 && fatMassKg in 0.0..300.0 && fatFreeMassKg in 0.0..300.0 &&
            waterPct in 0.0..100.0 && (muscleMassKg?.let { it in 0.0..300.0 } ?: true) && bmrKcal in 0.0..10_000.0 &&
            (waistToHeight?.let { it in 0.1..2.0 } ?: true)
    }

    private fun nutrition(deviceId: String, n: NutritionSection, latestAllowed: Long, x: Extras) {
        val from = parseDate(n.fromDate)
        val to = parseDate(n.toDate)
        if (from == null || to == null || to.isBefore(from)) { x.skipped += 1 + n.entries.size; return }
        val ok = n.entries.mapNotNull { e ->
            val d = parseDate(e.date) ?: return@mapNotNull null
            if (d.isBefore(from) || d.isAfter(to) || e.atMs !in 1..latestAllowed || e.meal !in MEALS) return@mapNotNull null
            e.clean()
        }
        x.skipped += n.entries.size - ok.size
        x.food += store.syncFood(deviceId, from, to, ok, replace = !n.additive)
    }

    private fun FoodEntryDto.clean(): FoodEntryDto? {
        val water = meal == "WATER"
        val n = text(name) ?: if (water) "Water" else return null
        return copy(
            name = n, portion = text(portion).orEmpty(),
            kcal = if (water) null else kcal?.coerceIn(0, 10_000),
            proteinG = if (water) null else proteinG?.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000.0),
            carbsG = if (water) null else carbsG?.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000.0),
            fatG = if (water) null else fatG?.takeIf { it.isFinite() }?.coerceIn(0.0, 1_000.0),
            waterMl = if (water) (waterMl?.takeIf { it in 1..5_000 } ?: return null) else null,
            source = source.takeIf { it in FOOD_SOURCES } ?: "MANUAL",
            grams = grams?.takeIf { it.isFinite() && it in 0.0..5_000.0 },
            gramsBasis = gramsBasis?.takeIf { it in GRAMS_BASES },
            estimatedGrams = estimatedGrams?.takeIf { it.isFinite() && it in 0.0..5_000.0 },
            uid = uid?.takeIf { UID.matches(it) }, localId = localId?.takeIf { it > 0 },
        )
    }

    private fun coach(deviceId: String, c: CoachSection, latestAllowed: Long, x: Extras) {
        val completions = c.completions.filter { CODE.matches(it.kind) && parseDate(it.date) != null && it.atMs in 0..latestAllowed }
        val streaks = c.streaks.filter { CODE.matches(it.kind) && parseDate(it.lastDate) != null && it.current in 0..10_000 && it.best in 0..10_000 }
        x.skipped += (c.completions.size - completions.size) + (c.streaks.size - streaks.size)
        x.completions += store.insertCompletions(completions)
        val goals = c.goals?.let { g ->
            CoachGoalsDto(
                goals = g.goals.filter { CODE.matches(it) }.distinct().take(10),
                targetWeightKg = g.targetWeightKg?.takeIf { it.isFinite() && it in 2.0..300.0 },
                kcalTarget = g.kcalTarget?.takeIf { it in 500..10_000 },
                stepGoal = g.stepGoal?.takeIf { it in 0..200_000 },
                sleepGoalMin = g.sleepGoalMin?.takeIf { it in 0..1_440 },
                bedtime = g.bedtime?.takeIf(::isTime), wakeTime = g.wakeTime?.takeIf(::isTime),
            )
        }
        val snapshot = CoachSection(c.updatedMs.coerceIn(0, latestAllowed), goals, emptyList(), streaks)
        store.putSnapshot(SNAPSHOT_COACH, json.encodeToString(CoachSection.serializer(), snapshot), clock.millis(), deviceId)
    }

    private fun breathing(deviceId: String, b: BreathingSection, latestAllowed: Long, x: Extras) {
        fun spo2(v: Double?) = v?.takeIf { it.isFinite() && it in 50.0..100.0 }
        val nights = b.nights.filter { it.startMs in 1..latestAllowed && spo2(it.meanSpo2) != null && spo2(it.lowestSpo2) != null && it.samples in 0..1_000 }
        x.skipped += b.nights.size - nights.size
        x.nights += store.upsertBreathingNights(nights)
        val summary = BreathingSection(
            computedMs = b.computedMs.coerceIn(0, latestAllowed), nightsCounted = b.nightsCounted.coerceIn(0, 10_000),
            nightsNeeded = b.nightsNeeded.coerceIn(0, 1_000), usualMeanSpo2 = spo2(b.usualMeanSpo2), lowestSpo2 = spo2(b.lowestSpo2),
            shareUnder90 = b.shareUnder90?.takeIf { it.isFinite() && it in 0.0..1.0 }, lowerNights = b.lowerNights?.coerceIn(0, 10_000),
            lastNightLower = b.lastNightLower, nights = emptyList(),
        )
        store.putSnapshot(SNAPSHOT_BREATHING, json.encodeToString(BreathingSection.serializer(), summary), clock.millis(), deviceId)
    }

    private fun deletion(deviceId: String, d: DeletionDto, scopes: Set<Scope>, x: Extras) {
        val scope = when (d.kind) {
            DeletionDto.WEIGH_IN -> Scope.BODY
            DeletionDto.FOOD -> Scope.NUTRITION
            DeletionDto.WORKOUT_SESSION, DeletionDto.WORKOUT_SET -> Scope.TRAINING
            DeletionDto.MEMORY_FACT -> Scope.COACH_MEMORY
            else -> null
        }
        if (scope == null || scope !in scopes || !UID.matches(d.uid)) { x.skipped++; return }
        val removed = when (d.kind) {
            DeletionDto.WEIGH_IN -> store.deleteWeighIn(deviceId, d.uid)
            DeletionDto.FOOD -> store.deleteFood(deviceId, d.uid)
            DeletionDto.WORKOUT_SESSION -> store.deleteWorkoutSession(deviceId, d.uid)
            DeletionDto.WORKOUT_SET -> store.deleteWorkoutSet(deviceId, d.uid)
            else -> store.forgetMemory(d.uid, clock.millis(), deviceId)
        }
        if (removed) x.deleted++
    }

    // ---- 0.9 coach platform ----

    private fun training(deviceId: String, t: TrainingSection, latestAllowed: Long, x: Extras) {
        val sessions = t.sessions.filter { it.isValid(latestAllowed) }.map { it.clean() }
        val sets = t.sets.filter { it.isValid() }.map { it.clean() }
        x.skipped += (t.sessions.size - sessions.size) + (t.sets.size - sets.size)
        if (sessions.isNotEmpty() || sets.isNotEmpty()) {
            val (a, b) = store.syncWorkouts(deviceId, sessions, sets)
            x.workouts += a; x.sets += b
        }
        t.program?.let { p ->
            val today = java.time.Instant.ofEpochMilli(clock.millis()).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            val clean = ProgramRules.validate(p, allowed = null, defaultStart = today, defaultWhere = "HOME").program
            store.putSnapshot(SNAPSHOT_PROGRAM, json.encodeToString(ProgramDto.serializer(), clean), clock.millis(), deviceId)
        }
    }

    private fun WorkoutSessionDto.isValid(latestAllowed: Long) = UID.matches(uid) && startedAt in 1..latestAllowed &&
        endedAt in startedAt..minOf(latestAllowed, startedAt + MAX_SESSION_SEC * 1000L)

    private fun WorkoutSessionDto.clean() = copy(
        programId = programId?.takeIf { REF.matches(it) }, sessionId = sessionId?.takeIf { REF.matches(it) },
        where = where.takeIf { it in ProgramRules.WHERES } ?: "HOME", feeling = feeling?.takeIf { CODE.matches(it) },
    )

    private fun WorkoutSetDto.isValid() = UID.matches(uid) && UID.matches(sessionUid) && ProgramRules.EXERCISE_ID.matches(exerciseId) &&
        setIndex in 0..MAX_SET_INDEX && reps in 0..MAX_SET_REPS

    private fun WorkoutSetDto.clean() = copy(
        loadKg = loadKg?.takeIf { it.isFinite() && it in 0.0..ProgramRules.MAX_LOAD_KG },
        rpe = rpe?.takeIf { it in 1..10 }, durationSec = durationSec?.takeIf { it in 0..MAX_SESSION_SEC },
    )

    private fun memory(deviceId: String, m: MemorySection, latestAllowed: Long, x: Extras) {
        for (f in m.facts) {
            val ok = UID.matches(f.uid) && f.createdAt in 1..latestAllowed && f.updatedAt in f.createdAt..latestAllowed
            val text = cleanFact(f.text)
            if (!ok || (text == null && !f.forgotten)) { x.skipped++; continue }
            // Per-device row cap: a phone cannot fill the shared memory (forgetting is always allowed).
            if (!f.forgotten && store.memoryFact(f.uid) == null && store.activeMemoryCount(deviceId) >= MAX_FACTS_PER_DEVICE) { x.skipped++; continue }
            val clean = f.copy(
                text = if (f.forgotten) "" else text!!, kind = f.kind.takeIf { it in MemoryFactDto.KINDS } ?: MemoryFactDto.OTHER,
                source = f.source.takeIf { it in MemoryFactDto.SOURCES } ?: MemoryFactDto.SOURCE_USER,
            )
            if (store.upsertMemory(clean, deviceId)) x.facts++
        }
    }

    // ---- 0.9 modes: the behaviour record ----

    /**
     * Valid events are stored by uid (a re-sent uid is kept as first stored) and all count as stored; invalid ones are
     * skipped: an unknown kind or mode, a bad uid, a time outside 1..[latestAllowed], or attrs that are not small and
     * primitive ([isCleanAttrs]). Events carry no names, free text or photos, and these checks keep it that way.
     */
    private fun insights(deviceId: String, sec: InsightsSection, latestAllowed: Long, x: Extras) {
        val ok = sec.events.filter { e ->
            UID.matches(e.uid) && e.atMs in 1..latestAllowed && e.kind in InsightEventDto.KINDS && e.mode in CoachModeDto.MODES && isCleanAttrs(e.attrs)
        }.distinctBy { it.uid }
        x.skipped += sec.events.size - ok.size
        if (ok.isNotEmpty()) store.insertInsights(deviceId, ok)
        x.insights += ok.size
    }

    private fun parseDate(s: String): LocalDate? = if (s.length != 10) null else try { LocalDate.parse(s) } catch (e: Exception) { null }

    private fun isTime(s: String): Boolean = s.length == 5 && try { LocalTime.parse(s); true } catch (e: Exception) { false }

    /** Trimmed, control and format characters removed, whitespace collapsed, at most [MAX_TEXT]; null when empty. */
    private fun text(s: String): String? =
        s.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT).trim().ifEmpty { null }

    private fun SampleDto.isValid(latestAllowed: Long) =
        metric in METRICS && source in SOURCES && epochMs in 1..latestAllowed && value.isFinite() && value in 0.0..MAX_VALUE

    private fun SleepDto.isValid(latestAllowed: Long) =
        startMs > 0 && endMs > startMs && endMs <= latestAllowed && endMs - startMs <= MAX_SESSION_SEC * 1000L

    private fun DeviceInfoDto.isValid() =
        deviceId >= 0 && batteryPct in 0..100 && firmware.trim().length in 1..64 && firmware.none { it.isISOControl() }

    companion object {
        private val METRICS = Metric.entries.associateBy { it.name }
        private val SOURCES = SampleSource.entries.map { it.name }.toSet()
        private val STAGES = SleepStage.entries.map { it.name }.toSet()
        const val MAX_FUTURE_MS = 24 * 3_600_000L
        const val MAX_SESSION_SEC = 24 * 3_600
        const val MAX_VALUE = 1e9
        const val MAX_TEXT = 80
        const val SNAPSHOT_COACH = "coach"
        const val SNAPSHOT_BREATHING = "breathing"
        /** 0.9: the phone's active programme (training scope). */
        const val SNAPSHOT_PROGRAM = "program"
        const val MAX_SET_REPS = 500
        /** Active memory facts one phone may hold (ingest and `POST /v1/coach/memory`). */
        const val MAX_FACTS_PER_DEVICE = 500
        const val MAX_SET_INDEX = 99
        /** A programme or session reference from the phone. */
        private val REF = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}")

        /** An insight attribute name: a short identifier. */
        private val ATTR_KEY = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        /** The longest string an insight attribute may hold (enums and model ids, never free text). */
        const val MAX_ATTR_STRING = 40

        /** At most [InsightEventDto.MAX_ATTRS] keys, each a short name with a number, boolean, null or short string. */
        fun isCleanAttrs(attrs: kotlinx.serialization.json.JsonObject): Boolean =
            attrs.size <= InsightEventDto.MAX_ATTRS && attrs.all { (k, v) ->
                ATTR_KEY.matches(k) && v is kotlinx.serialization.json.JsonPrimitive &&
                    (!v.isString || (v.content.length <= MAX_ATTR_STRING && v.content.none { it.isISOControl() }))
            }

        /** A memory fact's text: cleaned like other user text, capped at [MemoryFactDto.MAX_TEXT]; null when empty. */
        fun cleanFact(s: String): String? = ProgramRules.clean(s, MemoryFactDto.MAX_TEXT)
        private val CODE = Regex("[A-Z][A-Z0-9_]{0,31}")
        /** A phone's row uid: a UUID or similar opaque id. */
        private val UID = Regex("[A-Za-z0-9-]{8,64}")
        private val MEALS = setOf("BREAKFAST", "LUNCH", "DINNER", "SNACK", "WATER")
        val FOOD_SOURCES = setOf("MANUAL", "BARCODE", "PHOTO_ESTIMATE")
        val GRAMS_BASES = setOf("ESTIMATED", "EDITED", "WEIGHED")
        private val json = Json { encodeDefaults = false; explicitNulls = false }
    }
}

/** `POST /v1/ingest` (device token): body [IngestBatch] → [IngestResult]. */
fun Route.ingestRoutes(ingest: Ingest, limits: Limits, limiter: RateLimiter) {
    post("/v1/ingest") {
        // Per device, checked before the body is read: 429 `rate_limited` past [Limits.ingestsPerMinute].
        if (!limiter.tryAcquire(call.device.id)) throw ApiError(HttpStatusCode.TooManyRequests, "rate_limited")
        val batch = call.receiveLimited(IngestBatch.serializer(), limits.maxIngestBytes)
        call.respond(ingest.ingest(call.device, batch))
    }
}
