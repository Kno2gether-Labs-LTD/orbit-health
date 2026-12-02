package dev.avijit.orbithealth.cycle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NHS_MENTAL_HEALTH =
    "https://www.nhs.uk/nhs-services/mental-health-services/where-to-get-urgent-help-for-mental-health/"

private const val NHS_DOMESTIC_ABUSE = "https://www.nhs.uk/live-well/getting-help-for-domestic-violence/"

class GuidanceTest {
    private val items = Guidance.preparing + Guidance.pregnancy + Guidance.afterNotes + Guidance.support
    private val groups = Guidance.urgent + Guidance.afterUrgent
    private val allText = items.flatMap { listOf(it.title, it.body) } + groups.flatMap { it.signs + it.contact + listOfNotNull(it.note) } +
        Guidance.exercise + Guidance.FOOD_SAFETY + Guidance.UK_ONLY + Guidance.NHS_ADVICE

    private val unsafeSign = "Someone's life is at risk, or you don't feel you can keep yourself or someone else safe"
    private val mentalHealth = listOf(
        "Call 999 or go to A&E. Don't drive yourself" to listOf(unsafeSign),
        "Get an urgent same-day GP appointment, or call 111 and choose the mental health option. You can also call " +
            "Samaritans on 116 123, day or night" to listOf(
            "Thoughts of suicide, or of harming yourself or someone else",
            "Seeing or hearing things that aren't there",
            "Feeling very confused",
            "Unusually high or rapidly changing moods",
        ),
    )

    /** In both lists, in a group of their own straight after the main 999 group. */
    private val anyone999 = listOf(
        "A fit (seizure), or someone who won't wake up",
        "Signs of a stroke (a drooping face, a weak or numb arm, or slurred or confused speech, even if they've stopped)",
        "Signs of a severe allergic reaction (a swollen mouth, lips, tongue or throat, or difficulty breathing or swallowing)",
        "Lips or skin turning blue, grey or very pale",
        "Anything else that seems life-threatening",
    )

    private val hurtOrFrightened = listOf(
        "Call 999. If you can't speak, listen to the operator. Cough or tap the handset if you can. On a mobile, press 55 " +
            "when asked. This doesn't let the police track your location." to
            listOf("Someone hurting or frightening you, if you're in immediate danger"),
        "Free advice, even if it's not an emergency: England 0808 2000 247 (24 hours), Scotland 0800 027 1234, Wales " +
            "0808 80 10 800 (24 hours), Northern Ireland 0808 802 1414; Men's Advice Line 0808 801 0327; rape and sexual " +
            "abuse support in England and Wales 0808 500 2222 (24 hours). You can also tell your GP or midwife." to
            listOf("Someone hurting or frightening you"),
    )
    private val helplines = listOf("08082000247", "08000271234", "08088010800", "08088021414", "08088010327", "08085002222")

    /** The spec's signs, under the contact it gives. Exact text, so a dropped or softened word fails. */
    @Test fun `urgent signs are under the right contact`() {
        assertEquals(
            listOf(
                "Call 999" to listOf(
                    "Severe tummy pain that stops you doing everyday things, or focusing on TV or reading",
                    "Bleeding with shoulder pain, or with feeling sick, faint or dizzy, or passing out",
                    "Heavy bleeding that soaks a pad soon after putting it on",
                    "Sudden intense tummy pain with feeling very dizzy or fainting, feeling sick or looking very pale",
                    "The baby is coming now with a strong urge to push",
                ),
                "Call 999" to anyone999,
                *mentalHealth.toTypedArray(),
                *hurtOrFrightened.toTypedArray(),
                "Call your maternity unit now, day or night (111 if you can't reach them)" to listOf(
                    "Any bleeding (under 20 weeks, an early pregnancy unit can also help)",
                    "Your baby's movements are less than usual, have stopped or have changed (don't wait until tomorrow)",
                    "A severe headache",
                    "Blurred vision or flashing lights",
                    "Pain below the ribs",
                    "Sudden swelling of the face, hands or feet",
                    "Vomiting with feeling very unwell",
                    "Your waters breaking",
                    "Before 37 weeks: contractions or tightenings",
                    "Before 37 weeks: period-type pains",
                    "Before 37 weeks: unusual backache",
                ),
                "Early pregnancy (or a missed period and possibly pregnant, even without a positive test): call your GP " +
                    "or 111. Call 999 for anything in the 999 list" to listOf(
                    "Low tummy pain on one side",
                    "Bleeding or brown discharge",
                    "Pain in the tip of your shoulder",
                    "Discomfort when you pee or poo",
                ),
                "Tell your midwife" to listOf("No movement felt by 24 weeks"),
            ),
            Guidance.urgent.map { it.contact to it.signs },
        )
    }

    @Test fun `after pregnancy signs are under the right contact`() {
        assertEquals(
            listOf(
                "Call 999. Don't drive yourself" to listOf(
                    "Heavy bleeding that soaks a pad soon after putting it on, or sudden very heavy blood loss",
                    "Bleeding with severe tummy pain, shoulder pain, feeling sick, faint or dizzy, or passing out",
                    "Chest pain or difficulty breathing",
                ),
                "Call 999. Don't drive yourself" to anyone999,
                *mentalHealth.toTypedArray(),
                *hurtOrFrightened.toTypedArray(),
                "Call your midwife, maternity unit or GP straight away (111 if you can't reach them)" to listOf(
                    "A high temperature or flu-like feelings",
                    "Unusual or smelly discharge, or leaking fluid",
                    "A sore, tender tummy",
                    "Pain, swelling or redness in one leg",
                    "A severe headache, changes in your vision or vomiting",
                    "Large clots",
                    "A wound that's more red, painful or swollen, or leaking",
                    "Bleeding or pain that isn't getting better after a few days",
                    "Still feeling pregnant after about a week",
                    "Anything that worries you",
                ),
            ),
            Guidance.afterUrgent.map { it.contact to it.signs },
        )
    }

    @Test fun `mental health groups are the same in both lists and never mention a baby`() {
        val inUrgent = Guidance.urgent.subList(2, 4)
        val inAfter = Guidance.afterUrgent.subList(2, 4)
        assertEquals(inUrgent.map { it.copy(url = null) }, inAfter)
        val note = "The person may not realise they're ill, so if you're worried about someone, call for them."
        for (group in inUrgent) {
            assertEquals(NHS_MENTAL_HEALTH, group.url)
            assertEquals(note, group.note)
        }
        for (group in Guidance.urgent + Guidance.afterUrgent - inUrgent.toSet() - inAfter.toSet()) {
            if (group.contact !in hurtOrFrightened.map { it.first }) assertNull(group.note)
        }
        val text = inUrgent.flatMap { it.signs + it.contact + it.note!! }.joinToString()
        assertFalse(Regex("bab(y|ies)|pregnan|birth", RegexOption.IGNORE_CASE).containsMatchIn(text))
        assertFalse(Guidance.support.any { "Samaritans" in it.title + it.body })
    }

    @Test fun `hurt or frightened groups are the same in both lists and never say who`() {
        val inUrgent = Guidance.urgent.subList(4, 6)
        val inAfter = Guidance.afterUrgent.subList(4, 6)
        assertEquals(inUrgent.map { it.copy(url = null) }, inAfter)
        for (group in inUrgent) {
            assertEquals(NHS_DOMESTIC_ABUSE, group.url)
            assertEquals("If someone might check your phone, use another one if you can. Calls can show in your call history.", group.note)
        }
        val text = inUrgent.flatMap { it.signs + it.contact + it.note!! }.joinToString()
        val who = Regex("partner|husband|\\bwife|boyfriend|girlfriend|family|relative|parent|\\b(he|she|him|her|his)\\b|bab(y|ies)|pregnan", RegexOption.IGNORE_CASE)
        assertFalse(text, who.containsMatchIn(text))
    }

    @Test fun `dial numbers match each contact`() {
        val both = listOf(listOf("999"), listOf("999"), listOf("999"), listOf("111", "116123"), listOf("999"), helplines, listOf("111"))
        assertEquals(both + listOf(listOf("111", "999"), emptyList()), Guidance.urgent.map { it.dial })
        assertEquals(both, Guidance.afterUrgent.map { it.dial })
        val number = Regex("0[\\d ]{9,}\\d|116 123|999|111")
        for (group in groups) {
            // Every number in the text, in the same order. The 55 to press during a call is never one.
            assertEquals(group.contact, number.findAll(group.contact).map { it.value.replace(" ", "") }.distinct().toList(), group.dial)
            assertFalse("55" in group.dial)
        }
    }

    @Test fun `links`() {
        assertTrue(Guidance.urgent.any { it.url == "https://www.nhs.uk/pregnancy/common-symptoms/vaginal-bleeding/" })
        for (url in (Guidance.preparing + Guidance.pregnancy).map { it.url } + Guidance.urgent.map { it.url }) {
            assertTrue("$url", url!!.startsWith("https://www.nhs.uk/"))
        }
        assertEquals(2, Guidance.urgent.count { it.url == NHS_DOMESTIC_ABUSE })
        // The signs for anyone aren't under the pregnancy bleeding link.
        assertEquals(listOf("https://www.nhs.uk/conditions/stroke/symptoms/"), Guidance.urgent.filter { it.signs == anyone999 }.map { it.url })
        assertEquals(listOf(null), Guidance.afterUrgent.filter { it.signs == anyone999 }.map { it.url })
        for (url in Guidance.afterUrgent.map { it.url } + Guidance.afterNotes.map { it.url }) assertNull(url)
        assertEquals(
            listOf("Your midwife or GP" to null, "Miscarriage UK" to "tel:03030036464", "Tommy's" to "tel:08000147800"),
            Guidance.support.map { it.title to it.url },
        )
        assertTrue(Guidance.support[1].body.contains("0303 003 6464"))
        assertTrue(Guidance.support[2].body.contains("0800 0147 800"))
    }

    @Test fun `after pregnancy text says its source and never what happened`() {
        assertEquals("Based on NHS advice.", Guidance.NHS_ADVICE)
        for (item in Guidance.afterNotes) assertTrue(item.id, item.body.endsWith(Guidance.NHS_ADVICE))
        val notes = Guidance.afterNotes.joinToString { it.body }
        assertTrue(notes.contains("Bleeding can last for days or weeks, and isn't always a period."))
        assertTrue(notes.contains("You can get pregnant again before your periods come back."))
        assertTrue(notes.contains("For exercise, ask your midwife, GP or physio first."))

        val text = (Guidance.afterNotes + Guidance.support.take(1)).flatMap { listOf(it.id, it.title, it.body) } +
            Guidance.afterUrgent.flatMap { it.signs + it.contact + listOfNotNull(it.note) }
        val hints = Regex("birth|baby|babies|newborn|miscarr|abortion|terminat|stillb|caesar|c-section|lost|sorry|congrat|labour", RegexOption.IGNORE_CASE)
        for (line in text) assertFalse(line, hints.containsMatchIn(line))
    }

    @Test fun `no banned words`() {
        val banned = Regex("safe|infertile|normal|ovulation confirmed", RegexOption.IGNORE_CASE)
        assertEquals(2, allText.count { it == unsafeSign }) // the only text that can say "safe"
        for (line in allText.filter { it != unsafeSign }) assertFalse(line, banned.containsMatchIn(line))
        assertEquals(1, banned.findAll(unsafeSign).count())
    }

    @Test fun `guidance has the checked values`() {
        fun all(items: List<GuidanceItem>) = items.joinToString(" ") { it.body }
        val preparing = all(Guidance.preparing)
        for (text in listOf("400 micrograms", "3 months before", "first 12 weeks", "5 mg", "GP", "every 2 to 3 days", "sooner")) {
            assertTrue(text, preparing.contains(text))
        }
        val pregnancy = all(Guidance.pregnancy)
        val wanted = listOf(
            "400 micrograms", "first 12 weeks", "5 mg", "10 micrograms", "October to March", "200 mg of caffeine", "alcohol",
            "liver", "vitamin A (retinol)", "unpasteurised", "undercooked meat", "raw fish or shellfish", "shark, swordfish and marlin",
            "4 cans", "2 steaks", "2 portions", "doppler", "Not the full list", "mould-ripened soft cheese", "cured meats",
            "thoroughly cooked or steaming hot", "liver pâté", "cold-smoked or cured fish",
        )
        for (text in wanted) assertTrue(text, pregnancy.contains(text))
        assertTrue(Guidance.exercise.all { pregnancy.contains(it) })
        assertEquals(
            listOf(
                "Stop if you feel uncomfortable, too hot or unwell.",
                "Don't lie flat on your back for more than a few minutes.",
                "Avoid sports with a risk of falling or being hit.",
            ),
            Guidance.exercise,
        )
        assertEquals(
            "Use pasteurised dairy, wash fruit, veg and salad, and cook meat, fish and eggs all the way through.",
            Guidance.FOOD_SAFETY,
        )
        assertEquals("30 Nov 2026", Guidance.CHECKED)
        assertEquals(items.size, items.map { it.id }.toSet().size)
    }
}
