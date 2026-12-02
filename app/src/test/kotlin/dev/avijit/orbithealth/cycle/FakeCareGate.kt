package dev.avijit.orbithealth.cycle

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/** A [CareGate] tests control. [now] is what [current] gives if it should differ from [state]. */
class FakeCareGate(initial: CareState = OFF, read: Boolean = true) : CareGate {
    override val state = MutableStateFlow(initial)
    var now: CareState? = null
    override val known = MutableStateFlow<CareState?>(null)
    /** Holds [current] back, like a slow read. */
    var slow: CompletableDeferred<Unit>? = null
    val firstRead = CompletableDeferred<Unit>().apply { if (read) complete(Unit) }

    override suspend fun current(): CareState {
        slow?.await()
        return now ?: state.value
    }

    override suspend fun awaitFirstRead() = firstRead.await()

    companion object {
        val OFF = CareState(careMode = false, exerciseCleared = false)
        val ON = CareState(careMode = true, exerciseCleared = true)
    }
}
