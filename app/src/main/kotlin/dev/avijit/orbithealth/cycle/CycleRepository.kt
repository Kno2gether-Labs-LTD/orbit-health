package dev.avijit.orbithealth.cycle

import androidx.room.withTransaction
import dev.avijit.orbithealth.data.CoachModeEntity
import dev.avijit.orbithealth.data.CycleDayEntity
import dev.avijit.orbithealth.data.CycleStateEntity
import dev.avijit.orbithealth.data.CycleStateRow
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.savePregnancyEnd
import dev.avijit.orbithealth.data.savePregnancyRemoved
import dev.avijit.orbithealth.data.savePregnancyStart
import java.time.Clock
import java.time.LocalDate
import java.time.Period as DatePeriod
import java.time.ZoneId
import java.time.temporal.ChronoUnit.DAYS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

data class PregnancyInfo(val due: LocalDate, val fromScan: Boolean)

/** UNKNOWN: no birthday, or it can't be read. Only ADULT allows the features for 18 and over. */
enum class AgeCheck { ADULT, UNDER_18, UNKNOWN }

/**
 * [pregnancy] is null when there are no dates, even if the "I'm pregnant" switch is on. [pregnancyRecorded] covers both,
 * and is true if the switch can't be read. [pregnantSwitch] is the switch alone, and null if it can't be read.
 */
data class CycleSettings(
    val enabled: Boolean,
    val goal: CycleGoal,
    val tryingSince: LocalDate?,
    val usualLength: Int?,
    val declaredLastStart: LocalDate?,
    val fertileEstimates: Boolean,
    val ignoreBefore: LocalDate?,
    val paused: Boolean,
    val periodReminder: Boolean,
    val coachConsent: Boolean,
    val suggestionDismissed: Boolean,
    val pregnancy: PregnancyInfo?,
    val pregnancyRecorded: Boolean,
    val pregnantSwitch: Boolean?,
    val care: CareState,
    /** The day the latest pregnancy ended, if one has. Only [CycleRepository.endPregnancy] sets it: [CycleRepository.update] ignores it. */
    val pregnancyEndedOn: LocalDate? = null,
)

/**
 * Cycle logs, settings, pregnancy and protection, stored only in the encrypted database. Each change is one
 * transaction. Refused input throws [IllegalArgumentException]; its message is fixed text that says nothing about her
 * data, because it could end up in a crash log.
 *
 * Never call the pregnancy or protection functions inside another transaction (see [RoomCareGate.protecting]).
 * [onProtected] steps Commander down as soon as protection starts. [dateChanges] emits straight away, then whenever the
 * date changes (midnight or a time-zone change).
 */
class CycleRepository(
    private val db: OrbitDatabase,
    private val gate: RoomCareGate,
    birthDate: Flow<LocalDate?>,
    private val clock: Clock,
    private val onProtected: suspend () -> Unit = {},
    private val dateChanges: Flow<Any?> = flowOf(Unit),
    private val zone: () -> ZoneId,
) {
    private val dao = db.cycleDao()

    private val age: Flow<AgeCheck> = birthDate.map(::ageOf).catch { emit(AgeCheck.UNKNOWN) }

    private fun today(): LocalDate = LocalDate.now(clock.withZone(zone()))

    private fun ageOf(birthDate: LocalDate?): AgeCheck = when {
        birthDate == null -> AgeCheck.UNKNOWN
        DatePeriod.between(birthDate, today()).years >= ADULT_AGE -> AgeCheck.ADULT
        else -> AgeCheck.UNDER_18
    }

    suspend fun ageCheck(): AgeCheck = age.first()

    // ---- reading ----

    val settings: Flow<CycleSettings> = dao.row().map { it.toSettings() }.distinctUntilChanged()

    fun days(from: LocalDate): Flow<List<CycleDay>> = dao.days(from.toEpochDay()).map { rows -> rows.map { it.toDay() } }

    private class Source(val row: CycleStateRow, val input: CycleInput)

    /**
     * Estimates are always paused while a pregnancy is recorded. Her birthday can change after she turns on TRYING or
     * fertile estimates, so age is checked again here.
     */
    private val source: Flow<Source> = combine(dao.row(), days(LocalDate.EPOCH), age) { row, days, age ->
        val s = row.toSettings()
        val adult = age == AgeCheck.ADULT
        Source(
            row,
            CycleInput(
                days = days,
                goal = if (adult) s.goal else CycleGoal.TRACK,
                usualLength = s.usualLength,
                declaredLastStart = s.declaredLastStart,
                fertileEstimates = adult && s.fertileEstimates,
                ignoreBefore = s.ignoreBefore,
                paused = s.paused || row.recorded,
            ),
        )
    }

    /** Also checks her age again. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val daily: Flow<Source> = dateChanges.flatMapLatest { source }

    /** Worked out again whenever the date changes. */
    fun view(): Flow<CycleView> = daily.map { estimateCycle(it.input, today()) }

    /** Today's GP prompts, without any dismissed in the last 30 days. Like [view], worked out again when the date changes. */
    fun prompts(): Flow<Set<GpPrompt>> = daily.map { source ->
        val today = today()
        val state = source.row.current
        val dismissed = dismissals(state.dismissedPrompts)
        gpPrompts(estimateCycle(source.input, today), source.input, state.tryingSince?.let(LocalDate::ofEpochDay), today)
            .filterNot { prompt -> dismissed[prompt]?.let { today.toEpochDay() - it in 0 until DISMISSED_DAYS } ?: false }
            .toSet()
    }

    // ---- days ----

    /** Replaces that day's log. A day with nothing in it is removed. */
    suspend fun saveDay(d: CycleDay) {
        val note = d.note?.takeIf { it.isNotBlank() }
        val temperature = d.temperatureC
        val day = d.copy(note = note)
        require(day.date <= today()) { "Future dates can't be saved" }
        require(temperature == null || temperature in TEMPERATURES) { "Temperature is out of range" }
        require(note == null || note.codePointCount(0, note.length) <= MAX_NOTE) { "Note is too long" }
        if (day == CycleDay(day.date)) clearDay(day.date) else dao.saveDay(day.toEntity())
    }

    suspend fun clearDay(date: LocalDate) = dao.deleteDay(date.toEpochDay())

    // ---- settings ----

    /**
     * Saves only the settings listed below. Changes to protected ones are ignored, so no screen can change protection
     * or a pregnancy this way. Limits apply only to what changes, so an old value never blocks another setting.
     */
    suspend fun update(change: (CycleSettings) -> CycleSettings) {
        val adult = ageCheck() == AgeCheck.ADULT
        db.withTransaction {
            val row = dao.rowNow()
            val old = row.toSettings()
            val new = change(old)
            val today = today()
            val needsAdult = (new.goal == CycleGoal.TRYING && old.goal != CycleGoal.TRYING) || (new.fertileEstimates && !old.fertileEstimates)
            require(adult || !needsAdult) { NOT_ADULT }
            require(new.usualLength == old.usualLength || new.usualLength == null || new.usualLength in USUAL_LENGTHS) { "Length is out of range" }
            for ((was, now) in listOf(old.tryingSince to new.tryingSince, old.declaredLastStart to new.declaredLastStart)) {
                require(now == was || now == null || now <= today) { "Future dates can't be saved" }
            }
            val state = row.current
            dao.saveState(
                state.copy(
                    enabled = new.enabled,
                    goal = new.goal.name,
                    tryingSince = new.tryingSince?.toEpochDay(),
                    usualLength = new.usualLength,
                    // Once a pregnancy has ended, only resumeEstimates can set it.
                    declaredLastStart = if (state.ignoreBefore == null) new.declaredLastStart?.toEpochDay() else state.declaredLastStart,
                    fertileEstimates = new.fertileEstimates,
                    periodReminder = new.periodReminder,
                    coachConsent = new.coachConsent,
                    suggestionDismissed = new.suggestionDismissed,
                ),
            )
        }
    }

    /** Hides [p] for 30 days from today, by the same clock as [prompts]. */
    suspend fun dismissPrompt(p: GpPrompt) = dismissPrompt(p, today())

    suspend fun dismissPrompt(p: GpPrompt, today: LocalDate) = db.withTransaction {
        val state = dao.rowNow().current
        val dismissed = dismissals(state.dismissedPrompts) + (p to today.toEpochDay())
        dao.saveState(state.copy(dismissedPrompts = dismissed.entries.joinToString(",") { "${it.key.name}=${it.value}" }))
    }

    /**
     * True once for each estimated period start: [send] runs only if this period's reminder hasn't been sent, and [start]
     * is recorded only once [send] says it worked, so the reminder isn't sent again for the same period (even if the
     * estimate moves a few days or the phone restarts) and a failed post doesn't use it up. In one transaction, so two
     * callers at once can't both send.
     */
    suspend fun claimReminder(start: LocalDate, send: suspend () -> Boolean = { true }): Boolean = db.withTransaction {
        val state = dao.rowNow().current
        val sent = state.reminderSentFor
        if (sent != null && Math.abs(sent - start.toEpochDay()) <= SAME_REMINDER_DAYS) return@withTransaction false
        if (!send()) return@withTransaction false
        dao.saveState(state.copy(reminderSentFor = start.toEpochDay()))
        true
    }

    // ---- pregnancy and protection ----

    /**
     * Starts a pregnancy and protection, or adds or corrects its dates. Null [info] keeps any recorded dates. It asks
     * again about exercise and sharing the week only for a new pregnancy, including a due date moved over 42 days.
     */
    suspend fun startPregnancy(info: PregnancyInfo?) {
        require(ageCheck() == AgeCheck.ADULT) { NOT_ADULT }
        require(info == null || isValidDue(info.due, today())) { "Date is out of range" }
        startProtection(after = onProtected) {
            gate.protecting {
                db.withTransaction {
                    dao.savePregnancyStart(info?.due?.toEpochDay(), info?.fromScan ?: false)
                    savePregnantAnswer(true)
                }
            }
        }
    }

    /**
     * Never asks why, and works without a birthday. Protection stays on until [returnToUsualPlans]. Does nothing if no
     * pregnancy is recorded, so a second tap can't move the end date or pause estimates again.
     */
    suspend fun endPregnancy() = clearPregnancy { dao.savePregnancyEnd(today().toEpochDay()) }

    /**
     * Only for when she says she wasn't pregnant, and never chosen for her. Like [endPregnancy], it keeps protection on
     * and does nothing if none is recorded, but it doesn't pause estimates or hide earlier periods.
     */
    suspend fun removeMistakenPregnancy() = clearPregnancy { dao.savePregnancyRemoved() }

    /** [save] must come first: it saves protection as on, which is read as on only while a pregnancy is recorded. */
    private suspend fun clearPregnancy(save: suspend () -> Unit) = gate.protecting {
        db.withTransaction {
            if (dao.rowNow().recorded) {
                save()
                savePregnantAnswer(false)
            }
        }
    }

    /** The "I'm pregnant" switch. Changes only that column, so the mode and the other answer are never rewritten. */
    private suspend fun savePregnantAnswer(pregnant: Boolean) {
        val answers = db.coachModeDao()
        if (answers.savePregnant(pregnant, clock.millis()) == 0 && pregnant) {
            answers.upsert(CoachModeEntity(stateJson = null, pregnant = true, eatingDisorderHistory = false, updatedAtMs = clock.millis()))
        }
    }

    /**
     * Turns estimates back on from [firstPeriod], the first day of her first period since the pregnancy ended. Call it
     * again to correct that day, earlier or later. False with no changes if a pregnancy is recorded, none has ended, or
     * the date is before it ended or in the future.
     */
    suspend fun resumeEstimates(firstPeriod: LocalDate): Boolean = db.withTransaction {
        val row = dao.rowNow()
        val day = firstPeriod.toEpochDay()
        val ended = row.current.pregnancyEndedOn
        if (row.recorded || ended == null || day < ended || firstPeriod > today()) return@withTransaction false
        dao.saveState(row.current.copy(paused = false, ignoreBefore = day, declaredLastStart = day))
        true
    }

    /**
     * The only way protection ends. Refused while a pregnancy is recorded: it must be ended first, or the switch turned
     * off if there are no dates. The screen must first tell her to check with her midwife, GP or physio.
     */
    suspend fun returnToUsualPlans() = db.withTransaction {
        val row = dao.rowNow()
        require(!row.recorded) { "Not available right now" }
        dao.saveState(row.current.copy(careMode = false, exerciseCleared = false))
    }

    /** Can only be turned on during protection, so it can't be set ahead of time. */
    suspend fun setExerciseCleared(yes: Boolean) {
        suspend fun save() = db.withTransaction {
            val state = dao.rowNow().current
            dao.saveState(state.copy(exerciseCleared = yes && state.careMode))
        }
        if (yes) save() else gate.protecting { save() }
    }

    private companion object {
        const val ADULT_AGE = 18
        const val MAX_NOTE = 500
        const val DISMISSED_DAYS = 30
        /** Starts this close are the same period. Under the shortest usable cycle, so the next one always gets its reminder. */
        const val SAME_REMINDER_DAYS = 10
        const val NOT_ADULT = "Needs an adult birthday"
        val TEMPERATURES = 34.0..42.0
        val USUAL_LENGTHS = 21..35
    }
}

private fun CycleStateRow.toSettings(): CycleSettings {
    val s: CycleStateEntity = current
    return CycleSettings(
        enabled = s.enabled,
        goal = enumOrNull<CycleGoal>(s.goal) ?: CycleGoal.TRACK,
        tryingSince = s.tryingSince?.let(LocalDate::ofEpochDay),
        usualLength = s.usualLength,
        declaredLastStart = s.declaredLastStart?.let(LocalDate::ofEpochDay),
        fertileEstimates = s.fertileEstimates,
        ignoreBefore = s.ignoreBefore?.let(LocalDate::ofEpochDay),
        paused = s.paused,
        periodReminder = s.periodReminder,
        coachConsent = s.coachConsent,
        suggestionDismissed = s.suggestionDismissed,
        pregnancy = s.dueDay?.let { PregnancyInfo(LocalDate.ofEpochDay(it), s.dueFromScan) },
        pregnancyRecorded = recorded,
        pregnantSwitch = switchOn,
        care = care.toState(),
        pregnancyEndedOn = s.pregnancyEndedOn?.let(LocalDate::ofEpochDay),
    )
}

private fun CycleDay.toEntity() = CycleDayEntity(
    day = date.toEpochDay(),
    flow = flow?.name,
    symptoms = symptoms.sorted().joinToString(",") { it.name },
    bleedingBetween = bleedingBetween,
    test = test?.name,
    temperatureC = temperatureC,
    note = note,
)

/** Unknown codes are left out. */
private fun CycleDayEntity.toDay() = CycleDay(
    date = LocalDate.ofEpochDay(day),
    flow = flow?.let { enumOrNull<Bleeding>(it) },
    symptoms = symptoms.split(',').mapNotNull { enumOrNull<Symptom>(it) }.toSet(),
    bleedingBetween = bleedingBetween,
    test = test?.let { enumOrNull<OvulationTest>(it) },
    temperatureC = temperatureC,
    note = note,
)

/** The day each prompt was dismissed. Anything unreadable is left out, so that prompt shows. */
private fun dismissals(text: String): Map<GpPrompt, Long> = text.split(',').mapNotNull { entry ->
    val prompt = enumOrNull<GpPrompt>(entry.substringBefore('='))
    val day = entry.substringAfter('=', "").toLongOrNull()
    if (prompt != null && day != null) prompt to day else null
}.toMap()

/** Not the coroutine Flow imported above. */
private typealias Bleeding = dev.avijit.orbithealth.cycle.Flow

private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? = enumValues<T>().firstOrNull { it.name == name }
