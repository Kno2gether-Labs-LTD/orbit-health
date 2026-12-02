package dev.avijit.orbithealth.sensors

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.timeout

/**
 * Live heart rate for workouts from the best source at hand: the sources in order (a paired chest strap first, then
 * the ring), each used until it fails, ends or sends nothing for [staleMs], then the next. Emits null first and
 * between sources (nothing to show), and readings outside [PLAUSIBLE] are dropped. A source factory returning null
 * (nothing paired) or throwing (the ring is busy) is skipped.
 */
object LiveHeartRate {
    val PLAUSIBLE = 30..240
    const val STALE_MS = 15_000L

    @OptIn(FlowPreview::class)
    fun of(sources: List<suspend () -> Flow<Int>?>, staleMs: Long = STALE_MS): Flow<Int?> = flow {
        emit(null)
        for (source in sources) {
            val f = try {
                source()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            try {
                // A failure ends the source normally (caught before the timeout's buffer, so no reading already sent is lost).
                f.catch { e -> if (e is CancellationException) throw e }.timeout(staleMs.milliseconds).collect { bpm ->
                    if (bpm in PLAUSIBLE) emit(bpm)
                }
            } catch (e: TimeoutCancellationException) {
                // Quiet for too long: try the next source.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Lost (out of range, disconnected): try the next source.
            }
            emit(null) // the next source takes over
        }
    }
}
