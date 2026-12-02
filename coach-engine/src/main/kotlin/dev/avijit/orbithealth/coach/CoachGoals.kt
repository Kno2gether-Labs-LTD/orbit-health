package dev.avijit.orbithealth.coach

import java.time.LocalTime

/** What the user wants from Orbit (the "Your goals" step). Several can be chosen. */
enum class GoalKind(val label: String, val detail: String) {
    LOSE_FAT("Lose fat", "Gently, with a small daily kcal gap"),
    BUILD_MUSCLE("Build muscle", "Protein and a small kcal surplus"),
    MAINTAIN("Maintain", "Keep weight and waist steady"),
    SLEEP_BETTER("Sleep better", "A steadier bedtime and a wind-down"),
    MOVE_MORE("Move more", "Steps through the day"),
    ;

    /** The weight goals: they bring meal logging, the weigh-in and the waist check-in into the plan. */
    val isWeight: Boolean get() = this == LOSE_FAT || this == BUILD_MUSCLE || this == MAINTAIN
}

/**
 * The user's goals: [kinds] (never empty once chosen), an optional [targetWeightKg] and the usual [wakeTime], which
 * times the morning weigh-in and breakfast nudge.
 */
data class CoachGoals(
    val kinds: Set<GoalKind>,
    val targetWeightKg: Double? = null,
    val wakeTime: LocalTime = DEFAULT_WAKE,
) {
    val hasWeightGoal: Boolean get() = kinds.any { it.isWeight }

    /**
     * Toggles [kind]. Maintain and the two change goals exclude each other (lose fat and build muscle together is a
     * recomposition and allowed). The last goal can't be turned off: there is always something to aim at.
     */
    fun toggle(kind: GoalKind): CoachGoals {
        val next = if (kind in kinds) kinds - kind else when (kind) {
            GoalKind.MAINTAIN -> kinds - GoalKind.LOSE_FAT - GoalKind.BUILD_MUSCLE + kind
            GoalKind.LOSE_FAT, GoalKind.BUILD_MUSCLE -> kinds - GoalKind.MAINTAIN + kind
            else -> kinds + kind
        }
        return if (next.isEmpty()) this else copy(kinds = next)
    }

    companion object {
        val DEFAULT_WAKE: LocalTime = LocalTime.of(7, 0)

        /**
         * The paved path: sleep better and move more for everyone, maintain too once a scale is paired, and a wake
         * time of the bedtime plus the sleep goal (rounded to 15 min).
         */
        fun defaults(scalePaired: Boolean, bedtime: LocalTime, sleepGoalMin: Int): CoachGoals {
            val kinds = buildSet {
                if (scalePaired) add(GoalKind.MAINTAIN)
                add(GoalKind.SLEEP_BETTER)
                add(GoalKind.MOVE_MORE)
            }
            val wake = bedtime.plusMinutes(sleepGoalMin.toLong())
            val rounded = LocalTime.of(wake.hour, 0).plusMinutes(((wake.minute + 7) / 15 * 15).toLong())
            return CoachGoals(kinds, null, rounded)
        }

        /** "LOSE_FAT,SLEEP_BETTER" ↔ the set; unknown names are skipped. */
        fun encodeKinds(kinds: Set<GoalKind>): String = kinds.sortedBy { it.ordinal }.joinToString(",") { it.name }

        fun decodeKinds(s: String?): Set<GoalKind>? =
            s?.split(',')?.mapNotNull { n -> GoalKind.entries.firstOrNull { it.name == n.trim() } }?.toSet()?.takeIf { it.isNotEmpty() }
    }
}
