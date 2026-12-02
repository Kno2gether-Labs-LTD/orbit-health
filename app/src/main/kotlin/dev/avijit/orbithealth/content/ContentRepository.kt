package dev.avijit.orbithealth.content

import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The manifest as the server answered a conditional fetch. */
sealed interface ManifestResult {
    data class Fresh(val text: String, val etag: String?) : ManifestResult
    data object NotModified : ManifestResult
    /** The server has no pack installed (404 `no_content`). */
    data object NoContent : ManifestResult
}

/** Where packs come from: the paired Orbit Server ([dev.avijit.orbithealth.server.ServerContentSource]) or a fake. */
interface ContentSource {
    /** The current manifest, conditional on [etag] (the one stored with the cached manifest). Throws on network errors. */
    suspend fun manifest(etag: String?): ManifestResult

    /**
     * Downloads the media file at manifest path [path] (`media/x.mp4`) into [out], failing (throwing) rather than
     * writing more than [maxBytes]. Throws on any failure.
     */
    suspend fun media(path: String, out: File, maxBytes: Long)
}

sealed interface RefreshResult {
    data class Updated(val version: Int) : RefreshResult
    /** Same ETag, an older version, the same pack again, or a server without a pack: the current pack stays. */
    data object Unchanged : RefreshResult
    /** No paired server: the cached (or starter) pack stays. */
    data object NoServer : RefreshResult
    /**
     * Network error (`network`), an unreadable manifest (`bad_manifest`) or a storage error (`io`); [reason] is a
     * short code, no content. The current pack stays.
     */
    data class Failed(val reason: String) : RefreshResult
}

/** Local media for one exercise and athlete; either may be null (not fetched yet, failed, or not in the pack). */
data class MediaFiles(val still: File?, val loop: File?)

/**
 * [files] pinned in the cache until [close]: LRU eviction never deletes them meanwhile. Hand these to the player and
 * close the lease when the player is done. Closing twice is harmless.
 */
class MediaLease internal constructor(val files: MediaFiles, private val release: () -> Unit) : AutoCloseable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    override fun close() {
        if (closed.compareAndSet(false, true)) release()
    }
}

/**
 * The content pack the app uses: the cached server pack or the bundled [starter], as [pack]. [refresh] asks [source]
 * (null when no server is paired) for the manifest: a higher version replaces the pack, and so does a different pack
 * at the same version (a forced re-import on the server); a lower version never does. Media are fetched on demand
 * ([lease], [ensureMedia], [prefetch]), bounded to the manifest's size, verified against its size and sha256 before
 * use (a mismatch deletes the download, so the UI shows the still and the next call fetches again), and kept under
 * [capBytes] with LRU eviction that spares leased files. Storage and network errors come back as results, never
 * exceptions.
 */
class ContentRepository(
    private val source: suspend () -> ContentSource?,
    cacheDir: File,
    private val starter: () -> ContentPack,
    private val capBytes: Long = 600_000_000,
) {
    private val starterEquipment by lazy { runCatching { starter().equipment }.getOrDefault(emptyList()) }
    private val cache = ContentCache(cacheDir, capBytes)
    private val lock = Mutex()
    /** Leased paths and their lease counts. */
    private val pinned = HashMap<String, Int>()
    private val _pack = MutableStateFlow(initial())
    val pack: StateFlow<ContentPack> = _pack.asStateFlow()

    /** A pack without an equipment list (older server packs) uses the starter's, so the kit pickers always have one. */
    private fun withEquipment(p: ContentPack): ContentPack = if (p.equipment.isNotEmpty()) p else p.copy(equipment = starterEquipment)

    private fun initial(): ContentPack {
        val base = starter()
        val cached = runCatching { cache.manifestText()?.let { ContentPack.parse(it) } }.getOrNull()
        return withEquipment(if (cached != null && cached.version >= base.version) cached else base)
    }

    suspend fun refresh(): RefreshResult = lock.withLock {
        val src = source() ?: return RefreshResult.NoServer
        val etag = try { withContext(Dispatchers.IO) { cache.etag() } } catch (e: Exception) { null }
        val result = try {
            withContext(Dispatchers.IO) { src.manifest(etag) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return RefreshResult.Failed("network")
        }
        when (result) {
            ManifestResult.NotModified, ManifestResult.NoContent -> RefreshResult.Unchanged
            is ManifestResult.Fresh -> {
                val next = try {
                    withEquipment(ContentPack.parse(result.text))
                } catch (e: Exception) {
                    return RefreshResult.Failed("bad_manifest")
                }
                val current = _pack.value
                if (next.version < current.version) return RefreshResult.Unchanged
                try {
                    withContext(Dispatchers.IO) { cache.saveManifest(result.text, result.etag) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return RefreshResult.Failed("io")
                }
                if (next == current) return RefreshResult.Unchanged
                _pack.value = next
                RefreshResult.Updated(next.version)
            }
        }
    }

    /**
     * The still and loop for [exerciseId] shown by [gender] (the other athlete when the pack has none for [gender]),
     * from the cache or downloaded now, pinned until the lease is closed. What can't be had is null. Without [loop]
     * only the still is fetched (thumbnails: a library grid never downloads every loop).
     */
    suspend fun lease(exerciseId: String, gender: Gender, loop: Boolean = true): MediaLease {
        val keep = mutableSetOf<String>()
        val files = ensure(exerciseId, gender, keep, budget = false, pin = true, withLoop = loop)
        val paths = keep.toSet()
        return MediaLease(files) { synchronized(pinned) { paths.forEach { p -> pinned[p]?.let { if (it <= 1) pinned.remove(p) else pinned[p] = it - 1 } } } }
    }

    /** [lease] for the length of [block]. */
    suspend fun <T> useMedia(exerciseId: String, gender: Gender, block: suspend (MediaFiles) -> T): T =
        lease(exerciseId, gender).use { block(it.files) }

    /**
     * Like [lease] without the pin: the files may be evicted later, so prefer [lease] for anything that plays them.
     */
    suspend fun ensureMedia(exerciseId: String, gender: Gender): MediaFiles = ensure(exerciseId, gender, mutableSetOf(), budget = false, pin = false)

    /**
     * Fetches media for [ids] (e.g. this week's exercises) so workouts play offline. Never evicts and never goes over
     * the cap: it stops at the first file that would not fit. True when everything listed is now cached.
     */
    suspend fun prefetch(ids: List<String>, gender: Gender): Boolean {
        val keep = mutableSetOf<String>()
        for (id in ids) {
            try {
                ensure(id, gender, keep, budget = true, pin = false)
            } catch (e: OverBudget) {
                return false
            }
        }
        return true
    }

    /** Bytes on disk: media plus any partial downloads. */
    suspend fun cachedBytes(): Long = lock.withLock { withContext(Dispatchers.IO) { runCatching { cache.mediaBytes() }.getOrDefault(0L) } }

    private class OverBudget : Exception()

    private suspend fun ensure(exerciseId: String, gender: Gender, keep: MutableSet<String>, budget: Boolean, pin: Boolean, withLoop: Boolean = true): MediaFiles {
        val ex = _pack.value.exercise(exerciseId) ?: return MediaFiles(null, null)
        val own = ex.media[gender]
        // A moving demo beats a still: when this athlete has no loop yet, play the other athlete's (still and loop
        // together, so the header matches the video). Thumbnails ([withLoop] false) keep the chosen athlete's still.
        val ref = (if (withLoop && own?.loop == null) ex.media.values.firstOrNull { it.loop != null } else null)
            ?: own ?: ex.media.values.firstOrNull() ?: return MediaFiles(null, null)
        val src = source()
        return lock.withLock {
            val still = file(ref.still, ref.stillBytes, ref.stillSha256, src, keep, budget, pin)
            val loop = if (withLoop) ref.loop?.let { file(it, ref.bytes, ref.sha256, src, keep, budget, pin) } else null
            MediaFiles(still, loop)
        }
    }

    /**
     * A verified local copy of [path], downloading it if needed; null when unsafe, unavailable, corrupt or on a
     * storage error. With [budget], throws [OverBudget] instead of downloading past the cap.
     */
    private suspend fun file(
        path: String, bytes: Long, sha256: String, src: ContentSource?, keep: MutableSet<String>, budget: Boolean, pin: Boolean,
    ): File? = withContext(Dispatchers.IO) {
        try {
            val target = cache.fileFor(path) ?: return@withContext null
            if (target.isFile && (bytes <= 0 || target.length() == bytes)) {
                hold(path, keep, pin)
                return@withContext target
            }
            target.delete()
            if (src == null) return@withContext null
            if (budget && cache.mediaBytes() + bytes.coerceAtLeast(0) > capBytes) throw OverBudget()
            val tmp = cache.tempFile()
            try {
                src.media(path, tmp, if (bytes > 0) bytes + DOWNLOAD_MARGIN else UNKNOWN_SIZE_CAP)
                val ok = (bytes <= 0 || tmp.length() == bytes) && (sha256.isEmpty() || sha256Of(tmp).equals(sha256, ignoreCase = true))
                if (!ok) return@withContext null
                target.parentFile?.mkdirs()
                if (!tmp.renameTo(target)) return@withContext null
                hold(path, keep, pin)
                cache.evict(keep + synchronized(pinned) { pinned.keys.toSet() })
                target.takeIf { it.isFile }
            } finally {
                tmp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OverBudget) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun hold(path: String, keep: MutableSet<String>, pin: Boolean) {
        cache.touch(path)
        keep += path
        if (pin) synchronized(pinned) { pinned[path] = (pinned[path] ?: 0) + 1 }
    }

    private fun sha256Of(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Slack over the manifest's size for a download (it is then checked exactly against size and sha256). */
        const val DOWNLOAD_MARGIN = 64L * 1024
        /** Limit for a file whose size the manifest doesn't give (older packs). */
        const val UNKNOWN_SIZE_CAP = 50L * 1024 * 1024
    }
}

/**
 * Asks for a content refresh at the moments that matter (app start, after a successful push, after pairing): one at a
 * time on [scope] (a request while one runs is folded into a single follow-up), quietly: failures are logged by kind
 * and never thrown.
 */
class ContentRefresher(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val refresh: suspend () -> RefreshResult,
    private val log: (String) -> Unit = {},
    private val io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
) {
    private val again = java.util.concurrent.atomic.AtomicBoolean(false)
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    fun request() {
        again.set(true)
        if (!running.compareAndSet(false, true)) return
        scope.launch(io) {
            try {
                while (again.getAndSet(false)) {
                    val r = try {
                        refresh()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        RefreshResult.Failed(e.javaClass.simpleName)
                    }
                    when (r) {
                        is RefreshResult.Updated -> log("content pack ${r.version} installed")
                        is RefreshResult.Failed -> log("content refresh failed: ${r.reason}")
                        else -> Unit
                    }
                }
            } finally {
                running.set(false)
                if (again.get()) request()
            }
        }
    }
}
