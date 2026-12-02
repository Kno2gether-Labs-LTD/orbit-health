package dev.avijit.orbit.server.coach

import dev.avijit.orbithealth.sync.ProposalDto
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * The server half of the proposal wire contract (sync-protocol/src/test/resources/wire/proposals.json): what
 * ProposalRules.build emits for every kind is exactly the fixture the phone's test accepts.
 */
class ProposalWireContractTest {
    private val fixture = Json.parseToJsonElement(File("../sync-protocol/src/test/resources/wire/proposals.json").readText()).jsonObject
    private val today = LocalDate.parse(fixture["today"]!!.jsonPrimitive.content)
    private val checks = ProposalRules.Checks(
        allowed = setOf("bodyweight_squat", "wall_sit", "db_goblet_squat", "push_up", "glute_bridge"), today = today,
        referenceLoads = mapOf("db_goblet_squat" to 12.0),
    )

    @Test fun everyKindBuildsTheFixturesPayload() {
        val items = fixture["proposals"]!!.jsonArray.map { it.jsonObject }
        assertEquals(ProposalDto.KINDS, items.map { it["kind"]!!.jsonPrimitive.content }.toSet())
        for (item in items) {
            val kind = item["kind"]!!.jsonPrimitive.content
            val payload = item["payload"] as JsonObject
            val built = ProposalRules.build(kind, item["summary"]!!.jsonPrimitive.content, false, payload, checks, ProposalDto.ORIGIN_CHAT, 1L)
            assertNotNull("$kind was refused", built)
            if (kind == ProposalDto.REPLACE_PROGRAM) {
                val p = built!!.payload["program"]!!.jsonObject
                assertEquals("sam_plan", p["id"]!!.jsonPrimitive.content)
            } else {
                assertEquals(kind, payload, built!!.payload)
            }
        }
    }

    @Test fun anUpperCaseMealFromAModelIsSentLowerCase() {
        val built = ProposalRules.build(
            ProposalDto.MOVE_MEAL, "Salad", false,
            Json.parseToJsonElement("""{"date":"2026-11-24","meal":"LUNCH","mealTemplateId":"chicken_salad"}""").jsonObject, checks, ProposalDto.ORIGIN_CHAT, 1L,
        )!!
        assertEquals("lunch", built.payload["meal"]!!.jsonPrimitive.content)
    }

    @Test fun aWireReplaceProgramGetsThePhonesIdShape() {
        val raw = Json.parseToJsonElement(
            """{"program":{"id":"AI-Draft 1","templateId":"Home No-Kit","name":"Sam's plan","startDate":"2026-11-23","weeks":6,"sessions":[{"id":"Day A","name":"Full body","dayOfWeek":3,"where":"HOME","items":[{"exerciseId":"bodyweight_squat","sets":3,"reps":"8-12","restSec":60},{"exerciseId":"push_up","sets":3,"reps":"8-12","restSec":60},{"exerciseId":"glute_bridge","sets":3,"reps":"10","restSec":60}]}]}}""",
        ).jsonObject
        val p = ProposalRules.build(ProposalDto.REPLACE_PROGRAM, "New plan", true, raw, checks, ProposalDto.ORIGIN_REVIEW, 1L)!!.payload["program"]!!.jsonObject
        assertEquals("ai_draft_1", p["id"]!!.jsonPrimitive.content)
        assertEquals("home_no_kit", p["templateId"]!!.jsonPrimitive.content)
        assertEquals("day_a", p["sessions"]!!.jsonArray.first().jsonObject["id"]!!.jsonPrimitive.content)
    }
}
