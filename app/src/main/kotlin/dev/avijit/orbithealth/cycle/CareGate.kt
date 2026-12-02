package dev.avijit.orbithealth.cycle

import dev.avijit.orbithealth.data.CareRow
import dev.avijit.orbithealth.data.CycleDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [careMode]: protection is on. [exerciseCleared]: she has confirmed that her midwife or doctor says exercise is OK. */
data class CareState(val careMode: Boolean, val exerciseCleared: Boolean) {
    companion object {
        /** Still loading, or can't be read: protected. */
        val UNKNOWN = CareState(careMode = true, exerciseCleared = false)
    }
}

/** Whether protection is on. Check it before showing or starting any plan. */
interface CareGate {
    /** [CareState.UNKNOWN] until the first read, and while reads fail. */
    val state: StateFlow<CareState>

    /**
     * [state] when it's known, or null while it's UNKNOWN. A real "on, not confirmed" equals [CareState.UNKNOWN], so use
     * this for anything that must only show when protection is known to be on. Never use it to allow something.
     */
    val known: StateFlow<CareState?>

    /** Reads it now. Any failure gives [CareState.UNKNOWN]. Safe to call inside a database transaction. */
    suspend fun current(): CareState

    /** Returns once the first read has worked or failed. Until then nothing is known, so show nothing. */
    suspend fun awaitFirstRead()
}

/**
 * Saves protection with [save], then runs [after] (Commander's step-down). Both finish even if the screen closes. If
 * [after] fails, protection stays on, and the step-down is tried again at app start and at 00:15. Never logged. If
 * [save] fails, its error is thrown and [after] doesn't run.
 */
internal suspend fun startProtection(after: suspend () -> Unit, save: suspend () -> Unit) = withContext(NonCancellable) {
    save()
    try {
        after()
    } catch (e: Exception) {
        // Commander's rules don't apply meanwhile (see commanderBlocked).
    }
}

internal fun CareRow.toState() = CareState(careMode = on, exerciseCleared = cleared)

/**
 * [CareGate] on Room. It must never show "not protected" because of a slow, failed or out-of-date read, so [state] only
 * takes results from the latest [session]. A saved change starts a new session at UNKNOWN, which reads straight away.
 * While reads fail it stays UNKNOWN. It retries after 5 seconds, then doubles the wait each time up to 60 seconds, and
 * goes back to 5 once a read works. [pause] is the wait, so tests can control it. If [current] works during a wait, it
 * reads again straight away, but only once until a planned retry runs or a read works. Otherwise, if only the watch
 * keeps failing, frequent callers would make it retry all the time.
 *
 * The lock only covers changes in memory, never a database read: a caller inside a transaction could otherwise deadlock.
 */
class RoomCareGate(private val dao: () -> CycleDao, scope: CoroutineScope, private val pause: suspend (Long) -> Unit = { delay(it) }) : CareGate {
    private val _state = MutableStateFlow(CareState.UNKNOWN)
    override val state: StateFlow<CareState> = _state.asStateFlow()
    private val _known = MutableStateFlow<CareState?>(null)
    override val known: StateFlow<CareState?> = _known.asStateFlow()

    private val session = MutableStateFlow(0L)
    private var changes = 0 // running in protecting()
    private var retrying = false // this session's watch failed, and hasn't read successfully since
    private var waiting = false // in pause(), before the next retry
    private var readEarly = false // current() has already cut a wait short
    private var nextWaitMs = FIRST_WAIT_MS
    private val firstRead = CompletableDeferred<Unit>()

    init {
        scope.launch { session.collectLatest { watch(it) } }
    }

    private suspend fun watch(id: Long) {
        while (true) {
            try {
                openDao().care().collect { publish(id, it.toState()) }
            } catch (e: Throwable) { // including the database library failing to load
                currentCoroutineContext().ensureActive()
            }
            pause(watchFailed(id))
            retryStarts(id)
        }
    }

    /** The first use opens the database, so never on the main thread. */
    private suspend fun openDao() = withContext(Dispatchers.IO) { dao() }

    @Synchronized
    private fun publish(id: Long, care: CareState) {
        if (!isLatest(id)) return
        _state.value = care
        _known.value = care
        retrying = false
        readEarly = false
        nextWaitMs = FIRST_WAIT_MS
        firstRead.complete(Unit)
    }

    /** Returns how long to wait before trying again. */
    @Synchronized
    private fun watchFailed(id: Long): Long {
        if (isLatest(id)) {
            setUnknown()
            retrying = true
            waiting = true
            firstRead.complete(Unit)
        }
        return nextWaitMs.also { nextWaitMs = minOf(it * 2, MAX_WAIT_MS) }
    }

    @Synchronized
    private fun retryStarts(id: Long) {
        if (!isLatest(id)) return
        waiting = false
        readEarly = false
    }

    /** If protection may have changed during the read, this answer may be old. */
    @Synchronized
    private fun currentWorked(id: Long, care: CareState): CareState {
        if (!isLatest(id)) return CareState.UNKNOWN
        if (waiting && !readEarly) {
            readEarly = true
            startAgain()
        }
        return care
    }

    /** If the watch is already retrying, leaves it alone: frequent callers would otherwise make it retry all the time. */
    @Synchronized
    private fun currentFailed() {
        setUnknown()
        firstRead.complete(Unit)
        if (!retrying) startAgain()
    }

    /** Only call this while holding the lock. */
    private fun setUnknown() {
        _known.value = null
        _state.value = CareState.UNKNOWN
    }

    @Synchronized
    private fun isLatest(id: Long) = changes == 0 && id == session.value

    @Synchronized
    private fun startAgain(change: Int = 0) {
        changes += change
        setUnknown()
        retrying = false
        waiting = false
        session.value++
    }

    override suspend fun current(): CareState {
        val id = session.value
        val care = try {
            openDao().careNow().toState()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            currentFailed()
            return CareState.UNKNOWN
        }
        return currentWorked(id, care)
    }

    override suspend fun awaitFirstRead() = firstRead.await()

    /**
     * Use for any [change] that can add protection. Everyone sees UNKNOWN before it's saved and until it's read back.
     * If it fails or is cancelled, the old state is read again.
     *
     * **Never call this inside a database transaction.** Start the transaction inside [change] instead. Otherwise this
     * reads back before the outer transaction is saved, and can show "not protected". This isn't checked: Room keeps
     * track of its transactions privately, and throwing here could stop protection from being turned on.
     */
    suspend fun <T> protecting(change: suspend () -> T): T {
        startAgain(change = 1)
        try {
            return change()
        } finally {
            startAgain(change = -1)
        }
    }

    private companion object {
        const val FIRST_WAIT_MS = 5_000L
        const val MAX_WAIT_MS = 60_000L
    }
}
