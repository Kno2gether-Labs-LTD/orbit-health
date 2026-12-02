package dev.avijit.orbithealth.ui.cycle

import android.app.Application
import android.content.ClipData
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.MainActivity
import dev.avijit.orbithealth.ui.nav.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Text shared to Orbit: the manifest filter, and taking the text out of the Intent. Made-up text only. */
@RunWith(RobolectricTestRunner::class)
class PartnerIntentTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun shared(text: CharSequence?, type: String = "text/plain") = Intent(Intent.ACTION_SEND).setType(type).apply {
        if (text != null) {
            putExtra(Intent.EXTRA_TEXT, text)
            clipData = ClipData.newPlainText(null, text) // Android copies it here too
        }
    }

    private fun Intent.empty() = !hasExtra(Intent.EXTRA_TEXT) && clipData == null

    @Test fun onlyPlainTextSharesReachOrbit() {
        val pm = app.packageManager
        fun resolves(i: Intent) = pm.queryIntentActivities(i.setPackage(app.packageName), 0).map { it.activityInfo.name }
        assertEquals(listOf(MainActivity::class.java.name), resolves(Intent(Intent.ACTION_SEND).setType("text/plain")))
        assertTrue(resolves(Intent(Intent.ACTION_SEND).setType("image/png")).isEmpty())
        assertTrue(resolves(Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain")).isEmpty())
        assertTrue(resolves(Intent(Intent.ACTION_VIEW).setType("text/plain")).isEmpty())
    }

    @Test fun theTextIsTakenOutOfTheIntentOnce() {
        val intent = shared("ORBIT1.made-up")
        assertEquals("ORBIT1.made-up", SharedText.take(intent, restored = false))
        assertTrue(intent.empty())
        assertNull("it can't be read again", SharedText.take(intent, restored = false))
    }

    @Test fun oversizedRestoredOrRecentsLaunchesAreDroppedButStillRemoved() {
        val big = shared("x".repeat(SharedText.MAX_CHARS + 1))
        assertNull(SharedText.take(big, restored = false))
        assertTrue(big.empty())
        assertEquals("y".repeat(SharedText.MAX_CHARS), SharedText.take(shared("y".repeat(SharedText.MAX_CHARS)), restored = false))

        val restored = shared("ORBIT1.made-up")
        assertNull(SharedText.take(restored, restored = true))
        assertTrue(restored.empty())

        val history = shared("ORBIT1.made-up").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(SharedText.take(history, restored = false))
        assertTrue(history.empty())
    }

    @Test fun otherIntentsAreLeftAlone() {
        val launch = Intent(Intent.ACTION_MAIN).putExtra(Intent.EXTRA_TEXT, "kept")
        assertNull(SharedText.take(launch, restored = false))
        assertEquals("kept", launch.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(SharedText.take(null, restored = false))
        val image = shared("ORBIT1.made-up", type = "image/png")
        assertNull(SharedText.take(image, restored = false))
        assertTrue("removed anyway", image.empty())
        assertNull("no text", SharedText.take(shared(null), restored = false))
    }

    /** Minor 2: a share that opened Orbit inside another app's task goes to Orbit's own task instead. */
    @Test fun aShareOutsideOrbitsTaskIsHandedToTheMainTask() {
        val intent = shared("ORBIT1.made-up")
        assertEquals("ORBIT1.made-up", SharedText.take(intent, restored = false))
        val main = SharedText.handOff(app, intent, taskRoot = false)!!
        assertEquals(MainActivity::class.java.name, main.component!!.className)
        assertEquals(Routes.PARTNER, main.getStringExtra(dev.avijit.orbithealth.coach.ReminderScheduler.EXTRA_OPEN))
        assertTrue(main.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertFalse("the text stays in memory, never in an Intent", main.hasExtra(Intent.EXTRA_TEXT))
        assertNull(main.clipData)
        assertNull("already the task's root: nothing to hand off", SharedText.handOff(app, shared("ORBIT1.made-up"), taskRoot = true))
        assertNull(SharedText.handOff(app, Intent(Intent.ACTION_MAIN), taskRoot = false))
    }

    /**
     * Fix round 2, Minor 2: the SEND copy finishes first, then Orbit's own task is started from the application context,
     * so the Intent can't be delivered back to the copy that's leaving. A SEND launched as its task's root stays as it is.
     */
    @Test fun theHandOffFinishesFirstThenStartsFromTheApplication() {
        val a = Robolectric.buildActivity(Recording::class.java).create().get()
        assertTrue(SharedText.handOffAndFinish(a, shared("ORBIT1.made-up"), taskRoot = false))
        assertEquals(listOf("finish", "application starts ${MainActivity::class.java.name}"), a.log)

        val root = Robolectric.buildActivity(Recording::class.java).create().get()
        assertFalse(SharedText.handOffAndFinish(root, shared("ORBIT1.made-up"), taskRoot = true))
        assertFalse(SharedText.handOffAndFinish(root, Intent(Intent.ACTION_MAIN), taskRoot = false))
        assertEquals(emptyList<String>(), root.log)
    }

    /** Records what's finished and started, and by which context. */
    class Recording : android.app.Activity() {
        val log = mutableListOf<String>()
        private var app: android.content.Context? = null

        override fun getApplicationContext(): android.content.Context = app ?: object : android.content.ContextWrapper(super.getApplicationContext()) {
            override fun startActivity(intent: Intent) { log += "application starts ${intent.component?.className}" }
        }.also { app = it }

        override fun startActivity(intent: Intent) { log += "activity starts ${intent.component?.className}" }

        override fun finish() {
            log += "finish"
            super.finish()
        }
    }

    @Test fun thePartnerScreenCanBeOpenedForIt() {
        assertTrue(Routes.isOpenable(Routes.PARTNER))
        assertFalse("her sharing screen never opens from outside", Routes.isOpenable(Routes.SHARE))
    }
}
