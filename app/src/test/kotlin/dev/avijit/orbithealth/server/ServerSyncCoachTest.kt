package dev.avijit.orbithealth.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.platform.TrainingChanges
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.data.SampleRepository
import dev.avijit.orbithealth.sync.DeletionDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProgramDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.sync.WorkoutSessionDto
import dev.avijit.orbithealth.sync.WorkoutSetDto
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The 0.9 coach push and pulls (training, programme, proposals, acks, memory) against a mock server. Synthetic ("Sam"). */
@RunWith(RobolectricTestRunner::class)
class ServerSyncCoachTest {
    private val cert = HeldCertificate.Builder().commonName("Orbit Server").addSubjectAlternativeName("orbit.invalid").build()
    private val pin = PinnedTls.fingerprint(cert.certificate)
    private val web = MockWebServer()
    private val ingests = ConcurrentLinkedQueue<IngestBatch>()
    private val requests = ConcurrentLinkedQueue<String>()
    @Volatile private var stateBody = """{"lastEpochMsByMetric":{},"protocol":2,"supportedScopes":["heart","training","coach_memory"],"proposalsSeq":7,"memorySeq":3}"""
    @Volatile private var ackCode = 200
    private val acksSeen = ConcurrentLinkedQueue<String>()
    private val reviews = ConcurrentLinkedQueue<String>()

    private val now = Instant.parse("2026-11-23T08:00:00Z")
    private val clock = MutableClock(now)
    private lateinit var db: OrbitDatabase
    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var store: ServerStore
    private lateinit var sync: ServerSync

    private val box = object : SecretBox {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }

    private class FakeCoach : CoachSyncSource {
        val sessions = mutableListOf(WorkoutSessionDto("w0000001", 1_000, 2_000, "p1", "s1", "HOME", "SOLID"))
        val sets = mutableListOf(WorkoutSetDto("t0000001", "w0000001", "goblet_squat", 0, 10, 12.0, 7))
        var program: ProgramDto? = ProgramDto("p1", "home_no_kit", "Home", "2026-11-23", 6, emptyList(), 2)
        val facts = mutableListOf(MemoryFactDto("fact0001", "Trains before work", createdAt = 1, updatedAt = 2))
        val pushedFacts = mutableListOf<MemoryFactDto>()
        val received = mutableListOf<ProposalDto>()
        val receivedFacts = mutableListOf<MemoryFactDto>()
        val acks = mutableListOf("prop-aaaa1111" to "APPLIED", "prop-gone0001" to "DECLINED")
        val asked = mutableListOf<Long>()
        var repushed = 0
        override suspend fun repushFacts() { repushed++ }

        override suspend fun trainingChangedAfter(afterMs: Long, limit: Int): TrainingChanges {
            asked += afterMs
            return if (afterMs >= 2_000) TrainingChanges(emptyList(), emptyList(), afterMs, false) else TrainingChanges(sessions, sets, 2_000, false)
        }
        override suspend fun activeProgramDto() = program
        override suspend fun unpushedFacts(limit: Int) = facts.toList()
        override suspend fun factsPushed(facts: List<MemoryFactDto>) { pushedFacts += facts; this.facts.removeAll(facts) }
        override suspend fun receiveProposals(remote: List<ProposalDto>) { received += remote }
        override suspend fun receiveMemory(remote: List<MemoryFactDto>) { receivedFacts += remote }
        override suspend fun unackedProposals(limit: Int) = acks.toList()
        override suspend fun proposalAcked(id: String, status: String) { acks.remove(id to status) }
    }

    private val coach = FakeCoach()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = OrbitDatabase.inMemory(ctx)
        dir = File(ctx.noBackupFilesDir, "server-coach-test").apply { deleteRecursively(); mkdirs() }
        web.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requests += "${request.method} $path"
                return when {
                    path == "/v1/state" -> json(stateBody)
                    path == "/v1/coach/review" -> { reviews += request.body.readUtf8(); json("""{"proposals":[],"source":"rules"}""") }
                    path == "/v1/ingest" -> {
                        ingests += ServerClient.json.decodeFromString(IngestBatch.serializer(), request.body.readUtf8())
                        json("""{"samplesNew":0,"samplesDup":0,"sleepNew":0,"sleepDup":0}""")
                    }
                    path.startsWith("/v1/coach/proposals/prop-undo0001/ack") -> {
                        val body = request.body.readUtf8()
                        acksSeen += body
                        // Still PENDING on the server: UNDONE refused until APPLIED has been seen.
                        if ("UNDONE" in body && acksSeen.none { "APPLIED" in it }) json("""{"error":"bad_transition"}""", 409)
                        else json("""{"id":"prop-undo0001","kind":"ADD_REST_DAY","summary":"Rest","big":false,"payload":{},"createdAt":1,"status":"PENDING"}""")
                    }
                    path.startsWith("/v1/coach/proposals/prop-gone0001/ack") -> json("""{"error":"bad_transition"}""", 409)
                    path.startsWith("/v1/coach/proposals/") && path.endsWith("/ack") ->
                        if (ackCode == 200) json("""{"id":"prop-aaaa1111","kind":"ADD_REST_DAY","summary":"Rest","big":false,"payload":{},"createdAt":1,"status":"APPLIED"}""")
                        else json("""{"error":"boom"}""", ackCode)
                    path == "/v1/coach/proposals?since=0" -> json(
                        """{"proposals":[{"id":"prop-bbbb2222","kind":"ADD_REST_DAY","summary":"Rest Wednesday","big":false,"payload":{"date":"2026-11-25"},"createdAt":1,"seq":7}],"serverTimeMs":1,"cursor":7,"hasMore":false}""",
                    )
                    path.startsWith("/v1/coach/proposals?since=") -> json("""{"proposals":[],"serverTimeMs":1,"cursor":7,"hasMore":false}""")
                    path == "/v1/coach/memory?since=0" -> json(
                        """{"facts":[{"uid":"fact-remote1","text":"Prefers evening sessions","createdAt":1,"updatedAt":2,"seq":3}],"serverTimeMs":1,"cursor":3,"hasMore":false}""",
                    )
                    path.startsWith("/v1/coach/memory?since=") -> json("""{"facts":[],"serverTimeMs":1,"cursor":3,"hasMore":false}""")
                    else -> json("""{"error":"not_found"}""", 404)
                }
            }
        }
        web.start()
        val recorder = NetworkRecorder { }
        store = ServerStore(File(dir, "server.bin"), box)
        sync = ServerSync(
            store, { ServerClient(it, PinnedTls.client(it.fingerprint!!), recorder, clock) }, RepositorySyncSource(SampleRepository(db)),
            { null }, scope, clock, zone = { "Europe/London" }, coach = { coach },
        )
    }

    @After fun tearDown() {
        scope.cancel(); web.shutdown(); db.close(); dir.deleteRecursively()
    }

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private suspend fun pair(scopes: Set<Scope>) {
        val wire = scopes.map { it.wire }.toSet()
        store.save(PairedServer(web.url("/").toString().trimEnd('/'), pin, "secret-device-token", "d1", "Home Mac", wire, wire))
    }

    private class FakeInsights : InsightSyncSource {
        val pending = mutableListOf(
            dev.avijit.orbithealth.sync.InsightEventDto("ev000001", 1_000, "check_in", "PARTNER"),
            dev.avijit.orbithealth.sync.InsightEventDto("ev000002", 2_000, "strike", "COMMANDER"),
        )
        val synced = mutableListOf<String>()
        override suspend fun unsyncedInsights(limit: Int) = pending.take(limit)
        override suspend fun insightsSynced(uids: List<String>) { synced += uids; pending.removeAll { it.uid in uids } }
    }

    private fun insightSync(fake: FakeInsights): ServerSync {
        val recorder = NetworkRecorder { }
        return ServerSync(
            store, { ServerClient(it, PinnedTls.client(it.fingerprint!!), recorder, clock) }, RepositorySyncSource(SampleRepository(db)),
            { null }, scope, clock, coach = { coach }, insights = { fake },
        )
    }

    @Test fun theRecordGoesUpWithInsightsOnceTheServerListsIt() = runBlocking {
        stateBody = stateBody.replace("\"coach_memory\"]", "\"coach_memory\",\"insights\"]")
        val fake = FakeInsights()
        pair(Scope.PAIRING_DEFAULT + Scope.INSIGHTS)
        assertTrue(insightSync(fake).syncNow()!!.ok)
        assertEquals(listOf("ev000001", "ev000002"), ingests.mapNotNull { it.insights }.flatMap { it.events }.map { it.uid })
        assertEquals(listOf("ev000001", "ev000002"), fake.synced)
        ingests.clear()
        assertTrue(insightSync(fake).syncNow()!!.ok)
        assertTrue(ingests.none { it.insights != null }) // nothing new
    }

    @Test fun theRecordStaysOnThePhoneWithoutTheScopeOrOnAServerThatDoesNotListIt() = runBlocking {
        val fake = FakeInsights()
        // Chosen, but this server does not list insights (an older server).
        pair(Scope.PAIRING_DEFAULT + Scope.INSIGHTS)
        assertTrue(insightSync(fake).syncNow()!!.ok)
        // Listed, but not chosen.
        stateBody = stateBody.replace("\"coach_memory\"]", "\"coach_memory\",\"insights\"]")
        pair(Scope.PAIRING_DEFAULT + Scope.TRAINING)
        assertTrue(insightSync(fake).syncNow()!!.ok)
        assertTrue(ingests.none { it.insights != null })
        assertTrue(fake.synced.isEmpty())
        assertEquals(2, fake.pending.size)
    }

    @Test fun withoutTheCoachScopesNothingCoachIsSentOrFetched() = runBlocking {
        pair(Scope.PAIRING_DEFAULT)
        assertTrue(sync.syncNow()!!.ok)
        assertTrue(ingests.none { it.training != null || it.memory != null })
        assertTrue(requests.none { "/v1/coach/" in it })
        // The server's supported scopes were recorded for the scope screens.
        assertEquals(setOf("heart", "training", "coach_memory"), store.current()!!.supportedScopes)
    }

    @Test fun trainingAndMemoryGoUpProposalsAndFactsComeDown() = runBlocking {
        pair(Scope.PAIRING_DEFAULT + Scope.TRAINING + Scope.COACH_MEMORY)
        val r = sync.syncNow()!!
        assertTrue(r.error, r.ok)
        val training = ingests.mapNotNull { it.training }
        assertEquals(listOf("w0000001"), training.flatMap { it.sessions }.map { it.uid })
        assertEquals(listOf("t0000001"), training.flatMap { it.sets }.map { it.uid })
        assertEquals("p1", training.mapNotNull { it.program }.single().id)
        assertEquals(listOf("fact0001"), ingests.mapNotNull { it.memory }.flatMap { it.facts }.map { it.uid })
        assertEquals(listOf("fact0001"), coach.pushedFacts.map { it.uid })
        // Acks: one acknowledged, one the server had moved on from (409): both done.
        assertTrue(coach.acks.isEmpty())
        assertEquals(listOf("prop-bbbb2222"), coach.received.map { it.id })
        assertEquals(listOf("fact-remote1"), coach.receivedFacts.map { it.uid })

        // Next push: cursors moved on, the unchanged programme is not re-sent, nothing re-fetched.
        // (A server that holds no workouts is sent everything again.)
        stateBody = stateBody.replace("\"protocol\":2", "\"protocol\":2,\"lastWorkoutMs\":2000")
        ingests.clear(); requests.clear(); coach.received.clear(); coach.receivedFacts.clear()
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(listOf(0L, 2_000L), coach.asked)
        assertTrue(ingests.none { it.training != null || it.memory != null })
        assertTrue(requests.none { "/v1/coach/proposals?" in it || "/v1/coach/memory?" in it })

        // A new proposal on the server (its sequence moved): fetched from the stored cursor.
        stateBody = stateBody.replace("\"proposalsSeq\":7", "\"proposalsSeq\":9")
        assertTrue(sync.syncNow()!!.ok)
        assertTrue("GET /v1/coach/proposals?since=7" in requests)
    }

    @Test fun aFailedAckIsRetriedNextTime() = runBlocking {
        pair(Scope.PAIRING_DEFAULT + Scope.TRAINING)
        ackCode = 500
        assertTrue(!sync.syncNow()!!.ok)
        assertTrue(("prop-aaaa1111" to "APPLIED") in coach.acks)
    }

    @Test fun memoryAndWorkoutDeletionsTravelWithTheirScopes() = runBlocking {
        val phone = object : ServerSyncSource by RepositorySyncSource(SampleRepository(db)) {
            val pending = mutableListOf(Tombstone(1, DeletionDto.MEMORY_FACT, "fact0009"), Tombstone(2, DeletionDto.WORKOUT_SET, "t0000009"))
            override suspend fun tombstones(limit: Int) = pending.take(limit)
            override suspend fun clearTombstones(ids: List<Long>) { pending.removeAll { it.id in ids } }
        }
        val recorder = NetworkRecorder { }
        val s = ServerSync(store, { ServerClient(it, PinnedTls.client(it.fingerprint!!), recorder, clock) }, phone, { null }, scope, clock, coach = { coach })
        pair(Scope.PAIRING_DEFAULT + Scope.COACH_MEMORY)
        assertTrue(s.syncNow()!!.ok)
        assertEquals(listOf(DeletionDto(DeletionDto.MEMORY_FACT, "fact0009")), ingests.flatMap { it.deletions.orEmpty() })
        assertEquals(listOf(2L), phone.pending.map { it.id }) // the workout one waits for the training scope
    }

    @Test fun acceptedThenUndoneBeforeAPushWalksTheServerThroughApplied() = runBlocking {
        pair(Scope.PAIRING_DEFAULT + Scope.TRAINING)
        coach.acks.clear()
        coach.acks += "prop-undo0001" to "UNDONE"
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(3, acksSeen.size)
        assertTrue("APPLIED" in acksSeen.toList()[1] && "UNDONE" in acksSeen.toList()[2])
        assertTrue(coach.acks.isEmpty())
    }

    @Test fun aServerHoldingNoMemoryGetsEveryFactAgain() = runBlocking {
        pair(Scope.PAIRING_DEFAULT + Scope.COACH_MEMORY)
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(0, coach.repushed)
        stateBody = stateBody.replace("\"memorySeq\":3", "\"memorySeq\":0")
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(1, coach.repushed)
    }

    @Test fun aSuccessfulPushAsksForTheContentPackAndAFailedOneDoesNot() = runBlocking {
        var pushed = 0
        val recorder = NetworkRecorder { }
        val s = ServerSync(store, { ServerClient(it, PinnedTls.client(it.fingerprint!!), recorder, clock) }, RepositorySyncSource(SampleRepository(db)), { null }, scope, clock, coach = { coach }, onPushed = { pushed++ })
        pair(Scope.PAIRING_DEFAULT)
        assertTrue(s.syncNow()!!.ok)
        assertEquals(1, pushed)
        stateBody = "not json"
        assertTrue(!s.syncNow()!!.ok)
        assertEquals(1, pushed)
    }

    @Test fun aServerReportingNoMemorySeqAsTheRealOneDoesGetsEveryFactAgain() = runBlocking {
        pair(Scope.PAIRING_DEFAULT + Scope.COACH_MEMORY)
        // The real /v1/state with an empty coach_memory table: the key is absent (null), not 0.
        stateBody = """{"lastEpochMsByMetric":{},"protocol":2,"supportedScopes":["heart","training","coach_memory"],"proposalsSeq":7}"""
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(1, coach.repushed)
    }

    @Test fun theWeeklyReviewRunsAtMostOnceAWeekAndOnlyWithTraining() = runBlocking {
        pair(Scope.PAIRING_DEFAULT + Scope.COACH_MEMORY)
        assertTrue(sync.syncNow()!!.ok)
        assertTrue(reviews.isEmpty()) // no training scope
        pair(Scope.PAIRING_DEFAULT + Scope.TRAINING)
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(1, reviews.size)
        assertTrue(requests.any { it.startsWith("GET /v1/coach/proposals?since=") })
        clock.advance(3 * 86_400_000L)
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(1, reviews.size) // not again within the week
        clock.advance(5 * 86_400_000L)
        assertTrue(sync.syncNow()!!.ok)
        assertEquals(2, reviews.size)
    }
}
