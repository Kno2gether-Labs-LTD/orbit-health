package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.sync.MomentRequest as K

/**
 * The phone's own wording (used when no server is paired, it has no model, or it can't be reached) and every
 * moment's quick replies. A few variants per kind, picked by the moment's key so a day reads the same on every
 * screen, in the mode's tone: Guide gentle, Partner direct and warm, Commander firm (never shaming).
 */
object MomentCopy {
    const val NOT_TODAY = "not_today"
    const val SHORT = "short"
    const val PLACE = "place:"
    const val PHOTO = "photo"
    const val PROOF = "proof"
    const val TYPE = "type"
    const val SKIPPED = "skipped"
    const val FEEL = "feel:"
    const val SORE = "sore:"
    const val PAIN = "pain"
    const val MOVE = "move"
    const val SKIP = "skip"
    const val ELSEWHERE = "elsewhere"
    const val SEE_PLAN = "see_plan"
    const val THANKS = "thanks"
    const val TURN_ON = "turn_on"
    const val NOT_NOW = "not_now"
    const val FOOD = "food:"
    const val TIME = "time:"
    const val DAYS = "days:"
    const val LIMIT = "limit:"
    const val GOAL = "goal:"

    const val STEP_SORENESS = "soreness"
    const val STEP_DAYS = "days"

    const val SHORT_MINUTES = 30

    private fun pick(key: String, options: List<String>) = options[Math.floorMod(key.hashCode(), options.size)]

    fun replies(d: DueMoment, places: List<Place>, mode: CoachMode): List<MomentReply> = when (d.kind) {
        K.MORNING_PLAN -> {
            val suggested = d.facts[MomentFacts.PLACE_ID]
            val ordered = places.sortedBy { if (it.id == suggested) 0 else 1 }
            ordered.map { MomentReply(PLACE + it.id, it.name) } + MomentReply(NOT_TODAY, "Not today") + MomentReply(SHORT, "Short on time")
        }
        K.GET_TO_KNOW -> when (if (d.step == STEP_DAYS) STEP_DAYS else d.topic) {
            "food" -> listOf(
                MomentReply(FOOD + "vegetarian", "Vegetarian"), MomentReply(FOOD + "halal", "Halal"),
                MomentReply(FOOD + "vegan", "Vegan"), MomentReply(FOOD + "none", "I eat everything"),
            )
            "schedule" -> listOf(MomentReply(TIME + "morning", "Mornings"), MomentReply(TIME + "lunch", "Lunchtime"), MomentReply(TIME + "evening", "Evenings"))
            STEP_DAYS -> listOf(
                MomentReply(DAYS + "135", "Mon · Wed · Fri"), MomentReply(DAYS + "246", "Tue · Thu · Sat"),
                MomentReply(DAYS + "12345", "Every weekday"), MomentReply(DAYS + "67", "Weekends"),
            )
            "body" -> listOf(
                MomentReply(LIMIT + "none", "Nothing to mind"), MomentReply(LIMIT + "knees", "Knees"),
                MomentReply(LIMIT + "back", "Back"), MomentReply(LIMIT + "wrists", "Wrists"), MomentReply(LIMIT + "no_jumping", "No jumping"),
            )
            "goals" -> listOf(
                MomentReply(GOAL + "LOSE_FAT", "Lose fat"), MomentReply(GOAL + "BUILD_MUSCLE", "Build muscle"),
                MomentReply(GOAL + "MOVE_MORE", "Move more"), MomentReply(GOAL + "SLEEP_BETTER", "Sleep better"),
            )
            else -> emptyList()
        }
        K.MEAL_CHECK -> listOf(
            if (d.facts[MomentFacts.PROOF] == "true") MomentReply(PROOF, "Prove it") else MomentReply(PHOTO, "Photo"),
            MomentReply(TYPE, "Type it"), MomentReply(SKIPPED, "Skipped"),
        )
        K.EVENING_CHECK -> if (d.step == STEP_SORENESS) listOf(
            MomentReply(SORE + "0", "Not sore"), MomentReply(SORE + "2", "A little"), MomentReply(SORE + "5", "Some"),
            MomentReply(SORE + "8", "Very sore"), MomentReply(PAIN, "Pain"),
        ) else listOf(
            MomentReply(FEEL + "great", "Great"), MomentReply(FEEL + "ok", "OK"), MomentReply(FEEL + "low", "Low"), MomentReply(FEEL + "unwell", "Unwell"),
        )
        K.POST_WORKOUT -> listOf(MomentReply(FEEL + "easy", "Easy"), MomentReply(FEEL + "solid", "Solid"), MomentReply(FEEL + "brutal", "Brutal"))
        K.MISSED_SESSION -> listOf(
            MomentReply(MOVE, "Move it"),
            MomentReply(SKIP, if (mode == CoachMode.COMMANDER) "Skip it (counts as a miss)" else "Skip this week"),
            MomentReply(ELSEWHERE, "I trained elsewhere"),
        )
        K.WEEKLY_REVIEW -> listOf(MomentReply(SEE_PLAN, "See plan"), MomentReply(THANKS, "Thanks"))
        K.PERMISSION_ASK -> listOf(MomentReply(TURN_ON, "Turn on"), MomentReply(NOT_NOW, "Not now"))
        else -> emptyList()
    }

    /** What the coach can't see without [scope], in plain words. */
    fun scopeName(scope: String?): String = when (scope) {
        "nutrition" -> "your food log"
        "training" -> "your workouts"
        "coach_memory" -> "what you've told me"
        else -> "that data"
    }

    /** [now]: the local time it is posted (a morning greeting only before noon). */
    fun text(d: DueMoment, mode: CoachMode, now: java.time.LocalTime = java.time.LocalTime.of(9, 0)): String {
        val k = d.key
        val morning = now < java.time.LocalTime.NOON
        val session = d.facts[MomentFacts.SESSION] ?: "today's session"
        return when (d.kind) {
            K.MORNING_PLAN -> if (d.facts[MomentFacts.WEEKEND] == "true") pick(k, listOf(
                "$session is on today. Where are you training?",
                "Weekend session: $session. Where will you be?",
            )) else when (mode) {
                CoachMode.GUIDE -> pick(k, listOf(
                    if (morning) "Morning! $session is on today. Where would you like to train?" else "$session is on today. Where would you like to train?",
                    "$session today, whenever suits you. Where will it be?",
                ))
                CoachMode.PARTNER -> pick(k, listOf("$session today. Where are we training?", "Ready for $session? Tell me where and I'll shape it."))
                CoachMode.COMMANDER -> pick(k, listOf("$session today. Where are you training?", "$session is due. Confirm where, and I'll set it up."))
            }
            K.GET_TO_KNOW -> when (if (d.step == STEP_DAYS) STEP_DAYS else d.topic) {
                "food" -> pick(k, listOf("Quick one so I can plan meals you'll actually enjoy: any food rules I should know? Tell me what you love, too.", "What do you like to eat? Pick any that fit, or tell me in your own words."))
                "schedule" -> pick(k, listOf("When do you usually like to train?", "What time of day suits training best for you?"))
                STEP_DAYS -> "And which days usually work?"
                "body" -> pick(k, listOf("Anything I should go easy on? Injuries or things that hurt.", "Is there anything your body needs me to mind when I plan sessions?"))
                "goals" -> pick(k, listOf("What would success look like for you in a few months?", "What matters most to you right now?"))
                else -> "Tell me a bit about you?"
            }
            K.MEAL_CHECK -> {
                val meal = d.facts[MomentFacts.MEAL]
                when {
                    d.facts[MomentFacts.PROOF] == "true" -> "Your $meal isn't logged yet. A quick photo keeps today on track."
                    meal != null -> pick(k, listOf("How was $meal? A photo or a few words is plenty.", "Did you have $meal? Log it in a few seconds."))
                    else -> pick(k, listOf("Nothing logged today yet. Want to add what you ate?", "How did eating go today? A photo or a few words is plenty."))
                }
            }
            K.EVENING_CHECK -> if (d.step == STEP_SORENESS) "Any soreness?" else when (mode) {
                CoachMode.COMMANDER -> "Check-in time. How do you feel today?"
                else -> pick(k, listOf("How are you feeling this evening?", "Before you wind down: how was today?"))
            }
            K.POST_WORKOUT -> pick(k, listOf("Nice work on $session. How did it feel?", "$session done. Easy, solid or brutal?"))
            K.MISSED_SESSION -> when (mode) {
                CoachMode.COMMANDER -> "$session didn't happen today. It counts as a miss unless you trained elsewhere. What now?"
                else -> pick(k, listOf("$session didn't happen today, and that's OK. What would you like to do?", "No $session today. Shall we move it to your next free day?"))
            }
            K.WEEKLY_REVIEW -> {
                val sessions = d.facts[MomentFacts.SESSIONS]
                val meals = d.facts[MomentFacts.MEALS_LOGGED]
                val streak = d.facts[MomentFacts.STREAK]
                val parts = listOfNotNull(
                    sessions?.let { "$it ${if (it == "1") "session" else "sessions"}" },
                    meals?.let { "$it meals logged" },
                    streak?.takeIf { it != "0" }?.let { "a $it-day streak" },
                )
                val pending = d.facts[MomentFacts.PENDING]?.toIntOrNull() ?: 0
                "Your week: " + (if (parts.isEmpty()) "a fresh start." else parts.joinToString(", ") + ".") +
                    (if (pending > 0) " I have $pending ${if (pending == 1) "suggestion" else "suggestions"} for next week below." else "")
            }
            K.PERMISSION_ASK -> "I can't see ${scopeName(d.facts[MomentFacts.SCOPE] ?: d.topic)} on your server, so I can only guess there. Let it see that?"
            else -> ""
        }.take(K.MAX_TEXT)
    }
}
