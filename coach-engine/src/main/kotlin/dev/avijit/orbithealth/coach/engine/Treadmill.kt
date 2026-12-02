package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.ExerciseDef

/** The kit id of a treadmill (or walking pad) at a place. */
const val TREADMILL = "treadmill"

/** Why a treadmill walk is planned. */
enum class TreadmillReason { CARDIO_DAY, BUSY_GYM }

/** A treadmill walk the engine suggests for today: one of the pack's programmes, at [place]. Never started by itself. */
data class TreadmillPlan(val programme: CardioProgramme, val place: Place, val reason: TreadmillReason) {
    val text: String get() = when (reason) {
        TreadmillReason.CARDIO_DAY -> "Cardio day: ${programme.name} on the treadmill (${programme.minutes} min) counts as today's session"
        TreadmillReason.BUSY_GYM -> "The gym looks busy: ${programme.name} on the treadmill at ${place.name} (${programme.minutes} min) instead"
    }
}

/** At least half of [session]'s exercises are cardio in [catalog]. */
fun isCardioDay(session: SessionPlan, catalog: List<ExerciseDef>): Boolean {
    if (session.items.isEmpty()) return false
    val byId = catalog.associateBy { it.id }
    val cardio = session.items.count { byId[it.exerciseId]?.category == "cardio" || byId[it.exerciseId]?.pattern == "cardio" }
    return cardio * 2 >= session.items.size
}

/**
 * A treadmill walk for [plan]'s day, or null. Only when a place's kit has a [TREADMILL] (home first) and the pack has
 * treadmill programmes, and only on a training day (never on a rest or low-readiness recovery day):
 * - a cardio day ([isCardioDay]) gets a walk at the treadmill's place;
 * - a gym session on a busy day ([busy], from [isBusy]) gets a walk at another place with a treadmill instead.
 * The programme is the longest that fits [minutes] (else the shortest). It is a suggestion: speed changes still wait for
 * the user's Accept, and the belt only starts from a tap.
 */
fun planTreadmill(
    plan: TodayPlan?,
    places: List<Place>,
    programmes: List<CardioProgramme>,
    catalog: List<ExerciseDef>,
    busy: Boolean = false,
    minutes: Int = DEFAULT_WALK_MINUTES,
): TreadmillPlan? {
    val session = plan?.session?.takeIf { !plan.restDay && !it.id.endsWith("_recovery") } ?: return null
    val walks = programmes.filter { it.kind == CardioProgramme.TREADMILL && it.isValid() }
    if (walks.isEmpty()) return null
    val withTreadmill = places.filter { TREADMILL in it.kit }.sortedBy { if (it.kind == PlaceKind.HOME) 0 else 1 }
    if (withTreadmill.isEmpty()) return null
    val pick = walks.filter { it.minutes <= minutes }.maxByOrNull { it.minutes } ?: walks.minBy { it.minutes }
    if (isCardioDay(session, catalog)) {
        val place = withTreadmill.firstOrNull { it.kind.where() == session.where } ?: withTreadmill.first()
        return TreadmillPlan(pick, place, TreadmillReason.CARDIO_DAY)
    }
    if (busy && session.where == Where.GYM) {
        val away = withTreadmill.firstOrNull { it.kind != PlaceKind.GYM } ?: return null
        return TreadmillPlan(pick, away, TreadmillReason.BUSY_GYM)
    }
    return null
}

const val DEFAULT_WALK_MINUTES = 30
