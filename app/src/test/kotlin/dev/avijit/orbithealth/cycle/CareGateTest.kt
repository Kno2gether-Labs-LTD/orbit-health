package dev.avijit.orbithealth.cycle

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.engine.CoachMode
import dev.avijit.orbithealth.coach.engine.ModeChange
import dev.avijit.orbithealth.coach.engine.changeMode
import dev.avijit.orbithealth.coach.engine.commanderBlockedReason
import dev.avijit.orbithealth.coach.platform.RoomModeStore
import dev.avijit.orbithealth.coach.platform.canChangeMode
import dev.avijit.orbithealth.data.CareRow
import dev.avijit.orbithealth.data.CoachModeEntity
import dev.avijit.orbithealth.data.CycleDao
import dev.avijit.orbithealth.data.CycleStateEntity
import dev.avijit.orbithealth.data.OrbitDatabase
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Anything the gate can't be sure of counts as protected. Made-up data only. */
@RunWith(RobolectricTestRunner::class)
class CareGateTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), OrbitDatabase::class.java)
        .allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val off = CareState(careMode = false, exerciseCleared = false)

    init { db.openHelper.writableDatabase } // opening it in the background while close() runs can deadlock in Room 2.6

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
    }

    private suspend fun CareGate.awaitState(wanted: CareState) = withTimeout(5_000) { state.first { it == wanted } }

    private suspend fun save(care: Boolean, cleared: Boolean = false) =
        db.cycleDao().saveState(CycleStateEntity(careMode = care, exerciseCleared = cleared))

    /** The real DAO, but reads can fail or wait. */
    private class TestDao(private val real: CycleDao) : CycleDao by real {
        @Volatile var broken = false
        @Volatile var wait: CompletableDeferred<Unit>? = null
        @Volatile var afterRead: (suspend () -> Unit)? = null

        private suspend fun check() { wait?.await(); if (broken) error("can't read") }
        override fun care(): Flow<CareRow> = flow { check(); emitAll(real.care().onEach { check() }) }
        override suspend fun careNow(): CareRow { check(); return real.careNow().also { afterRead?.invoke() } }
    }

    /** "On, not confirmed" equals UNKNOWN, so only [CareGate.known] can tell them apart. */
    @Test fun knownTellsUnknownFromAReadThatEqualsIt() = runBlocking {
        save(care = true)
        val dao = TestDao(db.cycleDao())
        val gate = RoomCareGate({ dao }, scope) { delay(20) }
        val on = CareState(careMode = true, exerciseCleared = false)
        suspend fun known(wanted: CareState?) = withTimeout(5_000) { gate.known.first { it == wanted } }
        known(on)
        gate.protecting {
            assertNull("while it's changing", gate.known.value)
            save(care = true, cleared = true)
        }
        known(on.copy(exerciseCleared = true))
        save(care = true)
        known(on)
        dao.broken = true
        assertEquals(CareState.UNKNOWN, gate.current())
        assertNull("a read failed", gate.known.value)
        known(null)
        dao.broken = false
        known(on)
        val waiting = RoomCareGate({ TestDao(db.cycleDao()).also { it.wait = CompletableDeferred() } }, scope)
        assertNull("before the first read", waiting.known.value)
    }

    @Test fun unknownIsProtectedAndNotCleared() = assertEquals(CareState(careMode = true, exerciseCleared = false), CareState.UNKNOWN)

    @Test fun startsProtectedUntilASlowReadFinishes() = runBlocking {
        val dao = TestDao(db.cycleDao()).apply { wait = CompletableDeferred() }
        val gate = RoomCareGate({ dao }, scope, pause = { delay(10) })
        delay(100)
        assertEquals(CareState.UNKNOWN, gate.state.value)
        dao.wait!!.complete(Unit)
        gate.awaitState(off)
        assertEquals(off, gate.current())
    }

    @Test fun staysProtectedWhileReadsFailThenRecovers() = runBlocking {
        save(care = false)
        val dao = TestDao(db.cycleDao()).apply { broken = true }
        val gate = RoomCareGate({ dao }, scope, pause = { delay(10) })
        delay(100)
        assertEquals(CareState.UNKNOWN, gate.state.value)
        assertEquals(CareState.UNKNOWN, gate.current())
        dao.broken = false
        gate.awaitState(off)
        assertEquals(off, gate.current())
    }

    @Test fun aLaterFailureProtectsThenRecovers() = runBlocking {
        save(care = false)
        val dao = TestDao(db.cycleDao())
        val gate = RoomCareGate({ dao }, scope, pause = { delay(10) })
        gate.awaitState(off)
        dao.broken = true
        save(care = false, cleared = true) // makes the gate read again
        gate.awaitState(CareState.UNKNOWN)
        dao.broken = false
        gate.awaitState(CareState(careMode = false, exerciseCleared = true))
        Unit
    }

    @Test fun aFailedCurrentAlsoProtectsTheState() = runBlocking {
        save(care = false)
        val dao = TestDao(db.cycleDao())
        val gate = RoomCareGate({ dao }, scope, pause = { delay(10) })
        gate.awaitState(off)
        dao.broken = true
        assertEquals(CareState.UNKNOWN, gate.current())
        assertEquals(CareState.UNKNOWN, gate.state.value)
        dao.broken = false
        gate.awaitState(off)
        Unit
    }

    @Test fun aDatabaseThatCantOpenIsProtectedThenRecovers() = runBlocking {
        var opens = false
        val gate = RoomCareGate({ if (opens) db.cycleDao() else throw UnsatisfiedLinkError("no database") }, scope, pause = { delay(10) })
        assertEquals(CareState.UNKNOWN, gate.current())
        delay(50)
        assertEquals(CareState.UNKNOWN, gate.state.value)
        opens = true
        gate.awaitState(off)
        Unit
    }

    @Test fun ifWatchingStopsTheStateIsProtectedUntilItStartsAgain() = runBlocking {
        var watches = 0
        val dao = object : CycleDao by db.cycleDao() {
            override fun care(): Flow<CareRow> = if (++watches == 1) flowOf(CareRow(on = false, cleared = false)) else flow { delay(60_000) }
        }
        val gate = RoomCareGate({ dao }, scope, pause = { delay(10) })
        withTimeout(5_000) { while (watches < 2) delay(5) }
        assertEquals(CareState.UNKNOWN, gate.state.value)
    }

    @Test fun updatesWhenProtectionChanges() = runBlocking {
        val gate = RoomCareGate({ db.cycleDao() }, scope)
        gate.awaitState(off)
        save(care = true)
        gate.awaitState(CareState.UNKNOWN)
        save(care = true, cleared = true)
        gate.awaitState(CareState(careMode = true, exerciseCleared = true))
        save(care = false)
        gate.awaitState(off)
        Unit
    }

    @Test fun protectsBeforeAChangeIsSavedAndUntilItIsReadBack() = runBlocking {
        val dao = TestDao(db.cycleDao())
        val gate = RoomCareGate({ dao }, scope, pause = { delay(10) })
        gate.awaitState(off)
        gate.protecting {
            assertEquals(CareState.UNKNOWN, gate.state.value)
            delay(100) // a read that finishes now would still say "not protected"
            assertEquals(CareState.UNKNOWN, gate.state.value)
            assertEquals(CareState.UNKNOWN, gate.current())
            save(care = true, cleared = true)
            dao.wait = CompletableDeferred()
        }
        delay(100)
        assertEquals("a slow read stays protected", CareState.UNKNOWN, gate.state.value)
        dao.wait!!.complete(Unit)
        gate.awaitState(CareState(careMode = true, exerciseCleared = true))
        Unit
    }

    @Test fun aChangeThatFailsIsReadAgain() = runBlocking {
        val gate = RoomCareGate({ db.cycleDao() }, scope)
        gate.awaitState(off)
        assertTrue(runCatching { gate.protecting { error("not saved") } }.isFailure)
        gate.awaitState(off)
        Unit
    }

    @Test fun retriesWaitLongerEachTimeUntilAReadWorks() = runBlocking {
        val dao = TestDao(db.cycleDao()).apply { broken = true }
        val waits = Channel<Long>(Channel.UNLIMITED)
        val goOn = Channel<Unit>(Channel.UNLIMITED)
        val gate = RoomCareGate({ dao }, scope, pause = { waits.send(it); goOn.receive() })
        suspend fun nextWait() = withTimeout(5_000) { waits.receive() }
        for (wanted in listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L)) {
            assertEquals(wanted, nextWait())
            assertEquals(CareState.UNKNOWN, gate.state.value)
            // Asking again while a retry is due doesn't start another, or make the wait short again.
            assertEquals(CareState.UNKNOWN, gate.current())
            assertNull("an extra retry", withTimeoutOrNull(100) { waits.receive() })
            goOn.send(Unit)
        }
        nextWait()
        dao.broken = false
        goOn.send(Unit)
        gate.awaitState(off)
        dao.broken = true
        save(care = false, cleared = true) // makes the gate read again
        assertEquals("a read worked, so it starts again", 5_000L, nextWait())
    }

    /** The watch fails and waits for its retry, but a one-off read works. */
    private inner class WatchFails : CycleDao by db.cycleDao() {
        @Volatile var broken = true
        @Volatile var wait: CompletableDeferred<Unit>? = null
        val watches = java.util.concurrent.atomic.AtomicInteger()
        override fun care(): Flow<CareRow> = flow {
            watches.incrementAndGet()
            wait?.await()
            if (broken) error("can't watch")
            emitAll(db.cycleDao().care())
        }
    }

    @Test fun aSuccessfulCurrentReadsAgainAtOnceDuringALongWait() = runBlocking {
        val dao = WatchFails()
        val waiting = Channel<Long>(Channel.UNLIMITED)
        val gate = RoomCareGate({ dao }, scope, pause = { waiting.send(it); awaitCancellation() })
        withTimeout(5_000) { waiting.receive() }
        dao.broken = false
        dao.wait = CompletableDeferred()
        assertEquals(off, gate.current())
        withTimeout(5_000) { while (dao.watches.get() < 2) delay(5) }
        delay(100)
        assertEquals("protected until the new read works", CareState.UNKNOWN, gate.state.value)
        dao.wait!!.complete(Unit)
        gate.awaitState(off)
        Unit
    }

    @Test fun repeatedCallsDontCauseARetryLoop() = runBlocking {
        val dao = WatchFails()
        val waits = Channel<Long>(Channel.UNLIMITED)
        val goOn = Channel<Unit>(Channel.UNLIMITED)
        val gate = RoomCareGate({ dao }, scope, pause = { waits.send(it); goOn.receive() })
        suspend fun nextWait() = withTimeout(5_000) { waits.receive() }
        assertEquals(5_000L, nextWait())
        repeat(20) { gate.current(); delay(2) }
        assertEquals("one early read, and the wait still gets longer", 10_000L, nextWait())
        repeat(20) { gate.current(); delay(2) }
        assertNull("another early read", withTimeoutOrNull(200) { waits.receive() })
        assertEquals(2, dao.watches.get())
        assertEquals(CareState.UNKNOWN, gate.state.value)
        goOn.send(Unit) // the retry that was due
        assertEquals(20_000L, nextWait())
        repeat(20) { gate.current(); delay(2) }
        assertEquals("then one more is allowed", 40_000L, nextWait())
        assertNull(withTimeoutOrNull(200) { waits.receive() })
        assertEquals(4, dao.watches.get())
    }

    @Test fun currentDoesntReadAgainWhileTheWatchWorksOrIsAlreadyReading() = runBlocking {
        val dao = WatchFails().apply { broken = false; wait = CompletableDeferred() }
        val gate = RoomCareGate({ dao }, scope, pause = { awaitCancellation() })
        withTimeout(5_000) { while (dao.watches.get() < 1) delay(5) }
        repeat(10) { assertEquals(off, gate.current()) }
        dao.wait!!.complete(Unit)
        gate.awaitState(off)
        repeat(10) { gate.current() }
        delay(100)
        assertEquals(1, dao.watches.get())
    }

    @Test fun theFirstReadIsAwaitedWhetherItWorksOrFails() = runBlocking {
        for (broken in listOf(false, true)) {
            val dao = TestDao(db.cycleDao()).apply { wait = CompletableDeferred() }
            val gate = RoomCareGate({ dao }, scope, pause = { awaitCancellation() })
            assertNull("still reading", withTimeoutOrNull(100) { gate.awaitFirstRead() })
            dao.broken = broken
            dao.wait!!.complete(Unit)
            withTimeout(5_000) { gate.awaitFirstRead() }
            assertEquals(if (broken) CareState.UNKNOWN else off, gate.state.value)
        }
    }

    @Test fun aChangeIsReadStraightAwayDuringALongWait() = runBlocking {
        val dao = TestDao(db.cycleDao()).apply { broken = true }
        val waiting = Channel<Long>(Channel.UNLIMITED)
        val gate = RoomCareGate({ dao }, scope, pause = { waiting.send(it); awaitCancellation() })
        withTimeout(5_000) { waiting.receive() }
        dao.broken = false
        gate.protecting { save(care = true, cleared = true) }
        gate.awaitState(CareState(careMode = true, exerciseCleared = true))
        Unit
    }

    @Test fun overlappingChangesStayProtectedUntilTheLastOneFinishes() = runBlocking {
        val gate = RoomCareGate({ db.cycleDao() }, scope)
        gate.awaitState(off)
        for (firstFinishesFirst in listOf(true, false)) {
            val ends = List(2) { CompletableDeferred<Unit>() }
            val started = List(2) { CompletableDeferred<Unit>() }
            val jobs = List(2) { i -> launch(Dispatchers.Default) { gate.protecting { started[i].complete(Unit); ends[i].await() } } }
            started.forEach { it.await() }
            val first = if (firstFinishesFirst) 0 else 1
            ends[first].complete(Unit)
            jobs[first].join()
            delay(100) // time for a wrong read to be used
            assertEquals(CareState.UNKNOWN, gate.state.value)
            assertEquals(CareState.UNKNOWN, gate.current())
            ends[1 - first].complete(Unit)
            jobs[1 - first].join()
            gate.awaitState(off)
        }
    }

    @Test fun aCancelledChangeIsReadAgain() = runBlocking {
        val gate = RoomCareGate({ db.cycleDao() }, scope)
        gate.awaitState(off)
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) { gate.protecting { started.complete(Unit); awaitCancellation() } }
        started.await()
        assertEquals(CareState.UNKNOWN, gate.state.value)
        job.cancelAndJoin()
        gate.awaitState(off)
        assertEquals(off, gate.current())
    }

    @Test fun anOldReadThatFinishesAfterAChangeIsntUsed() = runBlocking {
        val dao = TestDao(db.cycleDao())
        val gate = RoomCareGate({ dao }, scope)
        gate.awaitState(off)
        dao.afterRead = { gate.protecting { save(care = true) } } // the read already has "not protected"
        assertEquals(CareState.UNKNOWN, gate.current())
    }

    @Test fun anUnreadableValueIsProtected() = runBlocking {
        val raw = db.openHelper.writableDatabase
        save(care = false)
        assertEquals(CareRow(on = false, cleared = false), db.cycleDao().careNow())
        for (bad in listOf("'?'", "2", "''", "0.5", "x'00'")) {
            raw.execSQL("UPDATE cycle_state SET careMode = $bad, exerciseCleared = $bad")
            assertEquals(bad, CareRow(on = true, cleared = false), db.cycleDao().careNow())
            assertEquals(bad, CareState.UNKNOWN, RoomCareGate({ db.cycleDao() }, scope).current())
        }
    }

    @Test fun aRecordedPregnancyIsAlwaysProtected() = runBlocking {
        val dao = db.cycleDao()
        assertEquals("a new install", CareRow(on = false, cleared = false), dao.careNow())
        db.coachModeDao().upsert(CoachModeEntity(stateJson = null, pregnant = true, eatingDisorderHistory = false, updatedAtMs = 1))
        assertEquals("the answer, even with no state row", CareRow(on = true, cleared = false), dao.careNow())
        db.coachModeDao().upsert(CoachModeEntity(stateJson = null, pregnant = false, eatingDisorderHistory = false, updatedAtMs = 1))
        dao.saveState(CycleStateEntity(careMode = false, dueDay = 20_700))
        assertEquals("the due date", CareRow(on = true, cleared = false), dao.careNow())
    }

    // ---- Commander ----

    private val monday = LocalDate.of(2026, 11, 30)
    private val clock = Clock.fixed(Instant.parse("${monday}T09:00:00Z"), ZoneOffset.UTC)
    private val modes = RoomModeStore(db, clock, { ZoneOffset.UTC }, body = { 30 to 23.0 })

    @Test fun careModeBlocksCommanderWithoutThePregnancyAnswer() = runBlocking {
        save(care = true)
        val e = modes.eligibility.first()
        assertEquals(false to true, e.pregnant to e.careMode)
        val reason = commanderBlockedReason(e)
        assertNotNull(reason)
        assertTrue("after a pregnancy, the reason mustn't mention one", "pregnan" !in reason!!.lowercase())
        val partner = changeMode(null, CoachMode.PARTNER, monday)
        assertTrue(canChangeMode(partner, CoachMode.COMMANDER, monday, false, e) is ModeChange.NotEligible)
        save(care = false)
        assertNull(commanderBlockedReason(modes.eligibility.first()))
    }
}
