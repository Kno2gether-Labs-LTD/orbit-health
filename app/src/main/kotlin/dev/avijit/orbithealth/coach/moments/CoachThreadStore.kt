package dev.avijit.orbithealth.coach.moments

import android.util.Log
import dev.avijit.orbithealth.server.SecretBox
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * The coach thread ([CoachThread]) in one file sealed with [box] (AES-GCM, AndroidKeyStore key) in no-backup storage:
 * the chat and its moments survive restarts without a Room schema change (the Fold runs Room v9). Read once, on first
 * use (small); every [update] changes memory at once and writes behind on [writer]. With no [file] it lives in memory
 * only (tests). An unreadable file starts an empty thread and is replaced by the next write.
 */
class CoachThreadStore(
    private val file: File? = null,
    private val box: SecretBox? = null,
    private val writer: CoroutineScope? = null,
) {
    private val lock = Any()
    private val writeLock = Mutex()
    private val _state: MutableStateFlow<CoachThread> by lazy { MutableStateFlow(read()) }

    val state: StateFlow<CoachThread> get() = _state.asStateFlow()

    fun current(): CoachThread = _state.value

    /** Applies [change] atomically and saves the result (in the background). Returns the new thread. */
    fun update(change: (CoachThread) -> CoachThread): CoachThread {
        val next = synchronized(lock) {
            val n = trim(change(_state.value))
            _state.value = n
            n
        }
        persist()
        return next
    }

    private fun trim(t: CoachThread) = t.copy(
        moments = t.moments.takeLast(CoachThread.MAX_MOMENTS),
        chat = t.chat.takeLast(CoachThread.MAX_TURNS),
    )

    private fun persist() {
        val f = file ?: return
        val b = box ?: return
        val scope = writer ?: return
        scope.launch(Dispatchers.IO) {
            writeLock.withLock {
                try {
                    // The newest state at write time (writes coalesce under the lock).
                    val blob = b.seal(JSON.encodeToString(CoachThread.serializer(), _state.value).toByteArray(Charsets.UTF_8))
                    f.parentFile?.mkdirs()
                    val tmp = File(f.parentFile, "${f.name}.tmp")
                    java.io.FileOutputStream(tmp).use { out -> out.write(blob); out.fd.sync() }
                    if (!tmp.renameTo(f)) Log.w(TAG, "coach thread not saved")
                    // The Check-ins settings (switches and times only, nothing personal) also go on their own, so an
                    // unreadable thread never resets them.
                    val p = prefsFile(f)
                    val ptmp = File(f.parentFile, "${p.name}.tmp")
                    java.io.FileOutputStream(ptmp).use { out -> out.write(JSON.encodeToString(MomentPrefs.serializer(), _state.value.prefs).toByteArray(Charsets.UTF_8)); out.fd.sync() }
                    ptmp.renameTo(p)
                } catch (e: Exception) {
                    Log.w(TAG, "coach thread not saved: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun read(): CoachThread {
        val f = file ?: return CoachThread()
        val b = box ?: return CoachThread()
        if (!f.exists()) return readPrefs(f)?.let { CoachThread(prefs = it) } ?: CoachThread()
        return try {
            JSON.decodeFromString(CoachThread.serializer(), b.open(f.readBytes()).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            logWarn("coach thread unreadable: ${e.javaClass.simpleName}")
            // Kept aside (never overwritten by the next save), and the settings come back from their own copy.
            runCatching { f.copyTo(File(f.parentFile, "${f.name}.unreadable"), overwrite = true) }
            CoachThread(prefs = readPrefs(f) ?: MomentPrefs())
        }
    }

    private fun readPrefs(f: File): MomentPrefs? = runCatching {
        prefsFile(f).takeIf { it.exists() }?.readText()?.let { JSON.decodeFromString(MomentPrefs.serializer(), it) }
    }.getOrNull()

    private fun prefsFile(f: File) = File(f.parentFile, "${f.name}.prefs")

    private fun logWarn(msg: String) { runCatching { Log.w(TAG, msg) } }

    companion object {
        private const val TAG = "OrbitCoach"
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}
