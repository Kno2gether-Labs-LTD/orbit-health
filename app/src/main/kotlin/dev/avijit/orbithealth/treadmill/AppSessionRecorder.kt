package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.platform.InsightLog
import dev.avijit.orbithealth.coach.platform.TrainingStore
import dev.avijit.orbithealth.coach.platform.WorkoutSetRow
import dev.avijit.orbithealth.ftms.SessionTotals
import dev.avijit.orbithealth.ftms.Source
import dev.avijit.orbithealth.sync.InsightEventDto
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.sync.withLock

/**
 * Saves treadmill sessions through the existing [TrainingStore] only (phase 1: no Room change): a HOME session named
 * "Desk walk" or after the programme, one set (exercise [EXERCISE_ID], the time in `durationSec`, the distance,
 * steps and energy as the set's note), then finished. The numbers with no column yet go to [summaries]. Started and
 * finished are logged to the insight record for training walks only: a desk walk is activity, never a workout, so it
 * logs no session events. Events carry ids, kinds and counts only (no distance or steps). A running walk is
 * checkpointed so [recoverOrphans] can close it after a crash.
 */
class AppSessionRecorder(
    private val training: TrainingStore,
    private val insights: InsightLog?,
    private val summaries: CardioSummaryStore,
    private val clock: Clock,
    private val zone: () -> ZoneId,
) : SessionRecorder {
    /** Start times by session uid (this process). */
    private val startedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Guards the open checkpoint: a checkpoint racing [finished] can never re-create the entry it cleared. */
    private val openLock = kotlinx.coroutines.sync.Mutex()
    private val done = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override suspend fun started(mode: TreadmillMode): String {
        val plan = SessionPlan(planId(mode), name(mode), LocalDate.now(clock.withZone(zone())).dayOfWeek.value, Where.HOME, emptyList())
        val uid = training.startSession(plan, Where.HOME)
        startedAt[uid] = clock.millis()
        // Closable at the next launch even if the app dies before the first checkpoint.
        runCatching { summaries.saveOpen(summary(uid, mode, SessionTotals.ZERO, EndReason.INTERRUPTED)) }
        if (mode !is TreadmillMode.Desk) {
            insights?.log(InsightEventDto.SESSION_STARTED, mapOf("sessionId" to plan.id, "machine" to "treadmill", "placeKind" to "HOME"))
        }
        return uid
    }

    override suspend fun checkpoint(uid: String, mode: TreadmillMode, totals: SessionTotals) {
        openLock.withLock { if (uid !in done) summaries.saveOpen(summary(uid, mode, totals, EndReason.INTERRUPTED)) }
    }

    private fun summary(uid: String, mode: TreadmillMode, totals: SessionTotals, reason: EndReason) = CardioSummary(
        sessionUid = uid, kind = if (mode is TreadmillMode.Desk) DESK else PROGRAMME,
        programmeId = (mode as? TreadmillMode.Guided)?.programme?.id,
        distanceM = Math.round(totals.distanceM).toInt(), distanceFromMachine = totals.distanceSource == Source.MACHINE,
        steps = totals.steps, stepsEstimated = totals.stepsSource != Source.MACHINE,
        kcal = totals.kcal?.let { Math.round(it).toInt() }, kcalEstimated = totals.kcalSource != Source.MACHINE,
        elapsedSec = totals.elapsedSec, averageKmh = round2(totals.averageSpeedKmh), maxKmh = totals.maxSpeedKmh,
        reason = reason.name.lowercase(), endedAtMs = clock.millis(),
        startedAtMs = startedAt[uid], name = name(mode), activeKcal = totals.activeKcal?.let { Math.round(it).toInt() },
    )

    /**
     * Closes walks the app never finished (it was killed mid-walk): their last checkpoint becomes the set and the
     * summary (reason "interrupted"). Call at launch, before any walk starts. Returns the uids closed.
     */
    suspend fun recoverOrphans(): List<String> {
        val n = ArrayList<String>()
        for (open in summaries.openSessions()) {
            try {
                // Saved already (the app died after saving, before clearing the checkpoint): only the entry goes.
                if (summaries.get(open.sessionUid) != null) continue
                training.logSet(
                    open.sessionUid,
                    WorkoutSetRow(
                        uid = "", sessionUid = open.sessionUid, exerciseId = EXERCISE_ID, setIndex = 0, reps = 0, loadKg = null, rpe = null,
                        durationSec = open.elapsedSec, note = noteOf(open),
                    ),
                )
                training.finishSession(open.sessionUid, null)
                summaries.save(open.copy(reason = EndReason.INTERRUPTED.name.lowercase()))
                if (open.kind != DESK) {
                    insights?.log(
                        InsightEventDto.SESSION_FINISHED,
                        mapOf("sessionId" to "treadmill:${open.programmeId}", "machine" to "treadmill", "minutes" to minutes(open.elapsedSec), "reason" to "interrupted"),
                    )
                }
                n += open.sessionUid
            } finally {
                summaries.clearOpen(open.sessionUid)
            }
        }
        return n
    }

    override suspend fun finished(uid: String, mode: TreadmillMode, totals: SessionTotals, reason: EndReason) {
        // Marked done first (under the checkpoint lock), so no later checkpoint writes the open entry back; the entry
        // itself is cleared only after the walk is saved, so a crash in between still leaves it to recover.
        if (!openLock.withLock { done.add(uid) }) return
        training.logSet(
            uid,
            WorkoutSetRow(
                uid = "", sessionUid = uid, exerciseId = EXERCISE_ID, setIndex = 0, reps = 0, loadKg = null, rpe = null,
                durationSec = totals.elapsedSec, note = note(totals),
            ),
        )
        training.finishSession(uid, null)
        summaries.save(summary(uid, mode, totals, reason))
        openLock.withLock { summaries.clearOpen(uid) }
        startedAt.remove(uid)
        // INSIGHTS carries ids, kinds and counts only; a desk walk is not a workout and logs nothing.
        if (mode !is TreadmillMode.Desk) {
            insights?.log(
                InsightEventDto.SESSION_FINISHED,
                mapOf("sessionId" to planId(mode), "machine" to "treadmill", "minutes" to minutes(totals.elapsedSec), "reason" to reason.name.lowercase()),
            )
        }
    }

    companion object {
        /** The catalogue's treadmill exercise, so the set reads as cardio wherever sets are listed. */
        const val EXERCISE_ID = "treadmill_walk"
        const val DESK_PLAN_ID = dev.avijit.orbithealth.coach.platform.DESK_WALK_SESSION_ID
        const val DESK = "desk"
        const val PROGRAMME = "programme"

        private fun minutes(sec: Int) = (sec + 30) / 60

        /** The note for a summary (as [note] for live totals). */
        fun noteOf(s: CardioSummary): String = buildList {
            add(km(s.distanceM.toDouble()))
            add("%,d steps".format(Locale.UK, s.steps) + if (s.stepsEstimated) " (est.)" else "")
            s.kcal?.let { add("$it kcal" + if (s.kcalEstimated) " (est.)" else "") }
        }.joinToString(" · ")

        fun planId(mode: TreadmillMode) = when (mode) {
            is TreadmillMode.Desk -> DESK_PLAN_ID
            is TreadmillMode.Guided -> "treadmill:${mode.programme.id}"
        }

        fun name(mode: TreadmillMode) = when (mode) {
            is TreadmillMode.Desk -> "Desk walk"
            is TreadmillMode.Guided -> mode.programme.name
        }

        /** "1.23 km · 2,210 steps (est.) · 101 kcal (est.)": estimates labelled. */
        fun note(t: SessionTotals): String = buildList {
            add(km(t.distanceM))
            add("%,d steps".format(Locale.UK, t.steps) + if (t.stepsSource != Source.MACHINE) " (est.)" else "")
            t.kcal?.let { add("${Math.round(it)} kcal" + if (t.kcalSource != Source.MACHINE) " (est.)" else "") }
        }.joinToString(" · ")

        fun km(m: Double): String = "%.2f km".format(Locale.UK, m / 1000.0)

        private fun round2(v: Double) = Math.round(v * 100) / 100.0
    }
}
