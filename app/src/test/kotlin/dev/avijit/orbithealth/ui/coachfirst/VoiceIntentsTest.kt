package dev.avijit.orbithealth.ui.coachfirst

import dev.avijit.orbithealth.ui.coach.VoiceIntents
import dev.avijit.orbithealth.ui.coach.WorkoutIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceIntentsTest {
    @Test fun workoutPhrasesMapToLocalIntents() {
        mapOf(
            "next" to WorkoutIntent.NEXT, "Next set" to WorkoutIntent.NEXT, "done" to WorkoutIntent.NEXT, "I'm done" to WorkoutIntent.NEXT,
            "skip the rest" to WorkoutIntent.NEXT,
            "too hard" to WorkoutIntent.TOO_HARD, "That was too heavy!" to WorkoutIntent.TOO_HARD, "make it lighter" to WorkoutIntent.TOO_HARD,
            "too easy" to WorkoutIntent.TOO_EASY, "that was easy" to WorkoutIntent.TOO_EASY,
            "just right" to WorkoutIntent.JUST_RIGHT,
            "how many left" to WorkoutIntent.HOW_MANY_LEFT, "How many sets are left?" to WorkoutIntent.HOW_MANY_LEFT, "sets remaining" to WorkoutIntent.HOW_MANY_LEFT,
            "pause" to WorkoutIntent.PAUSE, "hold on" to WorkoutIntent.PAUSE, "pause the timer" to WorkoutIntent.PAUSE,
            "carry on" to WorkoutIntent.RESUME, "resume" to WorkoutIntent.RESUME,
        ).forEach { (said, want) -> assertEquals(said, want, VoiceIntents.parse(said)) }
    }

    @Test fun questionsForTheCoachAreNotIntents() {
        assertNull(VoiceIntents.parse(""))
        assertNull(VoiceIntents.parse("What should I eat tonight?"))
        assertNull(VoiceIntents.parse("How did I sleep"))
    }

    @Test fun setsLeftReadsNaturally() {
        assertEquals("That was the last one.", VoiceIntents.setsLeft(0))
        assertEquals("One set left.", VoiceIntents.setsLeft(1))
        assertEquals("4 sets left.", VoiceIntents.setsLeft(4))
    }
}
