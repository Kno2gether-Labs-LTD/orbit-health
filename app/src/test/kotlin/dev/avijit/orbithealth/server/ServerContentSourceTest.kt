package dev.avijit.orbithealth.server

import dev.avijit.orbithealth.content.ManifestResult
import dev.avijit.orbithealth.data.NetworkLogEntity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The content endpoints over the pinned client (`/v1/content/manifest`, `/v1/content/media/{file}`). */
class ServerContentSourceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cert = HeldCertificate.Builder().commonName("Orbit Server").addSubjectAlternativeName("orbit.invalid").build()
    private val web = MockWebServer()
    private val logged = mutableListOf<NetworkLogEntity>()

    @Before fun setUp() {
        web.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        web.start()
    }

    @After fun tearDown() = web.shutdown()

    private fun source(): ServerContentSource {
        val pin = PinnedTls.fingerprint(cert.certificate)
        val server = PairedServer(web.url("/").toString().trimEnd('/'), pin, "device-token-123", "dev-1", "Box", setOf("heart"))
        return ServerContentSource(ServerClient(server, PinnedTls.client(pin), { logged += it }))
    }

    @Test fun manifestFreshNotModifiedAndNoContent() = runBlocking {
        web.enqueue(MockResponse().setHeader("ETag", "\"3\"").setBody("""{"version":3}"""))
        web.enqueue(MockResponse().setResponseCode(304))
        web.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"no_content"}"""))
        val s = source()
        assertEquals(ManifestResult.Fresh("""{"version":3}""", "\"3\""), s.manifest(null))
        val first = web.takeRequest()
        assertEquals("/v1/content/manifest", first.path)
        assertEquals("Bearer device-token-123", first.getHeader("Authorization"))
        assertEquals(null, first.getHeader("If-None-Match"))
        assertEquals(ManifestResult.NotModified, s.manifest("\"3\""))
        assertEquals("\"3\"", web.takeRequest().getHeader("If-None-Match"))
        assertEquals(ManifestResult.NoContent, s.manifest(null))
        assertEquals(listOf("content_manifest"), logged.map { it.purpose }.distinct())
    }

    @Test fun mediaStreamsToTheFileUnderItsOwnPath() = runBlocking {
        val bytes = ByteArray(300_000) { (it % 7).toByte() }
        web.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val out = tmp.newFile()
        source().media("media/squat__female.mp4", out, bytes.size.toLong())
        assertArrayEquals(bytes, out.readBytes())
        assertEquals("/v1/content/media/squat__female.mp4", web.takeRequest().path)
        assertTrue(logged.single().ok)
        assertEquals("content_media", logged.single().purpose)
    }

    @Test fun mediaLargerThanAllowedIsCutOff() = runBlocking {
        web.enqueue(MockResponse().setBody(Buffer().write(ByteArray(300_000))))
        web.enqueue(MockResponse().setBody(Buffer().write(ByteArray(300_000))).removeHeader("Content-Length").setChunkedBody(Buffer().write(ByteArray(300_000)), 4096))
        val out = tmp.newFile()
        for (i in 1..2) {
            try {
                source().media("media/big.mp4", out, 100_000)
                fail("over the limit must fail")
            } catch (e: ServerHttpError) {
                assertEquals("too_large", e.code)
            }
            assertTrue(out.length() <= 100_000)
        }
    }

    @Test fun mediaErrorsThrowAndUnsafePathsNeverLeave() = runBlocking {
        web.enqueue(MockResponse().setResponseCode(404))
        val out = tmp.newFile()
        try {
            source().media("media/absent.mp4", out, 100)
            fail()
        } catch (e: IOException) {
        } catch (e: ServerException) {
        }
        assertFalse(logged.single().ok)
        try {
            source().media("../orbit.db", File(tmp.root, "x"), 100)
            fail()
        } catch (e: IllegalArgumentException) {
        }
        assertEquals(1, web.requestCount)
    }
}
