package dev.avijit.orbithealth.coach.engine

import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProposalsTest {
    private val monday = LocalDate.of(2026, 11, 23)
    private val catalog = Fixtures.catalog
    private val kit = Kit.NONE
    private val limits = Limits(knees = true)
    private val program = Program(
        "p", "t", "Test", monday, 4,
        listOf(
            SessionPlan("s1", "A", 1, Where.HOME, listOf(PlannedExercise("bodyweight_squat", 3, "10-12", 60, null), PlannedExercise("plank", 2, "30s", 30, null))),
            SessionPlan("s2", "B", 4, Where.HOME, listOf(PlannedExercise("glute_bridge", 3, "12", 60, null))),
        ),
        3,
    )

    private val today = monday.minusDays(2)
    private fun check(p: Proposal, prog: Program? = program) = validate(p, catalog, kit, limits, prog, today)

    @Test fun everyKindRoundTripsWithItsKind() {
        val all: List<Proposal> = listOf(
            SwapSession("1", "Swap Monday and Tuesday", monday, monday.plusDays(1)),
            ReplaceExercise("2", "Lunges instead of squats", "s1", "bodyweight_squat", "reverse_lunge"),
            ChangeLoad("3", "Heavier bridges", "glute_bridge", 10.0),
            AddRestDay("4", "Rest on Thursday", monday.plusDays(3)),
            ReplaceProgram("5", "A new programme", program),
            MoveMeal("6", "Oats for breakfast", monday, "breakfast", "overnight_oats"),
            RememberFact("7", "Remember: knee surgery in 2024", "Had knee surgery in 2024"),
        )
        for (p in all) {
            val text = EngineJson.encodeToString(Proposal.serializer(), p)
            assertEquals(p, EngineJson.decodeFromString(Proposal.serializer(), text))
            assertTrue(text, text.contains("\"kind\":"))
        }
        assertTrue(EngineJson.encodeToString(Proposal.serializer(), all[0]).contains("\"kind\":\"swap_session\""))
    }

    @Test fun bigIsDecidedOnThePhoneNotByTheSender() {
        val wire = """{"kind":"replace_program","id":"5","summary":"x","big":false,"program":${EngineJson.encodeToString(Program.serializer(), program)}}"""
        val decoded = EngineJson.decodeFromString(Proposal.serializer(), wire)
        assertTrue("a server saying small is ignored", isBig(decoded, program))
        assertTrue(isBig(ReplaceExercise("2", "x", "s1", "bodyweight_squat", "reverse_lunge"), program))
        assertTrue(isBig(SwapSession("1", "x", monday, monday.plusDays(1)), program))
        assertTrue(isBig(RememberFact("7", "x", "fact"), program))
        assertFalse(isBig(AddRestDay("4", "x", monday), program))
        assertFalse(isBig(MoveMeal("6", "x", monday, "lunch", "chicken_salad"), program))
        assertFalse(EngineJson.encodeToString(Proposal.serializer(), AddRestDay("4", "x", monday)).contains("big"))
    }

    @Test fun changeLoadSizeRules() {
        val loaded = apply(program, ChangeLoad("0", "x", "glute_bridge", 40.0)).copy(version = 3)
        // Server marks +50 kg as small: still big.
        val wire = """{"kind":"change_load","id":"3","summary":"x","big":false,"exerciseId":"glute_bridge","loadKg":90.0}"""
        assertTrue(isBig(EngineJson.decodeFromString(Proposal.serializer(), wire), loaded))
        assertFalse("+2.5 kg on 40", isBig(ChangeLoad("3", "x", "glute_bridge", 42.5), loaded))
        assertTrue("+10% is more than 5 kg here", isBig(ChangeLoad("3", "x", "glute_bridge", 46.0), loaded))
        assertTrue("-6 kg", isBig(ChangeLoad("3", "x", "glute_bridge", 34.0), loaded))
        val light = apply(program, ChangeLoad("0", "x", "glute_bridge", 10.0))
        assertTrue("+1.5 kg on 10 kg is over 10%", isBig(ChangeLoad("3", "x", "glute_bridge", 11.5), light))
        assertTrue("no planned load yet", isBig(ChangeLoad("3", "x", "glute_bridge", 10.0), program))
        assertTrue("no programme", isBig(ChangeLoad("3", "x", "glute_bridge", 10.0), null))
        val deloadDay = monday.plusWeeks(3)
        assertTrue("raising in a deload week", isBig(ChangeLoad("3", "x", "glute_bridge", 41.0), loaded, deloadDay))
        assertFalse("lowering in a deload week", isBig(ChangeLoad("3", "x", "glute_bridge", 38.0), loaded, deloadDay))
        assertFalse("raising in a normal week", isBig(ChangeLoad("3", "x", "glute_bridge", 41.0), loaded, monday))
    }

    @Test fun changeLoadJudgesEveryInstance() {
        fun bridgeAt(vararg loads: Double?) = program.copy(sessions = loads.mapIndexed { i, kg ->
            SessionPlan("s${i + 1}", "S$i", i + 1, Where.HOME, listOf(PlannedExercise("glute_bridge", 3, "12", 60, kg)))
        })
        assertTrue("the 20 kg item jumps", isBig(ChangeLoad("3", "x", "glute_bridge", 62.0), bridgeAt(20.0, 60.0)))
        assertFalse(isBig(ChangeLoad("3", "x", "glute_bridge", 62.0), bridgeAt(60.0, 61.0)))
        assertTrue("one instance has no load", isBig(ChangeLoad("3", "x", "glute_bridge", 62.0), bridgeAt(60.0, null)))
    }

    @Test fun cleanTextIsAnAllowlistOverCodePoints() {
        assertNull("ZWJ", cleanText("a\u200Db"))
        assertNull("tag character", cleanText("hi" + String(Character.toChars(0xE0041))))
        assertNull("hangul filler", cleanText("hi\u3164"))
        assertNull("braille blank", cleanText("hi\u2800"))
        assertNull("U+115F", cleanText("\u115Fhi"))
        assertNull("stray variation selector", cleanText("a\uFE0F"))
        assertNull("unpaired surrogate", cleanText("hi\uD83D"))
        assertNull("bell", cleanText("hi\u0007"))
        assertEquals("Crème brûlée, naïve café", cleanText("Crème brûlée, naïve café"))
        val emoji = String(Character.toChars(0x1F4AA))
        assertEquals(Character.OTHER_SYMBOL.toInt(), Character.getType(emoji.codePointAt(0)))
        assertEquals("Strong $emoji", cleanText("Strong $emoji"))
        assertEquals("a b\nc", cleanText("  a \u00A0  b  \n\n  c \t"))
        assertEquals("x\ny", cleanText("x\r\ny"))
    }

    @Test fun freeTextIsNormalisedAndHiddenFormattingRejected() {
        val ok = check(RememberFact("7", "  Remembered  ", "  Prefers   mornings  ")) as ValidationResult.Valid
        val fact = ok.proposal as RememberFact
        assertEquals("Prefers mornings", fact.text)
        assertEquals("Remembered", fact.summary)
        assertFalse("bidi override", check(RememberFact("7", "x", "Allergic to \u202Enuts")).ok)
        assertFalse("zero-width joiner", check(RememberFact("7", "x", "a\u200Db")).ok)
        assertFalse("bidi in a summary", check(AddRestDay("4", "Rest \u202E", monday)).ok)
        assertEquals("multi\nline", (((check(RememberFact("7", "x", "multi\nline")) as ValidationResult.Valid).proposal) as RememberFact).text)
        val good = buildProgram(Fixtures.starter.programs.first(), CoachProfile(null, CoachGoals(setOf(GoalKind.LOSE_FAT))), kit, limits, catalog, monday, 1)
        val spaced = good.copy(name = "  New plan ", sessions = good.sessions.map { it.copy(name = " ${it.name} ") })
        val v = check(ReplaceProgram("5", "x", spaced), null) as ValidationResult.Valid
        val np = (v.proposal as ReplaceProgram).program
        assertEquals("New plan", np.name)
        assertEquals(good.sessions.map { it.name }, np.sessions.map { it.name })
        assertFalse(check(ReplaceProgram("5", "x", good.copy(name = "Plan\u202E")), null).ok)
        assertFalse(check(ReplaceProgram("5", "x", good.copy(sessions = listOf(good.sessions[0].copy(name = "")))), null).ok)
    }

    /** Review Focus 2: unknown ids, exercises the kit or limits can't do, and absurd loads or reps are rejected. */
    @Test fun rejectsUnknownIneligibleAndAbsurd() {
        assertTrue(check(ReplaceExercise("1", "x", "s1", "bodyweight_squat", "reverse_lunge")).ok)
        assertFalse("unknown id", check(ReplaceExercise("1", "x", "s1", "bodyweight_squat", "teleport_squat")).ok)
        assertFalse("needs a barbell", check(ReplaceExercise("1", "x", "s1", "bodyweight_squat", "back_squat")).ok)
        assertFalse("not knee friendly", check(ReplaceExercise("1", "x", "s1", "bodyweight_squat", "forward_lunge")).ok)
        assertFalse("not in that session", check(ReplaceExercise("1", "x", "s1", "glute_bridge", "reverse_lunge")).ok)
        assertFalse("no such session", check(ReplaceExercise("1", "x", "s9", "bodyweight_squat", "reverse_lunge")).ok)
        assertTrue(check(ChangeLoad("3", "x", "glute_bridge", 0.0)).ok)
        assertTrue(check(ChangeLoad("3", "x", "glute_bridge", 300.0)).ok)
        assertFalse("500 kg", check(ChangeLoad("3", "x", "glute_bridge", 500.0)).ok)
        assertFalse("negative", check(ChangeLoad("3", "x", "glute_bridge", -5.0)).ok)
        assertFalse("NaN", check(ChangeLoad("3", "x", "glute_bridge", Double.NaN)).ok)
        assertFalse("not in the programme", check(ChangeLoad("3", "x", "push_up", 10.0)).ok)

        val good = buildProgram(Fixtures.starter.programs.first(), CoachProfile(null, CoachGoals(setOf(GoalKind.LOSE_FAT))), kit, limits, catalog, monday, 1)
        assertTrue(check(ReplaceProgram("5", "x", good), null).ok)
        fun withItem(i: PlannedExercise) = ReplaceProgram("5", "x", good.copy(sessions = listOf(good.sessions[0].copy(items = listOf(i)))))
        val base = PlannedExercise("bodyweight_squat", 3, "8-12", 60, null)
        assertTrue(check(withItem(base), null).ok)
        assertFalse("unknown id", check(withItem(base.copy(exerciseId = "nope")), null).ok)
        assertFalse("ineligible", check(withItem(base.copy(exerciseId = "back_squat")), null).ok)
        assertFalse("500 kg", check(withItem(base.copy(loadKg = 500.0)), null).ok)
        assertFalse("0 reps", check(withItem(base.copy(reps = "0")), null).ok)
        assertFalse("60 reps", check(withItem(base.copy(reps = "40-60")), null).ok)
        assertFalse("reversed range", check(withItem(base.copy(reps = "12-8")), null).ok)
        assertFalse("junk reps", check(withItem(base.copy(reps = "lots")), null).ok)
        assertFalse("0 sets", check(withItem(base.copy(sets = 0)), null).ok)
        assertFalse("20 sets", check(withItem(base.copy(sets = 20)), null).ok)
        assertTrue("a hold", check(withItem(base.copy(exerciseId = "plank", reps = "45s")), null).ok)
        assertFalse("a 2-hour hold", check(withItem(base.copy(exerciseId = "plank", reps = "7200s")), null).ok)
        assertFalse("no sessions", check(ReplaceProgram("5", "x", good.copy(sessions = emptyList())), null).ok)
        assertFalse("bad day", check(ReplaceProgram("5", "x", good.copy(sessions = listOf(good.sessions[0].copy(dayOfWeek = 8)))), null).ok)
        assertFalse("bad weeks", check(ReplaceProgram("5", "x", good.copy(weeks = 0)), null).ok)
        val dup = good.copy(sessions = listOf(good.sessions[0], good.sessions[0].copy(dayOfWeek = 5)))
        assertFalse("duplicate session ids", check(ReplaceProgram("5", "x", dup), null).ok)
        val invalid = check(withItem(base.copy(exerciseId = "nope", loadKg = 500.0)), null) as ValidationResult.Invalid
        assertEquals(2, invalid.problems.size)
    }

    @Test fun validatesDatesMealsAndFacts() {
        assertTrue(check(SwapSession("1", "x", monday, monday.plusDays(1))).ok)
        assertFalse("same day", check(SwapSession("1", "x", monday, monday)).ok)
        assertFalse("outside the programme", check(AddRestDay("4", "x", monday.plusWeeks(9))).ok)
        assertTrue(check(AddRestDay("4", "x", monday)).ok)
        assertTrue(check(MoveMeal("6", "x", monday, "lunch", "chicken_salad")).ok)
        assertFalse(check(MoveMeal("6", "x", monday, "brunch", "chicken_salad")).ok)
        assertFalse(check(MoveMeal("6", "x", monday, "lunch", " ")).ok)
        assertTrue(check(RememberFact("7", "x", "Prefers morning sessions")).ok)
        assertFalse(check(RememberFact("7", "x", "  ")).ok)
        assertFalse(check(RememberFact("7", "x", "a".repeat(501))).ok)
        assertFalse("blank summary", check(AddRestDay("4", " ", monday)).ok)
    }

    @Test fun applySwapsSessionsAndBumpsTheVersion() {
        val tue = monday.plusDays(1)
        val p = apply(program, SwapSession("1", "x", monday, tue))
        assertEquals(4, p.version)
        assertEquals(null, p.sessionOn(monday))
        assertEquals("s1", p.sessionOn(tue)!!.id)
        assertEquals("next week unchanged", "s1", p.sessionOn(monday.plusWeeks(1))!!.id)
        val back = apply(p, SwapSession("1b", "x", monday, tue))
        assertEquals("s1", back.sessionOn(monday)!!.id)
        assertEquals(null, back.sessionOn(tue))
    }

    @Test fun applyRestReplaceLoadAndProgramme() {
        val thu = monday.plusDays(3)
        assertEquals(null, apply(program, AddRestDay("4", "x", thu)).sessionOn(thu))
        val r = apply(program, ReplaceExercise("2", "x", "s1", "bodyweight_squat", "reverse_lunge"))
        assertEquals(listOf("reverse_lunge", "plank"), r.session("s1")!!.items.map { it.exerciseId })
        val loaded = apply(program, ChangeLoad("0", "x", "bodyweight_squat", 100.0))
        val swapped = apply(loaded, ReplaceExercise("2", "x", "s1", "bodyweight_squat", "reverse_lunge")).session("s1")!!.items[0]
        assertEquals("the old load does not carry over", null, swapped.loadKg)
        assertEquals(3, r.session("s1")!!.items[0].sets)
        assertEquals(12.5, apply(program, ChangeLoad("3", "x", "glute_bridge", 12.5)).session("s2")!!.items[0].loadKg!!, 0.0)
        val other = program.copy(id = "q", name = "New", version = 1)
        val replaced = apply(program, ReplaceProgram("5", "x", other))
        assertEquals("q", replaced.id)
        assertEquals("the version keeps rising", 4, replaced.version)
        assertSame(program, apply(program, MoveMeal("6", "x", monday, "lunch", "chicken_salad")))
        assertSame(program, apply(program, RememberFact("7", "x", "fact")))
    }

    @Test fun undoOnlyWhileNothingChangedSince() {
        val after = apply(program, ChangeLoad("3", "x", "glute_bridge", 20.0))
        val undone = undo(program, after.version, after) as UndoResult.Undone
        assertEquals(program.sessions, undone.program.sessions)
        assertEquals(program.overrides, undone.program.overrides)
        assertEquals(5, undone.program.version)
        val later = apply(after, AddRestDay("4", "x", monday))
        assertTrue(undo(program, after.version, later) is UndoResult.Refused)
    }

    @Test fun newProgrammesAreCheckedForDatesDaysOverridesAndIds() {
        val good = buildProgram(Fixtures.starter.programs.first(), CoachProfile(null, CoachGoals(setOf(GoalKind.LOSE_FAT))), kit, limits, catalog, monday, 1)
        fun ok(p: Program) = check(ReplaceProgram("5", "x", p), null).ok
        assertTrue(ID_PATTERN.matches(good.id))
        assertTrue(ok(good))
        assertTrue(ok(good.copy(startDate = today.minusDays(14))))
        assertFalse("too old", ok(good.copy(startDate = today.minusDays(15))))
        assertTrue(ok(good.copy(startDate = today.plusDays(30))))
        assertFalse("too far ahead", ok(good.copy(startDate = today.plusDays(31))))
        assertFalse("two sessions on a Monday", ok(good.copy(sessions = good.sessions.map { it.copy(dayOfWeek = 1) })))
        assertTrue(ok(good.copy(overrides = listOf(DateOverride(monday, null), DateOverride(monday.plusDays(1), "s1")))))
        assertFalse("override outside", ok(good.copy(overrides = listOf(DateOverride(monday.plusWeeks(20), null)))))
        assertFalse("override to an unknown session", ok(good.copy(overrides = listOf(DateOverride(monday, "s9")))))
        assertFalse("two overrides one date", ok(good.copy(overrides = listOf(DateOverride(monday, null), DateOverride(monday, "s1")))))
        assertFalse("programme id", ok(good.copy(id = "Prog-1")))
        assertFalse("template id", ok(good.copy(templateId = "../x")))
        assertFalse("session id", ok(good.copy(sessions = listOf(good.sessions[0].copy(id = "s 1")))))
        assertFalse("long id", ok(good.copy(id = "a".repeat(65))))
    }

    @Test fun unreadableProposalsAreInvalidNotExceptions() {
        val bad = """{"kind":"add_rest_day","id":"4","summary":"x","date":"2026-13-45"}"""
        assertEquals(null, decodeProposal(bad))
        assertFalse(parseAndValidate(bad, catalog, kit, limits, program, today).ok)
        assertFalse(parseAndValidate("{", catalog, kit, limits, program, today).ok)
        assertFalse(parseAndValidate("""{"kind":"launch_rocket","id":"1","summary":"x"}""", catalog, kit, limits, program, today).ok)
        val badProgram = EngineJson.encodeToString(Proposal.serializer(), ReplaceProgram("5", "x", program)).replace("2026-11-23", "not-a-date")
        assertFalse(parseAndValidate(badProgram, catalog, kit, limits, null, today).ok)
        assertTrue(parseAndValidate("""{"kind":"add_rest_day","id":"4","summary":"x","date":"2026-11-24"}""", catalog, kit, limits, program, today).ok)
    }

    @Test fun emojiSequencesAreAllowedButStrayJoinersAreNot() {
        val heart = "\u2764\uFE0F"
        assertEquals("Nice $heart", cleanText("Nice $heart"))
        val family = listOf(0x1F468, 0x200D, 0x1F469, 0x200D, 0x1F467).joinToString("") { String(Character.toChars(it)) }
        assertEquals(family, cleanText(family))
        val heartOnFire = listOf(0x2764, 0xFE0F, 0x200D, 0x1F525).joinToString("") { String(Character.toChars(it)) }
        assertEquals(heartOnFire, cleanText(heartOnFire))
        val thumbsTone = listOf(0x1F44D, 0x1F3FD).joinToString("") { String(Character.toChars(it)) }
        assertEquals(thumbsTone, cleanText(thumbsTone))
        assertNull("ZWJ between letters", cleanText("a\u200Db"))
        assertNull("trailing ZWJ", cleanText(String(Character.toChars(0x1F468)) + "\u200D"))
        assertNull("ZWJ before a letter", cleanText(String(Character.toChars(0x1F468)) + "\u200Da"))
        assertNull("leading selector", cleanText("\uFE0Fhi"))
        assertNull("bidi override", cleanText("\u202Ehi"))
        assertNull("tag character after an emoji", cleanText(String(Character.toChars(0x1F3F4)) + String(Character.toChars(0xE0067))))
    }

    @Test fun aTreadmillSessionIsAlwaysBigChecksTheCatalogueAndLeavesTheProgramme() {
        val walk = AddTreadmillSession("8", "A brisk treadmill walk on Wednesday?", monday.plusDays(2), "brisk_intervals_25")
        val text = EngineJson.encodeToString(Proposal.serializer(), walk)
        assertTrue(text, text.contains("\"kind\":\"add_treadmill_session\""))
        assertEquals(walk, decodeProposal(text))
        assertTrue("always needs a tap", isBig(walk, program))
        val cardio = setOf("brisk_intervals_25", "steady_walk_20")
        assertTrue(validate(walk, catalog, kit, limits, program, today, cardio = cardio).ok)
        assertTrue("no catalogue: only the id's shape", check(walk).ok)
        assertFalse("not in the pack", validate(walk.copy(programmeId = "sprint_10"), catalog, kit, limits, program, today, cardio = cardio).ok)
        assertFalse(check(walk.copy(programmeId = "Bad Id!")).ok)
        assertFalse("too far ahead", check(walk.copy(date = today.plusDays(TREADMILL_DAYS_AHEAD + 1))).ok)
        assertFalse("in the past", check(walk.copy(date = today.minusDays(3))).ok)
        assertFalse(check(walk.copy(summary = " ")).ok)
        assertSame("the programme is not changed", program, apply(program, walk))
    }
}
