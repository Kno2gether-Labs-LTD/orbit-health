package dev.avijit.orbithealth.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Parsing synthetic Open Food Facts answers (org.json needs the Android runtime). */
@RunWith(RobolectricTestRunner::class)
class OpenFoodFactsTest {
    @Test fun perServingWhenGiven() {
        val item = OpenFoodFacts.parse(
            """{"status":1,"product":{"product_name":"Oat bar","brands":"Synthetic Foods, Other",
              "serving_size":"40 g","nutriments":{"energy-kcal_serving":162.4,"proteins_serving":3.04,
              "carbohydrates_serving":24,"fat_serving":5.5,"energy-kcal_100g":406}}}""",
        )!!
        assertEquals("Oat bar (Synthetic Foods)", item.name)
        assertEquals("40 g", item.portion)
        assertEquals(162, item.kcal)
        assertEquals(3.0, item.proteinG!!, 0.0)
        assertEquals(24.0, item.carbsG!!, 0.0)
        assertEquals(5.5, item.fatG!!, 0.0)
    }

    @Test fun per100gOtherwiseAndMissingValuesStayEmpty() {
        val item = OpenFoodFacts.parse("""{"product":{"product_name":"Plain yoghurt","nutriments":{"energy-kcal_100g":61}}}""")!!
        assertEquals("100 g", item.portion)
        assertEquals(61, item.kcal)
        assertNull(item.proteinG)
    }

    @Test fun notFoundShapes() {
        assertNull(OpenFoodFacts.parse("""{"status":0,"status_verbose":"product not found"}"""))
        assertNull(OpenFoodFacts.parse("""{"product":{"product_name":""}}"""))
        assertNull(OpenFoodFacts.parse("not json"))
    }

    @Test fun jsonNullsAreNotTheWordNull() {
        assertNull(OpenFoodFacts.parse("""{"product":{"product_name":null,"brands":"X"}}"""))
        val item = OpenFoodFacts.parse("""{"product":{"product_name":"Rice cakes","brands":null,"serving_size":null,"nutriments":{"energy-kcal_100g":null}}}""")!!
        assertEquals("Rice cakes", item.name)
        assertEquals("100 g", item.portion)
        assertNull(item.kcal)
    }

    @Test fun barcodes() {
        assertTrue(OpenFoodFacts.isBarcode("5012345678900"))
        assertTrue(OpenFoodFacts.isBarcode("12345670"))
        assertFalse(OpenFoodFacts.isBarcode("1234"))
        assertFalse(OpenFoodFacts.isBarcode("50123abc78900"))
        assertFalse(OpenFoodFacts.isBarcode("../etc/passwd"))
    }
}
