package dev.avijit.orbithealth.ui.coach

import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.platform.CoachPlatform
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.ExerciseDef
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/**
 * What every coach-first screen reads: the platform's stores (only the `Stores.kt` interfaces), the content pack, a
 * clock, and the live heart rate when a ring streams one (null otherwise).
 */
class CoachUiDeps(
    val platform: CoachPlatform,
    val pack: Flow<ContentPack>,
    val clock: Clock = Clock.systemDefaultZone(),
    val heartRate: Flow<Int?> = flowOf(null),
    /** Today's date, moving on at local midnight and when the time zone changes (the app passes [CoachDates.ticking]). */
    val today: Flow<LocalDate> = flowOf(LocalDate.now(clock)),
    /** 0.9: the diet codes from "Food you love" (the meal plan's hard filters and notes). */
    val diet: Flow<Set<String>> = flowOf(emptySet()),
    /** 0.9 places and the behaviour record (the pre-session check and the real-gym player). Null: off. */
    val places: dev.avijit.orbithealth.coach.platform.PlaceStore? = null,
    val insights: dev.avijit.orbithealth.coach.platform.InsightLog? = null,
    /** The pre-session check's result, read by the player. */
    val precheck: dev.avijit.orbithealth.ui.workout.PrecheckHolder? = null,
    /** The coach mode now (the player's off-window check). Null: Guide. */
    val mode: (suspend () -> dev.avijit.orbithealth.coach.engine.CoachMode)? = null,
)

object CoachDates {
    /**
     * The local date now, then again whenever it changes: checked every [everyMs] and at each midnight in [zone]
     * (read each time, so a time-zone change shows within a minute).
     */
    fun ticking(zone: () -> java.time.ZoneId = { java.time.ZoneId.systemDefault() }, clock: Clock = Clock.systemUTC(), everyMs: Long = 60_000): Flow<LocalDate> =
        kotlinx.coroutines.flow.flow {
            while (true) {
                val z = zone()
                val now = clock.instant().atZone(z)
                emit(now.toLocalDate())
                val untilMidnight = java.time.Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(z)).toMillis() + 50
                kotlinx.coroutines.delay(minOf(everyMs, untilMidnight.coerceAtLeast(1)))
            }
        }.distinctUntilChanged()
}

/** Plain-English helpers shared by the coach screens. */
object CoachCopy {
    fun dayShort(isoDay: Int): String = DayOfWeek.of(isoDay).getDisplayName(TextStyle.SHORT, Locale.UK)
    fun dayLong(isoDay: Int): String = DayOfWeek.of(isoDay).getDisplayName(TextStyle.FULL, Locale.UK)

    fun load(kg: Double?): String? = kg?.let { if (it % 1.0 == 0.0) "${it.toInt()} kg" else "%.1f kg".format(Locale.UK, it) }

    /** "3 × 10 · 16 kg", "2 × 45s". */
    fun prescription(sets: Int, reps: String, loadKg: Double?): String =
        "$sets × $reps" + (load(loadKg)?.let { " · $it" } ?: "")

    /** About two minutes a set plus rest, rounded to 5 min (a session preview estimate). */
    fun minutes(session: SessionPlan): Int {
        val sec = session.items.sumOf { it.sets * (45 + it.restSec) }
        return ((sec / 60 + 4) / 5 * 5).coerceAtLeast(10)
    }

    fun kitLine(session: SessionPlan, pack: ContentPack): String {
        val kit = session.items.mapNotNull { pack.exercise(it.exerciseId) }.flatMap { it.equipment }.filter { it != "none" && it != "mat" }.distinct()
        return if (kit.isEmpty()) "no kit" else kit.take(2).joinToString(", ") { equipmentName(it).lowercase() }
    }

    fun equipmentName(e: String): String = when (e) {
        "none" -> "No kit"
        "pullup_bar" -> "Pull-up bar"
        "jump_rope" -> "Jump rope"
        "ab_wheel" -> "Ab wheel"
        "foam_roller" -> "Foam roller"
        else -> e.replaceFirstChar { it.uppercase() }
    }

    /** "Dumbbell · legs" under a library card. */
    fun libraryCaption(e: ExerciseDef): String {
        val kit = e.equipment.firstOrNull { it != "none" && it != "mat" }?.let(::equipmentName) ?: "No kit"
        val muscle = e.muscles.firstOrNull() ?: e.pattern.replace('_', ' ')
        return "$kit · $muscle"
    }

    fun whereName(w: dev.avijit.orbithealth.coach.engine.Where): String = when (w) {
        dev.avijit.orbithealth.coach.engine.Where.GYM -> "Gym"
        dev.avijit.orbithealth.coach.engine.Where.HOME -> "Home"
        dev.avijit.orbithealth.coach.engine.Where.OUTDOOR -> "Outdoors"
    }

    /** The programme's four phases over its weeks (Program.dc.html): Foundation, Build, Strength, Peak. */
    val PHASES = listOf("Foundation", "Build", "Strength", "Peak")

    /** 0-based phase of [week] in a [weeks]-week programme. */
    fun phaseOf(week: Int, weeks: Int): Int = (((week - 1).coerceAtLeast(0) * PHASES.size) / weeks.coerceAtLeast(1)).coerceIn(0, PHASES.size - 1)

    /** Weeks per phase, in order (12 → 3,3,3,3; 6 → 2,1,2,1). */
    fun phaseWeeks(weeks: Int): List<Int> = (1..weeks).groupingBy { phaseOf(it, weeks) }.eachCount().let { m -> PHASES.indices.map { m[it] ?: 0 } }

    /** The session on [date] if any. */
    fun sessionOn(program: Program?, date: LocalDate): SessionPlan? = program?.sessionOn(date)
}
