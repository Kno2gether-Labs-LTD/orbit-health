package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.sync.MomentRequest as K

/**
 * Which data group a chat turn is about, so the coach can offer PERMISSION_ASK inline when the server can't see it.
 * The need comes from the turn's subject (the open moment's kind or topic, else the question's words); whether to ask
 * comes from the scopes the server lists and grants (never from the agent's answer text).
 */
object ChatScopes {
    const val NUTRITION = "nutrition"
    const val TRAINING = "training"
    const val COACH_MEMORY = "coach_memory"
    val ASKABLE = listOf(NUTRITION, TRAINING, COACH_MEMORY)

    private val FOOD_WORDS = listOf("food", "meal", "eat", "ate", "calorie", "kcal", "protein", "diet", "breakfast", "lunch", "dinner", "snack", "carb")
    private val TRAINING_WORDS = listOf("workout", "session", "training", "train", "lift", "squat", "gym", "exercise", "sets", "reps", "programme", "program")
    private val MEMORY_WORDS = listOf("remember", "told you", "know about me", "my preferences", "forget")

    /** The scope [topic] (an open moment's kind or get-to-know topic) or [question] needs, or null. */
    fun needed(question: String, topic: String?): String? {
        when (topic) {
            K.MEAL_CHECK, "food" -> return NUTRITION
            K.MORNING_PLAN, K.POST_WORKOUT, K.MISSED_SESSION -> return TRAINING
            "schedule", "body", "goals", K.GET_TO_KNOW -> return COACH_MEMORY
        }
        val q = question.lowercase()
        fun has(words: List<String>) = words.any { w -> Regex("\\b" + Regex.escape(w)).containsMatchIn(q) }
        return when {
            has(FOOD_WORDS) -> NUTRITION
            has(TRAINING_WORDS) -> TRAINING
            has(MEMORY_WORDS) -> COACH_MEMORY
            else -> null
        }
    }

    /** The hint sent as `AskRequest.topic` for a moment: its get-to-know topic, else its kind. */
    fun topicOf(m: CoachMoment): String = m.topic?.takeIf { m.kind == K.GET_TO_KNOW } ?: m.kind
}
