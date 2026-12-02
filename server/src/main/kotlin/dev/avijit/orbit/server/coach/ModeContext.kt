package dev.avijit.orbit.server.coach

import dev.avijit.orbithealth.sync.CoachContextDto
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.EligibleExerciseDto
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.SessionContextDto
import java.util.UUID

/**
 * 0.9 coach modes and places for the brain (spec 2026-11-21-coach-modes-and-places-design.md). The phone enforces
 * every mode rule (approach A); the server only explains them, so everything here is prompt context, the busy-station
 * rule for drafts and the busy patterns it remembers.
 */
object ModeContext {
    /** A station counts as contended at this place and hour from this many busy reports in the last 4 weeks (spec call 7). */
    const val BUSY_THRESHOLD = 2
    /** Busy-pattern facts written per review at most. */
    const val MAX_PATTERNS_PER_REVIEW = 3
    /** A station code: "leg_press", "cable_stack", or "machine:<exercise id>" for a machine without a keyword. */
    private val STATION = Regex("[a-z][a-z0-9_]{0,31}(:[a-z0-9_]{1,64})?")
    private val PLACE_KINDS = mapOf("GYM" to "your gym", "HOME" to "home", "OUTDOOR" to "your outdoor spot", "HOTEL" to "the hotel")
    private val DIET_CODE = Regex("[a-z][a-z0-9_:-]{0,39}")
    private val CHECK_INGREDIENTS = setOf("halal", "kosher")

    /** The one tone line per mode the agent and the brain speak in. */
    fun tone(mode: String): String = when (mode) {
        CoachModeDto.PARTNER -> "Partner: Direct and encouraging. Hold them to what they planned, kindly."
        CoachModeDto.COMMANDER -> "Commander: Firm and brief, never shaming. Short sentences and a clear next step."
        else -> "Guide: Warm and supportive. Logging is optional and missed sessions are re-planned quietly."
    }

    /** The explain-only rule shared by the programme and review prompts and the agent. */
    const val EXPLAIN_ONLY = "The phone enforces the coach mode's rules (logging, proof photos, strikes, warnings and pauses); you only " +
        "explain them. Never threaten, never shame, and never cut food: a missed session never means eating less."

    /** The mode as one validated value, or null for an older phone or an unknown mode. */
    fun mode(m: CoachModeDto?): CoachModeDto? = m?.takeIf { it.mode in CoachModeDto.MODES }

    /** Stations with at least [BUSY_THRESHOLD] busy reports for today's place and hour. */
    fun busyStations(session: SessionContextDto?): Set<String> =
        session?.busyStations.orEmpty().filter { (s, n) -> n >= BUSY_THRESHOLD && STATION.matches(s) }.keys

    /** The diet codes the phone sent, cleaned. */
    fun diet(ctx: CoachContextDto?): List<String> = ctx?.diet.orEmpty().map { it.trim().lowercase() }.filter { DIET_CODE.matches(it) }.distinct().take(20)

    /**
     * Context lines for a programme or review request: the mode and its tone, today's place, busy stations and the
     * diet rules. Empty for an older phone that sends none of them.
     */
    fun block(ctx: CoachContextDto?): String {
        if (ctx == null) return ""
        val lines = ArrayList<String>()
        mode(ctx.mode)?.let { m ->
            lines += "Coach mode: ${m.mode}. Tone: ${tone(m.mode)}"
            if (m.paused) lines += "Their Commander plan is paused: explain how to restart or step down; propose no new progression."
        }
        ctx.session?.let { s ->
            val busy = busyStations(s)
            lines += "Today's session: ${s.placeKind.takeIf { it in PLACE_KINDS }?.lowercase() ?: "gym"}, ${s.minutes.coerceIn(5, 240)} minutes" +
                (s.hour?.takeIf { it in 0..23 }?.let { " around %02d:00".format(it) } ?: "") + (if (s.busy) ", busy today" else "") + "."
            if (busy.isNotEmpty()) lines += "Often busy at this place and hour: ${busy.sorted().joinToString(", ")}. Avoid exercises at these stations when an exercise of the same pattern elsewhere is eligible."
        }
        val diet = diet(ctx)
        if (diet.isNotEmpty()) {
            lines += "Diet rules and preferences: ${diet.joinToString(", ")}. Honour them in every meal suggestion. For " +
                "halal, kosher and allergies, add \"check ingredients\" to the meal and never claim a meal is free of an allergen."
        }
        return if (lines.isEmpty()) "" else "\n\n" + lines.joinToString("\n")
    }

    /** True when [diet] needs a "check ingredients" line on meal ideas. */
    fun needsIngredientCheck(diet: List<String>): Boolean = diet.any { it in CHECK_INGREDIENTS || it.startsWith("allergy") }

    data class Avoided(val program: ProgramDto, val swapped: Int)

    /**
     * Moves exercises off contended stations: each item whose eligible exercise sits at a busy station is replaced by
     * an eligible exercise of the same pattern at a station that is not busy and not already in that session (its load
     * cleared, since it is a different exercise). An exercise with no such equivalent is kept.
     */
    fun avoidBusy(program: ProgramDto, ctx: CoachContextDto): Avoided {
        val busy = busyStations(ctx.session)
        if (busy.isEmpty()) return Avoided(program, 0)
        val byId = ctx.eligible.associateBy { it.id }
        fun isBusy(e: EligibleExerciseDto?) = e?.station != null && e.station in busy
        var swapped = 0
        val sessions = program.sessions.map { s ->
            val used = s.items.map { it.exerciseId }.toMutableSet()
            s.copy(items = s.items.map { item ->
                val e = byId[item.exerciseId]
                if (!isBusy(e)) return@map item
                val alt = ctx.eligible.filter { it.pattern.equals(e!!.pattern, ignoreCase = true) && !isBusy(it) && it.id !in used }
                    .sortedBy { it.id }.firstOrNull() ?: return@map item
                used += alt.id
                swapped++
                item.copy(exerciseId = alt.id, loadKg = null)
            })
        }
        return Avoided(program.copy(sessions = sessions), swapped)
    }

    /**
     * Busy-pattern facts for today's place and hour: one per contended station (at most [MAX_PATTERNS_PER_REVIEW]),
     * worded with the place kind, never a name ("Leg press is often busy around 18:00 at your gym"). The uid is derived
     * from place kind, station and hour, so the same pattern is written once and a forgotten one stays forgotten.
     */
    fun patternFacts(session: SessionContextDto?, fallbackHour: Int, nowMs: Long): List<MemoryFactDto> {
        if (session == null) return emptyList()
        val hour = session.hour?.takeIf { it in 0..23 } ?: fallbackHour
        val kind = session.placeKind.takeIf { it in PLACE_KINDS } ?: "GYM"
        return session.busyStations.filter { (s, n) -> n >= BUSY_THRESHOLD && STATION.matches(s) }
            .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(MAX_PATTERNS_PER_REVIEW)
            .map { (station, _) ->
                val uid = "pattern-" + UUID.nameUUIDFromBytes("busy|$kind|$station|$hour".toByteArray())
                val text = "${station.removePrefix("machine:").replace('_', ' ').replaceFirstChar { it.uppercase() }} is often busy around %02d:00 at ${PLACE_KINDS.getValue(kind)}".format(hour)
                MemoryFactDto(uid, text, MemoryFactDto.PATTERN, MemoryFactDto.SOURCE_REVIEW, nowMs, nowMs)
            }
    }
}
