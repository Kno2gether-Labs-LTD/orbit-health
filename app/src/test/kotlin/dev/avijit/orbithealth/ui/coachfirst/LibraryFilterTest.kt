package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.ui.library.ExerciseLibrary
import dev.avijit.orbithealth.ui.library.LibraryFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFilterTest {
    private val all = TestCoach.pack.exercises

    @Test fun eachFilterNarrowsAndAllCombine() {
        assertEquals(all.size, ExerciseLibrary.filter(all, LibraryFilter(), Kit.NONE).size)
        val home = ExerciseLibrary.filter(all, LibraryFilter(where = Where.HOME), Kit.NONE)
        assertTrue(home.isNotEmpty() && home.all { "home" in it.locations })
        val bodyweight = ExerciseLibrary.filter(all, LibraryFilter(where = Where.HOME, myKit = true), Kit.NONE)
        assertTrue(bodyweight.isNotEmpty() && bodyweight.all { Kit.ALWAYS.containsAll(it.equipment) })
        assertTrue(bodyweight.size < home.size)
        val knees = ExerciseLibrary.filter(all, LibraryFilter(knee = true), Kit.NONE)
        assertTrue(knees.all { it.kneeFriendly } && knees.size < all.size)
        val legs = ExerciseLibrary.filter(all, LibraryFilter(muscle = "Legs"), Kit.NONE)
        assertTrue(legs.isNotEmpty() && legs.all { e -> e.muscles.any { it in ExerciseLibrary.MUSCLES.getValue("Legs") } })
        val low = ExerciseLibrary.filter(all, LibraryFilter(lowImpact = true), Kit.NONE)
        assertTrue(low.all { it.impact == Impact.LOW })
        val combined = ExerciseLibrary.filter(all, LibraryFilter(where = Where.HOME, myKit = true, knee = true, muscle = "Legs", lowImpact = true), Kit.NONE)
        assertTrue(combined.all { it in bodyweight && it in knees && it in legs && it in low })
    }

    @Test fun myKitUsesTheKitForThePlaceOrAnyPlace() {
        val dumbbell = all.first { it.equipment == setOf("dumbbell") && "gym" in it.locations }
        assertTrue(ExerciseLibrary.fitsKit(dumbbell, null, Kit(gym = setOf("dumbbell"))))
        assertTrue(!ExerciseLibrary.fitsKit(dumbbell, Where.GYM, Kit.NONE))
        assertTrue(!ExerciseLibrary.fitsKit(dumbbell, Where.HOME, Kit(gym = setOf("dumbbell"))))
    }

    @Test fun searchMatchesNameAndMuscles() {
        val squats = ExerciseLibrary.filter(all, LibraryFilter(query = "squat"), Kit.NONE)
        assertTrue(squats.isNotEmpty() && squats.all { it.name.lowercase().contains("squat") || it.muscles.any { m -> m.contains("squat") } || it.pattern.contains("squat") })
        assertTrue(ExerciseLibrary.filter(all, LibraryFilter(query = "zzzz"), Kit.NONE).isEmpty())
    }
}
