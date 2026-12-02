package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.engine.ChangeLoad
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.Proposal
import dev.avijit.orbithealth.coach.engine.SwapSession
import dev.avijit.orbithealth.coach.platform.CoachSetup
import dev.avijit.orbithealth.coach.platform.FoodPrefs
import dev.avijit.orbithealth.coach.platform.PrecheckAnswer
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.MomentRequest as K
import java.time.LocalDate

/** What a reply may change, implemented over the app's stores in AppGraph (and faked in tests). */
interface MomentActions {
    suspend fun places(): List<Place>
    suspend fun lastAnswer(placeId: String): PrecheckAnswer?
    /** Saves today's pre-session answer (the pre-check and the player shape the session there). */
    suspend fun savePrecheck(answer: PrecheckAnswer)
    /** Stores [proposal] as a pending card that needs the user's tap (never auto-applied). Its id, or null if invalid. */
    suspend fun suggest(proposal: Proposal): String?
    /** The next day within 3 with nothing planned (engine `nextFreeDay`), or null. */
    suspend fun nextFreeDay(from: LocalDate): LocalDate?
    /** Moves the session off [from] (engine `moveSession`): the day it went to, or null when it couldn't. */
    suspend fun moveSession(sessionId: String, from: LocalDate): LocalDate?
    suspend fun editFoodPrefs(change: (FoodPrefs) -> FoodPrefs)
    suspend fun editSetup(change: (CoachSetup) -> CoachSetup)
    /** Sets the usual hour of every place (the schedule answer). */
    suspend fun setUsualHour(hour: Int)
    suspend fun remember(text: String, kind: String)
    suspend fun addGoal(goal: GoalKind)
    /** The check-in's feeling (and pain); true when the day is now unwell. */
    suspend fun feel(feeling: String?, pain: Boolean): Boolean
    suspend fun soreness(value: Int)
    suspend fun sessionFeeling(sessionUid: String, feeling: String)
    /** The heaviest loaded exercise of a finished session: (exercise id, kg), or null. */
    suspend fun heaviestLoad(sessionUid: String): Pair<String, Double>?
    /** Records today's planned session as done elsewhere (a session row started and finished now). */
    suspend fun trainedElsewhere(sessionId: String)
    suspend fun log(kind: String, attrs: Map<String, Any?>)
    /** PATCHes the server's scopes to add just [scope]; false when it couldn't. */
    suspend fun enableScope(scope: String): Boolean
}

/** Where the app should go after a reply (only when the reply was tapped in the app, or a notification that opens it). */
enum class MomentOpen { SNAP_PLATE, PROOF, MANUAL_ENTRY, NOT_FEELING_RIGHT, PLAN }

/** What a reply did: [outcome] the short line under the collapsed reply, a follow-up step, where to go. */
data class MomentOutcome(
    val outcome: String? = null,
    val followUp: DueMoment? = null,
    val open: MomentOpen? = null,
    val proposalId: String? = null,
)

/**
 * The effects of each quick reply (the spec's moments table). A change that touches the plan beyond today's
 * session (Move to tomorrow from the morning plan, lighter loads after a brutal session) is a proposal card that still
 * needs a tap; an answer about you (food, schedule, limits, goals) is saved where the forms save it.
 */
class MomentEffects(private val actions: MomentActions) {

    suspend fun apply(m: CoachMoment, reply: MomentReply, today: LocalDate): MomentOutcome {
        val id = reply.id
        return when (m.kind) {
            K.MORNING_PLAN -> morning(m, id, today)
            K.GET_TO_KNOW -> getToKnow(m, id)
            K.MEAL_CHECK -> when (id) {
                MomentCopy.PHOTO -> MomentOutcome(open = MomentOpen.SNAP_PLATE)
                MomentCopy.PROOF -> MomentOutcome(open = MomentOpen.PROOF)
                MomentCopy.TYPE -> MomentOutcome(open = MomentOpen.MANUAL_ENTRY)
                MomentCopy.SKIPPED -> MomentOutcome("Noted as skipped.")
                else -> MomentOutcome()
            }
            K.EVENING_CHECK -> evening(m, id)
            K.POST_WORKOUT -> postWorkout(m, id)
            K.MISSED_SESSION -> missed(m, id, today)
            K.WEEKLY_REVIEW -> if (id == MomentCopy.SEE_PLAN) MomentOutcome(open = MomentOpen.PLAN) else MomentOutcome()
            K.PERMISSION_ASK -> if (id == MomentCopy.TURN_ON) {
                val scope = m.topic ?: m.facts[MomentFacts.SCOPE]
                if (scope != null && actions.enableScope(scope)) MomentOutcome("Done: your server can now see ${MomentCopy.scopeName(scope)}.")
                else MomentOutcome("That didn't work. You can turn it on in Agent & sync.")
            } else MomentOutcome()
            else -> MomentOutcome()
        }
    }

    /** Free text typed while [m] is open: a get-to-know answer is kept in the user's words. */
    suspend fun applyText(m: CoachMoment, text: String): MomentOutcome {
        val t = text.trim().take(FoodPrefs.MAX_TEXT)
        if (t.isEmpty() || m.kind != K.GET_TO_KNOW) return MomentOutcome()
        when (m.topic) {
            "food" -> actions.editFoodPrefs { p -> p.copy(loved = listOf(p.loved, t).filter { it.isNotBlank() }.joinToString(", ").take(FoodPrefs.MAX_TEXT)) }
            "schedule" -> actions.remember(t, "schedule")
            "body" -> actions.remember(t, "limitation")
            "goals" -> actions.remember(t, "goal")
            else -> return MomentOutcome()
        }
        return MomentOutcome("Got it, I'll remember that.")
    }

    private suspend fun morning(m: CoachMoment, id: String, today: LocalDate): MomentOutcome {
        val session = m.facts[MomentFacts.SESSION] ?: "Today's session"
        val places = actions.places()
        return when {
            id.startsWith(MomentCopy.PLACE) -> {
                val place = places.firstOrNull { it.id == id.removePrefix(MomentCopy.PLACE) } ?: return MomentOutcome()
                val last = actions.lastAnswer(place.id)
                actions.savePrecheck(PrecheckAnswer(place.id, last?.minutes ?: place.usualMinutes, last?.unavailable.orEmpty(), busy = false))
                MomentOutcome("$session will be shaped for ${place.name}.")
            }
            id == MomentCopy.SHORT -> {
                val place = places.firstOrNull { it.id == m.facts[MomentFacts.PLACE_ID] } ?: places.firstOrNull() ?: return MomentOutcome()
                val last = actions.lastAnswer(place.id)
                actions.savePrecheck(PrecheckAnswer(place.id, MomentCopy.SHORT_MINUTES, last?.unavailable.orEmpty(), busy = false))
                MomentOutcome("$session will fit ${MomentCopy.SHORT_MINUTES} minutes.")
            }
            id == MomentCopy.NOT_TODAY -> {
                // A move, never a swap: only to a day with nothing planned (swapping with a rest day is a move).
                val free = actions.nextFreeDay(today) ?: return MomentOutcome("OK, no session today. I'll check in this evening.")
                val p = SwapSession(proposalId(m, "move"), "Move $session to ${dayName(free)}", today, free)
                val pid = actions.suggest(p)
                MomentOutcome(if (pid != null) "Move it to ${dayName(free)}? Tap Accept on the card below." else "OK, no session today.", proposalId = pid)
            }
            else -> MomentOutcome()
        }
    }

    private suspend fun getToKnow(m: CoachMoment, id: String): MomentOutcome = when {
        id.startsWith(MomentCopy.FOOD) -> {
            val rule = id.removePrefix(MomentCopy.FOOD)
            actions.editFoodPrefs { p -> if (rule in FoodPrefs.RULES) p.copy(rules = p.rules + rule) else p }
            MomentOutcome("Saved to Food you love.")
        }
        id.startsWith(MomentCopy.TIME) -> {
            val time = id.removePrefix(MomentCopy.TIME)
            actions.editSetup { it.copy(preferredTime = time) }
            actions.setUsualHour(HOURS[time] ?: 18)
            MomentOutcome(followUp = DueMoment(K.GET_TO_KNOW, "schedule", m.key + ":" + MomentCopy.STEP_DAYS, step = MomentCopy.STEP_DAYS))
        }
        id.startsWith(MomentCopy.DAYS) -> {
            val days = id.removePrefix(MomentCopy.DAYS).mapNotNull { it.digitToIntOrNull() }.filter { it in 1..7 }.toSet()
            if (days.isNotEmpty()) actions.editSetup { it.copy(trainingDays = days) }
            MomentOutcome("Saved to your coaching setup.")
        }
        id.startsWith(MomentCopy.LIMIT) -> {
            val l = id.removePrefix(MomentCopy.LIMIT)
            actions.editSetup { s ->
                s.copy(limits = when (l) {
                    "knees" -> s.limits.copy(knees = true)
                    "back" -> s.limits.copy(back = true)
                    "wrists" -> s.limits.copy(wrists = true)
                    "no_jumping" -> s.limits.copy(noJumping = true)
                    else -> s.limits
                })
            }
            MomentOutcome(if (l == "none") "Good to know." else "Saved. I'll plan around it.")
        }
        id.startsWith(MomentCopy.GOAL) -> {
            GoalKind.entries.firstOrNull { it.name == id.removePrefix(MomentCopy.GOAL) }?.let { actions.addGoal(it) }
            MomentOutcome("Added to your goals.")
        }
        else -> MomentOutcome()
    }

    private suspend fun evening(m: CoachMoment, id: String): MomentOutcome {
        if (m.step == MomentCopy.STEP_SORENESS) {
            if (id == MomentCopy.PAIN) {
                actions.feel(null, pain = true)
                return MomentOutcome("Today is marked as a rest day.", open = MomentOpen.NOT_FEELING_RIGHT)
            }
            id.removePrefix(MomentCopy.SORE).toIntOrNull()?.let { actions.soreness(it) }
            return MomentOutcome("Check-in saved.")
        }
        val feeling = id.removePrefix(MomentCopy.FEEL)
        val unwell = actions.feel(feeling, pain = false)
        if (unwell) return MomentOutcome("Today is marked as a rest day.", open = MomentOpen.NOT_FEELING_RIGHT)
        return MomentOutcome(followUp = DueMoment(K.EVENING_CHECK, key = m.key + ":" + MomentCopy.STEP_SORENESS, step = MomentCopy.STEP_SORENESS))
    }

    private suspend fun postWorkout(m: CoachMoment, id: String): MomentOutcome {
        val uid = m.facts[MomentFacts.SESSION_UID] ?: return MomentOutcome()
        val feeling = id.removePrefix(MomentCopy.FEEL)
        actions.sessionFeeling(uid, feeling)
        if (feeling != "brutal") return MomentOutcome("Saved.")
        val (exercise, kg) = actions.heaviestLoad(uid) ?: return MomentOutcome("Saved. I'll keep it lighter next time.")
        val lighter = (Math.round(kg * LIGHTER / 2.5) * 2.5).coerceAtLeast(0.0)
        if (lighter >= kg) return MomentOutcome("Saved.")
        val pid = actions.suggest(ChangeLoad(proposalId(m, "load"), "Lighter next time: ${fmt(lighter)} kg instead of ${fmt(kg)} kg", exercise, lighter))
        return MomentOutcome(if (pid != null) "Saved. Lighter loads next time? Tap Accept below." else "Saved.", proposalId = pid)
    }

    private suspend fun missed(m: CoachMoment, id: String, today: LocalDate): MomentOutcome {
        val session = m.facts[MomentFacts.SESSION] ?: "the session"
        val sessionId = m.facts[MomentFacts.SESSION_ID]
        return when (id) {
            MomentCopy.MOVE -> {
                val to = sessionId?.let { actions.moveSession(it, today) }
                MomentOutcome(if (to != null) "Moved to ${dayName(to)}." else "That couldn't be moved. Your plan is as it was.")
            }
            MomentCopy.SKIP -> {
                // Read by the daily mode check: Partner won't move it; Commander still counts the miss.
                actions.log(InsightEventDto.SESSION_SKIPPED, mapOf("source" to "moment", "sessionId" to sessionId))
                MomentOutcome(if (m.facts[MomentFacts.MODE] == "COMMANDER") "Noted. It counts as a miss this week." else "Skipped for this week.")
            }
            MomentCopy.ELSEWHERE -> {
                if (sessionId != null) actions.trainedElsewhere(sessionId)
                actions.log(InsightEventDto.OFF_PLAN, mapOf("where" to "elsewhere"))
                MomentOutcome("Marked as done. Nice.")
            }
            else -> MomentOutcome()
        }
    }

    private fun dayName(d: LocalDate) = d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK)

    private fun fmt(kg: Double) = if (kg % 1.0 == 0.0) kg.toInt().toString() else "%.1f".format(java.util.Locale.UK, kg)

    companion object {
        /** A brutal session suggests 10% less next time (rounded to 2.5 kg). */
        const val LIGHTER = 0.9
        val HOURS = mapOf("morning" to 7, "lunch" to 12, "evening" to 18)

        /** A stable proposal id per moment (a repeated tap can't make a second card). */
        fun proposalId(m: CoachMoment, what: String) = "moment_${what}_" + m.key.lowercase().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").take(60)
    }
}
