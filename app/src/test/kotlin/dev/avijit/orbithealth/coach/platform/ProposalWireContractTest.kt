package dev.avijit.orbithealth.coach.platform

import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.PlannedExercise
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.ValidationResult
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.coach.engine.validate
import dev.avijit.orbithealth.coach.platform.CoachWire.toProposal
import dev.avijit.orbithealth.content.ContentPack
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone half of the proposal wire contract: every payload the server builds (the shared fixture in
 * sync-protocol/src/test/resources/wire/proposals.json) decodes with toProposal and passes the engine's validate.
 */
class ProposalWireContractTest {
    private val fixture = Json.parseToJsonElement(File("../sync-protocol/src/test/resources/wire/proposals.json").readText()).jsonObject
    private val today = LocalDate.parse(fixture["today"]!!.jsonPrimitive.content)
    private val pack = ContentPack.parse(File("src/main/assets/content/starter.json").readText())
    private val program = Program(
        "sam_current", "home_no_kit", "Sam", today, 6, listOf(
            SessionPlan("s1", "Full body", 3, Where.HOME, listOf(
                PlannedExercise("bodyweight_squat", 3, "8-12", 60, null),
                PlannedExercise("db_goblet_squat", 3, "8-12", 60, 12.0),
                PlannedExercise("push_up", 3, "8-12", 60, null),
            )),
        ), 1,
    )
    private val kit = Kit(gym = emptySet(), home = setOf("dumbbell"))

    private fun dto(item: JsonObject, payload: JsonObject = item["payload"] as JsonObject) = ProposalDto(
        "prop-" + item["kind"]!!.jsonPrimitive.content.lowercase(), item["kind"]!!.jsonPrimitive.content, item["summary"]!!.jsonPrimitive.content,
        big = false, payload = payload, createdAt = 1,
    )

    @Test fun everyServerKindDecodesAndValidatesOnThePhone() {
        val items = fixture["proposals"]!!.jsonArray.map { it.jsonObject }
        assertEquals(ProposalDto.KINDS, items.map { it["kind"]!!.jsonPrimitive.content }.toSet())
        for (item in items) {
            val kind = item["kind"]!!.jsonPrimitive.content
            val p = dto(item).toProposal()
            assertNotNull("$kind did not decode", p)
            val r = validate(p!!, pack.exercises, kit, Limits.NONE, program, today, cardio = pack.cardio("treadmill").map { it.id }.toSet())
            assertTrue("$kind was invalid: ${(r as? ValidationResult.Invalid)?.problems}", r is ValidationResult.Valid)
        }
    }

    @Test fun anOlderServersUpperCaseMealStillValidates() {
        val item = fixture["proposals"]!!.jsonArray.map { it.jsonObject }.first { it["kind"]!!.jsonPrimitive.content == ProposalDto.MOVE_MEAL }
        val upper = Json.parseToJsonElement("""{"date":"2026-11-24","meal":"LUNCH","mealTemplateId":"chicken_salad"}""").jsonObject
        val p = dto(item, upper).toProposal()!!
        assertTrue(validate(p, pack.exercises, kit, Limits.NONE, program, today) is ValidationResult.Valid)
    }
}
