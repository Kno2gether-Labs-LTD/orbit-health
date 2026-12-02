package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Impact

/** Work time assumed for a set of reps (a hold or interval such as "30s" uses its own time). */
const val WORK_SECONDS_PER_SET = 45
/** Sets are never trimmed below this while fitting a session into the time available. */
private const val MIN_SETS_WHEN_SHAPING = 2

private val HOLD = Regex("""^\s*(\d+)(?:\s*-\s*(\d+))?\s*s\s*$""")

/** About how long [item] takes: sets × (≈45 s of work, or the hold) plus a rest after each set, plus 1 min to set up. */
fun estimateMinutes(item: PlannedExercise): Int {
    val work = HOLD.matchEntire(item.reps)?.let { m -> (m.groupValues[2].ifEmpty { m.groupValues[1] }).toInt() } ?: WORK_SECONDS_PER_SET
    val seconds = item.sets.coerceAtLeast(1) * (work + item.restSec.coerceAtLeast(0))
    return (seconds + 59) / 60 + 1
}

/** Whether [ex] can be done with [freeKit] (plus bodyweight and a mat) and respects [limits]. */
fun isDoable(ex: ExerciseDef, freeKit: Set<String>, limits: Limits): Boolean =
    hasKitFor(ex, freeKit) && suits(ex, limits)

/**
 * A stand-in for [exerciseId]: the same pattern, doable with [freeKit] and [limits], at the same or an easier level,
 * not in [exclude]. The closest level wins, then the one sharing most equipment, then the id. Null when there is none.
 */
fun equivalent(exerciseId: String, freeKit: Set<String>, limits: Limits, catalog: List<ExerciseDef>, exclude: Set<String> = emptySet()): ExerciseDef? {
    val orig = catalog.firstOrNull { it.id == exerciseId } ?: return null
    return catalog.asSequence()
        .filter { it.id != exerciseId && it.id !in exclude && it.pattern == orig.pattern && it.level <= orig.level && isDoable(it, freeKit, limits) }
        .sortedWith(compareByDescending<ExerciseDef> { it.level }.thenByDescending { (it.equipment intersect orig.equipment).size }.thenBy { it.id })
        .firstOrNull()
}

/** Gentle bodyweight moves for topping up or waiting on a machine: mobility first, then other low-impact work. */
private fun fillers(catalog: List<ExerciseDef>, limits: Limits, exclude: Set<String>): List<ExerciseDef> =
    catalog.filter { Kit.ALWAYS.containsAll(it.equipment) && suits(it, limits) && it.id !in exclude && it.impact == Impact.LOW }
        .sortedWith(compareBy<ExerciseDef> { if (it.category == "mobility") 0 else 1 }.thenBy { it.level }.thenBy { it.id })

/** A mobility or low-impact bodyweight move (the Machine busy "wait" filler), or null when the catalogue has none. */
fun filler(catalog: List<ExerciseDef>, limits: Limits): ExerciseDef? = fillers(catalog, limits, emptySet()).firstOrNull()

/**
 * [plan] shaped for today. [swapped] maps an original exercise id to its stand-in; [dropped] lists items trimmed for
 * time (last first); [minutes] is the estimate for the doable items. Items with no doable stand-in stay at the end
 * of [plan] for "do later" (if the kit frees up) and are not counted in [minutes].
 */
data class ShapedSession(val plan: SessionPlan, val swapped: Map<String, String>, val dropped: List<String>, val minutes: Int)

/**
 * Re-shapes [plan] from the pre-session check:
 * 1. items whose kit isn't free (or that don't suit [limits]) swap to an [equivalent]; with none they are kept at
 *    the end for "do later", never dropped silently;
 * 2. fewer than [MIN_SESSION_ITEMS] doable items are topped up with gentle bodyweight fillers;
 * 3. to fit [SessionContext.minutes], the last items go first (never below [MIN_SESSION_ITEMS]), then sets come
 *    down to two, last item first;
 * 4. on a busy day ([isBusy]) same-station items sit together and less-busy stations come first, so contended
 *    machines come last. Swapped items lose their load (the next load comes from logs).
 */
fun shapeSession(plan: SessionPlan, ctx: SessionContext, limits: Limits, catalog: List<ExerciseDef>): ShapedSession {
    val byId = catalog.associateBy { it.id }
    val used = plan.items.map { it.exerciseId }.toMutableSet()
    val swapped = LinkedHashMap<String, String>()
    val doable = mutableListOf<PlannedExercise>()
    val later = mutableListOf<PlannedExercise>()
    for (item in plan.items) {
        val ex = byId[item.exerciseId]
        if (ex == null || isDoable(ex, ctx.freeKit, limits)) {
            doable += item
            continue
        }
        val alt = equivalent(ex.id, ctx.freeKit, limits, catalog, used)
        if (alt == null) {
            later += item
        } else {
            used += alt.id
            swapped[item.exerciseId] = alt.id
            doable += item.copy(exerciseId = alt.id, loadKg = null)
        }
    }
    if (doable.size < MIN_SESSION_ITEMS) {
        for (f in fillers(catalog, limits, used)) {
            if (doable.size >= MIN_SESSION_ITEMS) break
            used += f.id
            doable += filler(f.id, f.pattern)
        }
    }
    val dropped = mutableListOf<String>()
    while (doable.size > MIN_SESSION_ITEMS && doable.sumOf { estimateMinutes(it) } > ctx.minutes) {
        dropped += doable.removeAt(doable.lastIndex).exerciseId
    }
    var i = doable.lastIndex
    while (i >= 0 && doable.sumOf { estimateMinutes(it) } > ctx.minutes) {
        val cur = doable[i]
        if (cur.sets > MIN_SETS_WHEN_SHAPING) doable[i] = cur.copy(sets = cur.sets - 1) else i--
    }
    val ordered = if (isBusy(ctx)) byStation(doable, byId, ctx.busyStations) else doable
    val minutes = ordered.sumOf { estimateMinutes(it) }
    return ShapedSession(plan.copy(items = ordered + later), swapped, dropped, minutes)
}

/** Same-station items together, groups in order of how rarely their station is busy (ties keep plan order). */
private fun byStation(items: List<PlannedExercise>, byId: Map<String, ExerciseDef>, busy: Map<String, Int>): List<PlannedExercise> {
    val groups = LinkedHashMap<String, MutableList<PlannedExercise>>()
    for (item in items) {
        val station = byId[item.exerciseId]?.let(::stationOf) ?: FREE_STATION
        groups.getOrPut(station) { mutableListOf() } += item
    }
    return groups.entries.sortedBy { busy[it.key] ?: 0 }.flatMap { it.value }
}

/** [session] cut to about [maxMinutes]: the last items go first (one always stays), then its sets down to one. */
internal fun trimToMinutes(session: SessionPlan, maxMinutes: Int): SessionPlan {
    val items = session.items.toMutableList()
    while (items.size > 1 && items.sumOf { estimateMinutes(it) } > maxMinutes) items.removeAt(items.lastIndex)
    while (items.size == 1 && items[0].sets > 1 && estimateMinutes(items[0]) > maxMinutes) items[0] = items[0].copy(sets = items[0].sets - 1)
    return session.copy(items = items)
}
