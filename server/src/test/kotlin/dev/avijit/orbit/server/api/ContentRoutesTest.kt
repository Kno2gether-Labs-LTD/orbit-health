package dev.avijit.orbit.server.api

import dev.avijit.orbit.server.content.ContentStore
import dev.avijit.orbit.server.content.TestPacks
import dev.avijit.orbithealth.content.ContentPack
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ContentRoutesTest {
    private suspend fun ApiEnv.get(path: String, bearer: String?, vararg headers: Pair<String, String>): HttpResponse = client.get(path) {
        bearer?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        headers.forEach { (k, v) -> header(k, v) }
    }

    private fun ApiEnv.install(version: Int) {
        val content = ContentStore.forStore(store)
        val src = Files.createTempDirectory("pack")
        try { content.import(TestPacks.write(src, version)) } finally { src.toFile().deleteRecursively() }
    }

    @Test fun needsDeviceAuth() = withApi {
        install(1)
        assertEquals(HttpStatusCode.Unauthorized, get("/v1/content/manifest", null).status)
        assertEquals(HttpStatusCode.Unauthorized, get("/v1/content/media/squat__female.mp4", "bogus").status)
    }

    @Test fun noPackIs404() = withApi {
        val token = pairedDevice().deviceToken
        val r = get("/v1/content/manifest", token)
        assertEquals(HttpStatusCode.NotFound, r.status)
        assertEquals("""{"error":"no_content"}""", r.bodyAsText())
    }

    @Test fun manifestWithEtagAnd304() = withApi {
        install(4)
        val token = pairedDevice().deviceToken
        val r = get("/v1/content/manifest", token)
        assertEquals(HttpStatusCode.OK, r.status)
        val tag = r.headers[HttpHeaders.ETag]!!
        assertTrue(tag, Regex("\"[0-9a-f]{32}\"").matches(tag))
        assertEquals(4, ContentPack.parse(r.bodyAsText()).version)
        val same = get("/v1/content/manifest", token, HttpHeaders.IfNoneMatch to tag)
        assertEquals(HttpStatusCode.NotModified, same.status)
        assertEquals("", same.bodyAsText())
        assertEquals(HttpStatusCode.OK, get("/v1/content/manifest", token, HttpHeaders.IfNoneMatch to "\"4\"").status)
        install(5)
        val newer = get("/v1/content/manifest", token, HttpHeaders.IfNoneMatch to tag)
        assertEquals(HttpStatusCode.OK, newer.status)
        assertTrue(newer.headers[HttpHeaders.ETag] != tag)
        // The /api/v1 alias, like the other device routes.
        assertEquals(HttpStatusCode.OK, get("/api/v1/content/manifest", token).status)
    }

    @Test fun forcedReimportOfTheSameVersionReachesPhones() = withApi {
        install(4)
        val token = pairedDevice().deviceToken
        val tag = get("/v1/content/manifest", token).headers[HttpHeaders.ETag]!!
        val src = Files.createTempDirectory("pack")
        try {
            TestPacks.write(src, 4)
            Files.writeString(src.resolve("manifest.json"), Files.readString(src.resolve("manifest.json")).replace("2026-11-21T00:00:00Z", "2026-11-22T00:00:00Z"))
            ContentStore.forStore(store).import(src, force = true)
        } finally { src.toFile().deleteRecursively() }
        val r = get("/v1/content/manifest", token, HttpHeaders.IfNoneMatch to tag)
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("2026-11-22"))
    }

    @Test fun mediaWholeFileWithType() = withApi {
        install(1)
        val token = pairedDevice().deviceToken
        val r = get("/v1/content/media/squat__female.mp4", token)
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("video/mp4", r.headers[HttpHeaders.ContentType])
        assertEquals("bytes", r.headers[HttpHeaders.AcceptRanges])
        assertArrayEquals(TestPacks.LOOP, r.bodyAsBytes())
        val still = get("/v1/content/media/squat__female.jpg", token)
        assertEquals("image/jpeg", still.headers[HttpHeaders.ContentType])
        assertArrayEquals(TestPacks.STILL, still.bodyAsBytes())
        assertEquals(HttpStatusCode.NotFound, get("/v1/content/media/absent.mp4", token).status)
    }

    @Test fun rangeRequestReturns206() = withApi {
        install(1)
        val token = pairedDevice().deviceToken
        val size = TestPacks.LOOP.size
        val r = get("/v1/content/media/squat__female.mp4", token, HttpHeaders.Range to "bytes=100-199")
        assertEquals(HttpStatusCode.PartialContent, r.status)
        assertEquals("bytes 100-199/$size", r.headers[HttpHeaders.ContentRange])
        assertArrayEquals(TestPacks.LOOP.copyOfRange(100, 200), r.bodyAsBytes())
        val open = get("/v1/content/media/squat__female.mp4", token, HttpHeaders.Range to "bytes=4990-")
        assertEquals("bytes 4990-${size - 1}/$size", open.headers[HttpHeaders.ContentRange])
        assertArrayEquals(TestPacks.LOOP.copyOfRange(4990, size), open.bodyAsBytes())
        val suffix = get("/v1/content/media/squat__female.mp4", token, HttpHeaders.Range to "bytes=-10")
        assertArrayEquals(TestPacks.LOOP.copyOfRange(size - 10, size), suffix.bodyAsBytes())
        val beyond = get("/v1/content/media/squat__female.mp4", token, HttpHeaders.Range to "bytes=9000-9999")
        assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, beyond.status)
        assertEquals("bytes */$size", beyond.headers[HttpHeaders.ContentRange])
    }

    @Test fun dashboardShowsPackVersionAndSize() = dev.avijit.orbit.server.web.withDashboard {
        val b = dev.avijit.orbit.server.web.Browser(this)
        b.login()
        assertFalse(b.get("/devices").bodyAsText().contains("Content pack"))
        install(6)
        val html = b.get("/devices").bodyAsText()
        assertTrue(html, Regex("Content pack v6 · 1 exercises · [0-9.]+ MB").containsMatchIn(html))
    }

    @Test fun traversalRejected() = withApi {
        install(1)
        Files.writeString(store.dbPath.toAbsolutePath().parent.resolve("content/secret.txt"), "TOPSECRET")
        val token = pairedDevice().deviceToken
        for (p in listOf("..%2Fmanifest.json", "%2e%2e/%2e%2e/secret.txt", "..%2F..%2Forbit.db", "a%5C..%5Cb", "..%2F..%2Fsecret.txt")) {
            val r = get("/v1/content/media/$p", token)
            assertEquals(p, HttpStatusCode.BadRequest, r.status)
            assertFalse(p, "TOPSECRET" in r.bodyAsText())
        }
    }
}
