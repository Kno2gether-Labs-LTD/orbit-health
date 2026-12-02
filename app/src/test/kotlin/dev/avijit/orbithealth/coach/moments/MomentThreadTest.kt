package dev.avijit.orbithealth.coach.moments

import dev.avijit.orbithealth.server.SecretBox
import dev.avijit.orbithealth.sync.MomentRequest as K
import dev.avijit.orbithealth.ui.ask.AskMessage
import dev.avijit.orbithealth.ui.coach.ChatRow
import dev.avijit.orbithealth.ui.coach.chatTimeline
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentThreadTest {
    private fun moment(id: String, at: Long, snoozed: Long? = null) =
        CoachMoment(id, K.EVENING_CHECK, null, at, "How are you?", emptyList(), key = id, day = "2026-11-23", snoozedUntil = snoozed)

    @Test fun theThreadMixesTurnsAndMomentsInTimeOrderAndHidesSnoozedOnes() {
        val turns = listOf(AskMessage.User(0, "old", 0), AskMessage.User(1, "hi", 200), AskMessage.Agent(2, "hello", null, null, 300))
        val rows = chatTimeline(turns, listOf(moment("a", 250), moment("b", 100), moment("z", 50, snoozed = 10_000)), nowMs = 1_000)
        assertEquals(listOf("m0", "cb", "m1", "ca", "m2"), rows.map { it.key })
        assertTrue(chatTimeline(turns, listOf(moment("z", 50, snoozed = 10_000)), nowMs = 20_000).any { it is ChatRow.Moment })
    }

    @Test fun chatNeedsComeFromTheSubjectNotTheAnswer() {
        assertEquals("nutrition", ChatScopes.needed("anything", K.MEAL_CHECK))
        assertEquals("training", ChatScopes.needed("anything", K.POST_WORKOUT))
        assertEquals("coach_memory", ChatScopes.needed("anything", "body"))
        assertEquals("nutrition", ChatScopes.needed("What should I eat for lunch?", null))
        assertEquals("training", ChatScopes.needed("Was my last workout too heavy?", null))
        assertNull(ChatScopes.needed("How did I sleep?", null))
        assertEquals("food", ChatScopes.topicOf(CoachMoment("g", K.GET_TO_KNOW, "food", 0, "", emptyList(), key = "k", day = "2026-11-23")))
        assertEquals(K.MEAL_CHECK, ChatScopes.topicOf(CoachMoment("g", K.MEAL_CHECK, null, 0, "", emptyList(), key = "k", day = "2026-11-23")))
    }

    @Test fun theServerSeesOnlyFactsItsScopesAllowAndNeverIds() {
        val facts = mapOf(
            MomentFacts.SESSION to "Lower body", MomentFacts.SESSION_ID to "lower", MomentFacts.PLACE_ID to "gym",
            MomentFacts.PLACE_KIND to "GYM", MomentFacts.MEAL to "lunch", MomentFacts.PROOF to "true", MomentFacts.SESSION_UID to "abc",
        )
        assertEquals(mapOf(MomentFacts.MEAL to "lunch"), MomentFacts.forServer(facts, emptySet()))
        val all = MomentFacts.forServer(facts, setOf("training", "nutrition"))
        assertEquals(setOf(MomentFacts.SESSION, MomentFacts.PLACE_KIND, MomentFacts.MEAL, MomentFacts.PROOF), all.keys)
    }

    /** A reversible box (the real one is AndroidKeyStore AES-GCM). */
    private class XorBox : SecretBox {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun theThreadSurvivesARestartSealedOnDisk() {
        val dir = Files.createTempDirectory("thread").toFile()
        val file = File(dir, "coach_thread.bin")
        val scope = TestScope(StandardTestDispatcher())
        val store = CoachThreadStore(file, XorBox(), scope)
        store.update { it.copy(moments = listOf(moment("a", 1)), chatPairing = "d1", chat = listOf(StoredTurn(0, true, "secret words", at = 5))) }
        // The write runs on Dispatchers.IO from the scope; wait for the file.
        scope.advanceUntilIdle()
        runBlocking { repeat(50) { if (!file.exists()) kotlinx.coroutines.delay(20) } }
        assertTrue(file.exists())
        assertFalse("sealed, not plain JSON", String(file.readBytes()).contains("secret words"))
        val again = CoachThreadStore(file, XorBox(), scope).current()
        assertEquals("a", again.moments.single().id)
        assertEquals("secret words", again.chat.single().text)
        dir.deleteRecursively()
    }

    @Test fun typedTextRepliesOnlyToTheNewestRowAndCanBeCancelled() {
        val today = java.time.LocalDate.of(2026, 11, 23)
        val g = CoachMoment("g", K.GET_TO_KNOW, "food", 100, "What do you like to eat?", emptyList(), key = "g", day = today.toString())
        val asked = chatTimeline(listOf(AskMessage.User(0, "hi", 50)), listOf(g), 1_000)
        assertEquals("g", dev.avijit.orbithealth.ui.coach.replyTarget(asked, today, null)?.id)
        // The user asked something else after it: typing is a new question, not the food answer.
        val after = chatTimeline(listOf(AskMessage.User(0, "hi", 50), AskMessage.User(1, "How did I sleep?", 200)), listOf(g), 1_000)
        assertNull(dev.avijit.orbithealth.ui.coach.replyTarget(after, today, null))
        assertNull("cancelled", dev.avijit.orbithealth.ui.coach.replyTarget(asked, today, "g"))
        assertNull("expired after 2 days", dev.avijit.orbithealth.ui.coach.replyTarget(asked, today.plusDays(2), null))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun anUnreadableThreadKeepsTheCheckInsSettings() {
        val dir = Files.createTempDirectory("thread").toFile()
        val file = File(dir, "coach_thread.bin")
        val scope = TestScope(StandardTestDispatcher())
        val prefs = MomentPrefs(off = setOf(K.MEAL_CHECK), less = mapOf(K.EVENING_CHECK to 1), quietStart = "22:00", quietEnd = "08:00")
        CoachThreadStore(file, XorBox(), scope).update { it.copy(prefs = prefs, moments = listOf(moment("a", 1))) }
        scope.advanceUntilIdle()
        runBlocking { repeat(50) { if (!File(dir, "coach_thread.bin.prefs").exists()) kotlinx.coroutines.delay(20) } }
        // The key is gone (a box that can't open it): the thread is lost, the settings are not.
        val broken = object : SecretBox {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray): ByteArray = throw javax.crypto.AEADBadTagException()
        }
        val again = CoachThreadStore(file, broken, scope).current()
        assertTrue(again.moments.isEmpty())
        assertEquals(prefs, again.prefs)
        assertTrue("the unreadable copy is kept aside", File(dir, "coach_thread.bin.unreadable").exists())
        dir.deleteRecursively()
    }

    @Test fun theWeeklyReviewSaysTheStreakAndMorningGreetingsOnlyBeforeNoon() {
        val week = DueMoment(K.WEEKLY_REVIEW, key = "w", facts = mapOf(MomentFacts.SESSIONS to "3", MomentFacts.MEALS_LOGGED to "12", MomentFacts.STREAK to "5"))
        assertEquals("Your week: 3 sessions, 12 meals logged, a 5-day streak.", MomentCopy.text(week, dev.avijit.orbithealth.coach.engine.CoachMode.PARTNER))
        for (key in (0..20).map { "MORNING_PLAN:2026-11-2$it" }) {
            val d = DueMoment(K.MORNING_PLAN, key = key, facts = mapOf(MomentFacts.SESSION to "Lower body"))
            assertFalse(MomentCopy.text(d, dev.avijit.orbithealth.coach.engine.CoachMode.GUIDE, java.time.LocalTime.of(17, 0)).startsWith("Morning"))
        }
    }
}
