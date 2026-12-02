package dev.avijit.orbithealth.ui.coach

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.content.ContextCompat
import dev.avijit.orbithealth.ui.orb.OrbState
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What can be said during a workout and handled on the phone, offline. */
enum class WorkoutIntent { NEXT, TOO_HARD, TOO_EASY, JUST_RIGHT, HOW_MANY_LEFT, PAUSE, RESUME }

/**
 * Parses a spoken (or typed) phrase into a [WorkoutIntent]; null when it is a question for the coach instead.
 * Plain matching, no model: "next", "done", "too hard", "too heavy", "too easy", "how many left", "pause", "carry on".
 */
object VoiceIntents {
    private val LEFT = Regex("""\bhow many\b.*\b(left|remaining|to go|more)\b|\b(sets?|reps?) (left|remaining|to go)\b""")
    private val HARD = Regex("""\btoo (hard|heavy|much|tough)\b|\bthat was (hard|tough|brutal)\b|\b(make it|go) (lighter|easier)\b""")
    private val EASY = Regex("""\btoo (easy|light)\b|\bthat was easy\b|\b(make it|go) heavier\b""")
    private val RIGHT = Regex("""\bjust right\b|\bperfect\b|\bspot on\b""")
    private val PAUSE = Regex("""^(pause|hold on|wait|hang on|stop)\b|\b(pause|hold) (it|the timer|the workout)\b""")
    private val RESUME = Regex("""^(resume|continue|carry on|go on|keep going|unpause)\b""")
    private val NEXT = Regex("""^(next|done|finished|skip|go)\b|\b(next (set|one|exercise)|set done|i'?m done|that'?s done|skip (it|rest|the rest))\b""")

    fun parse(text: String): WorkoutIntent? {
        val t = text.lowercase(Locale.UK).replace(Regex("""[^a-z0-9' ]"""), " ").replace(Regex("""\s+"""), " ").trim()
        if (t.isEmpty()) return null
        return when {
            LEFT.containsMatchIn(t) -> WorkoutIntent.HOW_MANY_LEFT
            HARD.containsMatchIn(t) -> WorkoutIntent.TOO_HARD
            EASY.containsMatchIn(t) -> WorkoutIntent.TOO_EASY
            RIGHT.containsMatchIn(t) -> WorkoutIntent.JUST_RIGHT
            RESUME.containsMatchIn(t) -> WorkoutIntent.RESUME
            PAUSE.containsMatchIn(t) -> WorkoutIntent.PAUSE
            NEXT.containsMatchIn(t) -> WorkoutIntent.NEXT
            else -> null
        }
    }

    /** "3 sets left", "1 set left", "That was the last one". */
    fun setsLeft(n: Int): String = when (n) {
        0 -> "That was the last one."
        1 -> "One set left."
        else -> "$n sets left."
    }
}

/** An installed text-to-speech voice, with a friendly name for the picker. */
data class VoiceOption(val id: String, val label: String, val detail: String, val offline: Boolean)

data class VoiceState(
    /** On-device speech recognition exists on this phone (nothing said is sent to a recognition service). */
    val canListen: Boolean = false,
    /** Why the mic is hidden, when [canListen] is false. */
    val unavailableReason: String? = null,
    val listening: Boolean = false,
    val partial: String = "",
    val speaking: Boolean = false,
    val error: String? = null,
    val voices: List<VoiceOption> = emptyList(),
    val voice: VoiceOption? = null,
    /** Read-aloud is on only once a verified offline voice is applied; else [speechUnavailable] says why. */
    val canSpeak: Boolean = false,
    val speechUnavailable: String? = null,
) {
    /** The orb follows the voice: listening, then speaking; [thinking] is the caller's (waiting for the coach). */
    fun orb(thinking: Boolean = false, idle: OrbState = OrbState.IDLE): OrbState = when {
        listening -> OrbState.LISTENING
        speaking -> OrbState.SPEAKING
        thinking -> OrbState.THINKING
        else -> idle
    }
}

/** Speech in and out for the coach. The Android one uses [SpeechRecognizer] and [TextToSpeech]; tests use fakes. */
interface CoachVoice {
    val state: StateFlow<VoiceState>
    fun listen(onFinal: (String) -> Unit)
    fun stopListening()
    fun speak(text: String)
    fun stopSpeaking()
    fun selectVoice(id: String)
    fun release()
    /** Starts text-to-speech (off the main thread) so the voice list is ready; also done on the first [speak]. */
    fun prepare() {}
}

/** Shown where the mic would be when the phone can't recognise speech on the device. */
const val NO_ON_DEVICE_SPEECH =
    "Voice input needs on-device speech recognition, which this phone doesn't have. Type instead: nothing you say leaves the phone."


/** The screen's voice, provided by the navigation host; null in previews and most tests (the mic is hidden). */
val LocalCoachVoice = compositionLocalOf<CoachVoice?> { null }

/** Friendly names for installed voices, in a stable order (the canvas's "Voice: Aurora"). */
private val VOICE_NAMES = listOf("Aurora", "Nova", "Vega", "Lyra", "Orion", "Atlas", "Iris", "Juno", "Sol", "Rhea", "Cass", "Theo")

/** A voice may speak only when it runs on the phone and is installed (fail closed: no voice, no speech). */
fun isSafeOfflineVoice(voice: Voice?): Boolean =
    voice != null && !voice.isNetworkConnectionRequired && !voice.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)

/** Shown instead of read-aloud when the phone has no on-device voice. */
const val NO_OFFLINE_VOICE = "On-device voice not available on this phone"

internal fun voiceOptions(voices: Collection<Voice>, locale: Locale): List<VoiceOption> {
    val lang = locale.language
    // Offline voices only: a network voice would send the coach's words to the TTS provider.
    val usable = voices.filter { v ->
        v.locale.language == lang && !v.isNetworkConnectionRequired && !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
    }.sortedWith(compareBy({ it.locale.toLanguageTag() != locale.toLanguageTag() }, { it.name }))
    return usable.mapIndexed { i, v ->
        val base = VOICE_NAMES[i % VOICE_NAMES.size] + if (i >= VOICE_NAMES.size) " ${i / VOICE_NAMES.size + 1}" else ""
        VoiceOption(v.name, base, v.locale.getDisplayName(Locale.UK) + " · on this phone", offline = true)
    }
}

/**
 * Android speech: on-device recognition when the phone has it (API 31+), else the recognition service with offline
 * preferred; partial text as you speak; replies through [TextToSpeech] with the chosen voice (remembered).
 * Call from the main thread.
 */
class AndroidCoachVoice(context: Context) : CoachVoice {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("coach_voice", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(recognitionAvailable(app).let { VoiceState(canListen = it, unavailableReason = if (it) null else NO_ON_DEVICE_SPEECH) })
    override val state: StateFlow<VoiceState> = _state.asStateFlow()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var ttsStarted = false
    @Volatile private var released = false

    /** Text-to-speech is bound lazily, on a background thread (binding the engine can take a while). */
    override fun prepare() {
        if (ttsStarted || released) return
        ttsStarted = true
        Thread({
            val engine = runCatching {
                TextToSpeech(app) { status -> main.post { ttsReady = status == TextToSpeech.SUCCESS; if (ttsReady) onTtsReady() } }
            }.getOrNull()
            main.post { if (released) runCatching { engine?.shutdown() } else { tts = engine; if (ttsReady) onTtsReady() } }
        }, "orbit-tts").start()
    }

    private fun onTtsReady() {
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = _state.update { it.copy(speaking = true) }
            override fun onDone(id: String?) = _state.update { it.copy(speaking = false) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = _state.update { it.copy(speaking = false) }
        })
        val locale = Locale.getDefault()
        val options = runCatching { voiceOptions(engine.voices.orEmpty(), locale) }.getOrDefault(emptyList())
        val saved = prefs.getString(KEY_VOICE, null)
        val chosen = options.firstOrNull { it.id == saved } ?: options.firstOrNull()
        _state.update { it.copy(voices = options, voice = chosen) }
        chosen?.let { applyVoice(it.id) } ?: _state.update { it.copy(canSpeak = false, speechUnavailable = NO_OFFLINE_VOICE) }
        pendingSpeech?.let { pendingSpeech = null; speak(it) }
    }

    private fun applyVoice(id: String) {
        val engine = tts ?: return
        runCatching { engine.voices?.firstOrNull { it.name == id && isSafeOfflineVoice(it) }?.let { engine.voice = it } }
        val ok = runCatching { isSafeOfflineVoice(engine.voice) }.getOrDefault(false)
        _state.update { it.copy(canSpeak = ok, speechUnavailable = if (ok) null else NO_OFFLINE_VOICE) }
    }

    override fun listen(onFinal: (String) -> Unit) {
        if (!_state.value.canListen) {
            _state.update { it.copy(error = "Speech recognition isn't available on this phone. Type instead.") }
            return
        }
        stopSpeaking()
        val r = recognizer ?: create().also { recognizer = it } ?: return
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = _state.update { it.copy(listening = true, partial = "", error = null) }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) = _state.update {
                it.copy(listening = false, error = if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "I didn't catch that." else "The microphone stopped. Try again, or type.")
            }
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                _state.update { it.copy(listening = false, partial = "") }
                if (text.isNotBlank()) onFinal(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                _state.update { it.copy(partial = text) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        }
        runCatching { r.startListening(intent) }.onSuccess { _state.update { it.copy(listening = true, error = null) } }
            .onFailure { _state.update { it.copy(listening = false, error = "The microphone couldn't start.") } }
    }

    /** On-device only: nothing said goes to a cloud recognition service. */
    private fun create(): SpeechRecognizer? = runCatching {
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) SpeechRecognizer.createOnDeviceSpeechRecognizer(app) else null
    }.getOrNull()

    override fun stopListening() {
        runCatching { recognizer?.stopListening() }
        _state.update { it.copy(listening = false) }
    }

    override fun speak(text: String) {
        prepare()
        val engine = tts
        if (engine == null || !ttsReady) { pendingSpeech = text; return }
        // Fail closed: only a verified on-device voice speaks (never the engine's default, which may be a network one).
        if (!runCatching { isSafeOfflineVoice(engine.voice) }.getOrDefault(false)) {
            _state.update { it.copy(canSpeak = false, speechUnavailable = NO_OFFLINE_VOICE) }
            return
        }
        val params = Bundle().apply { putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false") }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, "coach-${System.nanoTime()}")
    }

    override fun stopSpeaking() {
        runCatching { tts?.stop() }
        _state.update { it.copy(speaking = false) }
    }

    override fun selectVoice(id: String) {
        val option = _state.value.voices.firstOrNull { it.id == id } ?: return
        prefs.edit().putString(KEY_VOICE, id).apply()
        _state.update { it.copy(voice = option) }
        applyVoice(id)
        speak("Hi, I'm ${option.label}.")
    }

    override fun release() {
        released = true
        runCatching { recognizer?.destroy() }
        recognizer = null
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        private const val KEY_VOICE = "voice"

        /** On-device recognition only (API 31+); a phone without it gets no mic. */
        fun recognitionAvailable(ctx: Context): Boolean = runCatching {
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        }.getOrDefault(false)
    }
}

/** One Android voice for a screen, released when it leaves; null in previews. */
@Composable
fun rememberCoachVoice(): CoachVoice? {
    if (LocalInspectionMode.current) return null
    val ctx = LocalContext.current
    val voice = remember(ctx) { runCatching { AndroidCoachVoice(ctx) }.getOrNull() }
    DisposableEffect(voice) { onDispose { voice?.release() } }
    return voice
}

/** RECORD_AUDIO, asked for just in time (the first mic tap). */
enum class MicPermission { UNKNOWN, GRANTED, DENIED }

class MicAccess(val permission: MicPermission, val request: (onGranted: () -> Unit) -> Unit)

@Composable
fun rememberMicAccess(): MicAccess {
    val ctx = LocalContext.current
    var permission by rememberSaveable {
        mutableStateOf(if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) MicPermission.GRANTED else MicPermission.UNKNOWN)
    }
    var then by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = if (granted) MicPermission.GRANTED else MicPermission.DENIED
        if (granted) then?.invoke()
        then = null
    }
    return MicAccess(permission) { onGranted ->
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            permission = MicPermission.GRANTED
            onGranted()
        } else {
            then = onGranted
            launcher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

/** The line shown instead of listening when the mic is off. */
const val MIC_DENIED_COPY = "The microphone is off, so type instead. You can allow it any time in Android settings."
