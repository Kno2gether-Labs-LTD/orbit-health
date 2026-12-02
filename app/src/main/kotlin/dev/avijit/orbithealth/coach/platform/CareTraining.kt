package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.CareSession
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.MOVED
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.engine.careCatalog
import dev.avijit.orbithealth.coach.engine.careSession
import dev.avijit.orbithealth.coach.engine.careStatus
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.cycle.CareGate
import dev.avijit.orbithealth.cycle.CareState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

val CareState.status: CareStatus get() = careStatus(careMode, exerciseCleared)

/**
 * Training or a plan change that isn't allowed now. The message is fixed and never says why. **Never log it**, not even
 * the class name: it shows that protection is on.
 */
class TrainingPausedException : IllegalStateException("This isn't available right now")

/**
 * The one check every training plan passes before it's shown and again before it's started. With protection off,
 * nothing changes. It only changes what's shown and started, never what's saved, so her usual plan comes back exactly
 * as it was.
 *
 * [lastLoad] is the last load logged for an exercise.
 */
class CareTraining(
    val gate: CareGate,
    private val catalog: suspend () -> List<ExerciseDef>,
    private val limits: suspend () -> Limits,
    private val lastLoad: suspend (exerciseId: String) -> Double?,
) {
    /** For screens: nothing until the first read, so no plan or message shows too early. */
    val states: Flow<CareState> = flow { gate.awaitFirstRead(); emitAll(gate.state) }

    /** [session] as it may be shown or started under [care]. */
    suspend fun check(session: SessionPlan?, care: CareState): CareSession = when (care.status) {
        // Nothing else is read, so nothing else can fail or change.
        CareStatus.OFF, CareStatus.PAUSED -> careSession(session, care.careMode, care.exerciseCleared, emptyList(), Limits.NONE)
        CareStatus.ON -> careSession(session?.let { lowered(it) }, care = true, cleared = true, catalog(), limits())
    }

    /**
     * The lower of the planned load and the last one logged, or none without both (R2, R81): with no planned load, the
     * last log may be from before protection. nextLoad could raise it, so it isn't used. She can still enter her own.
     */
    private suspend fun lowered(session: SessionPlan): SessionPlan = session.copy(
        items = session.items.map { item -> item.copy(loadKg = item.loadKg?.let { planned -> lastLoad(item.exerciseId)?.let { minOf(planned, it) } }) },
    )

    private suspend fun ready(session: SessionPlan, care: CareState): SessionPlan? = (check(session, care) as? CareSession.Ready)?.session

    /**
     * A day's plan from [program], made by [plan] from the exercises it may use. During protection there are no make-ups,
     * and the reason is left out because it could be about the usual plan.
     */
    suspend fun today(program: Program?, care: CareState, plan: suspend (Program, List<ExerciseDef>) -> TodayPlan): TodayPlan? {
        if (care.status == CareStatus.OFF) return program?.let { plan(it, catalog()) }
        val day = if (care.status == CareStatus.PAUSED) null else program?.let { plan(it.withoutMakeUps(), careCatalog(catalog(), care = true)) }
        val session = day?.session?.let { ready(it, care) }
        return TodayPlan(session, session == null, null, day?.extras.orEmpty().mapNotNull { ready(it, care) }, care.status)
    }

    /** [program] as it may be shown. **Never save it**: sessions are missing from it during protection. */
    suspend fun shown(program: Program?, care: CareState): Program? = if (program == null || care.status == CareStatus.OFF) program else
        program.withoutMakeUps().let { p -> p.copy(sessions = p.sessions.mapNotNull { ready(it, care) }) }

    private fun Program.withoutMakeUps() = copy(extras = extras.filter { it.reason == MOVED })

    /** The check when a workout starts, with a fresh read. A plan with no exercises only records something, so it's allowed. */
    suspend fun requireStart(plan: SessionPlan) {
        if (plan.items.isEmpty()) return
        val care = gate.current()
        if (care.careMode && check(plan, care) != CareSession.Ready(plan)) throw TrainingPausedException()
    }

    /** The check before any change to the saved plan, with a fresh read. Safe in a database transaction. */
    suspend fun requirePlanChanges() {
        if (gate.current().careMode) throw TrainingPausedException()
    }
}
