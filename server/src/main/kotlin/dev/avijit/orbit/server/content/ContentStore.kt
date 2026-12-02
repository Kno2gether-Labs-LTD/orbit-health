package dev.avijit.orbit.server.content

import dev.avijit.orbit.server.Store
import dev.avijit.orbithealth.content.ContentPack
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import kotlin.io.path.isRegularFile

/** A pack that could not be installed; the message is safe to print (paths and counts, no user data). */
class ContentImportException(msg: String) : Exception(msg)

/** A media path that tries to leave the pack's `media/` directory (or is otherwise malformed). */
class BadMediaPath : Exception("bad media path")

data class InstalledPack(val version: Int, val createdAt: String, val exercises: Int, val bytes: Long)

/**
 * Content packs installed under the data directory: `content/<version>_<stamp>/manifest.json` and `.../media/`, with
 * `content/current` naming the directory phones get. Packs hold no user data. Import verifies every referenced media
 * file (size and sha256) before anything becomes current, copies into a temp directory and renames it into place,
 * swaps the pointer atomically, and only then deletes an older copy of the same version, so a phone never sees a
 * half-installed or missing pack. Other versions are kept on disk (a rollback is `content import <old dir> --force`).
 * The manifest's ETag is a hash of its bytes, so a forced re-import of the same version still reaches phones.
 */
class ContentStore(val root: Path) {
    @Volatile private var tagCache: Pair<String, String>? = null

    /** The installed current pack, or null when none was imported (or the pointer is broken). */
    fun current(): InstalledPack? {
        val dir = currentDir() ?: return null
        val manifest = dir.resolve(MANIFEST)
        val pack = runCatching { ContentPack.parse(Files.readString(manifest)) }.getOrNull() ?: return null
        return InstalledPack(pack.version, pack.createdAt, pack.exercises.size, sizeOf(dir))
    }

    /** The installed pack's equipment ids (empty with no pack, or a pack without an equipment list). */
    fun equipmentIds(): Set<String> {
        val dir = currentDir() ?: return emptySet()
        return runCatching { ContentPack.parse(Files.readString(dir.resolve(MANIFEST))).equipment.map { it.id }.toSet() }.getOrDefault(emptySet())
    }

    /** The installed pack's valid treadmill programme ids (empty with no pack, or one without cardio programmes). */
    fun cardioIds(): Set<String> {
        val dir = currentDir() ?: return emptySet()
        return runCatching { ContentPack.parse(Files.readString(dir.resolve(MANIFEST))).cardio(dev.avijit.orbithealth.content.CardioProgramme.TREADMILL).map { it.id }.toSet() }
            .getOrDefault(emptySet())
    }

    /**
     * The installed pack's exercises (empty with no pack). Parsed once per installed pack and shared across
     * instances, since [forStore] makes a new store per request.
     */
    fun exercises(): List<dev.avijit.orbithealth.content.ExerciseDef> {
        val name = pointer() ?: return emptyList()
        val key = root.toAbsolutePath().normalize().toString()
        EXERCISES[key]?.let { (n, list) -> if (n == name) return list }
        val dir = currentDir() ?: return emptyList()
        val list = runCatching { ContentPack.parse(Files.readString(dir.resolve(MANIFEST))).exercises }.getOrNull() ?: return emptyList()
        EXERCISES[key] = name to list
        return list
    }

    /** The current manifest's bytes, or null. */
    fun manifestBytes(): ByteArray? = manifestWithTag()?.first

    /**
     * The current manifest's bytes and its ETag (a quoted sha256 prefix of those bytes), read from one directory so
     * the pair always matches. Null when no pack is installed.
     */
    fun manifestWithTag(): Pair<ByteArray, String>? {
        val name = pointer() ?: return null
        val file = root.resolve(name).resolve(MANIFEST).takeIf { it.isRegularFile() } ?: return null
        val bytes = try { Files.readAllBytes(file) } catch (e: java.io.IOException) { return null }
        val cached = tagCache
        val tag = if (cached != null && cached.first == name) cached.second else "\"${sha256(bytes).take(32)}\"".also { tagCache = name to it }
        return bytes to tag
    }

    /** The current pack's version, or null. */
    fun currentVersion(): Int? = pointer()?.takeIf { Files.isRegularFile(root.resolve(it).resolve(MANIFEST)) }?.substringBefore('_')?.toIntOrNull()

    /** The directory name `current` points at (`3` from older installs, `3_<stamp>` now), or null. */
    private fun pointer(): String? = runCatching { Files.readString(root.resolve(CURRENT)).trim() }.getOrNull()?.takeIf { DIR_NAME.matches(it) }

    /**
     * The file for [path] inside the current pack's `media/` (a manifest path `media/x.mp4` is requested as `x.mp4`),
     * or null when there is no pack or no such file. Throws [BadMediaPath] for `..`, absolute paths, backslashes,
     * control characters or anything that resolves (including through symlinks) outside `media/`.
     */
    fun mediaFile(path: String): Path? {
        val segments = checkedSegments(path)
        val dir = currentDir() ?: return null
        val media = dir.resolve(MEDIA).toAbsolutePath().normalize()
        val file = segments.fold(media) { p, s -> p.resolve(s) }.normalize()
        if (!file.startsWith(media)) throw BadMediaPath()
        if (!file.isRegularFile()) return null
        if (!file.toRealPath().startsWith(media.toRealPath())) throw BadMediaPath()
        return file
    }

    /** "Content pack v3 · 102 exercises · 21.4 MB" for the dashboard, or null. */
    fun summary(): String? = current()?.let { "Content pack v${it.version} · ${it.exercises} exercises · ${mb(it.bytes)}" }

    /**
     * Installs the pack in [dir] (`manifest.json` + `media/`) and makes it current. Refuses a version at or below the
     * current one unless [force] (re-import or rollback).
     */
    fun import(dir: Path, force: Boolean = false): InstalledPack {
        val manifestFile = dir.resolve(MANIFEST)
        if (!manifestFile.isRegularFile()) throw ContentImportException("no $MANIFEST in $dir")
        val text = Files.readString(manifestFile)
        val pack = try {
            ContentPack.parse(text)
        } catch (e: Exception) {
            throw ContentImportException("$MANIFEST is not a content pack (${e::class.java.simpleName})")
        }
        if (pack.version < 1) throw ContentImportException("pack version must be at least 1")
        val now = currentVersion()
        if (!force && now != null && pack.version <= now) {
            throw ContentImportException("version ${pack.version} is not newer than the installed v$now (use --force to replace or roll back)")
        }
        val files = verify(dir, pack)
        Files.createDirectories(root)
        val stamp = System.nanoTime()
        val name = "${pack.version}_$stamp"
        val target = root.resolve(name)
        val tmp = root.resolve(".import-${pack.version}-$stamp")
        try {
            Files.createDirectories(tmp.resolve(MEDIA))
            Files.write(tmp.resolve(MANIFEST), text.toByteArray())
            for (rel in files) {
                val out = tmp.resolve(rel)
                Files.createDirectories(out.parent)
                Files.copy(dir.resolve(rel), out, StandardCopyOption.COPY_ATTRIBUTES)
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            if (Files.exists(tmp)) tmp.toFile().deleteRecursively()
        }
        // New copy in place, then the pointer, then (only now) older copies of the same version.
        val pointerTmp = root.resolve(".$CURRENT.$stamp")
        Files.writeString(pointerTmp, name)
        Files.move(pointerTmp, root.resolve(CURRENT), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Files.list(root).use { entries ->
            entries.filter { p ->
                val n = p.fileName.toString()
                n != name && DIR_NAME.matches(n) && n.substringBefore('_') == pack.version.toString()
            }.toList()
        }.forEach { it.toFile().deleteRecursively() }
        return InstalledPack(pack.version, pack.createdAt, pack.exercises.size, sizeOf(target))
    }

    /** Every referenced media file must be a safe `media/…` path that exists with the declared size and sha256. */
    private fun verify(dir: Path, pack: ContentPack): List<String> {
        val wanted = LinkedHashMap<String, Pair<Long, String>>()
        for (e in pack.exercises) for (m in e.media.values) {
            wanted[m.still] = m.stillBytes to m.stillSha256
            m.loop?.let { wanted[it] = m.bytes to m.sha256 }
        }
        val problems = mutableListOf<String>()
        for ((rel, expect) in wanted) {
            val inside = rel.startsWith("$MEDIA/") && runCatching { checkedSegments(rel.removePrefix("$MEDIA/")) }.isSuccess
            if (!inside) { problems += "unsafe path $rel"; continue }
            val f = dir.resolve(rel)
            if (!f.isRegularFile()) { problems += "missing $rel"; continue }
            if (Files.size(f) != expect.first || sha256(f) != expect.second.lowercase(Locale.ROOT)) problems += "size or sha256 mismatch: $rel"
        }
        if (problems.isNotEmpty()) {
            throw ContentImportException("${problems.size} media problem(s): " + problems.take(5).joinToString("; ") + if (problems.size > 5) "; …" else "")
        }
        return wanted.keys.toList()
    }

    private fun currentDir(): Path? = pointer()?.let { root.resolve(it) }?.takeIf { Files.isRegularFile(it.resolve(MANIFEST)) }

    companion object {
        const val MANIFEST = "manifest.json"
        /** Parsed exercises by content root: (installed dir name, exercises). */
        private val EXERCISES = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<dev.avijit.orbithealth.content.ExerciseDef>>>()
        const val MEDIA = "media"
        const val CURRENT = "current"
        private val DIR_NAME = Regex("""\d{1,9}(_\d{1,20})?""")

        /** The data directory's store (next to `orbit.db`). */
        fun forStore(store: Store): ContentStore = ContentStore(store.dbPath.toAbsolutePath().parent.resolve("content"))

        private fun checkedSegments(path: String): List<String> {
            if (path.isEmpty() || path.length > 300 || path.startsWith("/") || path.any { it == '\\' || it.isISOControl() || it == ':' }) throw BadMediaPath()
            val segments = path.split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." }) throw BadMediaPath()
            return segments
        }

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun sha256(f: Path): String {
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(f).use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun sizeOf(dir: Path): Long = Files.walk(dir).use { s -> s.filter { it.isRegularFile() }.mapToLong { Files.size(it) }.sum() }

        private fun mb(bytes: Long): String = String.format(Locale.UK, "%.1f MB", bytes / 1_000_000.0)
    }
}
