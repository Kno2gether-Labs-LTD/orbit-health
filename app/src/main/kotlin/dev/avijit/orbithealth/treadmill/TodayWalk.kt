package dev.avijit.orbithealth.treadmill

import dev.avijit.orbithealth.coach.engine.AddTreadmillSession
import dev.avijit.orbithealth.coach.engine.TreadmillPlan
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.StoredProposal
import dev.avijit.orbithealth.content.CardioProgramme
import java.time.LocalDate

/** Today's walk on the treadmill screen: a programme and why. Starting it is still the user's Start belt tap. */
data class TodayWalk(val programme: CardioProgramme, val why: String, val planned: Boolean)

object TodayWalks {
    /**
     * A walk the user accepted from the coach (an applied ADD_TREADMILL_SESSION for [today]) comes first; else the
     * engine's suggestion ([engine], from planTreadmill); else none. Programmes missing from the pack are skipped.
     */
    fun pick(today: LocalDate, recent: List<StoredProposal>, programmes: List<CardioProgramme>, engine: TreadmillPlan?): TodayWalk? {
        val planned = recent.asSequence().filter { it.status == ProposalStatus.APPLIED }.mapNotNull { it.proposal as? AddTreadmillSession }
            .filter { it.date == today }.mapNotNull { p -> programmes.firstOrNull { it.id == p.programmeId } }.firstOrNull()
        if (planned != null) return TodayWalk(planned, "You planned ${planned.name} with your coach for today.", planned = true)
        return engine?.takeIf { e -> programmes.any { it.id == e.programme.id } }?.let { TodayWalk(it.programme, it.text, planned = false) }
    }
}
