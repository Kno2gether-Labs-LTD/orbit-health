package dev.avijit.orbit.server.content

import dev.avijit.orbit.server.withTempDir
import dev.avijit.orbithealth.content.ContentJson
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level
import dev.avijit.orbithealth.content.MediaRef
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** A synthetic pack on disk: one exercise with a female loop + still (dummy bytes). */
object TestPacks {
    val LOOP: ByteArray = ByteArray(5000) { (it % 251).toByte() }
    val STILL: ByteArray = "synthetic still".toByteArray()

    fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    fun write(dir: Path, version: Int, loop: ByteArray = LOOP, declaredLoopSha: String = sha(LOOP)): Path {
        Files.createDirectories(dir.resolve("media"))
        Files.write(dir.resolve("media/squat__female.mp4"), loop)
        Files.write(dir.resolve("media/squat__female.jpg"), STILL)
        val ex = ExerciseDef(
            "squat", "Squat", "strength", "squat", listOf("quads"), setOf("none"), setOf("home"), Level.BEGINNER, Impact.LOW,
            true, true, true, listOf("a", "b", "c"),
            mapOf(Gender.FEMALE to MediaRef("media/squat__female.mp4", "media/squat__female.jpg", LOOP.size.toLong(), declaredLoopSha, STILL.size.toLong(), sha(STILL))),
        )
        val pack = ContentPack(version, "2026-11-21T00:00:00Z", listOf(ex), emptyList(), emptyList(), emptyList())
        Files.writeString(dir.resolve("manifest.json"), ContentJson.encodeToString(ContentPack.serializer(), pack))
        return dir
    }
}

class ContentStoreTest {
    @Test fun importInstallsAndPointsCurrent(): Unit = withTempDir { dir ->
        val store = ContentStore(dir.resolve("data/content"))
        assertNull(store.current())
        val installed = store.import(TestPacks.write(dir.resolve("pack"), 3))
        assertEquals(3, installed.version)
        assertEquals(3, store.current()!!.version)
        val dirs = Files.list(dir.resolve("data/content")).use { l -> l.map { it.fileName.toString() }.toList() }
        assertTrue(dirs.toString(), dirs.any { it.startsWith("3_") && Files.isRegularFile(dir.resolve("data/content/$it/manifest.json")) })
        assertEquals(3, ContentPack.parse(String(store.manifestBytes()!!)).version)
        assertArrayEquals(TestPacks.LOOP, Files.readAllBytes(store.mediaFile("squat__female.mp4")!!))
        assertTrue(installed.bytes >= TestPacks.LOOP.size)
        assertTrue(store.summary()!!.startsWith("Content pack v3"))
    }

    @Test fun newerReplacesOlderIsRefusedUnlessForced(): Unit = withTempDir { dir ->
        val store = ContentStore(dir.resolve("content"))
        store.import(TestPacks.write(dir.resolve("p4"), 4))
        store.import(TestPacks.write(dir.resolve("p5"), 5))
        assertEquals(5, store.current()!!.version)
        assertThrows(ContentImportException::class.java) { store.import(TestPacks.write(dir.resolve("p2"), 2)) }
        assertThrows(ContentImportException::class.java) { store.import(TestPacks.write(dir.resolve("p5b"), 5)) }
        assertEquals(5, store.current()!!.version)
        store.import(TestPacks.write(dir.resolve("p2b"), 2), force = true)
        assertEquals(2, store.current()!!.version)
    }

    @Test fun forcedReimportSwapsThenDeletesTheOldCopy(): Unit = withTempDir { dir ->
        val store = ContentStore(dir.resolve("content"))
        store.import(TestPacks.write(dir.resolve("a"), 3))
        val (_, tagA) = store.manifestWithTag()!!
        val b = TestPacks.write(dir.resolve("b"), 3)
        Files.writeString(b.resolve("manifest.json"), Files.readString(b.resolve("manifest.json")).replace("2026-11-21T00:00:00Z", "2026-11-22T00:00:00Z"))
        store.import(b, force = true)
        val (bytes, tagB) = store.manifestWithTag()!!
        assertTrue("a changed manifest gets a new tag", tagA != tagB)
        assertTrue(String(bytes).contains("2026-11-22"))
        assertEquals(3, store.current()!!.version)
        val versionDirs = Files.list(dir.resolve("content")).use { l -> l.map { it.fileName.toString() }.filter { it.startsWith("3") }.toList() }
        assertEquals("the old copy is gone", 1, versionDirs.size)
        assertArrayEquals(TestPacks.LOOP, Files.readAllBytes(store.mediaFile("squat__female.mp4")!!))
    }

    @Test fun olderPointersStillWork(): Unit = withTempDir { dir ->
        val root = dir.resolve("content")
        val store = ContentStore(root)
        store.import(TestPacks.write(dir.resolve("a"), 2))
        val name = Files.readString(root.resolve("current"))
        Files.move(root.resolve(name), root.resolve("2"))
        Files.writeString(root.resolve("current"), "2")
        assertEquals(2, store.currentVersion())
        Files.writeString(root.resolve("current"), "../../etc")
        assertNull(store.currentVersion())
        assertNull(store.manifestWithTag())
    }

    @Test fun importRejectsShaMismatchAndMissingFiles(): Unit = withTempDir { dir ->
        val store = ContentStore(dir.resolve("content"))
        val bad = TestPacks.write(dir.resolve("bad"), 1, declaredLoopSha = "00".repeat(32))
        assertThrows(ContentImportException::class.java) { store.import(bad) }
        val missing = TestPacks.write(dir.resolve("missing"), 1).also { Files.delete(it.resolve("media/squat__female.jpg")) }
        assertThrows(ContentImportException::class.java) { store.import(missing) }
        assertNull(store.current())
        assertThrows(ContentImportException::class.java) { store.import(dir.resolve("nope")) }
    }

    @Test fun importRejectsUnsafeManifestPaths(): Unit = withTempDir { dir ->
        val p = TestPacks.write(dir.resolve("evil"), 1)
        val text = Files.readString(p.resolve("manifest.json")).replace("media/squat__female.jpg", "media/../../secret.jpg")
        Files.writeString(p.resolve("manifest.json"), text)
        assertThrows(ContentImportException::class.java) { ContentStore(dir.resolve("content")).import(p) }
    }

    @Test fun mediaFileRejectsTraversal(): Unit = withTempDir { dir ->
        val store = ContentStore(dir.resolve("content"))
        store.import(TestPacks.write(dir.resolve("pack"), 1))
        Files.writeString(dir.resolve("content/secret.txt"), "no")
        for (bad in listOf("../manifest.json", "../../secret.txt", "/etc/passwd", "a/../../x", "", ".", "a\\..\\b", "x\u0000.mp4")) {
            assertThrows(bad, BadMediaPath::class.java) { store.mediaFile(bad) }
        }
        assertNull(store.mediaFile("absent.mp4"))
    }
}
