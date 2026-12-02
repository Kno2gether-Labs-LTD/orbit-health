package dev.avijit.orbithealth.ui.cycle

import dev.avijit.orbithealth.cycle.Guidance
import dev.avijit.orbithealth.cycle.UrgentGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Minor 7: Get help's sections never crash on an edited list, and never drop a sign. Pure, no screen. */
class HelpSectionsTest {
    private val both = listOf(HelpList.BOTH, HelpList.BOTH_AFTER_FIRST)

    /** The after-pregnancy group whose 999 signs are also in the pregnancy list under another contact. */
    private val anyoneAfter = Guidance.afterUrgent.single { a -> a.dial == listOf("999") && Guidance.urgent.any { it.signs == a.signs && it.contact != a.contact } }
    private val anyoneUrgent = Guidance.urgent.single { it.signs == anyoneAfter.signs }

    private fun assertEverySignShown(urgent: List<UrgentGroup>, after: List<UrgentGroup>) {
        for (list in both) {
            val shown = helpSections(list, urgent, after).flatMap { it.groups }.flatMap { it.signs }.toSet()
            assertEquals(list.name, (urgent + after).flatMap { it.signs }.toSet(), shown)
        }
    }

    @Test fun theRealListsAreUnchanged() {
        for (list in HelpList.entries) assertEquals(helpSections(list), helpSections(list, Guidance.urgent, Guidance.afterUrgent))
        // The shared signs still show once, under the contact that says not to drive.
        val shown = helpSections(HelpList.BOTH).flatMap { it.groups }
        assertEquals(1, shown.count { it.signs == anyoneAfter.signs })
        assertEquals(anyoneAfter.contact, shown.single { it.signs == anyoneAfter.signs }.contact)
        assertEquals(anyoneUrgent.url, shown.single { it.signs == anyoneAfter.signs }.url)
    }

    @Test fun aSecondSharedGroupDoesntCrashOrDropASign() {
        // A later edit: the shared signs only in the after list, twice.
        val after = Guidance.afterUrgent + anyoneAfter.copy(contact = "Made-up second contact")
        val urgent = Guidance.urgent - anyoneUrgent
        assertEverySignShown(urgent, after)
    }

    @Test fun twoDifferentSharedGroupsDontDropASign() {
        // A later edit: another set of 999 signs in both lists under different contacts. Made-up signs.
        val signs = listOf("Made-up sign one", "Made-up sign two")
        val urgent = Guidance.urgent + anyoneUrgent.copy(contact = "Made-up contact A", signs = signs)
        val after = Guidance.afterUrgent + anyoneAfter.copy(contact = "Made-up contact B", signs = signs)
        assertEverySignShown(urgent, after)
    }

    @Test fun noSharedGroupDoesntCrashOrDropASign() {
        assertEverySignShown(Guidance.urgent - anyoneUrgent, Guidance.afterUrgent)
        assertEverySignShown(Guidance.urgent, Guidance.afterUrgent - anyoneAfter)
        assertEverySignShown(Guidance.urgent - anyoneUrgent, Guidance.afterUrgent - anyoneAfter)
        assertTrue(helpSections(HelpList.BOTH, emptyList(), emptyList()).all { it.groups.isEmpty() })
    }
}
