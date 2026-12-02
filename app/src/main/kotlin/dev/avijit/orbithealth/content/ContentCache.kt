package dev.avijit.orbithealth.content

import java.io.File
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The on-phone copy of the content pack: `manifest.json` (+ its ETag) and the media fetched so far under `media/`,
 * capped at [capBytes] with least-recently-used eviction. Access order is kept in `media-index.json` (a counter,
 * not wall time, so it is deterministic and survives restarts). Not thread-safe: [ContentRepository] serialises use.
 */
class ContentCache(val dir: File, private val capBytes: Long) {
    private val manifestFile = File(dir, "manifest.json")
    private val etagFile = File(dir, "manifest.etag")
    private val indexFile = File(dir, "media-index.json")
    private val tmpDir = File(dir, "tmp")
    private var index: MutableMap<String, Long> = loadIndex()
    private var tick: Long = (index.values.maxOrNull() ?: 0L)

    init {
        // Partial downloads left by a crash or a kill: never valid, so they go.
        runCatching { tmpDir.listFiles()?.filter { it.isFile && it.name.endsWith(".part") }?.forEach { it.delete() } }
    }

    fun manifestText(): String? = manifestFile.takeIf { it.isFile }?.readText()
    fun etag(): String? = etagFile.takeIf { it.isFile && manifestFile.isFile }?.readText()?.takeIf { it.isNotBlank() }

    fun saveManifest(text: String, etag: String?) {
        dir.mkdirs()
        atomicWrite(manifestFile, text.toByteArray())
        if (etag != null) atomicWrite(etagFile, etag.toByteArray()) else etagFile.delete()
    }

    /** The cache file for a manifest media path (`media/x.mp4`), or null when the path is unsafe. */
    fun fileFor(path: String): File? {
        if (!path.startsWith("media/") || path.length > 300) return null
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.contains('\\') || it.any(Char::isISOControl) }) return null
        val f = File(dir, path)
        val media = File(dir, "media").canonicalFile
        return f.takeIf { it.canonicalFile.startsWith(media) }
    }

    /** A fresh temp file for a download (in the cache dir, so the final rename stays on one file system). */
    fun tempFile(): File {
        tmpDir.mkdirs()
        return File.createTempFile("media", ".part", tmpDir)
    }

    fun touch(path: String) {
        index[path] = ++tick
        saveIndex()
    }

    fun forget(path: String) {
        fileFor(path)?.delete()
        if (index.remove(path) != null) saveIndex()
    }

    /** Bytes on disk counted against the cap: media plus partial downloads in `tmp/`. */
    fun mediaBytes(): Long = listOf(File(dir, "media"), tmpDir).sumOf { d -> d.walk().filter { it.isFile }.sumOf { it.length() } }

    /** Evicts least-recently-used media (never [keep]) until the total is within the cap. */
    fun evict(keep: Set<String>) {
        var total = mediaBytes()
        if (total <= capBytes) return
        val onDisk = File(dir, "media").walk().filter { it.isFile }.map { "media/" + it.relativeTo(File(dir, "media")).invariantSeparatorsPath }.toList()
        for (path in onDisk.sortedBy { index[it] ?: 0L }) {
            if (total <= capBytes) break
            if (path in keep) continue
            val f = fileFor(path) ?: continue
            total -= f.length()
            forget(path)
        }
    }

    private fun loadIndex(): MutableMap<String, Long> = try {
        if (indexFile.isFile) ContentJson.decodeFromString(INDEX, indexFile.readText()).toMutableMap() else mutableMapOf()
    } catch (e: Exception) {
        mutableMapOf()
    }

    private fun saveIndex() {
        dir.mkdirs()
        atomicWrite(indexFile, ContentJson.encodeToString(INDEX, index).toByteArray())
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("could not write ${target.name}")
        }
    }

    private companion object {
        val INDEX = MapSerializer(String.serializer(), Long.serializer())
    }
}
