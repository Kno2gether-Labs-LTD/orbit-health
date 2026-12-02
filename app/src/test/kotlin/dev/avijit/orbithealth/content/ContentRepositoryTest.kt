package dev.avijit.orbithealth.content

import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** A scripted server: a manifest per version and media bytes by manifest path. */
class FakeSource : ContentSource {
    var pack: ContentPack? = null
    val files = mutableMapOf<String, ByteArray>()
    /** Served instead of the real bytes for these paths (a corrupted download). */
    val corrupt = mutableSetOf<String>()
    val fetched = mutableListOf<String>()
    var manifestCalls = 0
    var lastEtag: String? = null
    var offline = false

    override suspend fun manifest(etag: String?): ManifestResult {
        manifestCalls++
        lastEtag = etag
        if (offline) throw IOException("offline")
        val p = pack ?: return ManifestResult.NoContent
        val tag = "\"${p.version}\""
        return if (etag == tag) ManifestResult.NotModified else ManifestResult.Fresh(ContentJson.encodeToString(ContentPack.serializer(), p), tag)
    }

    val limits = mutableMapOf<String, Long>()

    override suspend fun media(path: String, out: File, maxBytes: Long) {
        fetched += path
        limits[path] = maxBytes
        if (offline) throw IOException("offline")
        val bytes = files[path] ?: throw IOException("404")
        out.writeBytes(if (path in corrupt) bytes.reversedArray() + 1 else bytes)
    }
}

class ContentRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ref(id: String, g: String, loop: ByteArray?, still: ByteArray) = MediaRef(
        loop?.let { "media/${id}__$g.mp4" }, "media/${id}__$g.jpg", loop?.size?.toLong() ?: 0, loop?.let(::sha) ?: "", still.size.toLong(), sha(still),
    )

    private fun exercise(id: String, media: Map<Gender, MediaRef>) = ExerciseDef(
        id, id, "strength", "squat", emptyList(), setOf("none"), setOf("home"), Level.BEGINNER, Impact.LOW, true, true, true,
        listOf("a", "b", "c"), media,
    )

    private val loopF = ByteArray(1000) { 1 }
    private val stillF = ByteArray(100) { 2 }
    private val stillM = ByteArray(100) { 3 }

    private fun pack(version: Int, vararg extra: ExerciseDef) = ContentPack(
        version, "t", listOf(
            exercise("squat", mapOf(Gender.FEMALE to ref("squat", "female", loopF, stillF), Gender.MALE to ref("squat", "male", null, stillM))),
        ) + extra, emptyList(), emptyList(), emptyList(),
    )

    private val starter = pack(1)
    private fun source(version: Int = 2) = FakeSource().apply {
        pack = pack(version)
        files["media/squat__female.mp4"] = loopF
        files["media/squat__female.jpg"] = stillF
        files["media/squat__male.jpg"] = stillM
    }

    private fun repo(src: ContentSource?, dir: File = tmp.root, cap: Long = 600_000_000) =
        ContentRepository({ src }, dir, { starter }, cap)

    @Test fun noServerUsesTheStarterPack() = runTest {
        val r = repo(null)
        assertEquals(1, r.pack.value.version)
        assertEquals(RefreshResult.NoServer, r.refresh())
        assertEquals(1, r.pack.value.version)
        assertEquals(MediaFiles(null, null), r.ensureMedia("squat", Gender.FEMALE))
    }

    @Test fun newerVersionReplacesAndSurvivesRestart() = runTest {
        val src = source(2)
        val r = repo(src)
        assertEquals(RefreshResult.Updated(2), r.refresh())
        assertEquals(2, r.pack.value.version)
        // A new repository over the same cache starts from the cached pack.
        assertEquals(2, repo(null).pack.value.version)
    }

    @Test fun aServerPackWithoutEquipmentUsesTheStarters() = runTest {
        val kit = listOf(EquipmentDef("treadmill", "Treadmill", "Cardio", listOf("running machine"), setOf("home"), 1))
        val r = ContentRepository({ source(2) }, tmp.root, { starter.copy(equipment = kit) })
        assertEquals(kit, r.pack.value.equipment)
        r.refresh()
        assertEquals(2, r.pack.value.version)
        assertEquals(kit, r.pack.value.equipment)
    }

    @Test fun sameEtagIsANoOp() = runTest {
        val src = source(2)
        val r = repo(src)
        r.refresh()
        assertEquals(RefreshResult.Unchanged, r.refresh())
        assertEquals("\"2\"", src.lastEtag)
        assertEquals(2, r.pack.value.version)
    }

    @Test fun olderOrBrokenManifestNeverReplaces() = runTest {
        val src = source(2)
        val r = repo(src)
        r.refresh()
        src.pack = pack(1)
        assertEquals(RefreshResult.Unchanged, r.refresh())
        assertEquals(2, r.pack.value.version)
        val broken = object : ContentSource {
            override suspend fun manifest(etag: String?) = ManifestResult.Fresh("{not json", "\"9\"")
            override suspend fun media(path: String, out: File, maxBytes: Long) = throw IOException()
        }
        assertTrue(repo(broken).refresh() is RefreshResult.Failed)
        assertEquals(2, repo(broken).pack.value.version)
        src.offline = true
        assertTrue(r.refresh() is RefreshResult.Failed)
        assertEquals(2, r.pack.value.version)
    }

    @Test fun aDifferentPackAtTheSameVersionReplaces() = runTest {
        val src = source(2)
        val r = repo(src)
        r.refresh()
        val reimported = pack(2, exercise("row", emptyMap()))
        val tagged = object : ContentSource by src {
            override suspend fun manifest(etag: String?) = ManifestResult.Fresh(ContentJson.encodeToString(ContentPack.serializer(), reimported), "\"new\"")
        }
        val r2 = repo(tagged)
        assertEquals(RefreshResult.Updated(2), r2.refresh())
        assertNotNull(r2.pack.value.exercise("row"))
        assertEquals("the same pack again is no change", RefreshResult.Unchanged, r2.refresh())
    }

    @Test fun storageErrorsAreResultsNotExceptions() = runTest {
        val notADir = tmp.newFile("cache-is-a-file")
        val r = repo(source(2), notADir)
        assertEquals(RefreshResult.Failed("io"), r.refresh())
        assertEquals(1, r.pack.value.version)
        assertEquals(MediaFiles(null, null), r.ensureMedia("squat", Gender.FEMALE))
        r.lease("squat", Gender.FEMALE).use { assertEquals(MediaFiles(null, null), it.files) }
    }

    @Test fun downloadsAreBoundedByTheManifestSize() = runTest {
        val src = source()
        val r = repo(src)
        r.refresh()
        r.ensureMedia("squat", Gender.FEMALE)
        assertEquals(loopF.size + ContentRepository.DOWNLOAD_MARGIN, src.limits["media/squat__female.mp4"])
        assertEquals(stillF.size + ContentRepository.DOWNLOAD_MARGIN, src.limits["media/squat__female.jpg"])
    }

    @Test fun leftoverPartialDownloadsAreRemoved() = runTest {
        val part = File(tmp.root, "tmp/media123.part").apply { parentFile.mkdirs(); writeBytes(ByteArray(500)) }
        val r = repo(null)
        assertFalse(part.exists())
        assertEquals(0L, r.cachedBytes())
    }

    @Test fun serverWithoutAPackKeepsTheStarter() = runTest {
        val src = FakeSource()
        val r = repo(src)
        assertEquals(RefreshResult.Unchanged, r.refresh())
        assertEquals(1, r.pack.value.version)
    }

    @Test fun ensureMediaFetchesVerifiesAndCaches() = runTest {
        val src = source()
        val r = repo(src)
        r.refresh()
        val m = r.ensureMedia("squat", Gender.FEMALE)
        assertArrayEquals(loopF, m.loop!!.readBytes())
        assertArrayEquals(stillF, m.still!!.readBytes())
        val n = src.fetched.size
        assertEquals(m, r.ensureMedia("squat", Gender.FEMALE))
        assertEquals("cached: no second download", n, src.fetched.size)
        // Works from the cache once offline.
        src.offline = true
        assertNotNull(r.ensureMedia("squat", Gender.FEMALE).loop)
    }

    @Test fun shaMismatchDeletesTheFileAndRetriesNextCall() = runTest {
        val src = source()
        src.corrupt += "media/squat__female.mp4"
        val r = repo(src)
        r.refresh()
        val m = r.ensureMedia("squat", Gender.FEMALE)
        assertNull(m.loop)
        assertNotNull("the still is the fallback", m.still)
        assertFalse(File(tmp.root, "media/squat__female.mp4").exists())
        assertTrue(tmp.root.walk().none { it.isFile && it.name.contains("squat__female.mp4") })
        src.corrupt.clear()
        assertNotNull("re-fetched on the next call", r.ensureMedia("squat", Gender.FEMALE).loop)
        assertEquals(2, src.fetched.count { it == "media/squat__female.mp4" })
    }

    @Test fun missingLoopPlaysTheOtherAthletesLoop() = runTest {
        val src = source()
        val r = repo(src)
        r.refresh()
        val m = r.ensureMedia("squat", Gender.MALE)
        assertArrayEquals("the female loop plays", loopF, m.loop!!.readBytes())
        assertArrayEquals("with its own still, so the header matches", stillF, m.still!!.readBytes())
    }

    @Test fun thumbnailsKeepTheChosenAthletesStill() = runTest {
        val src = source()
        val r = repo(src)
        r.refresh()
        r.lease("squat", Gender.MALE, loop = false).use { l ->
            assertNull(l.files.loop)
            assertArrayEquals(stillM, l.files.still!!.readBytes())
        }
        assertFalse("a thumbnail never downloads a loop", src.fetched.any { it.endsWith(".mp4") })
    }

    @Test fun noLoopForEitherAthleteGivesTheChosenStill() = runTest {
        val src = source()
        src.pack = pack(2, exercise("plank", mapOf(Gender.FEMALE to ref("plank", "female", null, stillF), Gender.MALE to ref("plank", "male", null, stillM))))
        src.files["media/plank__female.jpg"] = stillF
        src.files["media/plank__male.jpg"] = stillM
        val r = repo(src)
        r.refresh()
        val m = r.ensureMedia("plank", Gender.MALE)
        assertNull(m.loop)
        assertArrayEquals(stillM, m.still!!.readBytes())
    }

    @Test fun missingGenderFallsBackToTheOtherAthlete() = runTest {
        val src = source()
        src.pack = pack(2, exercise("row", mapOf(Gender.FEMALE to ref("squat", "female", loopF, stillF))))
        val r = repo(src)
        r.refresh()
        assertNotNull(r.ensureMedia("row", Gender.MALE).still)
        assertEquals(MediaFiles(null, null), r.ensureMedia("unknown", Gender.MALE))
    }

    @Test fun lruEvictsTheLeastRecentlyUsedOverTheCap() = runTest {
        val a = ByteArray(400) { 4 }
        val b = ByteArray(400) { 5 }
        val c = ByteArray(400) { 6 }
        val src = FakeSource().apply {
            pack = ContentPack(
                2, "t",
                listOf("a" to a, "b" to b, "c" to c).map { (id, bytes) -> exercise(id, mapOf(Gender.FEMALE to ref(id, "female", null, bytes))) },
                emptyList(), emptyList(), emptyList(),
            )
            files["media/a__female.jpg"] = a; files["media/b__female.jpg"] = b; files["media/c__female.jpg"] = c
        }
        val r = repo(src, cap = 1000)
        r.refresh()
        r.ensureMedia("a", Gender.FEMALE)
        r.ensureMedia("b", Gender.FEMALE)
        r.ensureMedia("a", Gender.FEMALE) // a is now more recent than b
        r.ensureMedia("c", Gender.FEMALE)
        assertTrue(File(tmp.root, "media/a__female.jpg").exists())
        assertFalse("b was least recently used", File(tmp.root, "media/b__female.jpg").exists())
        assertTrue(File(tmp.root, "media/c__female.jpg").exists())
        assertTrue(r.cachedBytes() <= 1000)
    }

    private fun threeStills(): FakeSource {
        val a = ByteArray(400) { 4 }
        val b = ByteArray(400) { 5 }
        val c = ByteArray(400) { 6 }
        return FakeSource().apply {
            pack = ContentPack(
                2, "t",
                listOf("a" to a, "b" to b, "c" to c).map { (id, bytes) -> exercise(id, mapOf(Gender.FEMALE to ref(id, "female", null, bytes))) },
                emptyList(), emptyList(), emptyList(),
            )
            files["media/a__female.jpg"] = a; files["media/b__female.jpg"] = b; files["media/c__female.jpg"] = c
        }
    }

    @Test fun leasedFilesAreNeverEvicted() = runTest {
        val r = repo(threeStills(), cap = 1000)
        r.refresh()
        val lease = r.lease("a", Gender.FEMALE)
        r.ensureMedia("b", Gender.FEMALE)
        r.ensureMedia("c", Gender.FEMALE)
        assertTrue("a is the oldest but leased", lease.files.still!!.exists())
        assertFalse(File(tmp.root, "media/b__female.jpg").exists())
        lease.close()
        lease.close()
        r.ensureMedia("b", Gender.FEMALE)
        assertFalse("released: evictable again", File(tmp.root, "media/a__female.jpg").exists())
        assertTrue(r.useMedia("c", Gender.FEMALE) { it.still!!.exists() })
    }

    @Test fun prefetchStopsAtTheCap() = runTest {
        val src = threeStills()
        val r = repo(src, cap = 1000)
        r.refresh()
        assertFalse(r.prefetch(listOf("a", "b", "c"), Gender.FEMALE))
        assertTrue(r.cachedBytes() <= 1000)
        assertTrue(File(tmp.root, "media/a__female.jpg").exists())
        assertTrue(File(tmp.root, "media/b__female.jpg").exists())
        assertFalse("media/c__female.jpg" in src.fetched)
    }

    @Test fun prefetchFetchesEveryListedExercise() = runTest {
        val src = source()
        val r = repo(src)
        r.refresh()
        assertTrue(r.prefetch(listOf("squat", "nope"), Gender.FEMALE))
        assertTrue("media/squat__female.mp4" in src.fetched)
        assertTrue("media/squat__female.jpg" in src.fetched)
    }

    @Test fun unsafeManifestPathsAreNeverWritten() = runTest {
        val evil = MediaRef(null, "media/../../evil.jpg", 0, "", 3, sha(byteArrayOf(1, 2, 3)))
        val src = FakeSource().apply {
            pack = ContentPack(2, "t", listOf(exercise("x", mapOf(Gender.FEMALE to evil))), emptyList(), emptyList(), emptyList())
            files["media/../../evil.jpg"] = byteArrayOf(1, 2, 3)
        }
        val dir = File(tmp.root, "cache")
        val r = repo(src, dir)
        r.refresh()
        assertNull(r.ensureMedia("x", Gender.FEMALE).still)
        assertFalse(File(tmp.root, "evil.jpg").exists())
        assertTrue(src.fetched.isEmpty())
    }

    @Test fun theRefresherInstallsANewerServerPackOverTheStarterAndSwallowsFailures() = kotlinx.coroutines.runBlocking {
        val src = source(3)
        val r = repo(src)
        assertEquals(1, r.pack.value.version)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val logs = java.util.Collections.synchronizedList(mutableListOf<String>())
        val refresher = ContentRefresher(scope, { r.refresh() }, log = { logs += it })
        refresher.request()
        kotlinx.coroutines.withTimeout(5_000) { r.pack.first { it.version == 3 } }
        // Offline later: quiet, the pack stays.
        src.offline = true
        val failing = ContentRefresher(scope, { error("boom") }, log = { logs += it })
        failing.request()
        refresher.request()
        kotlinx.coroutines.withTimeout(5_000) { while (logs.none { "failed" in it }) kotlinx.coroutines.delay(10) }
        assertEquals(3, r.pack.value.version)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
}
