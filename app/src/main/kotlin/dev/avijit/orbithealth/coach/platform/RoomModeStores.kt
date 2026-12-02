package dev.avijit.orbithealth.coach.platform

import androidx.room.withTransaction
import dev.avijit.orbithealth.coach.engine.BusyEvent
import dev.avijit.orbithealth.coach.engine.Eligibility
import dev.avijit.orbithealth.coach.engine.EngineJson
import dev.avijit.orbithealth.coach.engine.ModeState
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.placesFromKit
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.cleanText
import dev.avijit.orbithealth.cycle.startProtection
import dev.avijit.orbithealth.data.BusyEventEntity
import dev.avijit.orbithealth.data.CoachModeEntity
import dev.avijit.orbithealth.data.InsightEventEntity
import dev.avijit.orbithealth.data.MachineSettingEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.PlaceEntity
import dev.avijit.orbithealth.data.ProofEntity
import dev.avijit.orbithealth.data.newUid
import dev.avijit.orbithealth.data.savePregnancyEnd
import dev.avijit.orbithealth.data.savePregnancyStart
import dev.avijit.orbithealth.server.InsightSyncSource
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.ProofRequest
import dev.avijit.orbithealth.sync.ProofResponse
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * [ModeStore] on the single `coach_mode` row (the engine's [ModeState] as JSON). No row (an upgrade from 0.8, or a
 * fresh install before onboarding): GUIDE, unlocked, not chosen. [body] gives the profile's age and BMI (null when
 * unknown).
 *
 * CycleRepository also changes this row, so each change reads and saves it in one transaction: saving the mode can't
 * overwrite a new pregnancy answer. [protecting] is RoomCareGate.protecting, so never call [saveEligibility] inside a
 * transaction. [onProtected] steps Commander down as soon as protection starts. [bodyChanges] emits when [body] may have changed, to keep [eligibility] up to date.
 */
class RoomModeStore(
    private val db: OrbitDatabase,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val body: suspend () -> Pair<Int?, Double?>,
    private val protecting: suspend (suspend () -> Unit) -> Unit = { it() },
    bodyChanges: Flow<Unit> = flowOf(Unit),
    private val onProtected: suspend () -> Unit = {},
) : ModeStore {
    private val dao = db.coachModeDao()
    private val cycle = db.cycleDao()

    private fun today() = LocalDate.now(clock.withZone(zone()))

    private fun parse(row: CoachModeEntity?): ModeState? = row?.stateJson?.let {
        try {
            EngineJson.decodeFromString(ModeState.serializer(), it)
        } catch (e: Exception) {
            null // unreadable: run GUIDE rather than fail
        }
    }

    override val state: Flow<ModeState> = dao.row().map { parse(it) ?: defaultModeState(today()) }
    override val chosen: Flow<Boolean> = dao.row().map { parse(it) != null }

    override suspend fun current(): ModeState = parse(dao.rowNow()) ?: defaultModeState(today())

    override suspend fun save(state: ModeState) {
        db.withTransaction {
            val row = dao.rowNow()
            dao.upsert(
                CoachModeEntity(
                    stateJson = EngineJson.encodeToString(ModeState.serializer(), state),
                    pregnant = row?.pregnant ?: false, eatingDisorderHistory = row?.eatingDisorderHistory ?: false,
                    updatedAtMs = clock.millis(), lastEvaluated = row?.lastEvaluated,
                ),
            )
        }
    }

    override val eligibility: Flow<Eligibility> = combine(dao.row(), cycle.care(), bodyChanges) { row, care, _ ->
        val (age, bmi) = body()
        Eligibility(age, bmi, row?.pregnant ?: false, row?.eatingDisorderHistory ?: false, careMode = care.on)
    }

    override suspend fun saveEligibility(pregnant: Boolean, eatingDisorderHistory: Boolean) {
        saveAnswer(pregnant, eatingDisorderHistory)
    }

    override suspend fun savePregnant(pregnant: Boolean): Boolean = saveAnswer(pregnant, eatingDisorderHistory = null)

    /** Null [eatingDisorderHistory] keeps the stored one. Returns whether a pregnancy is still recorded, read after the save. */
    private suspend fun saveAnswer(pregnant: Boolean, eatingDisorderHistory: Boolean?): Boolean {
        // Turning it on never relies on this read, which another change could make out of date.
        val mayChangeCare = pregnant || dao.rowNow()?.pregnant == true
        var recorded = true
        val save: suspend () -> Unit = { recorded = saveAnswers(pregnant, eatingDisorderHistory) }
        when {
            pregnant -> startProtection(after = onProtected) { protecting(save) }
            mayChangeCare -> protecting(save)
            else -> save()
        }
        return recorded
    }

    /** One transaction. The other answer is read and kept inside it, or changed only if [eatingDisorderHistory] is given. */
    private suspend fun saveAnswers(pregnant: Boolean, eatingDisorderHistory: Boolean?): Boolean = db.withTransaction {
        val old = cycle.rowNow()
        val hasDates = old.state?.dueDay != null
        if (pregnant && !old.recorded) cycle.savePregnancyStart(dueDay = null, fromScan = false)
        // With no dates, only the switch recorded it. With dates, it stays recorded until she ends it.
        if (!pregnant && old.recorded && !hasDates) cycle.savePregnancyEnd(today().toEpochDay())
        val now = clock.millis()
        if (eatingDisorderHistory == null) {
            // Only this column, so an unreadable other answer stays exactly as it is.
            if (dao.savePregnant(pregnant, now) == 0) {
                dao.upsert(CoachModeEntity(stateJson = null, pregnant = pregnant, eatingDisorderHistory = false, updatedAtMs = now))
            }
        } else {
            val row = dao.rowNow()
            dao.upsert(CoachModeEntity(stateJson = row?.stateJson, pregnant = pregnant, eatingDisorderHistory = eatingDisorderHistory, updatedAtMs = now, lastEvaluated = row?.lastEvaluated))
        }
        cycle.rowNow().recorded
    }

    override suspend fun saveEatingDisorder(yes: Boolean) {
        db.withTransaction {
            // Never writes the pregnancy answer: an unreadable one counts as protected, but Room reads it as false.
            if (dao.saveEatingDisorder(yes, clock.millis()) == 0) {
                dao.upsert(CoachModeEntity(stateJson = null, pregnant = false, eatingDisorderHistory = yes, updatedAtMs = clock.millis()))
            }
        }
    }

    override suspend fun lastEvaluated(): LocalDate? = dao.rowNow()?.lastEvaluated?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    override suspend fun markEvaluated(date: LocalDate) {
        db.withTransaction {
            val row = dao.rowNow()
            dao.upsert(
                (row ?: CoachModeEntity(stateJson = null, pregnant = false, eatingDisorderHistory = false, updatedAtMs = clock.millis()))
                    .copy(lastEvaluated = date.toString(), updatedAtMs = clock.millis()),
            )
        }
    }
}

/**
 * [PlaceStore] on Room. The first read with no places seeds them from the coaching [setup] (Review Focus 5): the
 * engine's [placesFromKit] over the kit programmes were built with ([CoachSetupDefaults.kitFor]), the user's default
 * place first, at the usual hour their preferred time implies.
 */
class RoomPlaceStore(
    db: OrbitDatabase,
    private val setup: suspend () -> CoachSetup,
    private val clock: Clock,
) : PlaceStore {
    private val dao = db.placeDao()
    private val lock = Mutex()

    override val places: Flow<List<Place>> = dao.all().onStart { seedIfEmpty() }.map { l -> l.map { it.toPlace() } }

    private suspend fun seedIfEmpty() = lock.withLock {
        if (dao.count() > 0) return@withLock
        val now = clock.millis()
        dao.insertAll(placesFromSetup(setup()).mapIndexed { i, p -> p.toEntity(i, now, now) })
    }

    override suspend fun save(place: Place) {
        lock.withLock {
            val now = clock.millis()
            val all = dao.allNow()
            val old = all.firstOrNull { it.id == place.id }
            val clean = place.copy(
                name = cleanText(place.name)?.take(MAX_NAME)?.ifBlank { null } ?: defaultName(place.kind),
                usualHour = place.usualHour?.coerceIn(0, 23),
                usualMinutes = place.usualMinutes.coerceIn(10, 240),
            )
            val e = clean.toEntity(old?.sortOrder ?: ((all.maxOfOrNull { it.sortOrder } ?: -1) + 1), old?.createdAtMs ?: now, now)
            dao.upsert(if (old == null) e else e.copy(lastMinutes = old.lastMinutes, lastUnavailable = old.lastUnavailable, lastBusy = old.lastBusy, lastUsedAtMs = old.lastUsedAtMs))
        }
    }

    override suspend fun delete(id: String): Boolean = lock.withLock {
        val all = dao.allNow()
        if (all.none { it.id == id } || all.size <= 1) return@withLock false
        dao.delete(id)
        dao.deleteSettingsOf(id)
        true
    }

    override fun machineSetting(placeId: String, exerciseId: String): Flow<String?> = dao.setting(placeId, exerciseId).map { it?.text }

    override suspend fun saveMachineSetting(placeId: String, exerciseId: String, text: String) {
        val clean = cleanText(text)?.trim()?.take(MAX_SETTING)
        if (clean.isNullOrBlank()) dao.deleteSetting(placeId, exerciseId)
        else dao.upsertSetting(MachineSettingEntity(placeId, exerciseId, clean, clock.millis()))
    }

    override suspend fun recordBusy(event: BusyEvent, choice: String?) {
        dao.insertBusy(BusyEventEntity(placeId = event.placeId, station = event.station.take(64), atMs = event.at.toEpochMilli(), choice = choice))
    }

    override suspend fun busyHistory(placeId: String, since: Instant): List<BusyEvent> =
        dao.busySince(placeId, since.toEpochMilli()).map { BusyEvent(it.placeId, it.station, Instant.ofEpochMilli(it.atMs)) }

    override suspend fun lastAnswer(placeId: String): PrecheckAnswer? {
        val e = dao.allNow().firstOrNull { it.id == placeId } ?: return null
        val minutes = e.lastMinutes ?: return null
        return PrecheckAnswer(placeId, minutes, e.lastUnavailable.orEmpty().split(',').filter { it.isNotBlank() }.toSet(), e.lastBusy)
    }

    override suspend fun saveAnswer(answer: PrecheckAnswer) {
        lock.withLock {
            val e = dao.allNow().firstOrNull { it.id == answer.placeId } ?: return@withLock
            dao.upsert(
                e.copy(
                    lastMinutes = answer.minutes.coerceIn(10, 240), lastUnavailable = answer.unavailable.sorted().joinToString(","),
                    lastBusy = answer.busy, lastUsedAtMs = clock.millis(),
                ),
            )
        }
    }

    override suspend fun lastPlaceId(): String? = dao.allNow().filter { it.lastUsedAtMs != null }.maxByOrNull { it.lastUsedAtMs!! }?.id

    companion object {
        const val GYM_ID = "gym"
        const val HOME_ID = "home"
        private const val MAX_NAME = 40
        private const val MAX_SETTING = 120

        /** The 0.8 kit as places ([placesFromKit]), the default place first, at the preferred time's hour. */
        fun placesFromSetup(setup: CoachSetup): List<Place> {
            val hour = when (setup.preferredTime) {
                "morning" -> 7
                "lunch" -> 12
                "evening" -> 18
                else -> null
            }
            val places = placesFromKit(CoachSetupDefaults.kitFor(setup)).map { it.copy(usualHour = hour) }
            return if (setup.defaultWhere == Where.GYM) places.sortedBy { if (it.kind == PlaceKind.GYM) 0 else 1 }
            else places.sortedBy { if (it.kind == PlaceKind.GYM) 1 else 0 }
        }

        /**
         * The coaching setup's kit ([CoachSetupDefaults.kitFor]: a gym with nothing ticked is the full gym) copied
         * onto the "gym" and "home" places, but only where a place's kit is still empty: edits in Places always win.
         * Returns the places that changed.
         */
        fun fillFromSetup(places: List<Place>, setup: CoachSetup): List<Place> {
            val kit = CoachSetupDefaults.kitFor(setup)
            return places.mapNotNull { p ->
                val from = when (p.id) { GYM_ID -> kit.gym; HOME_ID -> kit.home; else -> null }
                if (from != null && p.kit.isEmpty() && from.isNotEmpty()) p.copy(kit = from) else null
            }
        }

        fun defaultName(kind: PlaceKind) = when (kind) {
            PlaceKind.GYM -> "Gym"
            PlaceKind.OUTDOOR -> "Outdoors"
            PlaceKind.HOTEL -> "Hotel"
            PlaceKind.HOME -> "Home"
        }
    }
}

private fun PlaceEntity.toPlace() = Place(
    id, name, PlaceKind.entries.firstOrNull { it.name == kind } ?: PlaceKind.HOME,
    kit.split(',').filter { it.isNotBlank() }.toSet(), usualHour, usualMinutes,
)

private fun Place.toEntity(order: Int, created: Long, updated: Long) = PlaceEntity(
    id, name, kind.name, kit.filter { it.isNotBlank() && ',' !in it }.sorted().joinToString(","), usualHour, usualMinutes, order, created, updated,
)

/** [ProofStore] on Room (`proofs`). */
class RoomProofStore(db: OrbitDatabase) : ProofStore {
    private val dao = db.proofDao()

    override fun forDate(date: LocalDate): Flow<List<ProofRecord>> = dao.forDate(date.toString()).map { l -> l.map { it.toRecord() } }

    override suspend fun save(proof: ProofRecord) {
        dao.upsert(
            ProofEntity(
                proof.uid, proof.date.toString(), proof.meal.take(20), proof.kind, proof.judged, proof.verdict,
                proof.confidence.coerceIn(0.0, 1.0), proof.grams, proof.readingGrams, proof.createdAt.toEpochMilli(),
            ),
        )
    }
}

private fun ProofEntity.toRecord() = ProofRecord(
    uid, LocalDate.parse(date), meal, kind, judged, verdict, confidence, grams, readingGrams, Instant.ofEpochMilli(createdAt),
)

/**
 * [InsightLog] on Room (`insight_events`), and its push side ([InsightSyncSource]). [mode] names the coach mode at
 * the time of each event.
 */
class RoomInsightLog(
    db: OrbitDatabase,
    private val mode: suspend () -> String,
    private val clock: Clock,
    private val log: (String) -> Unit = {},
) : InsightLog, InsightSyncSource {
    private val dao = db.insightDao()

    override val events: Flow<List<InsightEvent>> = dao.recent(MAX_SHOWN).map { l ->
        l.map { e -> InsightEvent(e.uid, Instant.ofEpochMilli(e.atMs), e.kind, e.mode, parseAttrs(e.attrsJson).mapValues { (_, v) -> v.content }) }
    }

    override suspend fun log(kind: String, attrs: Map<String, Any?>) {
        if (kind !in InsightEventDto.KINDS) return
        try {
            val clean = sanitise(attrs)
            val m = try { mode() } catch (e: CancellationException) { throw e } catch (e: Exception) { "GUIDE" }
            dao.insert(InsightEventEntity(newUid(), clock.millis(), kind, m, EngineJson.encodeToString(JsonObject.serializer(), JsonObject(clean)), synced = false))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("insight not recorded: ${e.javaClass.simpleName}") // the record is best effort
        }
    }

    override suspend fun unsyncedInsights(limit: Int): List<InsightEventDto> = dao.unsynced(limit).map {
        InsightEventDto(it.uid, it.atMs, it.kind, it.mode, JsonObject(parseAttrs(it.attrsJson)))
    }

    override suspend fun insightsSynced(uids: List<String>) {
        for (page in uids.chunked(500)) dao.markSynced(page)
    }

    private fun parseAttrs(json: String): Map<String, JsonPrimitive> = try {
        EngineJson.decodeFromString(JsonObject.serializer(), json).mapNotNull { (k, v) -> (v as? JsonPrimitive)?.let { k to it } }.toMap()
    } catch (e: Exception) {
        emptyMap()
    }

    companion object {
        private const val MAX_SHOWN = 2_000
        private val KEY = Regex("[a-zA-Z][a-zA-Z0-9_]{0,31}")
        /** Codes, ids and enums only ("leg_press", "WAIT", "machine:leg_curl"): no spaces, so no sentences. */
        private val CODE = Regex("[A-Za-z0-9_.:-]{1,40}")

        /** Numbers, booleans and code-like strings; anything else (free text, nulls, objects) is dropped. */
        fun sanitise(attrs: Map<String, Any?>): Map<String, JsonElement> {
            val out = LinkedHashMap<String, JsonElement>()
            for ((k, v) in attrs) {
                if (out.size >= InsightEventDto.MAX_ATTRS) break
                if (!KEY.matches(k)) continue
                val p: JsonPrimitive = when (v) {
                    is Boolean -> JsonPrimitive(v)
                    is Int, is Long, is Short, is Byte -> JsonPrimitive((v as Number).toLong())
                    is Double -> if (v.isFinite()) JsonPrimitive(v) else continue
                    is Float -> if (v.isFinite()) JsonPrimitive(v.toDouble()) else continue
                    is Enum<*> -> JsonPrimitive(v.name)
                    is String -> if (CODE.matches(v)) JsonPrimitive(v) else continue
                    else -> continue
                }
                out[k] = p
            }
            return out
        }
    }
}

/** The three results "Prove this meal" can show. */
enum class ProofOutcome(val message: String) {
    LOGGED("Logged ✓"),
    SAVED_UNCHECKED("Saved — couldn't check it this time"),
    NOT_FOOD("That doesn't look like food — try again"),
}

/** The server's judge (`ServerClient.proof`); throws on any failure. Null in [ProofCapture] when no server can judge. */
fun interface ProofJudge {
    suspend fun judge(photo: ByteArray, request: ProofRequest): ProofResponse
}

/**
 * "Prove this meal" / "Show the scale": sends the photo to the user's server to judge and stores only the judgement.
 * No server, no model, or any failure: stored as submitted, unjudged, which counts as logged and is never a miss
 * (Review Focus 4). Only NOT_FOOD at or above [ProofResponse.MISS_CONFIDENCE] asks for another photo.
 */
class ProofCapture(
    private val proofs: ProofStore,
    private val judge: ProofJudge?,
    private val insights: InsightLog,
    private val clock: Clock,
    private val zone: () -> ZoneId,
) {
    suspend fun prove(
        photo: ByteArray, meal: String, kind: String, planMeal: String? = null, portionGrams: Int? = null, date: LocalDate? = null,
    ): ProofOutcome {
        val day = date ?: LocalDate.now(clock.withZone(zone()))
        val req = ProofRequest(kind = kind, planMeal = planMeal, portionGrams = portionGrams, zone = zone().id)
        insights.log(InsightEventDto.PROOF_SUBMITTED, mapOf("proofKind" to kind, "meal" to meal))
        val answer: ProofResponse? = if (judge == null) null else try {
            judge.judge(photo, req)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val judged = answer?.judged == true && answer.verdict in VERDICTS
        val verdict = if (judged) answer!!.verdict else ProofResponse.UNCLEAR
        val confidence = if (judged) answer!!.confidence.coerceIn(0.0, 1.0) else 0.0
        proofs.save(
            ProofRecord(
                newUid(), day, meal, kind, judged, verdict, confidence,
                answer?.grams?.takeIf { judged && it in 1..5_000 }, answer?.readingGrams?.takeIf { judged && it in 1..10_000 }, Instant.ofEpochMilli(clock.millis()),
            ),
        )
        val outcome = when {
            !judged -> ProofOutcome.SAVED_UNCHECKED
            verdict == ProofResponse.NOT_FOOD && confidence >= ProofResponse.MISS_CONFIDENCE -> ProofOutcome.NOT_FOOD
            else -> ProofOutcome.LOGGED
        }
        insights.log(
            InsightEventDto.PROOF_JUDGED,
            mapOf("proofKind" to kind, "meal" to meal, "judged" to judged, "verdict" to verdict, "confidence" to (Math.round(confidence * 100) / 100.0)),
        )
        return outcome
    }

    private companion object {
        val VERDICTS = setOf(ProofResponse.FOOD, ProofResponse.NOT_FOOD, ProofResponse.UNCLEAR)
    }
}
