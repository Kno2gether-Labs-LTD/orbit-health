package dev.avijit.orbithealth.coach

/**
 * How active the user says they are (onboarding's "Your profile"). Until a ring has counted a week of steps, the
 * kcal guide reads the level's [typicalSteps] as the activity factor; once real steps exist they win.
 */
enum class ActivityLevel(val label: String, val detail: String, val typicalSteps: Int) {
    LIGHT("Mostly sitting", "Desk days, little walking", 4_000),
    MODERATE("On my feet some", "Some walking most days", 6_500),
    ACTIVE("Active", "Exercise or lots of walking most days", 9_000),
    VERY_ACTIVE("Very active", "Hard training or a physical job", 12_000),
    ;

    companion object {
        val DEFAULT = MODERATE

        fun fromName(name: String?): ActivityLevel? = entries.firstOrNull { it.name == name }
    }
}
