package dev.avijit.orbit.server.web

import dev.avijit.orbit.server.DeviceRow
import dev.avijit.orbit.server.ProofJudgementRow
import dev.avijit.orbit.server.api.T0
import dev.avijit.orbithealth.sync.CoachModeDto
import dev.avijit.orbithealth.sync.InsightEventDto
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class InsightsPageTest {
    private val day = 86_400_000L
    private var n = 0
    private fun ev(kind: String, at: Long = T0 - day, mode: String = CoachModeDto.COMMANDER, attrs: JsonObject = JsonObject(emptyMap())) =
        InsightEventDto("sam-ev-%08d".format(n++), at, kind, mode, attrs)

    /** Sam's record: two weeks, a Commander week with misses and a Partner week before it. */
    private fun sam(): List<InsightEventDto> = listOf(
        ev(InsightEventDto.SESSION_FINISHED), ev(InsightEventDto.SESSION_FINISHED), ev(InsightEventDto.SESSION_SKIPPED),
        ev(InsightEventDto.MISS), ev(InsightEventDto.MISS), ev(InsightEventDto.STRIKE), ev(InsightEventDto.WARNING), ev(InsightEventDto.PAUSE),
        ev(InsightEventDto.MACHINE_BUSY, attrs = buildJsonObject { put("station", "leg_press"); put("choice", "WAIT") }),
        ev(InsightEventDto.MACHINE_BUSY, attrs = buildJsonObject { put("station", "leg_press"); put("choice", "SWAP") }),
        ev(InsightEventDto.MACHINE_BUSY, attrs = buildJsonObject { put("station", "cable_stack"); put("choice", "LATER") }),
        ev(InsightEventDto.PROPOSAL, attrs = buildJsonObject { put("status", "APPLIED") }),
        ev(InsightEventDto.PROPOSAL, attrs = buildJsonObject { put("status", "APPLIED") }),
        ev(InsightEventDto.PROPOSAL, attrs = buildJsonObject { put("status", "DECLINED") }),
        ev(InsightEventDto.PROPOSAL, attrs = buildJsonObject { put("status", "PENDING") }),
        ev(InsightEventDto.AGENT_ANSWER, attrs = buildJsonObject { put("latencyMs", 1000); put("tools", 1) }),
        ev(InsightEventDto.AGENT_ANSWER, attrs = buildJsonObject { put("latencyMs", 2000) }),
        ev(InsightEventDto.AGENT_ANSWER, attrs = buildJsonObject { put("latencyMs", 9000) }),
        ev(InsightEventDto.SESSION_FINISHED, at = T0 - 8 * day, mode = CoachModeDto.PARTNER),
        ev(InsightEventDto.MODE_CHANGED, at = T0 - 8 * day, mode = CoachModeDto.PARTNER),
        ev(InsightEventDto.CHECK_IN, at = T0 - 70 * day, mode = CoachModeDto.GUIDE), // older than 8 weeks
    )

    private fun proofs() = listOf(
        ProofJudgementRow("d1", T0 - day, "MEAL", true, "FOOD", 0.9, "m"),
        ProofJudgementRow("d1", T0 - day, "MEAL", true, "NOT_FOOD", 0.7, "m"),
        ProofJudgementRow("d1", T0 - day, "PORTION", false, "UNCLEAR", 0.0, null),
    )

    @Test fun deskWalkSessionEventsAreNotAdherence() {
        val desk = buildJsonObject { put("sessionId", dev.avijit.orbithealth.sync.WorkoutSessionDto.DESK_WALK_SESSION_ID) }
        val walk = buildJsonObject { put("sessionId", "treadmill:pyramid_24") }
        val r = InsightsReport.build(
            listOf(ev(InsightEventDto.SESSION_FINISHED, attrs = desk), ev(InsightEventDto.SESSION_FINISHED, attrs = walk)), emptyList(), ZoneOffset.UTC, T0, plannedPerWeek = null,
        )
        assertEquals(1, r.weeks.last().finished)
    }

    @Test fun theReportCountsTheRecord() {
        val r = InsightsReport.build(sam(), proofs(), ZoneOffset.UTC, T0, plannedPerWeek = null)
        assertEquals(8, r.weeks.size)
        val last = r.weeks.last()
        assertEquals(18, last.byMode[CoachModeDto.COMMANDER])
        assertEquals(2, last.finished)
        assertEquals(3, last.planned) // finished + skipped without a programme
        assertEquals(2, last.misses); assertEquals(1, last.strikes); assertEquals(1, last.warnings); assertEquals(1, last.pauses)
        assertEquals(2, r.weeks[6].byMode[CoachModeDto.PARTNER])
        assertEquals(20, r.totalEvents) // the 70-day-old check-in is outside the window
        assertEquals(2, r.proof.judged); assertEquals(1, r.proof.unjudged)
        assertEquals(0.8, r.proof.meanConfidence!!, 1e-9)
        assertEquals(mapOf("WAIT" to 1, "SWAP" to 1, "LATER" to 0), r.busy.single { it.station == "leg_press" }.choices)
        assertEquals(2.0 / 3.0, r.proposals.acceptRate!!, 1e-9)
        assertEquals(2000L, r.latency.p50); assertEquals(9000L, r.latency.p90); assertEquals(3, r.latency.count)
        // With a programme of 4 sessions a week, planned follows it.
        assertEquals(4, InsightsReport.build(sam(), proofs(), ZoneOffset.UTC, T0, plannedPerWeek = 4).weeks.last().planned)
    }

    @Test fun anEmptyRecordStillRenders() = withDashboard {
        val b = Browser(this)
        b.login()
        val r = b.get("/insights")
        assertEquals(HttpStatusCode.OK, r.status)
        val html = r.bodyAsText()
        assertTrue(html.contains("Insights"))
        assertTrue(html.contains("No behaviour record yet"))
    }

    @Test fun thePageRendersTheRecordBehindLogin() = withDashboard {
        store.insertDevice(DeviceRow("d1", "Pixel", "h", setOf("insights"), 1, null, false))
        store.insertInsights("d1", sam())
        proofs().forEach(store::insertProofJudgement)
        val anon = Browser(this)
        assertEquals(HttpStatusCode.SeeOther, anon.get("/insights").status)
        assertEquals(HttpStatusCode.SeeOther, anon.get("/dashboard/insights.csv").status)
        val b = Browser(this)
        b.login()
        val html = b.get("/insights").bodyAsText()
        for (s in listOf("Events by mode", "Adherence", "Misses", "Proof photos", "Machine busy", "leg_press", "Proposals", "67%", "Agent answers", "2.0 s", "9.0 s", "<svg")) {
            assertTrue(s, html.contains(s))
        }
        assertTrue("nav link", html.contains("href=\"/insights\""))
        assertFalse("no inline styles under the CSP", html.contains("style=\""))
    }

    @Test fun csvAndJsonExports() = withDashboard {
        store.insertDevice(DeviceRow("d1", "Pixel", "h", setOf("insights"), 1, null, false))
        store.insertInsights("d1", sam())
        proofs().forEach(store::insertProofJudgement)
        val b = Browser(this)
        b.login()
        val csv = b.get("/dashboard/insights.csv")
        assertEquals(HttpStatusCode.OK, csv.status)
        assertTrue(csv.headers[HttpHeaders.ContentType]!!.startsWith("text/csv"))
        assertTrue(csv.headers[HttpHeaders.ContentDisposition]!!.contains("orbit-insights-"))
        val lines = csv.bodyAsText().trimEnd().lines()
        assertEquals("uid,at_ms,at,kind,mode,device_id,attrs", lines.first())
        assertEquals(21 + 1, lines.size) // every event, the old one included
        val busy = lines.first { "machine_busy" in it && "WAIT" in it }
        assertTrue(busy, busy.endsWith(",d1,\"{\"\"station\"\":\"\"leg_press\"\",\"\"choice\"\":\"\"WAIT\"\"}\""))
        val json = Json.parseToJsonElement(b.get("/dashboard/insights.json").bodyAsText()).jsonObject
        assertEquals("orbit-insights", json["format"]!!.jsonPrimitive.content)
        assertEquals(21, json["events"]!!.jsonArray.size)
        assertEquals(3, json["proofJudgements"]!!.jsonArray.size)
        assertTrue(store.accessLog(10).any { it.action == "export" && it.detail == "insights (csv)" })
    }

    @Test fun theFullExportIncludesTheRecord() = withDashboard {
        store.insertDevice(DeviceRow("d1", "Pixel", "h", setOf("insights"), 1, null, false))
        store.insertInsights("d1", sam().take(2))
        store.insertProofJudgement(proofs().first())
        val b = Browser(this)
        b.login()
        b.get("/export")
        val json = Json.parseToJsonElement(b.post("/export", emptyMap()).bodyAsText()).jsonObject
        assertEquals(4, json["version"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, json["insightEvents"]!!.jsonArray.size)
        assertEquals(1, json["proofJudgements"]!!.jsonArray.size)
    }

    // ---------------------------------------------------------------- 0.9 proactive coach

    private fun mo(kind: String, momentKind: String, at: Long = T0 - day) =
        ev(kind, at = at, attrs = buildJsonObject { put("momentKind", momentKind); if (kind == InsightEventDto.MOMENT_ANSWERED) put("choice", "Gym") })

    private fun moments() = listOf(
        mo(InsightEventDto.MOMENT_SHOWN, "MORNING_PLAN"), mo(InsightEventDto.MOMENT_SHOWN, "MORNING_PLAN"), mo(InsightEventDto.MOMENT_SHOWN, "MORNING_PLAN"),
        mo(InsightEventDto.MOMENT_ANSWERED, "MORNING_PLAN"), mo(InsightEventDto.MOMENT_ANSWERED, "MORNING_PLAN"),
        mo(InsightEventDto.MOMENT_SNOOZED, "MORNING_PLAN"),
        mo(InsightEventDto.MOMENT_SHOWN, "MEAL_CHECK"), mo(InsightEventDto.MOMENT_LESS, "MEAL_CHECK"),
        mo(InsightEventDto.MOMENT_SHOWN, "<script>"), // not a kind: counted as other
        mo(InsightEventDto.MOMENT_SHOWN, "EVENING_CHECK", at = T0 - 70 * day), // outside the window
    )

    @Test fun theReportCountsCoachMomentsByKind() {
        val r = InsightsReport.build(moments(), emptyList(), ZoneOffset.UTC, T0, plannedPerWeek = null)
        val morning = r.moments.single { it.kind == "MORNING_PLAN" }
        assertEquals(3, morning.shown); assertEquals(2, morning.answered); assertEquals(1, morning.snoozed); assertEquals(0, morning.less)
        val meal = r.moments.single { it.kind == "MEAL_CHECK" }
        assertEquals(1, meal.shown); assertEquals(1, meal.less)
        assertEquals(1, r.moments.single { it.kind == "OTHER" }.shown)
        assertTrue(r.moments.none { it.kind == "EVENING_CHECK" })
        assertEquals("MORNING_PLAN", r.moments.first().kind) // most shown first
    }

    @Test fun thePageShowsTheCoachMomentsTable() = withDashboard {
        store.insertDevice(DeviceRow("d1", "Pixel", "h", setOf("insights"), 1, null, false))
        store.insertInsights("d1", moments())
        val b = Browser(this)
        b.login()
        val html = b.get("/insights").bodyAsText()
        for (s in listOf("Coach moments", "Shown", "Answered", "Snoozed", "Less of this", "Morning plan", "Meal check")) assertTrue(s, html.contains(s))
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("No behaviour record yet"))
    }

    @Test fun anEmptyRecordSaysNoMomentsYet() = withDashboard {
        val b = Browser(this)
        b.login()
        assertTrue(b.get("/insights").bodyAsText().contains("No coach moments yet"))
    }
}
