package dev.avijit.orbithealth.ftms

/** Where a session total came from. Anything but [MACHINE] is shown with an "estimated" label. */
enum class Source {
    /** The machine's own counter. */
    MACHINE,
    /** Integrated by the app from the belt speed (the counters read 0). */
    INTEGRATED,
    /** Estimated: steps from a height-derived stride, energy from the ACSM equations. */
    ESTIMATED,
}

/** A session's running totals. [kcal] is null when neither the machine nor an estimate (no weight) has one. */
data class SessionTotals(
    val elapsedSec: Int,
    val elapsedSource: Source,
    val distanceM: Double,
    val distanceSource: Source,
    val steps: Int,
    val stepsSource: Source,
    val kcal: Double?,
    val kcalSource: Source?,
    /** Energy without the resting part (the machine's figure when it counts; else ACSM net). */
    val activeKcal: Double?,
    val speedKmh: Double,
    val maxSpeedKmh: Double,
) {
    val averageSpeedKmh: Double get() = if (elapsedSec > 0) distanceM / elapsedSec * 3.6 else 0.0

    companion object {
        val ZERO = SessionTotals(0, Source.INTEGRATED, 0.0, Source.INTEGRATED, 0, Source.ESTIMATED, null, null, null, 0.0, 0.0)
    }
}

/**
 * A machine counter that wraps at [modulus] (the walking pad: time at 6000 s, steps at 10 000, kcal at 1000) or is
 * restarted by the console (a resume). A drop of more than half the modulus is a rollover; a smaller drop is a
 * restart, and what was counted before it is kept.
 */
class RolloverCounter(private val modulus: Long) {
    private var last: Long? = null
    private var offset = 0L

    fun update(raw: Int): Long {
        val v = raw.toLong()
        val prev = last
        if (prev != null && v < prev) offset += if (prev - v > modulus / 2) modulus else prev
        last = v
        return offset + v
    }

    val total: Long get() = offset + (last ?: 0)
}

/**
 * Turns Treadmill Data frames into session totals (FINDINGS §9: the walking pad may report only speed).
 *
 * Time and distance are always integrated from the speed that held since the previous frame (at most [MAX_GAP_MS]
 * per gap, so a link gap is never counted as walking). The machine's counters are preferred once they are non-zero,
 * rollovers and restarts handled; a total never goes backwards when the machine starts counting late. Steps fall back
 * to distance over a height-derived stride, energy to ACSM with the user's weight; both are then [Source.ESTIMATED].
 */
class SessionAccumulator(private val body: BodyStats) {
    private var lastAtMs: Long? = null
    private var speed = 0.0
    private var grade = 0.0
    private var maxSpeed = 0.0

    private var movingMs = 0L
    private var integratedM = 0.0
    private var estSteps = 0.0
    private var estKcal = 0.0
    private var estActiveKcal = 0.0
    /** The resting part over the moving time (ACSM 3.5 ml/kg/min), to take off a machine's gross figure. */
    private var restKcal = 0.0

    private val machineTime = RolloverCounter(TIME_MODULUS)
    private val machineDistance = RolloverCounter(DISTANCE_MODULUS)
    private val machineSteps = RolloverCounter(STEPS_MODULUS)
    private val machineKcal = RolloverCounter(KCAL_MODULUS)

    private var shownElapsed = 0
    private var shownDistance = 0.0
    private var shownSteps = 0
    private var shownKcal = 0.0
    private var timeFromMachine = false
    private var distanceFromMachine = false
    private var stepsFromMachine = false
    private var kcalFromMachine = false

    fun onData(atMs: Long, d: TreadmillData) {
        lastAtMs?.let { prev ->
            val dt = (atMs - prev).coerceIn(0, MAX_GAP_MS)
            if (speed > 0.0 && dt > 0) integrate(dt)
        }
        lastAtMs = atMs
        d.speedKmh?.let { speed = it; if (it > maxSpeed) maxSpeed = it }
        d.incline?.let { grade = it.inclinePct }

        d.elapsedSec?.let { machineTime.update(it) }
        d.distanceM?.let { machineDistance.update(it) }
        d.steps?.let { machineSteps.update(it) }
        d.energy?.totalKcal?.let { machineKcal.update(it) }

        val mt = machineTime.total
        timeFromMachine = timeFromMachine || mt > 0
        shownElapsed = maxOf(shownElapsed, if (timeFromMachine) mt.toInt() else (movingMs / 1000).toInt())

        val md = machineDistance.total
        distanceFromMachine = distanceFromMachine || md > 0
        shownDistance = maxOf(shownDistance, if (distanceFromMachine) md.toDouble() else integratedM)

        val ms = machineSteps.total
        stepsFromMachine = stepsFromMachine || ms > 0
        shownSteps = maxOf(shownSteps, if (stepsFromMachine) ms.toInt() else estSteps.toInt())

        val mk = machineKcal.total
        kcalFromMachine = kcalFromMachine || mk > 0
        shownKcal = maxOf(shownKcal, if (kcalFromMachine) mk.toDouble() else estKcal)
    }

    private fun integrate(dtMs: Long) {
        val sec = dtMs / 1000.0
        val metres = speed / 3.6 * sec
        movingMs += dtMs
        integratedM += metres
        estSteps += metres / Stride.stepLengthM(body.heightCm, body.sex, speed)
        body.weightKg?.let { kg ->
            estKcal += Acsm.kcalPerMinute(speed, grade, kg) * sec / 60.0
            estActiveKcal += Acsm.activeKcalPerMinute(speed, grade, kg) * sec / 60.0
            restKcal += Acsm.restingKcalPerMinute(kg) * sec / 60.0
        }
    }

    fun totals(): SessionTotals {
        val kcalKnown = kcalFromMachine || body.weightKg != null
        return SessionTotals(
            elapsedSec = shownElapsed,
            elapsedSource = if (timeFromMachine) Source.MACHINE else Source.INTEGRATED,
            distanceM = shownDistance,
            distanceSource = if (distanceFromMachine) Source.MACHINE else Source.INTEGRATED,
            steps = shownSteps,
            stepsSource = if (stepsFromMachine) Source.MACHINE else Source.ESTIMATED,
            kcal = if (kcalKnown) shownKcal else null,
            kcalSource = when { kcalFromMachine -> Source.MACHINE; kcalKnown -> Source.ESTIMATED; else -> null },
            activeKcal = when {
                // A console counts gross energy: active is that less the resting part (needs the user's weight).
                kcalFromMachine -> body.weightKg?.let { (shownKcal - restKcal).coerceAtLeast(0.0) }
                kcalKnown -> estActiveKcal
                else -> null
            },
            speedKmh = speed,
            maxSpeedKmh = maxSpeed,
        )
    }

    companion object {
        const val MAX_GAP_MS = 3_000L
        const val TIME_MODULUS = 6_000L
        const val STEPS_MODULUS = 10_000L
        const val KCAL_MODULUS = 1_000L
        const val DISTANCE_MODULUS = 1L shl 24
    }
}
