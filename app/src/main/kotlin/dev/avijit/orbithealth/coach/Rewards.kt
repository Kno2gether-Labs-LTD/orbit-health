package dev.avijit.orbithealth.coach

import java.time.LocalDate

/**
 * Small, varied encouragement for Today's plan (the "slot machine", kept tasteful): a line that changes with the
 * day and with each action done, and a streak milestone when one is reached. Deterministic for a given day and
 * count, so it never flickers while the screen recomposes.
 */
object Rewards {
    private val starting = listOf(
        "A fresh day. Pick the first one and the rest gets easier.",
        "Small things, done often. That's the whole trick.",
        "One tap at a time. Today's plan is short on purpose.",
        "Your plan is ready. Start wherever feels easiest.",
    )
    private val going = listOf(
        "Nice start. Momentum is a real thing.",
        "That's one down. Your future self noticed.",
        "Good. The next one is smaller than it looks.",
        "Steady wins this. You're steady today.",
        "Logged. Every honest data point makes Orbit smarter for you.",
    )
    private val nearly = listOf(
        "Nearly there. One more and the day is yours.",
        "So close. Finish strong, or rest easy: both count.",
        "Just one left. You've done the hard part.",
    )
    private val done = listOf(
        "All done. Go and enjoy the rest of your day.",
        "Plan complete. That's what consistency looks like.",
        "Everything ticked. Quietly impressive.",
        "Done for today. Sleep is the next good thing.",
    )

    fun line(day: LocalDate, doneCount: Int, total: Int): String {
        val pool = when {
            total > 0 && doneCount >= total -> done
            doneCount == 0 -> starting
            total - doneCount == 1 -> nearly
            else -> going
        }
        val i = Math.floorMod((day.toEpochDay() * 31 + doneCount * 7).toInt(), pool.size)
        return pool[i]
    }

    /** "7 days of weigh-ins in a row" for a milestone on [kind]. */
    fun milestoneLine(kind: ActionKind, streak: Int): String {
        val what = when (kind) {
            ActionKind.WEIGH_IN -> "weigh-ins"
            ActionKind.LOG_FOOD -> "food logging"
            ActionKind.WAIST -> "waist check-ins"
            ActionKind.WIND_DOWN -> "winding down on time"
            ActionKind.STEPS -> "hitting your steps"
            else -> "showing up"
        }
        val unit = if (kind.weekly) "weeks" else "days"
        return "$streak $unit of $what in a row"
    }
}
