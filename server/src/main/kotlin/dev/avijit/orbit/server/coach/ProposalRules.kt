package dev.avijit.orbit.server.coach

import dev.avijit.orbithealth.content.EquipmentCatalog
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ProposalDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.util.UUID

/**
 * Turns a suggested change (from the model, the review rules or the agent's `propose_change`) into a stored-safe
 * [ProposalDto], or null when it is not acceptable. The payload is rebuilt from validated fields, never passed through.
 *
 * - Exercise ids must be in [Checks.allowed] (what the phone last said the user can do, plus the programme's own ids);
 *   with no known set, an exercise change is refused.
 * - Loads 0..[ProgramRules.MAX_LOAD_KG] kg; dates within [Checks.today] − 1 .. + [MAX_DAYS_AHEAD] days.
 * - REPLACE_PROGRAM must survive [ProgramRules] with at least one session.
 * - UPDATE_KIT names a place kind, optionally a place id (never a name), and 1..20 equipment ids, each in
 *   [Checks.equipment] (the equipment list) or `custom:<slug>`; it is always big.
 * - ADD_TREADMILL_SESSION names a date and a programme id, one of [Checks.cardio] (the installed pack's treadmill
 *   programmes) when known; it is always big, and applying it only plans the walk (the belt starts from a tap).
 * - Bigness mirrors the engine's `isBig(p, program, today)`: [BIG_KINDS] are always big; CHANGE_LOAD is small only as a
 *   step of at most [SMALL_STEP_FRACTION] and [SMALL_STEP_KG] from a known reference load ([Checks.referenceLoads]: the
 *   last logged load, else the planned one), and big with no reference. The model may mark others big, never the reverse.
 */
object ProposalRules {
    const val MAX_DAYS_AHEAD = 60L
    const val MAX_SUMMARY = 140
    val BIG_KINDS = setOf(
        ProposalDto.REPLACE_PROGRAM, ProposalDto.REPLACE_EXERCISE, ProposalDto.SWAP_SESSION, ProposalDto.REMEMBER_FACT, ProposalDto.UPDATE_KIT,
        ProposalDto.ADD_TREADMILL_SESSION,
    )
    const val SMALL_STEP_FRACTION = 0.10
    const val SMALL_STEP_KG = 5.0
    /** Lower case, as the phone's engine reads meals. */
    private val MEALS = setOf("breakfast", "lunch", "dinner", "snack")
    private val REF = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** [referenceLoads]: per exercise id, the last logged load, else the programme's planned load. */
    data class Checks(
        val allowed: Set<String>,
        val today: LocalDate,
        val defaultWhere: String = "HOME",
        val referenceLoads: Map<String, Double> = emptyMap(),
        /** Equipment ids UPDATE_KIT may name (besides `custom:<slug>`): the built-in list, plus the installed pack's. */
        val equipment: Set<String> = EquipmentCatalog.BUILT_IN.ids,
        /** Treadmill programme ids ADD_TREADMILL_SESSION may name; empty: any well-formed id (the phone checks its pack). */
        val cardio: Set<String> = emptySet(),
    )

    /** The engine's policy: always-big kinds, and a load change beyond a small step from a known reference (or with none). */
    fun isBig(kind: String, payload: JsonObject, checks: Checks): Boolean = when (kind) {
        in BIG_KINDS -> true
        ProposalDto.CHANGE_LOAD -> {
            val ref = (payload["exerciseId"] as? JsonPrimitive)?.content?.let { checks.referenceLoads[it] }
            val load = (payload["loadKg"] as? JsonPrimitive)?.doubleOrNull
            if (ref == null || load == null || ref <= 0.0) true
            else Math.abs(load - ref).let { d -> d > ref * SMALL_STEP_FRACTION + 1e-9 || d > SMALL_STEP_KG + 1e-9 }
        }
        else -> false
    }

    /** Programme, template and session ids in the phone engine's shape ([a-z0-9_], ≤ 64); exercise ids stay as they are. */
    fun normaliseIds(p: ProgramDto): ProgramDto {
        fun id(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9' || it == '_') it else '_' }.joinToString("").take(64).ifEmpty { "x" }
        return p.copy(id = id(p.id), templateId = id(p.templateId), sessions = p.sessions.map { it.copy(id = id(it.id)) })
    }

    fun build(kind: String, summary: String?, big: Boolean, payload: JsonObject, checks: Checks, origin: String, nowMs: Long): ProposalDto? {
        if (kind !in ProposalDto.KINDS) return null
        val clean = payload(kind, payload, checks) ?: return null
        val text = ProgramRules.clean(summary, MAX_SUMMARY) ?: return null
        return ProposalDto(
            id = "prop-" + UUID.randomUUID(), kind = kind, summary = text, big = big || isBig(kind, clean, checks), payload = clean,
            createdAt = nowMs, status = ProposalDto.PENDING, updatedAt = nowMs, origin = origin,
        )
    }

    private fun payload(kind: String, p: JsonObject, c: Checks): JsonObject? = when (kind) {
        ProposalDto.SWAP_SESSION -> {
            val from = date(p, "fromDate", c) ?: return null
            val to = date(p, "toDate", c) ?: return null
            if (from == to) null else buildJsonObject { put("fromDate", from.toString()); put("toDate", to.toString()) }
        }
        ProposalDto.REPLACE_EXERCISE -> {
            val session = p.s("sessionId")?.takeIf { REF.matches(it) } ?: return null
            val from = p.s("fromId")?.takeIf { ProgramRules.EXERCISE_ID.matches(it) } ?: return null
            val to = p.s("toId")?.takeIf { it in c.allowed } ?: return null
            if (from == to) null else buildJsonObject { put("sessionId", session); put("fromId", from); put("toId", to) }
        }
        ProposalDto.CHANGE_LOAD -> {
            val id = p.s("exerciseId")?.takeIf { it in c.allowed } ?: return null
            val load = (p["loadKg"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in 0.0..ProgramRules.MAX_LOAD_KG } ?: return null
            buildJsonObject { put("exerciseId", id); put("loadKg", Math.round(load * 4) / 4.0) }
        }
        ProposalDto.ADD_REST_DAY -> date(p, "date", c)?.let { d -> buildJsonObject { put("date", d.toString()) } }
        ProposalDto.MOVE_MEAL -> {
            val d = date(p, "date", c) ?: return null
            val meal = p.s("meal")?.lowercase()?.takeIf { it in MEALS } ?: return null
            val template = p.s("mealTemplateId")?.takeIf { REF.matches(it) } ?: return null
            buildJsonObject { put("date", d.toString()); put("meal", meal); put("mealTemplateId", template) }
        }
        ProposalDto.UPDATE_KIT -> {
            val kind = p.s("placeKind")?.uppercase()?.takeIf { it in ProposalDto.PLACE_KINDS } ?: return null
            val placeId = p.s("placeId")
            val add = ids(p["add"], c) ?: return null
            val remove = ids(p["remove"], c) ?: return null
            val ok = (placeId == null || PLACE_ID.matches(placeId)) && (add.isNotEmpty() || remove.isNotEmpty()) &&
                add.size + remove.size <= ProposalDto.MAX_KIT_CHANGES && add.none { it in remove }
            if (!ok) null else buildJsonObject {
                if (placeId != null) put("placeId", placeId)
                put("placeKind", kind)
                put("add", JsonArray(add.map(::JsonPrimitive)))
                put("remove", JsonArray(remove.map(::JsonPrimitive)))
            }
        }
        ProposalDto.ADD_TREADMILL_SESSION -> {
            val d = date(p, "date", c) ?: return null
            val id = p.s("programmeId")?.takeIf { PROGRAMME_ID.matches(it) && (c.cardio.isEmpty() || it in c.cardio) } ?: return null
            buildJsonObject { put("date", d.toString()); put("programmeId", id) }
        }
        ProposalDto.REMEMBER_FACT -> ProgramRules.clean(p.s("text"), MemoryFactDto.MAX_TEXT)?.let { t -> buildJsonObject { put("text", t) } }
        ProposalDto.REPLACE_PROGRAM -> {
            val raw = p["program"] as? JsonObject ?: return null
            val program = try { normaliseIds(json.decodeFromJsonElement(ProgramDto.serializer(), raw)) } catch (e: Exception) { return null }
            val r = ProgramRules.validate(program, c.allowed, c.today, c.defaultWhere)
            if (r.program.sessions.isEmpty()) null
            else buildJsonObject { put("program", json.encodeToJsonElement(ProgramDto.serializer(), r.program)) }
        }
        else -> null
    }

    /** Cardio programme ids as the content pack writes them. */
    private val PROGRAMME_ID = Regex("[a-z0-9_]{1,64}")

    /** Place ids as the phone makes them. */
    private val PLACE_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** Whether [id] may be named as kit: a known equipment id or `custom:<slug>`. */
    fun validEquipmentId(id: String, known: Set<String>): Boolean = id in known || EquipmentCatalog.isCustom(id)

    /** A list of equipment ids (absent: empty), distinct, or null when it is not a list or names anything unknown. */
    private fun ids(e: JsonElement?, c: Checks): List<String>? {
        if (e == null || e is JsonNull) return emptyList()
        val arr = e as? JsonArray ?: return null
        if (arr.size > ProposalDto.MAX_KIT_CHANGES) return null
        val out = arr.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() ?: return null }.distinct()
        return out.takeIf { l -> l.all { validEquipmentId(it, c.equipment) } }
    }

    private fun date(p: JsonObject, key: String, c: Checks): LocalDate? {
        val d = try { LocalDate.parse(p.s(key) ?: return null) } catch (e: Exception) { return null }
        return d.takeIf { !it.isBefore(c.today.minusDays(1)) && !it.isAfter(c.today.plusDays(MAX_DAYS_AHEAD)) }
    }

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.trim()

    /** Reads a JSON element that should be an object (a model's payload); anything else is an empty object. */
    fun obj(e: JsonElement?): JsonObject = e as? JsonObject ?: JsonObject(emptyMap())
}
