package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.OpenBiaModel
import kotlin.math.roundToInt

/**
 * The Food log's daily kcal guide: BMR (Mifflin-St Jeor, from scale-core) × an activity factor from the user's
 * average daily steps, then −400 kcal for fat loss or +250 for muscle. A guide, never a prescription; the UI says so.
 */
object KcalGuide {
    const val FAT_LOSS_GAP = -400
    const val MUSCLE_SURPLUS = 250
    /** Never suggest less than this, whatever the sums say. */
    const val FLOOR = 1200

    data class Guide(val bmr: Int, val factor: Double, val adjustment: Int, val kcal: Int) {
        /** "BMR 1,580 × 1.38, −400 for fat loss". */
        val why: String get() = buildString {
            append("BMR ${java.text.NumberFormat.getIntegerInstance(java.util.Locale.UK).format(bmr)} × ${"%.2f".format(java.util.Locale.UK, factor)}")
            when {
                adjustment < 0 -> append(", −${-adjustment} for fat loss")
                adjustment > 0 -> append(", +$adjustment for muscle")
            }
        }
    }

    /** Activity factor from average daily steps (sedentary 1.2 … very active 1.9); unknown steps count as light. */
    fun activityFactor(avgSteps: Int?): Double = when {
        avgSteps == null -> 1.375
        avgSteps < 5_000 -> 1.2
        avgSteps < 7_500 -> 1.375
        avgSteps < 10_000 -> 1.55
        avgSteps < 12_500 -> 1.725
        else -> 1.9
    }

    /** Fat loss alone: the gap; muscle alone: the surplus; both (recomposition), maintain or neither: 0. */
    fun adjustment(goals: Set<GoalKind>): Int {
        val lose = GoalKind.LOSE_FAT in goals
        val build = GoalKind.BUILD_MUSCLE in goals
        return when {
            lose && !build -> FAT_LOSS_GAP
            build && !lose -> MUSCLE_SURPLUS
            else -> 0
        }
    }

    fun daily(weightKg: Double, heightCm: Double, age: Int, sex: Sex, avgSteps: Int?, goals: Set<GoalKind>): Guide {
        val male = when (sex) { Sex.MALE -> 1.0; Sex.FEMALE -> 0.0; Sex.UNSPECIFIED -> 0.5 }
        val bmr = OpenBiaModel.mifflin(weightKg, heightCm, age, male)
        val factor = activityFactor(avgSteps)
        val adj = adjustment(goals)
        val kcal = (((bmr * factor) + adj) / 10).roundToInt() * 10
        return Guide(bmr.roundToInt(), factor, adj, kcal.coerceAtLeast(FLOOR))
    }
}
