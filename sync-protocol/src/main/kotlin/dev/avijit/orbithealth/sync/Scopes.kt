package dev.avijit.orbithealth.sync

import dev.avijit.orbithealth.ring.Metric

/**
 * Data scopes a paired device may be granted. Sleep sessions use SLEEP; PROFILE covers device info/profile.
 *
 * The first six are the original (protocol 1) scopes, granted at pairing. [BODY], [NUTRITION], [COACH] and [BREATHING]
 * came with protocol 2 and are opt-in ([OPT_IN]): a server never grants them at pairing, and a phone only sends that
 * data once the user switches the scope on for the pairing (`PATCH /v1/devices/me/scopes`). A protocol-1 server refuses
 * them with 400 `unknown_scope`, so an old server can never be sent data it doesn't understand.
 * [TRAINING] and [COACH_MEMORY] ([COACH_PLATFORM], 0.9) are opt-in the same way.
 */
enum class Scope {
    HEART, SLEEP, ACTIVITY, STRESS, SPO2, PROFILE,
    /** Weigh-ins (raw weight and impedance plus the phone's body-composition estimates) and the waist check-in. */
    BODY,
    /** The food log: food entries and water. */
    NUTRITION,
    /** Goals and targets, plan completions and streaks. */
    COACH,
    /** The night-breathing summary (overnight SpO₂, never a diagnosis). */
    BREATHING,
    /** 0.9: workouts and sets the user logged, and the phone's active programme. */
    TRAINING,
    /** 0.9: the coach's memory: facts the user told the coach (editable, forgettable). */
    COACH_MEMORY,
    /** 0.9: the behaviour record (coach-mode events: ids, kinds and counts only; no text or photos). */
    INSIGHTS;

    val wire: String get() = name.lowercase()

    /** Granted at pairing (protocol 1). The others must be switched on by the user. */
    val optIn: Boolean get() = this in OPT_IN

    companion object {
        /** Exact wire name ("heart") to scope; anything else is null. */
        fun fromWire(s: String): Scope? = entries.firstOrNull { it.wire == s }

        val ALL_WIRE: Set<String> = entries.map { it.wire }.toSet()

        /**
         * The 0.9 coach-platform scopes. Opt-in like the protocol-2 ones; a phone offers them only when the server lists
         * them in `StateResponse.supportedScopes` (an older server refuses them with 400 `unknown_scope`).
         */
        val COACH_PLATFORM: Set<Scope> = setOf(TRAINING, COACH_MEMORY, INSIGHTS)

        /** Never granted at pairing, only when the user switches them on. */
        val OPT_IN: Set<Scope> = setOf(BODY, NUTRITION, COACH, BREATHING) + COACH_PLATFORM

        /** The original six, which pairing grants. */
        val PAIRING_DEFAULT: Set<Scope> = entries.toSet() - OPT_IN
        val PAIRING_DEFAULT_WIRE: Set<String> = PAIRING_DEFAULT.map { it.wire }.toSet()
    }
}

fun Metric.scope(): Scope = when (this) {
    Metric.HEART_RATE, Metric.HRV, Metric.BLOOD_PRESSURE_SYS, Metric.BLOOD_PRESSURE_DIA,
    Metric.RESPIRATORY_RATE -> Scope.HEART
    Metric.SPO2 -> Scope.SPO2
    Metric.STRESS -> Scope.STRESS
    Metric.STEPS, Metric.DISTANCE_M, Metric.CALORIES_KCAL, Metric.STEPS_DAY_TOTAL -> Scope.ACTIVITY
}
