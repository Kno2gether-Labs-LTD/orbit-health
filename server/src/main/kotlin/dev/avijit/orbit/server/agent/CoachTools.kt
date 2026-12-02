package dev.avijit.orbit.server.agent

import dev.avijit.orbit.server.AccessLog
import dev.avijit.orbit.server.Store
import dev.avijit.orbit.server.api.Ingest
import dev.avijit.orbit.server.coach.CoachBrain
import dev.avijit.orbit.server.coach.ProposalRules
import dev.avijit.orbithealth.content.EquipmentCatalog
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.Scope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong

/**
 * The coach tools of the phone's chat agent (not MCP, not the dashboard, which stay read-only):
 * `get_training` and `get_program` (training scope), `remember_fact` and `forget_fact` (coach_memory scope), and
 * `propose_change` (training, plus coach_memory for REMEMBER_FACT), which stores a PENDING [ProposalDto] for the phone and
 * never applies anything. [specs] lists only the tools the caller's scopes allow; a call to any other is refused as
 * `scope_denied` ([ScopeDenied]). Every call writes an access-log row, as the data tools do.
 */
class CoachTools(
    private val store: Store,
    private val accessLog: AccessLog,
    private val caller: Caller,
    private val deviceId: String?,
    private val brain: CoachBrain,
    private val zone: ZoneId,
    private val clock: Clock,
    /** The phone's "Learn from our chats": off, nothing new is remembered (no remember_fact, no REMEMBER_FACT). */
    private val learn: Boolean = false,
    /** The installed content pack's exercises, for `find_exercises` (catalogue content, offered to every caller). */
    private val catalog: () -> List<dev.avijit.orbithealth.content.ExerciseDef> = {
        runCatching { dev.avijit.orbit.server.content.ContentStore.forStore(store).exercises() }.getOrDefault(emptyList())
    },
) {
    private val training = Scope.TRAINING.wire in caller.scopes
    private val memory = Scope.COACH_MEMORY.wire in caller.scopes
    /** May write new facts: the scope and the user's learning switch. */
    private val remembers = memory && learn

    /** The equipment ids for UPDATE_KIT, compactly (the built-in list; "none" and "mat" are always assumed). */
    private val kitIds: String = (EquipmentCatalog.BUILT_IN.ids - setOf("none", "mat")).joinToString(",")

    val specs: List<ToolSpec> = buildList {
        add(ToolSpec(
            "find_exercises",
            "Search the exercise library: name, muscles, equipment, level, impact, joint-friendliness, three how-to cues and " +
                "which demo videos exist. Use it to name real exercises, explain how to do one, or find an alternative" +
                (if (training) " (pick a REPLACE_EXERCISE toId from results with in_your_list true; others the app won't accept)" else "") +
                ". All filters are optional; combine them.",
            schema(listOf(
                "query" to strProp("Words to match in the name or muscles, e.g. \"glutes\" or \"lunge\"."),
                "pattern" to strProp("A movement pattern, e.g. squat, hinge, lunge, push, pull, core, carry, cardio, mobility."),
                "equipment" to buildJsonObject {
                    put("type", "array"); put("items", buildJsonObject { put("type", "string") })
                    put("description", "Only exercises needing nothing beyond this kit (bodyweight and a mat are always fine), e.g. [\"dumbbell\", \"bench\"].")
                },
                "location" to enumProp("Where they'll train.", listOf("gym", "home", "outdoor")),
                "max_level" to enumProp("The hardest level to include.", listOf("beginner", "intermediate", "advanced")),
                "low_impact" to boolProp("Only low-impact (no jumping)."),
                "knee_friendly" to boolProp("Only knee-friendly."),
                "back_friendly" to boolProp("Only back-friendly."),
                "wrist_friendly" to boolProp("Only wrist-friendly."),
                "limit" to intProp("How many to return. Default ${ExerciseSearch.DEFAULT_LIMIT}.", 1, ExerciseSearch.MAX_LIMIT),
            )),
        ))
        if (training) {
            add(ToolSpec(
                "get_training",
                "Their logged workouts over the last N days: how many workouts and sets, and per exercise the sets, top load, " +
                    "average reps and effort (RPE 1 to 10), plus each workout's date, place and how it felt.",
                schema(listOf("days" to intProp("How many days back, today included. Default 14.", 1, MAX_DAYS))),
            ))
            add(ToolSpec(
                "get_program",
                "Their current training programme as the app holds it: name, weeks, start date, and each weekly session with its day, " +
                    "place and exercises (sets, reps, load).",
                schema(emptyList()),
            ))
        }
        if (remembers) {
            add(ToolSpec(
                "remember_fact",
                "Remember something lasting the person told you about themselves (an injury or limit, a preference, their schedule, " +
                    "their kit, a goal). One short fact in their words, at most ${MemoryFactDto.MAX_TEXT} characters. Don't store health readings.",
                schema(listOf(
                    "text" to strProp("The fact, e.g. \"trains before work on weekdays\"."),
                    "kind" to enumProp("What kind of fact. Default OTHER.", MemoryFactDto.KINDS.toList()),
                ), required = listOf("text")),
            ))
        }
        if (memory) {
            add(ToolSpec(
                "forget_fact",
                "Forget one remembered fact when they ask you to, by the id shown in brackets in your notes about them.",
                schema(listOf("id" to strProp("The fact's id.")), required = listOf("id")),
            ))
        }
        if (training) {
            add(ToolSpec(
                "propose_change",
                "Suggest a change to their plan. Nothing changes until they accept it in the app. Kinds and payloads: " +
                    "ADD_REST_DAY {date}; CHANGE_LOAD {exerciseId, loadKg}; REPLACE_EXERCISE {sessionId, fromId, toId}; " +
                    "SWAP_SESSION {fromDate, toDate}; MOVE_MEAL {date, meal, mealTemplateId}" + (if (remembers) "; REMEMBER_FACT {text}" else "") +
                    "; UPDATE_KIT {placeKind: GYM|HOME|OUTDOOR|HOTEL, add: [ids], remove: [ids]} when they gain or lose kit or train somewhere new " +
                    "(summary like \"Add Treadmill to Home?\"); ADD_TREADMILL_SESSION {date, programmeId} for a guided treadmill walk when " +
                    "they have a treadmill (programmeId one of: steady_walk_20, brisk_intervals_25, progressive_build_30, fat_burn_walk_30, " +
                    "recovery_walk_15, pyramid_24, or others in their content pack; it only plans the walk, they start the belt themselves). Dates are YYYY-MM-DD from today up to 60 days ahead; exercise ids must be ones " +
                    "in their programme; loads 0 to 300 kg. Kit ids (at most ${ProposalDto.MAX_KIT_CHANGES}): $kitIds, or custom:<slug> " +
                    "(lower case a-z, 0-9 and _, up to 33 characters) for anything else.",
                schema(listOf(
                    "kind" to enumProp("The kind of change.", (ProposalDto.KINDS - ProposalDto.REPLACE_PROGRAM - if (remembers) emptySet() else setOf(ProposalDto.REMEMBER_FACT)).toList()),
                    "summary" to strProp("One friendly sentence they will see, e.g. \"Take an extra rest day tomorrow.\""),
                    "payload" to buildJsonObject { put("type", "object"); put("description", "The kind's fields, as listed above.") },
                    "big" to buildJsonObject { put("type", "boolean"); put("description", "True for a change they should think about.") },
                ), required = listOf("kind", "summary", "payload")),
            ))
        }
    }

    fun run(name: String, a: JsonObject): JsonObject = when (name) {
        "find_exercises" -> findExercises(a)
        "get_training" -> getTraining(intArg(a, "days")?.coerceIn(1, MAX_DAYS) ?: 14)
        "get_program" -> logged("get_program", "", Scope.TRAINING) { programJson() }
        "remember_fact" -> if (remembers || !memory) remember(a) else throw IllegalArgumentException("learning from chats is off: nothing is remembered")
        "forget_fact" -> {
            val id = a.str("id") ?: throw IllegalArgumentException("id is required")
            logged("forget_fact", "", Scope.COACH_MEMORY) {
                // Only a fact that exists: a model's made-up id never leaves a tombstone behind.
                val known = store.memoryFact(id.take(64))?.takeIf { !it.forgotten }
                buildJsonObject { put("forgotten", known != null && store.forgetMemory(known.uid, clock.millis(), deviceId)) } to 1
            }
        }
        "propose_change" -> propose(a)
        else -> throw IllegalArgumentException("unknown tool")
    }

    private fun getTraining(days: Int): JsonObject = logged("get_training", "days=$days", Scope.TRAINING) {
        val today = LocalDate.now(clock.withZone(zone))
        val from = today.minusDays(days - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
        // Desk walks are activity, not workouts.
        val sessions = store.workoutSessions(from, clock.millis()).filter { it.countsAsTraining }
        val training = sessions.map { it.uid }.toSet()
        val sets = store.workoutSets(from, clock.millis()).filter { it.sessionUid in training }
        val bySession = sets.groupBy { it.sessionUid }
        buildJsonObject {
            put("days", days); put("workouts", sessions.size); put("sets", sets.size)
            putJsonArray("exercises") {
                for ((id, xs) in sets.groupBy { it.exerciseId }) addJsonObject {
                    put("exercise", id); put("name", CoachBrain.nameOf(id)); put("sets", xs.size)
                    put("top_load_kg", xs.mapNotNull { it.loadKg }.maxOrNull()?.let(::round1))
                    put("avg_reps", round1(xs.map { it.reps }.average()))
                    put("avg_rpe", xs.mapNotNull { it.rpe }.takeIf { it.isNotEmpty() }?.average()?.let(::round1))
                }
            }
            putJsonArray("workouts_list") {
                for (s in sessions.takeLast(MAX_LISTED)) addJsonObject {
                    put("date", Instant.ofEpochMilli(s.startedAt).atZone(zone).toLocalDate().toString())
                    put("minutes", (s.endedAt - s.startedAt) / 60_000); put("where", s.where.lowercase())
                    put("feeling", s.feeling?.lowercase()); put("sets", bySession[s.uid]?.size ?: 0)
                }
            }
            if (sessions.isEmpty()) put("note", "No workouts logged in this range.")
        } to sessions.size + sets.size
    }

    private fun findExercises(a: JsonObject): JsonObject {
        val f = ExerciseSearch.Filter(
            query = a.str("query")?.take(80),
            pattern = a.str("pattern")?.take(30),
            equipment = (a["equipment"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.take(40) }?.take(20)?.toSet(),
            location = a.str("location")?.lowercase()?.takeIf { it in setOf("gym", "home", "outdoor") },
            maxLevel = a.str("max_level")?.uppercase()?.let { v -> dev.avijit.orbithealth.content.Level.entries.firstOrNull { it.name == v } },
            lowImpact = a.flag("low_impact"), kneeFriendly = a.flag("knee_friendly"),
            backFriendly = a.flag("back_friendly"), wristFriendly = a.flag("wrist_friendly"),
            limit = intArg(a, "limit") ?: ExerciseSearch.DEFAULT_LIMIT,
        )
        val catalog = catalog()
        val r = ExerciseSearch.search(catalog, f)
        // The phone's eligible list is training data: only with that scope.
        val allowed = if (training) brain.allowedIds() else null
        accessLog.record(caller.actor, "find_exercises", "", r.matches.size)
        return buildJsonObject {
            put("matched", r.total); put("returned", r.matches.size)
            putJsonArray("exercises") {
                for (e in r.matches) addJsonObject {
                    put("id", e.id); put("name", e.name); put("pattern", e.pattern); put("category", e.category)
                    putJsonArray("muscles") { e.muscles.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray("equipment") { e.equipment.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray("locations") { e.locations.forEach { add(JsonPrimitive(it)) } }
                    put("level", e.level.name.lowercase()); put("impact", e.impact.name.lowercase())
                    putJsonArray("friendly_for") {
                        if (e.kneeFriendly) add(JsonPrimitive("knees")); if (e.backFriendly) add(JsonPrimitive("back")); if (e.wristFriendly) add(JsonPrimitive("wrists"))
                    }
                    e.station?.let { put("station", it) }
                    putJsonArray("cues") { e.cues.forEach { add(JsonPrimitive(it)) } }
                    put("video", ExerciseSearch.video(e))
                    if (allowed != null) put("in_your_list", e.id in allowed)
                }
            }
            when {
                catalog.isEmpty() -> put("note", "The exercise library isn't installed on this server yet.")
                r.total == 0 -> put("note", "Nothing matches all of those filters; try fewer.")
            }
        }
    }

    private fun programJson(): Pair<JsonObject, Int> {
        val p = brain.program() ?: return buildJsonObject { put("found", false) } to 0
        return buildJsonObject {
            put("found", true); put("name", p.name); put("weeks", p.weeks); put("start_date", p.startDate)
            put("sessions_per_week", p.sessions.size)
            putJsonArray("sessions") {
                for (s in p.sessions.sortedBy { it.dayOfWeek }) addJsonObject {
                    put("session_id", s.id); put("day", DayOfWeek.of(s.dayOfWeek).getDisplayName(TextStyle.FULL, Locale.UK))
                    put("name", s.name); put("where", s.where.lowercase())
                    putJsonArray("exercises") {
                        for (x in s.items) addJsonObject {
                            put("exercise", x.exerciseId); put("name", CoachBrain.nameOf(x.exerciseId))
                            put("sets", x.sets); put("reps", x.reps); put("load_kg", x.loadKg)
                        }
                    }
                }
            }
        } to 1
    }

    private fun remember(a: JsonObject): JsonObject = logged("remember_fact", "", Scope.COACH_MEMORY) {
        val text = Ingest.cleanFact(a.str("text") ?: "") ?: throw IllegalArgumentException("text is required")
        val kind = a.str("kind")?.uppercase()?.takeIf { it in MemoryFactDto.KINDS } ?: MemoryFactDto.OTHER
        val now = clock.millis()
        val fact = MemoryFactDto("fact-" + UUID.randomUUID(), text, kind, MemoryFactDto.SOURCE_CHAT, now, now)
        store.upsertMemory(fact, deviceId)
        buildJsonObject { put("remembered", true); put("id", fact.uid) } to 1
    }

    private fun propose(a: JsonObject): JsonObject {
        val kind = a.str("kind")?.uppercase() ?: throw IllegalArgumentException("kind is required")
        // Proposals are seen through the training scope; REMEMBER_FACT ones also need coach_memory.
        if (kind == ProposalDto.REMEMBER_FACT && !remembers) return logged("propose_change", "kind=$kind", Scope.COACH_MEMORY) { JsonObject(emptyMap()) to 0 }
        return logged("propose_change", "kind=${kind.take(20)}", Scope.TRAINING) {
            if (kind == ProposalDto.REPLACE_PROGRAM) throw IllegalArgumentException("a new programme is drafted in the app, not proposed in chat")
            val big = (a["big"] as? JsonPrimitive)?.booleanOrNull ?: false
            when (val r = brain.propose(kind, a.str("summary"), big, ProposalRules.obj(a["payload"]), ProposalDto.ORIGIN_CHAT, deviceId, zone, remembers)) {
                is CoachBrain.Proposed.Stored -> buildJsonObject {
                    put("proposed", true); put("id", r.proposal.id); put("kind", r.proposal.kind); put("big", r.proposal.big)
                    put("note", "Nothing has changed yet: they accept or decline it in the app.")
                } to 1
                CoachBrain.Proposed.Repeat -> buildJsonObject { put("proposed", false); put("note", "The same suggestion is already waiting for them in the app.") } to 0
                CoachBrain.Proposed.Full -> buildJsonObject { put("proposed", false); put("note", "They have plenty of suggestions waiting already; mention it instead.") } to 0
                CoachBrain.Proposed.Refused -> throw IllegalArgumentException(
                    "that change can't be suggested: use an exercise id from their programme, a load of 0 to 300 kg, dates from today to 60 days ahead, " +
                        "kit ids from the list (or custom:<slug>), and a summary",
                )
            }
        }
    }

    private fun <T> logged(action: String, detail: String, scope: Scope, block: () -> Pair<T, Int>): T {
        if (scope.wire !in caller.scopes) {
            accessLog.record(caller.actor, action, "DENIED $detail".trim(), 0)
            throw ScopeDenied(scope.wire)
        }
        val (result, rows) = block()
        accessLog.record(caller.actor, action, detail, rows)
        return result
    }

    private fun intArg(a: JsonObject, k: String): Int? =
        a[k]?.takeUnless { it is JsonNull }?.let { (it as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: throw IllegalArgumentException("$k must be a number") }

    companion object {
        /** Every coach tool name (offered or not), so a call outside the scopes is refused as scope_denied, not unknown. */
        val NAMES = setOf("find_exercises", "get_training", "get_program", "remember_fact", "forget_fact", "propose_change")
        const val MAX_DAYS = 90
        const val MAX_LISTED = 30

        private fun round1(v: Double): Double = (v * 10).roundToLong() / 10.0
        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.takeIf { it.isNotBlank() }
        private fun JsonObject.flag(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
        private fun boolProp(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }
        private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
        private fun intProp(desc: String, min: Int, max: Int) = buildJsonObject { put("type", "integer"); put("minimum", min); put("maximum", max); put("description", desc) }
        private fun enumProp(desc: String, values: List<String>) = buildJsonObject {
            put("type", "string"); put("description", desc); put("enum", JsonArray(values.map(::JsonPrimitive)))
        }
        private fun schema(props: List<Pair<String, JsonObject>>, required: List<String> = emptyList()) = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
            put("required", JsonArray(required.map(::JsonPrimitive)))
            put("additionalProperties", false)
        }
    }
}
