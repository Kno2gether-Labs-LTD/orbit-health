package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.ExerciseDef

/*
 * Limits while protection (care mode) is on (spec: docs/superpowers/specs/2026-11-30-cycle-partner-pregnancy-design.md,
 * section 3). The lists and the speed are our own cautious choices, not medical guidance. Only listed ids are allowed, so
 * anything new or unknown is blocked.
 */

val PREGNANCY_EXERCISES: Set<String> = setOf(
    "bodyweight_squat", "goblet_squat", "db_goblet_squat", "box_squat", "sumo_squat", "wall_sit", "calf_raise",
    "leg_extension", "incline_push_up", "band_chest_press", "lateral_raise", "front_raise", "cable_tricep_pushdown",
    "db_row", "lat_pulldown", "seated_cable_row", "band_row", "face_pull", "band_pull_apart", "bicep_curl",
    "hammer_curl", "bird_dog", "pallof_press", "cat_cow", "childs_pose", "arm_circles", "neck_stretch",
    "march_in_place", "stationary_bike", "treadmill_walk", "brisk_walk",
)

val PREGNANCY_MEALS: Set<String> = setOf(
    "overnight_oats", "greek_yoghurt_bowl", "avocado_toast", "cottage_cheese_fruit", "chicken_salad", "lentil_soup",
    "falafel_pitta", "chicken_rice_box", "bean_chilli_bowl", "chicken_stir_fry", "veggie_curry", "beef_chilli",
    "tofu_teriyaki", "turkey_meatballs", "pork_chop_mash", "cod_potatoes", "bean_burrito", "apple_peanut_butter",
    "hummus_veg", "skyr_pot", "mixed_nuts", "rice_cakes_cottage", "banana", "edamame",
)

/** The fastest treadmill speed the app sends, except for a tapped Slower on a belt that's already faster. */
const val PREGNANCY_MAX_KMH = 5.0

fun allowedInCare(exerciseId: String): Boolean = exerciseId in PREGNANCY_EXERCISES

/** [NeedsClearance]: she hasn't confirmed that exercise is OK, or protection can't be read. */
sealed interface CareSession {
    data class Ready(val session: SessionPlan) : CareSession
    data object Rest : CareSession
    data object NeedsClearance : CareSession
}

/** Training while protection is off, on but not confirmed (or can't be read), or on and confirmed. */
enum class CareStatus { OFF, PAUSED, ON }

fun careStatus(care: Boolean, cleared: Boolean): CareStatus = when {
    !care -> CareStatus.OFF
    cleared -> CareStatus.ON
    else -> CareStatus.PAUSED
}

/**
 * [session] as it may be shown or started. With [care] off it's unchanged. Otherwise blocked exercises, and ones that
 * aren't in [catalog] or don't suit [limits], are removed. Nothing left is a rest day. The caller lowers the loads
 * first, because there are no logs here.
 */
fun careSession(session: SessionPlan?, care: Boolean, cleared: Boolean, catalog: List<ExerciseDef>, limits: Limits): CareSession {
    val status = careStatus(care, cleared)
    if (status == CareStatus.PAUSED) return CareSession.NeedsClearance
    if (session == null) return CareSession.Rest
    if (status == CareStatus.OFF) return CareSession.Ready(session)
    val ok = careCatalog(catalog, care = true).filter { suits(it, limits) }.map { it.id }.toSet()
    val items = session.items.filter { it.exerciseId in ok }
    return if (items.isEmpty()) CareSession.Rest else CareSession.Ready(session.copy(items = items))
}

/** The exercises that swaps, fillers, finishers and shaping may choose from. */
fun careCatalog(all: List<ExerciseDef>, care: Boolean): List<ExerciseDef> = if (care) all.filter { allowedInCare(it.id) } else all

/** The walks that may be offered: none until she confirms exercise, then only those with every part at 5.0 km/h or less. */
fun careWalks(all: List<CardioProgramme>, care: Boolean, cleared: Boolean): List<CardioProgramme> = when (careStatus(care, cleared)) {
    CareStatus.OFF -> all
    CareStatus.PAUSED -> emptyList()
    CareStatus.ON -> all.filter { p -> p.segments.isNotEmpty() && p.segments.all { it.speedKmh <= PREGNANCY_MAX_KMH } }
}
