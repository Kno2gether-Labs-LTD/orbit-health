package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Impact

/**
 * The exercises the user can do at [where] with [kit] and [limits]: the catalogue lists [where] in its locations,
 * the kit for that place covers it ([hasKitFor]: bodyweight and a mat always count, a specific machine counts as
 * "machine" and unlocks its station), and each limit drops
 * exercises not tagged friendly for it ([Limits.noJumping] drops high-impact ones). Catalogue order is kept.
 */
fun eligible(catalog: List<ExerciseDef>, where: Where, kit: Kit, limits: Limits): List<ExerciseDef> {
    val have = kit.at(where)
    return catalog.filter { e -> where.wire in e.locations && hasKitFor(e, have) && suits(e, limits) }
}

/** Whether [e] respects [limits] (location and kit aside). */
fun suits(e: ExerciseDef, limits: Limits): Boolean =
    (!limits.knees || e.kneeFriendly) && (!limits.back || e.backFriendly) && (!limits.wrists || e.wristFriendly) &&
        (!limits.noJumping || e.impact == Impact.LOW)
