package dev.avijit.orbit.server.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToLong

/**
 * A deterministic stand-in model for tests and the debug end-to-end run (enabled only with `ORBIT_SCRIPTED_AGENT=1`).
 *
 * For a new question it calls one tool: `get_body_composition` for body fat, `get_weight_trend` for weight,
 * `get_nutrition` for food, `get_streaks` for streaks, `get_breathing` for breathing, `get_sleep(last night)` when the
 * question mentions sleep, otherwise `get_metric(HEART_RATE, last 24 h, avg)`. Once the tool result arrives it answers with the numbers from that
 * result, word for word, and never computes anything itself.
 */
class ScriptedProvider(private val clock: Clock, private val zone: ZoneId) : ModelProvider {
    override val model = MODEL

    /**
     * A food-photo request gets a fixed, plausible estimate (debug runs only; it never looks at the image). A coach
     * programme request gets one full-body session from the first eligible ids in the request; a coach review, none.
     */
    override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>, format: OutputFormat?): ModelReply = when (format?.name) {
        "food_estimate" -> ModelReply.Text(FOOD_ESTIMATE)
        "coach_proof" -> ModelReply.Text(PROOF)
        "coach_program" -> ModelReply.Text(program((messages.lastOrNull { it is Msg.User } as? Msg.User)?.text.orEmpty()))
        "coach_review" -> ModelReply.Text("""{"proposals":[]}""")
        else -> chat(messages, tools)
    }

    private fun program(request: String): String {
        val ids = ELIGIBLE_ID.findAll(request.substringAfter("\"eligible\"", "").substringBefore("\"eligibleExerciseIds\"").substringBefore("Template to follow")).map { it.groupValues[1] }.distinct().take(5).toList()
        val items = ids.joinToString(",") { """{"exerciseId":"$it","sets":3,"reps":"8-12","restSec":75,"loadKg":null}""" }
        // One full-body session on each day the person trains (their chosen days, else spread over the week).
        val chosen = Regex(""""trainingDays"\s*:\s*\[([0-9,\s]*)]""").find(request)?.groupValues?.get(1)
            ?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it in 1..7 }?.distinct()?.sorted().orEmpty()
        val perWeek = Regex(""""daysPerWeek"\s*:\s*(\d+)""").find(request)?.groupValues?.get(1)?.toIntOrNull() ?: 3
        val days = chosen.ifEmpty { dev.avijit.orbit.server.coach.FallbackProgram.daysFor(perWeek) }
        val sessions = days.mapIndexed { i, d -> """{"id":"s${i + 1}","name":"Full body","dayOfWeek":$d,"where":"HOME","items":[$items]}""" }
        return """{"name":"Full body","templateId":"scripted","weeks":4,"sessions":[${sessions.joinToString(",")}]}"""
    }

    override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply {
        // A coach moment: a fixed line with stray markdown and whitespace, which the server cleans.
        if ((messages.firstOrNull() as? Msg.System)?.text?.startsWith(dev.avijit.orbit.server.coach.MomentWriter.MARKER) == true) return ModelReply.Text(MOMENT)
        val lastUser = messages.indexOfLast { it is Msg.User }
        val result = messages.drop(lastUser + 1).filterIsInstance<Msg.ToolResult>().lastOrNull()
        if (result != null) return ModelReply.Text(answer(result))

        val question = (messages.getOrNull(lastUser) as? Msg.User)?.text.orEmpty().lowercase()
        // Coach tools, only when the agent offers them (the phone's chat, not MCP or the dashboard).
        if (tools.any { it.name == "propose_change" }) coachCall(question)?.let { return ModelReply.ToolCalls(listOf(it)) }
        val lifestyle = LIFESTYLE.firstOrNull { (words, _) -> words.containsMatchIn(question) }?.second
        val call = if (lifestyle != null) {
            ToolCall("scripted_1", lifestyle, buildJsonObject { if (lifestyle != "get_streaks" && lifestyle != "get_breathing" && lifestyle != "get_nutrition") put("days", 30) })
        } else if (SLEEP_WORDS.any { it in question }) {
            ToolCall("scripted_1", "get_sleep", buildJsonObject { put("night", LocalDate.now(clock.withZone(zone)).minusDays(1).toString()) })
        } else {
            val now = LocalDateTime.now(clock.withZone(zone))
            ToolCall("scripted_1", "get_metric", buildJsonObject {
                put("metric", "HEART_RATE")
                put("from", now.minus(Duration.ofHours(24)).format(MINUTES))
                put("to", now.format(MINUTES))
                put("agg", "avg")
            })
        }
        return ModelReply.ToolCalls(listOf(call))
    }

    private fun coachCall(q: String): ToolCall? {
        val today = LocalDate.now(clock.withZone(zone))
        return when {
            REMEMBER.containsMatchIn(q) -> ToolCall("scripted_1", "remember_fact", buildJsonObject {
                put("text", q.substringAfter("remember").removePrefix(" that").trim().trimEnd('.', '!').ifEmpty { q })
                put("kind", "OTHER")
            })
            REST_DAY.containsMatchIn(q) -> ToolCall("scripted_1", "propose_change", buildJsonObject {
                put("kind", "ADD_REST_DAY"); put("summary", "An extra rest day tomorrow")
                put("payload", buildJsonObject { put("date", today.plusDays(1).toString()) })
            })
            TRAINING.containsMatchIn(q) -> ToolCall("scripted_1", "get_training", buildJsonObject { put("days", 14) })
            PROGRAM.containsMatchIn(q) -> ToolCall("scripted_1", "get_program", buildJsonObject {})
            else -> null
        }
    }

    private fun answer(r: Msg.ToolResult): String {
        val o = try { Json.parseToJsonElement(r.content) as? JsonObject } catch (e: Exception) { null }
            ?: return "Sorry, I couldn't read your data just now."
        if (r.isError) {
            val scope = o.s("scope")
            return if (o.s("error") == "scope_denied" && scope != null) {
                "I don't have access to your $scope data. You can share it in the app under Agent & sync."
            } else if (o.s("error") == "scope_denied") {
                "No health data has been shared with me. You can share it in the app under Agent & sync."
            } else {
                "Sorry, I couldn't read your data just now."
            }
        }
        return when (r.name) {
            "get_sleep" -> sleepAnswer(o)
            "get_metric" -> metricAnswer(o)
            "get_weight_trend" -> if (o.s("found") != "true") "I couldn't find any weigh-ins in the last ${o.s("days")} days." else
                "Over the last ${o.s("days")} days your weight changed by ${o.s("change_kg")} kg, to ${(o["latest"] as? JsonObject)?.s("kg")} kg " +
                    "(${o.s("weigh_ins")} weigh-ins). Source: get_weight_trend."
            "get_body_composition" -> if (o.s("found") != "true") "I couldn't find any body-composition estimates in that range." else
                "Your estimated body fat went from ${(o["fat_pct"] as? JsonObject)?.s("first")}% to ${(o["fat_pct"] as? JsonObject)?.s("latest")}% " +
                    "over the last ${o.s("days")} days (an estimate). Source: get_body_composition."
            "get_nutrition" -> "On ${o.s("date")} you logged ${o.s("kcal")} kcal" +
                (o.s("kcal_target")?.let { " of a ~$it kcal guide (${o.s("kcal_remaining")} kcal left)" } ?: "") + ". Source: get_nutrition."
            "get_streaks" -> {
                val st = (o["streaks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                if (st.isEmpty()) "I couldn't find any streaks yet."
                else st.joinToString("; ", postfix = ". Source: get_streaks.") { "${it.s("kind")}: ${it.s("current")} ${it.s("unit")}${if (it.s("alive") == "true") "" else " (broken)"}" }
            }
            "get_breathing" -> when (o.s("status")) {
                null -> "I don't have a night-breathing summary yet."
                "not_enough_nights" -> "There aren't enough nights yet for a breathing summary (${o.s("nights_counted")} of ${o.s("nights_needed")})."
                else -> "${o.s("nights_lower_than_usual")} recent nights were lower than your usual overnight SpO2 of ${o.s("usual_mean_spo2")}%. " +
                    "This is not a diagnosis. Source: get_breathing."
            }
            "remember_fact" -> "Got it, I'll keep that in mind."
            "forget_fact" -> "Done, I've let that go."
            "propose_change" -> if (o.s("proposed") == "true") "Good idea. I've suggested it in your plan, so you can accept it when you're ready." else
                "That one's already waiting in your plan for you to accept."
            "get_training" -> "You've done ${o.s("workouts")} workouts in the last ${o.s("days")} days, ${o.s("sets")} sets in all."
            "get_program" -> if (o.s("found") != "true") "You don't have a programme yet. Want me to draft one?" else
                "You're on ${o.s("name")}, with ${o.s("sessions_per_week")} sessions a week."
            else -> "I looked at your data (${r.name}) but have nothing to add."
        }
    }

    private fun sleepAnswer(o: JsonObject): String {
        val night = o.s("night") ?: "last night"
        if (o.s("found") != "true") return "I couldn't find any sleep recorded for the night of $night."
        val asleep = o.s("asleep_min")?.toLongOrNull() ?: 0
        val stages = (o["stages_min"] as? JsonObject).orEmpty().entries
            .sortedBy { STAGE_ORDER.indexOf(it.key).let { i -> if (i < 0) 99 else i } }
            .joinToString(", ") { (k, v) -> "${k.lowercase()} ${(v as? JsonPrimitive)?.content} min" }
        val start = o.s("start")?.substringAfter('T')
        val end = o.s("end")?.substringAfter('T')
        return "On the night of $night you slept ${asleep / 60} h ${asleep % 60} min ($stages), " +
            "from $start to $end. Source: get_sleep."
    }

    private fun metricAnswer(o: JsonObject): String {
        val point = (o["points"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return "I couldn't find any heart-rate readings in the last 24 hours."
        val value = (point["value"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return "I couldn't find any heart-rate readings in the last 24 hours."
        val n = point.s("n") ?: "?"
        return "Your average heart rate over the last 24 hours was ${fmt(value)} ${o.s("unit") ?: "bpm"}, from $n readings. Source: get_metric."
    }

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.content

    private fun fmt(v: Double): String = if (v == v.roundToLong().toDouble()) v.roundToLong().toString() else v.toString()

    companion object {
        const val MODEL = "scripted"
        const val MOMENT = "\n  **Quick check-in:** how's your day going? \uD83D\uDE42  \n"
        /** A proof judgement for debug runs (it never looks at the photo). */
        const val PROOF = """{"verdict":"food","confidence":0.9,"items":["chicken curry","rice"],"grams":450,"reading_grams":null,"matches_plan":null,"note":"Looks like a proper meal."}"""

        const val FOOD_ESTIMATE = """{"image_quality":"ok","items":[
            {"name":"rice, white, cooked","visible":true,"grams":180,"grams_low":140,"grams_high":230,"basis":"a cupped handful",
             "per_100g":{"kcal":130,"protein_g":2.7,"carbs_g":28,"fat_g":0.3},"db_query":"rice white cooked","confidence":"high"},
            {"name":"chicken curry","visible":true,"grams":220,"grams_low":170,"grams_high":290,"basis":"half the plate",
             "per_100g":{"kcal":150,"protein_g":14,"carbs_g":5,"fat_g":8},"db_query":"chicken curry","confidence":"medium"},
            {"name":"cooking oil","visible":false,"grams":10,"grams_low":5,"grams_high":15,"basis":"implied by the sauce",
             "per_100g":{"kcal":884,"protein_g":0,"carbs_g":0,"fat_g":100},"db_query":"vegetable oil","confidence":"low"}],
            "clarifying_question":{"text":"Was it made with cream?","options":["No","A little","Lots"]},"overall_confidence":"medium"}"""
        private val SLEEP_WORDS = listOf("sleep", "slept", "night", "bed")
        private val ELIGIBLE_ID = Regex(""""id"\s*:\s*"([a-z0-9][a-z0-9_.-]{0,63})"""")
        private val REMEMBER = Regex("""\bremember\b""")
        private val REST_DAY = Regex("""\b(rest day|day off)""")
        private val TRAINING = Regex("""\b(workouts?|training|trained)\b""")
        private val PROGRAM = Regex("""\b(programme|program|my plan)\b""")
        /** Whole-word starts, so "heart rate" is not "ate" and "breathing" is not "eat". */
        private val LIFESTYLE = listOf(
            Regex("""\b(body fat|composition|muscle)""") to "get_body_composition",
            Regex("""\bweigh""") to "get_weight_trend",
            Regex("""\b(eat|ate\b|food|kcal|calorie)""") to "get_nutrition",
            Regex("""\bstreak""") to "get_streaks",
            Regex("""\b(breathing|apnoea|apnea)""") to "get_breathing",
        )
        private val STAGE_ORDER = listOf("DEEP", "LIGHT", "REM", "AWAKE")
        private val MINUTES = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    }
}
