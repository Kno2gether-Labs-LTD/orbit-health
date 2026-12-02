package dev.avijit.orbithealth.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationAskTest {
    @Test fun turnOnShowsTheDialogUntilRefusedForGoodThenOpensSettings() {
        assertEquals(NotificationAsk.Next.DIALOG, NotificationAsk.next(34, askedBefore = false, showRationale = false))
        // Refused once: Android shows the rationale, the dialog can still come.
        assertEquals(NotificationAsk.Next.DIALOG, NotificationAsk.next(34, askedBefore = true, showRationale = true))
        // Refused for good: only the settings can turn it on.
        assertEquals(NotificationAsk.Next.SETTINGS, NotificationAsk.next(34, askedBefore = true, showRationale = false))
        assertEquals(NotificationAsk.Next.SETTINGS, NotificationAsk.next(32, askedBefore = false, showRationale = false))
    }
}
