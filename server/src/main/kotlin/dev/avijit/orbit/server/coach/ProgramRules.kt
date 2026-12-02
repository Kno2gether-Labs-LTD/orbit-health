package dev.avijit.orbit.server.coach

import dev.avijit.orbithealth.sync.PlannedExerciseDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.SessionPlanDto
import java.time.LocalDate

/**
 * The server's checks on any programme (an AI draft, the fallback's, or the phone's own copy pushed for the coach to
 * read). The phone validates again before it offers or applies anything (Review Focus 2).
 *
 * Per item: an exercise id outside [allowed] (unknown, or one the user's kit or limits rule out) is dropped; sets
 * outside 1..[MAX_SETS] and reps that are not "N", "N-M" (1..[MAX_REPS]) or a hold "Ns" (5..600) are dropped; rest is
 * clamped to 0..600 s; a load outside 0..[MAX_LOAD_KG] kg is cleared (the first session sets it). Per session: a day
 * outside 1..7 drops the session; an unknown place becomes [defaultWhere]; empty sessions go. Text is cleaned and
 * capped. Nothing here throws.
 */
object ProgramRules {
    const val MAX_SETS = 8
    const val MAX_REPS = 50
    const val MAX_LOAD_KG = 300.0
    const val MAX_SESSIONS = 7
    const val MAX_ITEMS = 12
    val WHERES = setOf("GYM", "HOME", "OUTDOOR")
    val EXERCISE_ID = Regex("[a-z0-9][a-z0-9_.-]{0,63}")
    private val ID = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}")
    private val RANGE = Regex("(\\d{1,3})(?:-(\\d{1,3}))?")
    private val HOLD = Regex("(\\d{1,3})s")

    data class Result(val program: ProgramDto, val dropped: Int, val loadsCleared: Int, val notes: List<String>)

    /** [allowed] null: any well-formed id (the phone's own programme, which it validated itself). */
    fun validate(p: ProgramDto, allowed: Set<String>?, defaultStart: LocalDate, defaultWhere: String): Result {
        var dropped = 0
        var cleared = 0
        val usedIds = HashSet<String>()
        val sessions = ArrayList<SessionPlanDto>()
        for ((i, s) in p.sessions.withIndex()) {
            if (s.dayOfWeek !in 1..7 || sessions.size >= MAX_SESSIONS) { dropped += s.items.size; continue }
            val items = ArrayList<PlannedExerciseDto>()
            for (x in s.items) {
                val ok = EXERCISE_ID.matches(x.exerciseId) && (allowed == null || x.exerciseId in allowed) &&
                    x.sets in 1..MAX_SETS && repsOk(x.reps) && items.size < MAX_ITEMS
                if (!ok) { dropped++; continue }
                val load = x.loadKg?.takeIf { it.isFinite() && it in 0.0..MAX_LOAD_KG }
                if (x.loadKg != null && load == null) cleared++
                items += x.copy(reps = x.reps.trim(), restSec = x.restSec.coerceIn(0, 600), loadKg = load)
            }
            if (items.isEmpty()) continue
            var id = s.id.takeIf { ID.matches(it) } ?: "s${i + 1}"
            if (!usedIds.add(id)) { id = "$id-${i + 1}"; usedIds += id }
            sessions += SessionPlanDto(
                id = id, name = clean(s.name, 60) ?: "Session ${sessions.size + 1}", dayOfWeek = s.dayOfWeek,
                where = s.where.takeIf { it in WHERES } ?: defaultWhere, items = items,
            )
        }
        val start = try { LocalDate.parse(p.startDate).toString() } catch (e: Exception) { defaultStart.toString() }
        val program = ProgramDto(
            id = p.id.takeIf { ID.matches(it) } ?: "program",
            templateId = p.templateId.takeIf { ID.matches(it) } ?: "custom",
            name = clean(p.name, 60) ?: "Your programme",
            startDate = start, weeks = p.weeks.coerceIn(1, 52), sessions = sessions, version = p.version.coerceAtLeast(1),
        )
        val notes = buildList {
            if (dropped > 0) add("I left out $dropped exercise${if (dropped == 1) "" else "s"} that didn't fit your kit, limits or a sensible set and rep range.")
            if (cleared > 0) add("Some starting weights looked off, so your first session will set them.")
        }
        return Result(program, dropped, cleared, notes)
    }

    fun repsOk(reps: String): Boolean {
        val r = reps.trim()
        HOLD.matchEntire(r)?.let { return it.groupValues[1].toInt() in 5..600 }
        val m = RANGE.matchEntire(r) ?: return false
        val lo = m.groupValues[1].toInt()
        val hi = m.groupValues[2].ifEmpty { null }?.toInt() ?: lo
        return lo in 1..MAX_REPS && hi in lo..MAX_REPS
    }

    /** Trimmed, control and format characters removed, whitespace collapsed, at most [max]; null when empty. */
    fun clean(s: String?, max: Int): String? =
        s?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }?.replace(Regex("\\s+"), " ")?.trim()?.take(max)?.trim()?.ifEmpty { null }
}
