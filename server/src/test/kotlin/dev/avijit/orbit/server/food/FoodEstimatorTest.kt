package dev.avijit.orbit.server.food

import dev.avijit.orbit.server.agent.ModelProvider
import dev.avijit.orbit.server.agent.ModelReply
import dev.avijit.orbit.server.agent.Msg
import dev.avijit.orbit.server.agent.OutputFormat
import dev.avijit.orbit.server.agent.ScriptedProvider
import dev.avijit.orbit.server.agent.ToolSpec
import dev.avijit.orbithealth.sync.FoodEstimateRequest
import dev.avijit.orbithealth.sync.Per100gDto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class FoodEstimatorTest {
    companion object {
        /** A few bytes that start like a JPEG: the server only checks the magic and the size. */
        val JPEG: String = Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4))
    }

    private class Fixed(private val text: String) : ModelProvider {
        override val model = "vision-test"
        var sent: List<Msg> = emptyList()
        var format: OutputFormat? = null
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>): ModelReply = ModelReply.Text(text)
        override suspend fun chat(messages: List<Msg>, tools: List<ToolSpec>, format: OutputFormat?): ModelReply {
            sent = messages; this.format = format
            return ModelReply.Text(text)
        }
    }

    @Test fun estimateComputesTotalsAndRangeOnTheServer() = runBlocking {
        val p = Fixed(ScriptedProvider.FOOD_ESTIMATE)
        val r = FoodEstimator(null).estimate(p, FoodEstimateRequest(JPEG, "Sam's lunch, home-made", "LUNCH"))
        assertEquals(3, r.items.size)
        // 180 g × 130 + 220 g × 150 + 10 g × 884, per 100 g
        assertEquals(234.0 + 330.0 + 88.0, r.totals.kcal, 0.5)
        assertEquals(182.0 + 255.0 + 44.0, r.totals.kcalLow, 1.0)
        assertEquals(299.0 + 435.0 + 133.0, r.totals.kcalHigh, 1.0)
        assertEquals(false, r.items.last().visible)
        assertEquals("model", r.items.first().per100gSource)
        assertEquals("Was it made with cream?", r.clarifyingQuestion!!.text)
        assertEquals("vision-test", r.model)
        // One user message carrying the image and the hint as ground truth; structured output requested.
        val user = p.sent.filterIsInstance<Msg.User>().single()
        assertEquals(1, user.images.size)
        assertEquals("image/jpeg", user.images.single().mediaType)
        assertTrue(user.text.contains("treat this as true"))
        assertEquals("food_estimate", p.format!!.name)
    }

    @Test fun usdaValuesWinOnAConfidentMatch() = runBlocking {
        val usda = NutrientLookup { q -> if (q.startsWith("rice")) NutrientMatch("Rice, white, long-grain, cooked", Per100gDto(129.0, 2.7, 28.0, 0.3)) else null }
        val r = FoodEstimator(usda).estimate(Fixed(ScriptedProvider.FOOD_ESTIMATE), FoodEstimateRequest(JPEG))
        assertEquals("usda", r.items[0].per100gSource)
        assertEquals(129.0, r.items[0].per100g.kcal, 0.0)
        assertEquals("model", r.items[1].per100gSource)
        assertTrue(r.lookupAvailable)
    }

    @Test fun parseClampsAndValidates() {
        val text = """Here you go:
            ```json
            {"image_quality":"weird","items":[
              {"name":"  pasta\u0000 ","visible":true,"grams":5000,"grams_low":6000,"grams_high":10,"basis":"","per_100g":{"kcal":157,"protein_g":5.8,"carbs_g":31,"fat_g":0.9},"db_query":"pasta","confidence":"sure"},
              {"name":"no numbers","grams":50,"per_100g":"lots"},
              {"name":"impossible","grams":50,"per_100g":{"kcal":-5,"protein_g":1,"carbs_g":1,"fat_g":1}},
              {"name":"butter","visible":false,"grams":10,"per_100g":{"kcal":2000,"protein_g":1,"carbs_g":0,"fat_g":81}}
            ],"clarifying_question":null,"overall_confidence":"LOW"}
            ```"""
        val p = FoodEstimator.parse(text)!!
        assertEquals("ok", p.quality)
        assertEquals("low", p.confidence)
        assertNull(p.question)
        assertEquals(listOf("pasta", "butter"), p.items.map { it.name })
        val pasta = p.items[0]
        assertEquals(3000.0, pasta.grams, 0.0)
        assertTrue(pasta.low <= pasta.grams && pasta.high >= pasta.grams)
        assertEquals("medium", pasta.confidence)
        // kcal far above what the macros allow is replaced by the macros' energy (and never over 900 / 100 g).
        assertTrue(p.items[1].per100g.kcal <= 900.0)
        assertNull(FoodEstimator.parse("I can't see any food."))
        assertNull(FoodEstimator.parse("{\"items\": 3}"))
    }

    @Test fun imageMustBeAJpegUnderTheCap() {
        val est = FoodEstimator(null)
        assertNotNull(est.image("data:image/jpeg;base64,$JPEG"))
        for (bad in listOf("", "not base64 !!", Base64.getEncoder().encodeToString("PNG...".toByteArray()),
            Base64.getEncoder().encodeToString(ByteArray(FoodEstimator.MAX_IMAGE_BYTES + 10) { if (it < 3) 0xFF.toByte() else 0 }))) {
            try {
                est.image(bad); fail("accepted a bad image")
            } catch (e: EstimateError) {
                assertEquals("bad_image", e.code)
            }
        }
    }

    @Test fun usdaSearchResponsePicksAConfidentMatchOnly() {
        val json = """{"foods":[
            {"description":"Beverages, rice milk","foodNutrients":[{"nutrientId":1008,"value":47},{"nutrientId":1003,"value":0.3}]},
            {"description":"Rice, white, long-grain, regular, enriched, cooked","foodNutrients":[
              {"nutrientNumber":"208","value":130},{"nutrientNumber":"203","value":2.69},{"nutrientNumber":"205","value":28.2},{"nutrientNumber":"204","value":0.28}]}
        ]}"""
        val m = UsdaFdc.best("rice white cooked", json)!!
        assertTrue(m.description.startsWith("Rice, white"))
        assertEquals(130.0, m.per100g.kcal, 0.0)
        assertNull(UsdaFdc.best("chicken tikka masala", json))
        assertNull(UsdaFdc.best("rice", "not json"))
    }

    @Test fun usdaStateWordsAndTheTwoTimesGuard() = runBlocking {
        assertEquals(0.0, UsdaFdc.score("pasta cooked", "Pasta, dry, enriched"), 0.0)
        assertEquals(1.0, UsdaFdc.score("pasta cooked", "Pasta, cooked, enriched, without added salt"), 0.0)
        assertEquals(0.0, UsdaFdc.score("potato fried", "Potatoes, boiled, cooked in skin"), 0.0)
        // A "match" at 371 kcal/100 g against the model's 130 (dry rice for cooked): the model's value stays.
        val dry = NutrientLookup { NutrientMatch("Rice, white, long-grain, raw", Per100gDto(365.0, 7.1, 80.0, 0.7)) }
        val r = FoodEstimator(dry).estimate(Fixed(ScriptedProvider.FOOD_ESTIMATE), FoodEstimateRequest(JPEG))
        assertEquals("model", r.items[0].per100gSource)
        assertEquals(130.0, r.items[0].per100g.kcal, 0.0)
        assertTrue(FoodEstimator.agrees(129.0, 130.0)); assertFalse(FoodEstimator.agrees(365.0, 130.0)); assertFalse(FoodEstimator.agrees(40.0, 130.0))
    }
}
