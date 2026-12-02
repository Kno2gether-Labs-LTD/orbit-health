package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.coachfirst.TestCoach
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The coaching setup is persisted (DataStore), and finishing onboarding v3 saves it and builds the first programme. */
class CoachSetupStoreTest {
    @Test fun aSavedSetupIsReadBackWithEveryField() = runBlocking {
        val file = Files.createTempDirectory("coach-setup").resolve("coach_setup.preferences_pb").toFile()
        val store = DataStoreCoachSetupStore(file) { CoachSetupDefaults.of(male = false) }
        assertFalse(store.saved.first())
        assertEquals(CoachSetupDefaults.of(male = false), store.setup.first())
        val mine = CoachSetup(
            kit = Kit(gym = setOf("barbell", "bench"), home = setOf("dumbbell")), limits = Limits(knees = true, back = false, wrists = true, noJumping = true),
            defaultWhere = Where.GYM, athlete = Gender.MALE, trainingDays = setOf(2, 4, 6), preferredTime = "evening",
            autoApplySmall = false, learnFromChats = false,
        )
        store.save(mine)
        assertTrue(store.saved.first())
        assertEquals(mine, store.setup.first())
    }

    @Test fun finishingSetupBuildsTheFirstProgrammeFromTheChosenSetup() = runBlocking {
        val platform = TestCoach.platform()
        platform.setupStore.save(platform.setupStore.setup.first().copy(defaultWhere = Where.GYM, trainingDays = setOf(2, 4)))
        val program = platform.finishSetup()
        assertNotNull(program)
        assertTrue(program!!.sessions.isNotEmpty())
        assertEquals(setOf(Where.GYM), program.sessions.map { it.where }.toSet())
        assertTrue(program.sessions.map { it.dayOfWeek }.containsAll(setOf(2, 4))) // the template may add its minimum days
        assertEquals(program, platform.training.activeProgram.first())
    }

    @Test fun finishingAgainRebuildsOnlyWhenTheSetupChanged() = runBlocking {
        val platform = TestCoach.platform()
        var built: String? = null
        val first = platform.finishSetup({ built }, { built = it })
        assertNotNull(first)
        assertEquals(platform.setupStore.setup.first().programKey(), built)
        // "Finish later" then resume with nothing changed: the programme stands.
        assertEquals(null, platform.finishSetup({ built }, { built = it }))
        // The athlete changed: rebuilt.
        platform.setupStore.save(platform.setupStore.setup.first().copy(athlete = if (platform.setupStore.setup.first().athlete == Gender.MALE) Gender.FEMALE else Gender.MALE))
        assertNotNull(platform.finishSetup({ built }, { built = it }))
    }
}
