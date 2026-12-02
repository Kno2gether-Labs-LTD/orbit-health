package dev.avijit.orbit.server.web

import dev.avijit.orbit.server.ProofJudgementRow
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.MomentRequest
import kotlinx.html.FlowContent
import kotlinx.html.HTML
import kotlinx.html.a
import kotlinx.html.code
import kotlinx.html.div
import kotlinx.html.em
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.span
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/** One ISO week (Monday start, the user's zone) of the behaviour record. */
data class InsightWeek(
    val start: LocalDate, val byMode: Map<String, Int>, val finished: Int, val planned: Int,
    val misses: Int, val strikes: Int, val warnings: Int, val pauses: Int,
) {
    val total: Int get() = byMode.values.sum()
    /** Sessions finished / planned, or null when nothing was planned. */
    val adherence: Double? get() = if (planned > 0) finished.toDouble() / planned else null
}

data class ProofStats(val judged: Int, val unjudged: Int, val byVerdict: Map<String, Int>, val meanConfidence: Double?)

/** Machine-busy events at one station by the choice taken (WAIT, SWAP, LATER). */
data class BusyStation(val station: String, val choices: Map<String, Int>) { val total: Int get() = choices.values.sum() }

data class ProposalStats(val created: Int, val applied: Int, val declined: Int, val undone: Int) {
    /** Applied / (applied + declined): how often a decided proposal was taken. */
    val acceptRate: Double? get() = (applied + declined).takeIf { it > 0 }?.let { applied.toDouble() / it }
}

/** 0.9 proactive coach: one moment kind's outcomes ("less of this" taps in [less]). */
data class MomentStats(val kind: String, val shown: Int, val answered: Int, val snoozed: Int, val less: Int)

data class LatencyStats(val count: Int, val p50: Long?, val p90: Long?)

class InsightsVm(
    val weeks: List<InsightWeek>, val totalEvents: Int, val proof: ProofStats, val busy: List<BusyStation>,
    val proposals: ProposalStats, val latency: LatencyStats, val plannedFromProgram: Boolean,
    val moments: List<MomentStats> = emptyList(),
)

/**
 * The Insights page's numbers over the last [WEEKS] ISO weeks (spec goal 9): events by mode, adherence, misses and
 * the Commander ladder, proof judgements, busy machines, proposal outcomes and agent latency. Pure: the dashboard
 * passes the rows in.
 */
object InsightsReport {
    const val WEEKS = 8
    /** Moment events whose kind is missing or unknown. */
    const val OTHER_MOMENT = "OTHER"
    val CHOICES = listOf("WAIT", "SWAP", "LATER")

    /** Monday of the first week shown, at the start of the day in [zone]. */
    fun windowStart(zone: ZoneId, nowMs: Long): LocalDate =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(WEEKS - 1L)

    /**
     * [plannedPerWeek]: sessions a week in the phone's programme, when one is stored; a week's plan is then the larger
     * of that and the sessions the record shows coming due (finished + skipped).
     */
    fun build(events: List<InsightEventDto>, proofs: List<ProofJudgementRow>, zone: ZoneId, nowMs: Long, plannedPerWeek: Int?): InsightsVm {
        val first = windowStart(zone, nowMs)
        val fromMs = first.atStartOfDay(zone).toInstant().toEpochMilli()
        // A desk walk's session events (older phones logged them) are activity, not adherence.
        fun deskWalk(e: InsightEventDto) = (e.attrs["sessionId"] as? kotlinx.serialization.json.JsonPrimitive)?.content == dev.avijit.orbithealth.sync.WorkoutSessionDto.DESK_WALK_SESSION_ID
        val inWindow = events.filter { it.atMs in fromMs..nowMs && !deskWalk(it) }
        val byWeek = inWindow.groupBy { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
        val weeks = (0 until WEEKS).map { i ->
            val start = first.plusWeeks(i.toLong())
            val xs = byWeek[start].orEmpty()
            fun count(kind: String) = xs.count { it.kind == kind }
            val finished = count(InsightEventDto.SESSION_FINISHED)
            val due = finished + count(InsightEventDto.SESSION_SKIPPED)
            InsightWeek(
                start, CoachModeDto.MODES.associateWith { m -> xs.count { it.mode == m } }, finished,
                maxOf(due, plannedPerWeek ?: 0), count(InsightEventDto.MISS), count(InsightEventDto.STRIKE),
                count(InsightEventDto.WARNING), count(InsightEventDto.PAUSE),
            )
        }
        val ps = proofs.filter { it.atMs in fromMs..nowMs }
        val judged = ps.filter { it.judged }
        val proof = ProofStats(
            judged.size, ps.size - judged.size, judged.groupingBy { it.verdict }.eachCount(),
            judged.takeIf { it.isNotEmpty() }?.map { it.confidence }?.average(),
        )
        val busy = inWindow.filter { it.kind == InsightEventDto.MACHINE_BUSY }
            .groupBy { attr(it, "station")?.takeIf { s -> s.isNotBlank() } ?: "unknown" }
            .map { (station, xs) -> BusyStation(station, CHOICES.associateWith { c -> xs.count { attr(it, "choice")?.uppercase() == c } }) }
            .sortedWith(compareByDescending<BusyStation> { it.total }.thenBy { it.station })
        val statuses = inWindow.filter { it.kind == InsightEventDto.PROPOSAL }.map { attr(it, "status")?.uppercase().orEmpty() }
        val proposals = ProposalStats(
            statuses.count { it == "PENDING" || it == "CREATED" }, statuses.count { it == "APPLIED" },
            statuses.count { it == "DECLINED" }, statuses.count { it == "UNDONE" },
        )
        val latencies = inWindow.filter { it.kind == InsightEventDto.AGENT_ANSWER }
            .mapNotNull { (it.attrs["latencyMs"] as? JsonPrimitive)?.takeUnless { p -> p.isString }?.longOrNull?.takeIf { ms -> ms >= 0 } }.sorted()
        val momentKinds = setOf(InsightEventDto.MOMENT_SHOWN, InsightEventDto.MOMENT_ANSWERED, InsightEventDto.MOMENT_SNOOZED, InsightEventDto.MOMENT_LESS)
        val moments = inWindow.filter { it.kind in momentKinds }
            .groupBy { (attr(it, "momentKind") ?: attr(it, "kind"))?.takeIf { k -> k in MomentRequest.KINDS } ?: OTHER_MOMENT }
            .map { (kind, xs) ->
                fun n(k: String) = xs.count { it.kind == k }
                MomentStats(kind, n(InsightEventDto.MOMENT_SHOWN), n(InsightEventDto.MOMENT_ANSWERED), n(InsightEventDto.MOMENT_SNOOZED), n(InsightEventDto.MOMENT_LESS))
            }
            .sortedWith(compareByDescending<MomentStats> { it.shown }.thenBy { it.kind })
        return InsightsVm(weeks, inWindow.size, proof, busy, proposals,
            LatencyStats(latencies.size, percentile(latencies, 0.5), percentile(latencies, 0.9)), plannedPerWeek != null, moments)
    }

    /** Nearest-rank percentile of [sorted], or null when empty. */
    fun percentile(sorted: List<Long>, p: Double): Long? =
        if (sorted.isEmpty()) null else sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]

    private fun attr(e: InsightEventDto, key: String): String? = (e.attrs[key] as? JsonPrimitive)?.content

    // ---------------------------------------------------------------- export

    const val CSV_HEADER = "uid,at_ms,at,kind,mode,device_id,attrs"

    fun csvLine(deviceId: String?, e: InsightEventDto): String =
        listOf(e.uid, e.atMs.toString(), Instant.ofEpochMilli(e.atMs).toString(), e.kind, e.mode, deviceId.orEmpty(), e.attrs.toString())
            .joinToString(",") { csv(it) }

    /** RFC 4180: quoted when it holds a comma, quote or line break; a leading formula character is defused. */
    fun csv(v: String): String {
        val safe = if (v.isNotEmpty() && v[0] in "=+-@" && v.toLongOrNull() == null) "'$v" else v
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    // ---------------------------------------------------------------- page

    private val MODE_LABEL = mapOf(CoachModeDto.GUIDE to "Guide", CoachModeDto.PARTNER to "Partner", CoachModeDto.COMMANDER to "Commander")
    private val MODE_FILL = mapOf(CoachModeDto.GUIDE to "#2FB8A6", CoachModeDto.PARTNER to "#9C86FF", CoachModeDto.COMMANDER to "#FF7759")
    private val ORDER = listOf(CoachModeDto.GUIDE, CoachModeDto.PARTNER, CoachModeDto.COMMANDER)
    private val WEEK = DateTimeFormatter.ofPattern("d MMM", Locale.UK)

    fun page(h: HTML, c: Chrome, vm: InsightsVm) = h.shell(
        c, "Insights", "Insights", { +"How the coach "; em { +"is doing" } },
        "The behaviour record your phone shares under the insights scope, over the last $WEEKS weeks. Ids, kinds and counts only: no names, text or photos.",
    ) {
        if (vm.totalEvents == 0 && vm.proof.judged + vm.proof.unjudged == 0) {
            section(classes = "card table-card") {
                p(classes = "empty") { +"No behaviour record yet. Turn on Insights for a phone (Me › Agent & sync in the app) and it appears here after the next sync." }
            }
        }
        section(classes = "card export-card tint-neutral") {
            div(classes = "stats") {
                val all = vm.weeks.sumOf { it.planned }
                stat(vm.totalEvents.toString(), "events")
                stat(if (all > 0) pct(vm.weeks.sumOf { it.finished }.toDouble() / all) else "–", "adherence")
                stat(vm.proposals.acceptRate?.let(::pct) ?: "–", "proposals accepted")
                stat(vm.latency.p50?.let(::secs) ?: "–", "agent p50")
            }
            div(classes = "insight-actions") {
                a(href = "/dashboard/insights.csv", classes = "btn ghost small") { +"Download CSV" }
                a(href = "/dashboard/insights.json", classes = "btn ghost small") { +"Download JSON" }
            }
        }

        sectionTitle("Events by mode")
        section(classes = "card table-card") {
            p(classes = "caption") { raw(legend()) }
            table(classes = "log") {
                thead { tr { th { +"Week of" }; for (m in ORDER) th(classes = "num") { +MODE_LABEL.getValue(m) }; th(classes = "num") { +"All" }; th { +"" } } }
                tbody {
                    val max = vm.weeks.maxOf { it.total }.coerceAtLeast(1)
                    for (w in vm.weeks) tr {
                        td(classes = "when") { +WEEK.format(w.start) }
                        for (m in ORDER) td(classes = "num tnum") { +(w.byMode[m] ?: 0).toString() }
                        td(classes = "num tnum") { +w.total.toString() }
                        td { raw(stackBar(ORDER.map { (w.byMode[it] ?: 0) to MODE_FILL.getValue(it) }, max)) }
                    }
                }
            }
        }

        sectionTitle("Adherence")
        section(classes = "card table-card") {
            p(classes = "caption") {
                +(if (vm.plannedFromProgram) "Sessions finished out of those planned (the programme's sessions a week, or more if more came due)."
                else "Sessions finished out of those that came due (finished or skipped).")
            }
            table(classes = "log") {
                thead { tr { th { +"Week of" }; th(classes = "num") { +"Finished" }; th(classes = "num") { +"Planned" }; th(classes = "num") { +"Adherence" }; th { +"" } } }
                tbody {
                    for (w in vm.weeks) tr {
                        td(classes = "when") { +WEEK.format(w.start) }
                        td(classes = "num tnum") { +w.finished.toString() }
                        td(classes = "num tnum") { +w.planned.toString() }
                        td(classes = "num tnum") { +(w.adherence?.let(::pct) ?: "–") }
                        td { raw(stackBar(listOf((((w.adherence ?: 0.0).coerceIn(0.0, 1.0)) * 100).roundToInt() to "#2FB8A6"), 100)) }
                    }
                }
            }
        }

        sectionTitle("Misses, strikes, warnings and pauses")
        section(classes = "card table-card") {
            p(classes = "caption") { +"Busy machines, unjudged or low-confidence proofs and days marked unwell are never misses." }
            table(classes = "log") {
                thead { tr { th { +"Week of" }; th(classes = "num") { +"Misses" }; th(classes = "num") { +"Strikes" }; th(classes = "num") { +"Warnings" }; th(classes = "num") { +"Pauses" } } }
                tbody {
                    for (w in vm.weeks) tr {
                        td(classes = "when") { +WEEK.format(w.start) }
                        for (v in listOf(w.misses, w.strikes, w.warnings, w.pauses)) td(classes = "num tnum") { +v.toString() }
                    }
                }
            }
        }

        sectionTitle("Proof photos")
        section(classes = "card table-card") {
            p(classes = "caption") {
                +"Judged by this server's vision model; unjudged proofs (no model, a failure or a timeout) count as logged. "
                +(vm.proof.meanConfidence?.let { "Mean confidence of judged proofs: ${"%.2f".format(Locale.UK, it)}." } ?: "")
            }
            table(classes = "log") {
                thead { tr { th { +"Outcome" }; th(classes = "num") { +"Proofs" } } }
                tbody {
                    tr { td { +"Judged" }; td(classes = "num tnum") { +vm.proof.judged.toString() } }
                    for (v in listOf("FOOD", "NOT_FOOD", "UNCLEAR")) tr { td(classes = "detail") { +"· ${v.lowercase().replace('_', ' ')}" }; td(classes = "num tnum") { +(vm.proof.byVerdict[v] ?: 0).toString() } }
                    tr { td { +"Unjudged" }; td(classes = "num tnum") { +vm.proof.unjudged.toString() } }
                }
            }
        }

        sectionTitle("Machine busy")
        section(classes = "card table-card") {
            if (vm.busy.isEmpty()) p(classes = "empty") { +"No busy machines recorded." }
            else table(classes = "log") {
                thead { tr { th { +"Station" }; th(classes = "num") { +"Wait" }; th(classes = "num") { +"Swap" }; th(classes = "num") { +"Later" }; th(classes = "num") { +"All" } } }
                tbody {
                    for (b in vm.busy) tr {
                        td { code { +b.station } }
                        for (ch in CHOICES) td(classes = "num tnum") { +(b.choices[ch] ?: 0).toString() }
                        td(classes = "num tnum") { +b.total.toString() }
                    }
                }
            }
        }

        sectionTitle("Proposals")
        section(classes = "card table-card") {
            table(classes = "log") {
                thead { tr { th { +"Created" }; th(classes = "num") { +"Applied" }; th(classes = "num") { +"Declined" }; th(classes = "num") { +"Undone" }; th(classes = "num") { +"Accept rate" } } }
                tbody {
                    tr {
                        td(classes = "tnum") { +vm.proposals.created.toString() }
                        td(classes = "num tnum") { +vm.proposals.applied.toString() }
                        td(classes = "num tnum") { +vm.proposals.declined.toString() }
                        td(classes = "num tnum") { +vm.proposals.undone.toString() }
                        td(classes = "num tnum") { +(vm.proposals.acceptRate?.let(::pct) ?: "–") }
                    }
                }
            }
        }

        sectionTitle("Coach moments")
        section(classes = "card table-card") {
            if (vm.moments.isEmpty()) p(classes = "empty") { +"No coach moments yet." }
            else {
                p(classes = "caption") { +"Check-ins the phone started, by kind: shown, answered with a quick reply or text, snoozed for an hour, and \"less of this\" taps." }
                table(classes = "log") {
                    thead { tr { th { +"Kind" }; th(classes = "num") { +"Shown" }; th(classes = "num") { +"Answered" }; th(classes = "num") { +"Snoozed" }; th(classes = "num") { +"Less of this" } } }
                    tbody {
                        for (m in vm.moments) tr {
                            td { +momentLabel(m.kind) }
                            for (v in listOf(m.shown, m.answered, m.snoozed, m.less)) td(classes = "num tnum") { +v.toString() }
                        }
                    }
                }
            }
        }

        sectionTitle("Agent answers")
        section(classes = "card table-card") {
            table(classes = "log") {
                thead { tr { th { +"Answers" }; th(classes = "num") { +"p50" }; th(classes = "num") { +"p90" } } }
                tbody {
                    tr {
                        td(classes = "tnum") { +vm.latency.count.toString() }
                        td(classes = "num tnum") { +(vm.latency.p50?.let(::secs) ?: "–") }
                        td(classes = "num tnum") { +(vm.latency.p90?.let(::secs) ?: "–") }
                    }
                }
            }
        }
    }

    private fun FlowContent.stat(value: String, label: String) = div(classes = "stat") {
        span(classes = "value tnum") { +value }
        span(classes = "label") { +label }
    }

    /** "MORNING_PLAN" → "Morning plan". */
    private fun momentLabel(kind: String) = kind.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

    private fun pct(v: Double) = "${(v * 100).roundToInt()}%"
    private fun secs(ms: Long) = "%.1f s".format(Locale.UK, ms / 1000.0)

    /** A 160 × 10 bar of [parts] (value, fill) scaled to [max], on a faint track. Attributes only (the CSP forbids inline style). */
    fun stackBar(parts: List<Pair<Int, String>>, max: Int): String {
        val w = 160.0
        val sb = StringBuilder("""<svg class="ibar" width="160" height="10" viewBox="0 0 160 10" aria-hidden="true"><rect width="160" height="10" rx="5" fill="#F4F1EA" fill-opacity=".08"/>""")
        var x = 0.0
        for ((v, fill) in parts) {
            if (v <= 0) continue
            val seg = w * v / max.coerceAtLeast(1)
            sb.append("""<rect x="${"%.1f".format(Locale.UK, x)}" width="${"%.1f".format(Locale.UK, seg)}" height="10" fill="$fill"/>""")
            x += seg
        }
        return sb.append("</svg>").toString()
    }

    private fun legend(): String = ORDER.joinToString(" ") { m ->
        """<svg width="10" height="10" viewBox="0 0 10 10" aria-hidden="true"><rect width="10" height="10" rx="3" fill="${MODE_FILL.getValue(m)}"/></svg> ${MODE_LABEL.getValue(m)}"""
    }
}
