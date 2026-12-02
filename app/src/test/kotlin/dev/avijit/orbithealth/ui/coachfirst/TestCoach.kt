package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.engine.CoachProfile
import dev.avijit.orbithealth.coach.platform.InMemoryCoachPlatform
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.flowOf

/** Synthetic fixtures for the coach-first UI: "Sam", the real starter pack (no media), Monday 23 Nov 2026 at 09:00. */
object TestCoach {
    val monday: LocalDate = LocalDate.of(2026, 11, 23)
    val clock: Clock = Clock.fixed(Instant.parse("2026-11-23T09:00:00Z"), ZoneOffset.UTC)
    val pack: ContentPack by lazy { ContentPack.parse(File("src/main/assets/content/starter.json").readText()) }
    val profile = CoachProfile(body = null, goals = CoachGoals(setOf(GoalKind.LOSE_FAT)))

    fun platform(pack: ContentPack = this.pack, gate: CareGate = FakeCareGate()) =
        InMemoryCoachPlatform(pack = { pack }, profile = { profile }, clock = clock, careGate = gate)

    fun deps(platform: InMemoryCoachPlatform = platform(), pack: ContentPack = this.pack) = CoachUiDeps(platform, flowOf(pack), clock)
}
