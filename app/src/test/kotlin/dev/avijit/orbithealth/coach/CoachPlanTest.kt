package dev.avijit.orbithealth.coach

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Today's plan for Sam (synthetic). */
class CoachPlanTest {
    private val today = LocalDate.of(2026, 11, 20)
    private fun at(h: Int, m: Int = 0) = today.atTime(h, m).toInstant(ZoneOffset.UTC)

    private fun facts(
        kinds: Set<GoalKind> = setOf(GoalKind.LOSE_FAT, GoalKind.SLEEP_BETTER, GoalKind.MOVE_MORE),
        now: LocalTime = LocalTime.of(7, 20),
        scale: Boolean = true,
        ring: Boolean = true,
        synced: Instant? = at(7, 0),
        meals: Set<Meal> = emptySet(),
        weighed: Boolean = false,
        waist: LocalDate? = null,
        steps: Int = 1200,
        done: Map<ActionKind, Set<LocalDate>> = emptyMap(),
    ) = DayFacts(
        today = today, now = now, goals = CoachGoals(kinds, 68.0, LocalTime.of(7, 0)), bedtime = LocalTime.of(23, 15),
        scalePaired = scale, ringPaired = ring, weighedToday = weighed, mealsToday = meals, lastWaistDay = waist,
        lastSyncedAt = synced, nowInstant = today.atTime(now).toInstant(ZoneOffset.UTC), stepsToday = steps, stepTarget = 8000,
        doneDays = done,
    )

    @Test fun fatLossWithScaleAndRingHasEveryRelevantAction() {
        val plan = CoachPlan.build(facts())
        assertEquals(
            listOf(ActionKind.WEIGH_IN, ActionKind.LOG_FOOD, ActionKind.WIND_DOWN, ActionKind.WAIST, ActionKind.STEPS),
            plan.map { it.kind },
        )
        assertTrue(plan.size in CoachPlan.MIN_ACTIONS..CoachPlan.MAX_ACTIONS)
        assertEquals(LocalTime.of(7, 15), plan.first().due)
        assertEquals(LocalTime.of(22, 30), plan.first { it.kind == ActionKind.WIND_DOWN }.due)
        assertEquals("Log breakfast", plan.first { it.kind == ActionKind.LOG_FOOD }.title)
    }

    @Test fun aTrainingDayPutsTheProgrammesSessionInThePlan() {
        val w = WorkoutFact("s1", "Full body A", 5, done = false)
        val plan = CoachPlan.build(facts().copy(workout = w))
        val row = plan.single { it.kind == ActionKind.WORKOUT }
        assertEquals("Full body A", row.title)
        assertEquals("5 exercises · your programme", row.detail)
        assertFalse(row.done)
        assertTrue(plan.size <= CoachPlan.MAX_ACTIONS)
        assertEquals("Start your workout", CoachPlan.buttonLabel(row))
        // Done today: ticked. A readiness swap explains itself.
        assertTrue(CoachPlan.build(facts().copy(workout = w.copy(done = true))).single { it.kind == ActionKind.WORKOUT }.done)
        assertEquals("Readiness looks low", CoachPlan.build(facts().copy(workout = w.copy(reason = "Readiness looks low"))).single { it.kind == ActionKind.WORKOUT }.detail)
        // A rest day: no row.
        assertTrue(CoachPlan.build(facts()).none { it.kind == ActionKind.WORKOUT })
    }

    @Test fun stepsFromThePhoneOrHealthConnectCountWithoutARing() {
        assertTrue(CoachPlan.build(facts(ring = false)).none { it.kind == ActionKind.STEPS })
        assertTrue(CoachPlan.build(facts(ring = false).copy(otherStepsSource = true)).any { it.kind == ActionKind.STEPS })
    }

    @Test fun noScaleNoWeighIn() {
        val plan = CoachPlan.build(facts(scale = false))
        assertFalse(plan.any { it.kind == ActionKind.WEIGH_IN })
    }

    @Test fun aSleepOnlyGoalIsFilledToThree() {
        val plan = CoachPlan.build(facts(kinds = setOf(GoalKind.SLEEP_BETTER), scale = false))
        assertEquals(3, plan.size)
        assertEquals(setOf(ActionKind.WIND_DOWN, ActionKind.STEPS, ActionKind.LOG_FOOD), plan.map { it.kind }.toSet())
    }

    @Test fun staleRingComesFirstAndIsThePrimary() {
        val f = facts(synced = at(0, 30), now = LocalTime.of(9, 0))
        val plan = CoachPlan.build(f)
        assertEquals(ActionKind.RING, plan.first().kind)
        assertEquals(ActionKind.RING, CoachPlan.primary(plan, f.now, f).kind)
        // Never synced counts as stale too; an unpaired ring never asks.
        assertTrue(facts(synced = null).ringStale)
        assertFalse(facts(synced = null, ring = false).ringStale)
    }

    @Test fun completesFromData() {
        val plan = CoachPlan.build(
            facts(weighed = true, meals = setOf(Meal.BREAKFAST, Meal.LUNCH, Meal.DINNER), waist = today, steps = 9000),
        )
        assertTrue(plan.first { it.kind == ActionKind.WEIGH_IN }.done)
        assertTrue(plan.first { it.kind == ActionKind.LOG_FOOD }.done)
        assertTrue(plan.first { it.kind == ActionKind.WAIST }.done)
        assertTrue(plan.first { it.kind == ActionKind.STEPS }.done)
        assertFalse(plan.first { it.kind == ActionKind.WIND_DOWN }.done)
    }

    @Test fun mealNudgeAsksForTheEarliestMissingMeal() {
        val f = facts(meals = setOf(Meal.BREAKFAST), now = LocalTime.of(12, 40))
        val food = CoachPlan.build(f).first { it.kind == ActionKind.LOG_FOOD }
        assertEquals(Meal.LUNCH, food.meal)
        assertEquals("1 of 3 meals · any log keeps the streak", food.detail)
        assertFalse(food.done)
    }

    @Test fun waistLeavesThePlanOnceDoneThisWeek() {
        assertFalse(CoachPlan.build(facts(waist = today.minusDays(3))).any { it.kind == ActionKind.WAIST })
        assertTrue(CoachPlan.build(facts(waist = today.minusDays(7))).any { it.kind == ActionKind.WAIST })
    }

    @Test fun primaryIsWhatIsDueNowThenAnyTimeThenNext() {
        val f = facts(now = LocalTime.of(7, 20))
        val plan = CoachPlan.build(f)
        assertEquals(ActionKind.WEIGH_IN, CoachPlan.primary(plan, f.now, f).kind)
        // Weighed: breakfast (08:00) is within the half hour at 07:40.
        val g = facts(now = LocalTime.of(7, 40), weighed = true)
        assertEquals(ActionKind.LOG_FOOD, CoachPlan.primary(CoachPlan.build(g), g.now, g).kind)
        // Mid-morning, nothing due: an any-time action (waist) before the next timed one.
        val h = facts(now = LocalTime.of(10, 0), weighed = true, meals = setOf(Meal.BREAKFAST))
        assertEquals(ActionKind.WAIST, CoachPlan.primary(CoachPlan.build(h), h.now, h).kind)
    }

    @Test fun allDoneOffersWater() {
        val plan = listOf(PlanAction(ActionKind.STEPS, "", "", true, null, 3))
        val p = CoachPlan.primary(plan, LocalTime.NOON)
        assertEquals(ActionKind.WATER, p.kind)
        assertEquals("Add a glass of water", CoachPlan.buttonLabel(p))
    }

    @Test fun streaksShowOnActions() {
        val days = (1L..4L).map { today.minusDays(it) }.toSet()
        val plan = CoachPlan.build(facts(done = mapOf(ActionKind.WEIGH_IN to days)))
        // Not weighed yet today: the run up to yesterday is still alive.
        assertEquals(4, plan.first { it.kind == ActionKind.WEIGH_IN }.streak)
    }

    @Test fun mealAroundTimeOfDay() {
        val wake = LocalTime.of(7, 0)
        assertEquals(Meal.BREAKFAST, Meal.around(LocalTime.of(8, 0), wake))
        assertEquals(Meal.LUNCH, Meal.around(LocalTime.of(13, 0), wake))
        assertEquals(Meal.SNACK, Meal.around(LocalTime.of(16, 0), wake))
        assertEquals(Meal.DINNER, Meal.around(LocalTime.of(19, 30), wake))
        assertEquals(Meal.SNACK, Meal.around(LocalTime.of(23, 0), wake))
    }

    @Test fun goalsToggleKeepsMaintainExclusiveAndNeverEmpty() {
        val g = CoachGoals(setOf(GoalKind.MAINTAIN))
        assertEquals(setOf(GoalKind.LOSE_FAT), g.toggle(GoalKind.LOSE_FAT).kinds)
        assertEquals(setOf(GoalKind.LOSE_FAT, GoalKind.BUILD_MUSCLE), g.toggle(GoalKind.LOSE_FAT).toggle(GoalKind.BUILD_MUSCLE).kinds)
        assertEquals(setOf(GoalKind.MAINTAIN), g.toggle(GoalKind.LOSE_FAT).toggle(GoalKind.MAINTAIN).kinds)
        assertEquals(g, g.toggle(GoalKind.MAINTAIN))
    }

    @Test fun defaultGoalsFollowTheScaleAndBedtime() {
        val d = CoachGoals.defaults(scalePaired = true, bedtime = LocalTime.of(23, 15), sleepGoalMin = 450)
        assertEquals(setOf(GoalKind.MAINTAIN, GoalKind.SLEEP_BETTER, GoalKind.MOVE_MORE), d.kinds)
        assertEquals(LocalTime.of(6, 45), d.wakeTime)
        assertNull(d.targetWeightKg)
        assertFalse(GoalKind.MAINTAIN in CoachGoals.defaults(false, LocalTime.of(22, 50), 480).kinds)
        assertEquals(LocalTime.of(7, 0), CoachGoals.defaults(false, LocalTime.of(22, 53), 480).wakeTime)
    }

    @Test fun goalKindsRoundTrip() {
        val k = setOf(GoalKind.MOVE_MORE, GoalKind.LOSE_FAT)
        assertEquals(k, CoachGoals.decodeKinds(CoachGoals.encodeKinds(k)))
        assertEquals("LOSE_FAT,MOVE_MORE", CoachGoals.encodeKinds(k))
        assertNull(CoachGoals.decodeKinds("NOPE"))
        assertNull(CoachGoals.decodeKinds(null))
    }

    @Test fun rewardsVaryButAreStable() {
        val a = Rewards.line(today, 1, 5)
        assertEquals(a, Rewards.line(today, 1, 5))
        val week = (0L..6L).map { Rewards.line(today.plusDays(it), 0, 5) }.toSet()
        assertTrue(week.size > 1)
        assertTrue(Rewards.line(today, 5, 5).isNotBlank())
        assertEquals("7 days of weigh-ins in a row", Rewards.milestoneLine(ActionKind.WEIGH_IN, 7))
        assertEquals("3 weeks of waist check-ins in a row", Rewards.milestoneLine(ActionKind.WAIST, 3))
    }

    @Test fun withoutARingTheWindDownIsTickedByHand() {
        val ringFree = CoachPlan.build(facts(ring = false)).first { it.kind == ActionKind.WIND_DOWN }
        assertTrue(ringFree.manual)
        assertEquals("Done: I'm winding down", CoachPlan.buttonLabel(ringFree))
        val ticked = CoachPlan.build(facts(ring = false, done = mapOf(ActionKind.WIND_DOWN to setOf(today)))).first { it.kind == ActionKind.WIND_DOWN }
        assertTrue(ticked.done)
        val withRing = CoachPlan.build(facts()).first { it.kind == ActionKind.WIND_DOWN }
        assertFalse(withRing.manual)
        assertEquals("Start winding down", CoachPlan.buttonLabel(withRing))
    }
}
