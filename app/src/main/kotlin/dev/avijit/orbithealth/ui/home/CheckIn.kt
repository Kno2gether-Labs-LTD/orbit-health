package dev.avijit.orbithealth.ui.home

import androidx.compose.ui.graphics.Color
import java.time.LocalDate

/** How the user feels today: the daily one-tap check-in (the itch Today answers). Low to high. */
enum class Mood(val label: String, val core: Color, val glow: Color) {
    DRAINED("Drained", Color(0xFF6A6FA8), Color(0xFF4B4F8F)),
    LOW("Low", Color(0xFF8B8BE8), Color(0xFF6A5CF5)),
    OKAY("Okay", Color(0xFFB9A6FF), Color(0xFF8B6BFF)),
    GOOD("Good", Color(0xFFE6A6FF), Color(0xFFC26BFF)),
    BRIGHT("Bright", Color(0xFFFFB3D4), Color(0xFFFF7EB6)),
    ;

    /** Drained and Low: the plan's tone softens. */
    val low: Boolean get() = this == DRAINED || this == LOW
}

/**
 * The check-in log kept in DataStore: "epochDay:MOOD;…", oldest first, one entry per day (a later answer replaces the
 * day's earlier one), at most [KEEP] days. Unknown or malformed entries are skipped, so a hand-edited value never breaks
 * Today.
 */
object CheckInLog {
    const val KEEP = 120

    fun decode(s: String?): Map<LocalDate, Mood> {
        if (s.isNullOrBlank()) return emptyMap()
        val out = sortedMapOf<LocalDate, Mood>()
        s.split(';').forEach { part ->
            val (d, m) = part.split(':').takeIf { it.size == 2 } ?: return@forEach
            val day = d.trim().toLongOrNull()?.let { runCatching { LocalDate.ofEpochDay(it) }.getOrNull() } ?: return@forEach
            val mood = Mood.entries.firstOrNull { it.name == m.trim() } ?: return@forEach
            out[day] = mood
        }
        return out
    }

    fun encode(log: Map<LocalDate, Mood>): String =
        log.toSortedMap().entries.toList().takeLast(KEEP).joinToString(";") { "${it.key.toEpochDay()}:${it.value.name}" }

    fun with(s: String?, day: LocalDate, mood: Mood): String = encode(decode(s) + (day to mood))

    /** Days in a row checked in, ending today (or yesterday, so the streak isn't lost before today's answer). */
    fun streak(log: Map<LocalDate, Mood>, today: LocalDate): Int {
        var d = if (today in log) today else today.minusDays(1)
        var n = 0
        while (d in log) { n++; d = d.minusDays(1) }
        return n
    }

    /** The last seven days, oldest first, with the day's mood or null. */
    fun week(log: Map<LocalDate, Mood>, today: LocalDate): List<Pair<LocalDate, Mood?>> =
        (6 downTo 0).map { today.minusDays(it.toLong()).let { d -> d to log[d] } }
}

/**
 * Check-in totals that outlive the [CheckInLog] window: every day ever checked in, the current run and the best one.
 * Answering again on the same day changes nothing here.
 */
data class CheckInStats(val total: Int = 0, val streak: Int = 0, val best: Int = 0, val lastDay: LocalDate? = null) {
    /** After a check-in on [day]. */
    fun record(day: LocalDate): CheckInStats {
        if (lastDay == day) return this
        val run = if (lastDay == day.minusDays(1)) streak + 1 else 1
        return CheckInStats(total + 1, run, maxOf(best, run), day)
    }

    /** The run still alive on [today] (checked in today or yesterday), else 0. */
    fun currentStreak(today: LocalDate): Int = if (lastDay == today || lastDay == today.minusDays(1)) streak else 0

    fun encode(): String = "$total,$streak,$best,${lastDay?.toEpochDay() ?: ""}"

    companion object {
        fun decode(s: String?): CheckInStats {
            val p = s?.split(',') ?: return CheckInStats()
            if (p.size != 4) return CheckInStats()
            val n = p.take(3).map { it.trim().toIntOrNull()?.coerceAtLeast(0) ?: return CheckInStats() }
            val last = p[3].trim().toLongOrNull()?.let { runCatching { LocalDate.ofEpochDay(it) }.getOrNull() }
            return CheckInStats(n[0], n[1], maxOf(n[2], n[1]), last)
        }

        /**
         * Totals from a log alone (a beta install from before the totals were stored), merged with [stored] so neither
         * ever goes backwards.
         */
        fun merged(stored: CheckInStats, log: Map<LocalDate, Mood>): CheckInStats {
            if (log.isEmpty()) return stored
            val days = log.keys.sorted()
            var run = 0; var best = 0; var prev: LocalDate? = null
            for (d in days) { run = if (prev == d.minusDays(1)) run + 1 else 1; best = maxOf(best, run); prev = d }
            val last = days.last()
            return if (stored.lastDay != null && !stored.lastDay.isBefore(last)) stored.copy(total = maxOf(stored.total, log.size), best = maxOf(stored.best, best))
            else CheckInStats(maxOf(stored.total, log.size), run, maxOf(stored.best, best), last)
        }
    }
}

/** The stored values after a check-in of [mood] on [day]: the log and the totals, to be written together. */
fun checkInWrite(log: String?, stats: String?, day: LocalDate, mood: Mood): Pair<String, String> {
    val before = CheckInStats.merged(CheckInStats.decode(stats), CheckInLog.decode(log))
    return CheckInLog.with(log, day, mood) to before.record(day).encode()
}

/** What Today says back. Lines vary by day and mood (a small variable reward), but are stable within a day. */
object CheckInCopy {
    fun question(name: String?): String = if (name.isNullOrBlank()) "How do you feel today?" else "How do you feel, $name?"

    private val lines = mapOf(
        Mood.DRAINED to listOf(
            "Rest is part of the plan. One glass of water counts today.",
            "Low battery days happen. Be kind, keep it small.",
            "Go gently. An early night will do more than any workout.",
        ),
        Mood.LOW to listOf(
            "A slower day, then. One small thing is plenty.",
            "Ten minutes outside can lift a low morning.",
            "Noted. Today's plan stays light.",
        ),
        Mood.OKAY to listOf(
            "Steady is good. Pick the next thing and let it roll.",
            "Okay is a fine place to build from.",
            "Solid. Your plan is right below.",
        ),
        Mood.GOOD to listOf(
            "Nice. A brisk walk would land well today.",
            "Good energy. Use it on the thing you've been putting off.",
            "Love that. Keep the streak warm.",
        ),
        Mood.BRIGHT to listOf(
            "Bright days are for a little extra. Go for it.",
            "You're glowing. Ride it, then sleep on time.",
            "Brilliant. Bank this feeling: note what helped.",
        ),
    )

    fun response(mood: Mood, day: LocalDate): String {
        val pool = lines.getValue(mood)
        return pool[Math.floorMod(day.toEpochDay() * 31 + mood.ordinal * 7, pool.size.toLong()).toInt()]
    }

    /** The plan's encouraging line, softened on a low day. */
    fun planLine(mood: Mood?, line: String): String =
        if (mood?.low == true) "Low day: one small thing counts." else line

    /** "3 days in a row" style milestone, on the day it is reached. */
    fun milestone(streak: Int): String? = when (streak) {
        3 -> "Three check-ins in a row. A habit is forming."
        7 -> "A full week of check-ins. That's real."
        14 -> "Two weeks of showing up for yourself."
        30 -> "Thirty days. Your orbit is steady."
        else -> null
    }
}
