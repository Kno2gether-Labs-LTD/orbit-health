package dev.avijit.orbithealth.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.SampleRepository
import dev.avijit.orbithealth.sync.BreathingSection
import dev.avijit.orbithealth.sync.CoachGoalsDto
import dev.avijit.orbithealth.sync.CoachSection
import dev.avijit.orbithealth.sync.FoodEntryDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.sync.WaistDto
import dev.avijit.orbithealth.sync.WeighInDto
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The opt-in protocol-2 push (Sam's weigh-ins, food, plan and nights) against a new and an old server. */
@RunWith(RobolectricTestRunner::class)
class ServerSyncProtocol2Test {
    private val cert = HeldCertificate.Builder().commonName("Orbit Server").addSubjectAlternativeName("orbit.invalid").build()
    private val pin = PinnedTls.fingerprint(cert.certificate)
    private val web = MockWebServer()
    private val ingests = ConcurrentLinkedQueue<IngestBatch>()
    @Volatile private var stateBody = """{"lastEpochMsByMetric":{},"protocol":2}"""
    /** A protocol-1 server refuses the new scope names. */
    @Volatile private var oldServer = false

    private val now = Instant.parse("2026-11-20T12:00:00Z")
    private val clock = MutableClock(now)
    private val today = LocalDate.parse("2026-11-20")
    private lateinit var db: OrbitDatabase
    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var store: ServerStore
    private lateinit var sync: ServerSync
    private lateinit var server: ServerRepository

    private val box = object : SecretBox {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }

    /** Sam's phone: weigh-ins (row id = index + 1), food, a coach snapshot and a breathing summary. */
    private inner class Phone(private val repo: SampleRepository) : ServerSyncSource by RepositorySyncSource(repo) {
        val weighIns = mutableListOf<WeighInDto>()
        val food = mutableListOf<FoodEntryDto>()
        var goals = CoachGoalsDto(listOf("LOSE_FAT"), kcalTarget = 2100)
        var weighInsAsked = mutableListOf<Long>()
        val pending = mutableListOf<Tombstone>()
        override suspend fun tombstones(limit: Int) = pending.take(limit)
        override suspend fun clearTombstones(ids: List<Long>) { pending.removeAll { it.id in ids } }
        override suspend fun weighInMaxRowId() = weighIns.size.toLong().takeIf { it > 0 }
        override suspend fun weighInEarliestAfterRow(afterId: Long) = weighIns.drop(afterId.toInt()).minOfOrNull { it.epochMs }
        override suspend fun weighInsFrom(fromMs: Long): List<WeighInDto> { weighInsAsked += fromMs; return weighIns.filter { it.epochMs >= fromMs }.sortedBy { it.epochMs } }
        override suspend fun waist() = WaistDto("2026-11-18", 84.0)
        override suspend fun foodMaxRowId() = food.size.toLong().takeIf { it > 0 }
        override suspend fun foodEarliestDayAfterRow(afterId: Long) = food.drop(afterId.toInt()).minOfOrNull { LocalDate.parse(it.date) }
        override suspend fun foodFrom(from: LocalDate) = food.filter { LocalDate.parse(it.date) >= from }.sortedBy { it.date }
        override suspend fun coach(fromDay: LocalDate) = CoachSection(clock.millis(), goals)
        override suspend fun breathing() = BreathingSection(clock.millis(), 4, 10)
    }
    private lateinit var phone: Phone

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = OrbitDatabase.inMemory(ctx)
        dir = File(ctx.noBackupFilesDir, "server-p2-test").apply { deleteRecursively(); mkdirs() }
        web.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/pair" -> json("""{"deviceToken":"secret-device-token","deviceId":"d1","serverName":"Home Mac","scopes":["heart","sleep","activity","stress","spo2","profile"]}""")
                "/v1/state" -> json(stateBody)
                "/v1/ingest" -> {
                    ingests += ServerClient.json.decodeFromString(IngestBatch.serializer(), request.body.readUtf8())
                    json("""{"samplesNew":0,"samplesDup":0,"sleepNew":0,"sleepDup":0}""")
                }
                "/v1/devices/me/scopes" -> {
                    val body = request.body.readUtf8()
                    if (oldServer && Scope.OPT_IN.any { "\"${it.wire}\"" in body }) json("""{"error":"unknown_scope"}""", 400) else json(body)
                }
                else -> json("""{"error":"not_found"}""", 404)
            }
        }
        web.start()
        val recorder = NetworkRecorder { }
        phone = Phone(SampleRepository(db))
        store = ServerStore(File(dir, "server.bin"), box)
        sync = ServerSync(store, { ServerClient(it, PinnedTls.client(it.fingerprint!!), recorder, clock) }, phone, { null }, scope, clock, zone = { "Europe/London" })
        server = ServerRepository(store, sync, { PinnedTls.client(it) }, recorder, null, { "Pixel 9" }, clock, { "Europe/London" })
        phone.weighIns += listOf(WeighInDto(now.minusSeconds(20 * 86_400).toEpochMilli(), 74.0), WeighInDto(now.minusSeconds(86_400).toEpochMilli(), 72.5))
        phone.food += FoodEntryDto("2026-11-20", now.toEpochMilli(), "LUNCH", "Soup", "1 bowl", 210)
    }

    @After fun tearDown() {
        scope.cancel(); web.shutdown(); db.close(); dir.deleteRecursively()
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun link() = "orbit://pair?u=${java.net.URLEncoder.encode(web.url("/").toString().trimEnd('/'), "UTF-8")}&fp=$pin&t=one-time-token&n=Home+Mac"

    private suspend fun pairQuietly() {
        server.pair(link())
        withTimeout(5_000) { while (sync.lastResult.value == null) delay(10) }
        ingests.clear()
    }

    private fun sections() = ingests.filter { it.body != null || it.nutrition != null || it.coach != null || it.breathing != null }

    @Test fun anExistingPairingSendsNothingNew() = runBlocking {
        pairQuietly()
        assertEquals(Scope.PAIRING_DEFAULT, server.current()!!.scopes)
        assertTrue(sync.syncNow()!!.ok)
        assertTrue(sections().isEmpty())
    }

    @Test fun grantingBodySendsAllWeighInsThenAWindow() = runBlocking {
        pairQuietly()
        server.setScopes(Scope.PAIRING_DEFAULT + Scope.BODY)
        val r = sync.syncNow()!!
        assertTrue(r.error, r.ok)
        val first = sections().single().body!!
        assertTrue("the first push of a pairing only adds", first.additive)
        assertEquals("clamped to the oldest row sent", phone.weighIns.first().epochMs, first.fromMs)
        assertEquals("and to now, never unbounded", now.toEpochMilli(), first.toMs)
        assertEquals(2, first.weighIns.size)
        assertEquals(WaistDto("2026-11-18", 84.0), first.waist)
        assertEquals(2, r.extrasSent)
        assertNull("nothing else was granted", ingests.firstOrNull { it.nutrition != null || it.coach != null })

        // The server now holds them: the next push re-sends only the last week (deletions reach the server).
        ingests.clear()
        stateBody = """{"lastEpochMsByMetric":{},"protocol":2,"lastWeighInMs":${phone.weighIns.last().epochMs}}"""
        sync.syncNow()
        val second = sections().single().body!!
        assertFalse(second.additive)
        assertEquals("the oldest row in the window, not the window's start", phone.weighIns.last().epochMs, second.fromMs)
        assertEquals(1, second.weighIns.size)

        // A weigh-in the scale kept for weeks and sent late widens the window back to it.
        ingests.clear()
        phone.weighIns += WeighInDto(now.minusSeconds(30 * 86_400).toEpochMilli(), 75.0, offline = true, source = "OFFLINE")
        sync.syncNow()
        assertEquals(now.minusSeconds(30 * 86_400).toEpochMilli(), sections().single().body!!.fromMs)
    }

    @Test fun nutritionCoachAndBreathingOnceGranted() = runBlocking {
        pairQuietly()
        server.setScopes(Scope.PAIRING_DEFAULT + Scope.NUTRITION + Scope.COACH + Scope.BREATHING)
        sync.syncNow()
        val food = sections().mapNotNull { it.nutrition }.single()
        assertEquals("2026-11-20", food.fromDate)
        assertTrue(food.additive)
        assertEquals(listOf("Soup"), food.entries.map { it.name })
        assertNotNull(sections().mapNotNull { it.coach }.single().goals)
        assertNotNull(sections().mapNotNull { it.breathing }.singleOrNull())

        // Unchanged coach and breathing are not re-sent while the server has them.
        ingests.clear()
        stateBody = """{"lastEpochMsByMetric":{},"protocol":2,"lastFoodDate":"2026-11-20","coachUpdatedMs":1,"breathingComputedMs":1}"""
        clock.advance(60_000)
        sync.syncNow()
        val again = sections().mapNotNull { it.nutrition }.single()
        assertEquals("2026-11-20", again.fromDate); assertFalse(again.additive)
        assertTrue(sections().none { it.coach != null || it.breathing != null })
        phone.goals = phone.goals.copy(kcalTarget = 1900)
        sync.syncNow()
        assertEquals(1900, sections().mapNotNull { it.coach }.single().goals!!.kcalTarget)
    }

    @Test fun anOldServerRefusesTheNewScopesAndGetsNothingNew() = runBlocking {
        oldServer = true
        pairQuietly()
        try {
            server.setScopes(Scope.PAIRING_DEFAULT + Scope.BODY)
            fail("expected ScopeUnsupported")
        } catch (e: ScopeUnsupported) {
            // expected
        }
        assertEquals(Scope.PAIRING_DEFAULT, server.current()!!.scopes)
        sync.syncNow()
        assertTrue(sections().isEmpty())
    }

    @Test fun chunksNeverSplitATimestamp() {
        val rows = listOf(1, 1, 2, 2, 2, 3)
        assertEquals(listOf(listOf(1, 1), listOf(2, 2, 2), listOf(3)), ServerSync.chunkByKey(rows, 2) { it })
        val chunks = ServerSync.chunkByKey(rows, 2) { it }
        assertTrue(chunks.zipWithNext().all { (a, b) -> a.last() != b.first() })
        assertEquals(rows, chunks.flatten())
    }

    @Test fun aFreshPairingAgainstAServerWithDataOnlyAdds() = runBlocking {
        // The server already holds weigh-ins and food (an earlier phone); this phone has no cursor for the pairing.
        stateBody = """{"lastEpochMsByMetric":{},"protocol":2,"lastWeighInMs":1,"lastFoodDate":"2026-01-01"}"""
        pairQuietly()
        server.setScopes(Scope.PAIRING_DEFAULT + Scope.BODY + Scope.NUTRITION)
        phone.weighIns.clear(); phone.food.clear() // a reinstalled phone with nothing yet
        sync.syncNow()
        assertTrue("no empty or unbounded window is ever sent", sections().none { it.body?.weighIns?.isEmpty() == true && it.body?.additive == false })
        assertTrue(sections().none { it.nutrition != null })
        assertTrue(sections().all { (it.body?.toMs ?: 0) != Long.MAX_VALUE })
    }

    @Test fun tombstonesGoWithThePushAndAreClearedOnceAcked() = runBlocking {
        pairQuietly()
        server.setScopes(Scope.PAIRING_DEFAULT + Scope.BODY)
        phone.pending += listOf(Tombstone(1, "weigh_in", "aaaa1111bbbb2222"), Tombstone(2, "food", "cccc3333dddd4444"))
        sync.syncNow()
        val sent = ingests.flatMap { it.deletions.orEmpty() }
        assertEquals("only kinds this pairing shares", listOf("aaaa1111bbbb2222"), sent.map { it.uid })
        assertEquals(listOf(2L), phone.pending.map { it.id })
    }
}
