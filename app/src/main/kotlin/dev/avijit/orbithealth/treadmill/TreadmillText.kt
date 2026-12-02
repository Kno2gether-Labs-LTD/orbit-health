package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.ftms.Source
import java.util.Locale

/** Words and numbers for the treadmill screen and notification. Estimates always carry their label. */
object TreadmillText {
    const val LINK_LOST = "Treadmill disconnected — use its stop button or safety key"
    const val STRETCH = "Time for a stretch?"
    const val UNREACHABLE = "Treadmill not reachable — belt state unknown"
    const val CLEAR_STUCK = "I've stopped it at the console"
    const val CLEAR_STUCK_CONFIRM = "Only if the belt has stopped. Clear?"

    // While protection is on or can't be read. Each one also has to make sense while the app is still loading.
    const val WALK_NOT_NOW = "Orbit can't start or resume a walk right now. Slower, Pause and Stop still work."
    const val WALK_TOO_FAST = "Orbit can only start this walk if every speed is 5.0 km/h or less, including the treadmill's slowest speed."
    const val SPEED_NOT_SENT = "Orbit can't send speeds above 5.0 km/h right now, so nothing was sent. Slower and Stop still work."
    const val START_SPEED_NOT_SENT = "Orbit can't send speeds above 5.0 km/h right now, so it didn't send the speed you chose. The treadmill is using its own speed. Slower and Stop still work."
    const val SLOWER_NOT_SENT = "Orbit can't tell that this would slow the belt, so nothing was sent. Stop still works."
    const val RESUME_TOO_FAST = "The belt may have been going faster than 5.0 km/h and might go back to that speed, so Orbit can't resume it. Tap Stop, then start a new walk."
    const val START_PAUSED = "The treadmill says it's paused, so starting could bring back its old speed. Tap Stop, then start a new walk."

    fun clock(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(Locale.UK, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.UK, s / 60, s % 60)
    }

    fun kmh(v: Double): String = "%.1f km/h".format(Locale.UK, v)

    fun km(m: Double): String = "%.2f km".format(Locale.UK, m / 1000.0)

    fun steps(state: TreadmillState): String =
        "%,d steps".format(Locale.UK, state.totals.steps) + if (state.totals.stepsSource != Source.MACHINE) " (est.)" else ""

    fun kcal(state: TreadmillState): String? = state.totals.kcal?.let { "${Math.round(it)} kcal" + if (state.totals.kcalSource != Source.MACHINE) " (est.)" else "" }

    /** "Next: 4.5 km/h · Brisk". */
    fun suggestion(s: Suggestion): String = "Next: ${kmh(s.speedKmh)} · ${s.label}"

    /** The notification's title: the walk and its speed, or just "Treadmill" when it can't be reached. */
    fun notificationTitle(state: TreadmillState): String =
        if (state.unreachable) "Treadmill" else title(state) + " · " + kmh(state.targetKmh ?: state.beltKmh)

    fun title(state: TreadmillState): String = when (val m = state.mode) {
        is TreadmillMode.Desk -> "Desk walk"
        is TreadmillMode.Guided -> m.programme.name
        null -> "Treadmill"
    }

    /** The ongoing notification's line: time, distance, steps and speed. */
    fun notificationLine(state: TreadmillState): String = when {
        // Never the old walk at a stale speed: the truth is that nobody knows.
        state.unreachable && !state.linkLost -> UNREACHABLE
        state.linkLost -> LINK_LOST
        state.phase == Phase.STARTING || state.phase == Phase.COUNTDOWN -> "Starting… the treadmill counts down"
        state.phase == Phase.PAUSED || state.phase == Phase.PAUSING -> "Paused · ${clock(state.totals.elapsedSec)} · ${km(state.totals.distanceM)}"
        else -> listOf(clock(state.totals.elapsedSec), km(state.totals.distanceM), steps(state), kmh(state.beltKmh)).joinToString(" · ")
    }

    fun alert(a: SafetyAlert): Pair<String, String> = when (a) {
        SafetyAlert.SafetyKey -> "Safety key pulled" to "The belt has stopped and your session is saved. Put the key back before you start again."
        is SafetyAlert.MachineError -> if (a.code == dev.avijit.orbithealth.ftms.VendorError.OVERHEATING) {
            "Treadmill is too hot" to "It stopped to protect its motor. Your session is saved. Let it cool down before you walk again."
        } else {
            "Treadmill error ${a.code}" to "The treadmill reported a fault and the session ended. Your session is saved. Check its display before you start again."
        }
    }
}
