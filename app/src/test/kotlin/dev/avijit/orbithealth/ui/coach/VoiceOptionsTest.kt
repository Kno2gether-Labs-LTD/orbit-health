package dev.avijit.orbithealth.ui.coach

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Voice privacy: the picker (and so the default) only offers voices that run on the phone. */
@RunWith(RobolectricTestRunner::class)
class VoiceOptionsTest {
    private fun voice(name: String, locale: Locale, network: Boolean, features: Set<String> = emptySet()) =
        Voice(name, locale, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, network, features)

    @Test fun networkAndUninstalledVoicesAreNeverOffered() {
        val options = voiceOptions(
            listOf(
                voice("en-gb-cloud", Locale.UK, network = true),
                voice("en-gb-local", Locale.UK, network = false),
                voice("en-us-local", Locale.US, network = false),
                voice("en-gb-missing", Locale.UK, network = false, features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)),
                voice("fr-local", Locale.FRANCE, network = false),
            ),
            Locale.UK,
        )
        assertEquals(listOf("en-gb-local", "en-us-local"), options.map { it.id }) // the exact locale first
        assertTrue(options.all { it.offline && it.detail.endsWith("on this phone") })
    }

    @Test fun onlyAnInstalledOnDeviceVoiceMaySpeak() {
        assertTrue(isSafeOfflineVoice(voice("local", Locale.UK, network = false)))
        org.junit.Assert.assertFalse(isSafeOfflineVoice(null)) // no voice applied: silent, never the engine default
        org.junit.Assert.assertFalse(isSafeOfflineVoice(voice("cloud", Locale.UK, network = true)))
        org.junit.Assert.assertFalse(isSafeOfflineVoice(voice("missing", Locale.UK, network = false, features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))))
    }
}
