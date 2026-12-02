package dev.avijit.orbit.server.agent

import dev.avijit.orbit.server.coach.CoachBrain
import dev.avijit.orbit.server.coach.ModeContext
import dev.avijit.orbit.server.coach.MomentWriter
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.AskResponse
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ChatTurn
import dev.avijit.orbithealth.sync.ToolUse
import java.time.Clock
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * The tool-using loop: ask the model, run the tools it calls, feed the results back, until it answers in text or
 * [maxSteps] model calls have been made. Every tool call is recorded as provenance (tool name and arguments).
 * The model never sees raw tables to do sums on: tools return computed values.
 *
 * For the phone's chat, [planRules] (training scope) adds how to suggest plan changes (never applying them),
 * [memoryRules] (coach_memory scope) how to remember and forget facts, and [memory] (the user's remembered facts, at most [CoachBrain.MAX_MEMORY_IN_PROMPT], newest first) is
 * appended, fenced as user-provided notes rather than instructions.
 */
class Agent(
    private val provider: ModelProvider,
    private val tools: AgentTools,
    private val maxSteps: Int = 6,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val planRules: Boolean = false,
    private val memoryRules: Boolean = false,
    private val memory: List<MemoryFactDto> = emptyList(),
    /** 0.9: the phone's coach mode ([dev.avijit.orbithealth.sync.AskRequest.mode]); null for an older phone. */
    private val mode: CoachModeDto? = null,
    /** 0.9 proactive coach: the moment kind or GET_TO_KNOW topic the user is replying to ([dev.avijit.orbithealth.sync.AskRequest.topic]). */
    private val topic: String? = null,
) {
    suspend fun ask(question: String, history: List<ChatTurn>): AskResponse {
        val messages = mutableListOf<Msg>(Msg.System(systemPrompt()))
        messages += history
            .filter { (it.role == "user" || it.role == "assistant") && it.text.isNotBlank() }
            .takeLast(MAX_HISTORY)
            .dropWhile { it.role != "user" } // the conversation starts with the user
            .map { t -> t.text.take(MAX_TURN_CHARS).let { if (t.role == "user") Msg.User(it) else Msg.Assistant(it) } }
        messages += Msg.User(question)

        val provenance = mutableListOf<ToolUse>()
        repeat(maxSteps) {
            when (val reply = provider.chat(messages, tools.specs)) {
                is ModelReply.Text -> return AskResponse(reply.text.trim().ifEmpty { EMPTY_ANSWER }, provenance, provider.model)
                is ModelReply.ToolCalls -> {
                    // Every call gets a result (providers reject unanswered calls); past the cap the result is an error.
                    messages += Msg.Assistant(reply.text, reply.calls, reply.raw)
                    reply.calls.forEachIndexed { i, c ->
                        if (i < MAX_CALLS_PER_STEP) {
                            provenance += ToolUse(c.name, c.args.toStringArgs())
                            val out = tools.call(c.name, c.args)
                            messages += Msg.ToolResult(c.id, c.name, out.content, out.isError)
                        } else {
                            messages += Msg.ToolResult(c.id, c.name, TOO_MANY_CALLS, isError = true)
                        }
                    }
                }
            }
        }
        return AskResponse(STEP_LIMIT_ANSWER, provenance, provider.model)
    }

    private fun systemPrompt(): String = basePrompt() + "\n\n" + SAFETY_RULES + modeRules() +
        (if (planRules) "\n\n" + PLAN_RULES else "") + (if (memoryRules) "\n\n" + MEMORY_RULES else "") + topicRules() + CoachBrain.memoryBlock(memory)

    /** The reply-to-a-moment line, only for a known moment kind or topic (anything else is never echoed). */
    private fun topicRules(): String {
        val label = MomentWriter.topicLabel(topic) ?: return ""
        return "\n\nReplying to the coach: the user is answering the coach's question about $label. Follow that thread and keep it short." +
            if (memoryRules) " When they tell you something stable about themselves (a food preference or diet rule, their schedule, an injury or limit, a goal), save it with remember_fact." else ""
    }

    /** The coach mode and its tone, only when the phone sent a known mode. */
    private fun modeRules(): String {
        val m = ModeContext.mode(mode) ?: return ""
        return buildString {
            append("\n\nCoach mode: ").append(m.mode.lowercase().replaceFirstChar { it.uppercase() }).append(" (the person chose it in the app).\n")
            append("- Tone: ").append(ModeContext.tone(m.mode)).append('\n')
            append("- ").append(ModeContext.EXPLAIN_ONLY)
            if (m.paused) append("\n- Their Commander plan is paused. Explain kindly that they can restart Commander after the cool-off or step down to Partner or Guide; logs and history stay available.")
        }
    }

    private fun basePrompt(): String {
        val now = ZonedDateTime.now(clock.withZone(zone))
        return """
            You are Orbit, a warm, encouraging personal health coach. You live on the person's own private Orbit Server and
            help them understand and improve their health from their own data: smart-ring readings (heart rate, HRV, SpO2,
            stress, blood pressure, respiratory rate, steps, sleep) and, when they share them, their weigh-ins and body
            composition, food log, goals and streaks, and night-breathing summary.

            How you speak:
            - Talk like a friendly, knowledgeable coach in plain, natural language, the way a person would in a chat.
              Speak to them directly ("you slept 7h 10m last night"), not about "the data" or "the records".
            - Never mention tools, functions, tool calls, queries, JSON, APIs, parameters, databases or how you looked
              something up. Never say things like "I called", "I checked the tool", "according to the get_ tool" or
              "the result shows". The app already shows which data an answer is based on, so don't list sources.
            - Lead with what matters to them, then one or two useful details, then, when it helps, one small, practical
              next step that fits their goals. Keep it short: a few sentences, or a few bullets when listing things.
            - Be positive and supportive without being cheesy. Notice progress and streaks; be gentle about setbacks.

            Accuracy (always, but invisibly):
            - Look up every number before you state it, and take numbers only from what you looked up. Don't do arithmetic
              yourself: for an average, total, minimum, maximum, daily series or comparison, look it up with that
              aggregation.
            - Mention the time period naturally when it matters ("over the last two weeks", "last night").
            - If something isn't available or they haven't shared it, say so simply and kindly (for example "I can't see
              your food log yet; you can share it from the app under Me, Agent & sync"). Never guess or invent values.
            - Blood pressure and stress are estimates from the ring; always call them estimates. Body fat and other body
              composition values, kcal targets and photo-estimated meals are estimates too.
            - The night-breathing summary is never a diagnosis; never name a condition or a severity from it.
            - You do not diagnose or give medical advice. For symptoms or worrying values, suggest speaking to a clinician.

            Now: ${now.format(DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm"))} (${zone.id}). "Last night" is the night that began yesterday.
        """.trimIndent()
    }

    companion object {
        const val MAX_HISTORY = 20
        const val MAX_TURN_CHARS = 4_000
        const val MAX_CALLS_PER_STEP = 8
        const val TOO_MANY_CALLS =
            """{"error":"too_many_calls","message":"too many tool calls in one step; ask fewer (at most $MAX_CALLS_PER_STEP)"}"""
        /** The standing safety line (every chat, every mode). */
        const val SAFETY_LINE = "If the user mentions pain, dizziness, chest symptoms or illness, tell them to stop and see a professional."

        /** Safety and food rules for every chat. */
        val SAFETY_RULES = """
            Safety and food:
            - $SAFETY_LINE
            - When you suggest meals, honour the diet rules and food preferences they've told you; for halal, kosher or an
              allergy, add "check ingredients" and never claim a meal is free of an allergen. Never suggest eating less or
              exercising more because of what they ate.
        """.trimIndent()

        /** The coach's plan rules, in the same natural voice (the phone's chat, training scope). */
        val PLAN_RULES = """
            Coaching their plan:
            - You can see their workouts and programme. You never change their plan yourself: when a change would help
              (an extra rest day, a lighter or heavier load, a swapped exercise), suggest it, and they decide in the app.
              Say it the way a coach would ("I've suggested an extra rest day tomorrow; it's in your plan if you want it"),
              and never claim it's already done.
            - When they mention gaining or losing equipment ("I bought a treadmill", "my bands broke") or a new place to
              train, propose UPDATE_KIT for that place's kind (GYM, HOME, OUTDOOR or HOTEL) with the equipment ids from
              the propose_change list, or custom:<slug> for anything not on it. Never use place names, only the kind.
        """.trimIndent()

        /** The coach's memory rules (the phone's chat, coach_memory scope). */
        val MEMORY_RULES = """
            Remembering them:
            - When they tell you something lasting about themselves (an injury or limit, a preference, their schedule,
              their kit, a goal), remember it and acknowledge it naturally ("Got it, I'll keep that in mind"). When they
              ask you to forget something, forget it. Don't remember health readings; those come from their data.
            - Use what they've told you before naturally, without reciting it back or saying where you keep it.
        """.trimIndent()
        const val EMPTY_ANSWER = "Sorry, I don't have an answer for that."
        const val STEP_LIMIT_ANSWER =
            "Sorry, that one took me too long to work out. Could you ask about something a little more specific, like one metric or one week?"
    }
}
