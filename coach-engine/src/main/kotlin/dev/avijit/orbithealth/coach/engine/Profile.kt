package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.coach.ActivityLevel
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.content.Level
import dev.avijit.orbithealth.ring.UserProfile
import java.time.DayOfWeek
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where a session happens. [wire] matches the catalogue's `locations`. */
@Serializable
enum class Where(val wire: String) {
    @SerialName("gym") GYM("gym"),
    @SerialName("home") HOME("home"),
    @SerialName("outdoor") OUTDOOR("outdoor"),
}

/**
 * The equipment the user has, by place, in the catalogue's names ("dumbbell", "bench", "barbell", "rack",
 * "kettlebell", "band", "box", "cable", "machine", "pullup_bar", "bar", ...). "none" and "mat" are always assumed.
 * Outdoors uses the [home] kit (what can be carried out).
 */
@Serializable
data class Kit(val gym: Set<String> = emptySet(), val home: Set<String> = emptySet()) {
    fun at(where: Where): Set<String> = when (where) {
        Where.GYM -> gym
        Where.HOME, Where.OUTDOOR -> home
    } + ALWAYS

    companion object {
        /** Bodyweight (and a mat) only. */
        val NONE = Kit()
        val ALWAYS = setOf("none", "mat")
        private val GYM_KIT = setOf(
            "barbell", "rack", "bench", "dumbbell", "kettlebell", "cable", "machine", "pullup_bar", "bar", "box", "band",
            "ab_wheel", "jump_rope", "foam_roller",
        )
        /** A typical commercial gym, nothing at home. */
        val FULL_GYM = Kit(gym = GYM_KIT)
    }
}

/** What to protect. Each true flag drops exercises not tagged friendly for it; [noJumping] drops high impact. */
@Serializable
data class Limits(
    val knees: Boolean = false,
    val back: Boolean = false,
    val wrists: Boolean = false,
    val noJumping: Boolean = false,
) {
    companion object {
        val NONE = Limits()
    }
}

/**
 * What the coach engine knows about the person. Composes the app's existing types rather than copying them: [body]
 * is the ring/scale [UserProfile] (height, weight, sex, age; null until asked), [goals] the "Your goals" answer and
 * [activity] the onboarding activity level. [trainingDays] are the days they want to train, [where] their usual
 * place, [experience] caps exercise difficulty, and [athlete] is who demonstrates the loops (null: the app's default).
 */
data class CoachProfile(
    val body: UserProfile?,
    val goals: CoachGoals,
    val activity: ActivityLevel = ActivityLevel.DEFAULT,
    val experience: Level = Level.BEGINNER,
    val trainingDays: Set<DayOfWeek> = DEFAULT_DAYS,
    val where: Where = Where.HOME,
    val athlete: Gender? = null,
) {
    companion object {
        val DEFAULT_DAYS: Set<DayOfWeek> = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
    }
}
