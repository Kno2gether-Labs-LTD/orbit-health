package dev.avijit.orbithealth.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    private val squat = ExerciseDef(
        id = "bodyweight_squat", name = "Bodyweight squat", category = "strength", pattern = "squat",
        muscles = listOf("quads", "glutes"), equipment = setOf("none"), locations = setOf("gym", "home", "outdoor"),
        level = Level.BEGINNER, impact = Impact.LOW, kneeFriendly = true, backFriendly = true, wristFriendly = true,
        cues = listOf("Stand tall", "Sit down and back", "Drive up"),
        media = mapOf(
            Gender.FEMALE to MediaRef("media/bodyweight_squat__female.mp4", "media/bodyweight_squat__female.jpg", 1234, "ab".repeat(32)),
            Gender.MALE to MediaRef(null, "media/bodyweight_squat__male.jpg", 0, ""),
        ),
    )

    private val pack = ContentPack(
        version = 3, createdAt = "2026-11-21T12:00:00Z", exercises = listOf(squat),
        programs = listOf(
            ProgramTemplate(
                "home_no_kit", "Home no-kit", "general", 6, 2, 4,
                listOf(SessionTemplate("Full body A", listOf(Slot("squat", 3, "8-12", 60), Slot("core", 3, "30s", 45)))),
            ),
        ),
        meals = listOf(MealTemplate("oats", "Overnight oats", "breakfast", 420, 22, 55, 11, setOf("vegetarian", "quick"), 5)),
        storefront = listOf(StorefrontItem("orbit_ring", "Orbit Ring", "Sleep and heart", "ring", "https://orbitapps.space/orbit-health/devices#ring", 2)),
    )

    @Test fun roundTrips() {
        val text = ContentJson.encodeToString(ContentPack.serializer(), pack)
        assertEquals(pack, ContentPack.parse(text))
    }

    @Test fun usesCatalogueSpellingOnTheWire() {
        val text = ContentJson.encodeToString(ContentPack.serializer(), pack)
        assertTrue(text, "\"female\":" in text)
        assertTrue(text, "\"level\":\"beginner\"" in text)
        assertTrue(text, "\"impact\":\"low\"" in text)
        assertTrue(text, "\"kneeFriendly\":true" in text)
    }

    @Test fun ignoresUnknownFields() {
        val text = """
            {"version":1,"createdAt":"x","future":{"a":1},
             "exercises":[{"id":"a","name":"A","category":"core","pattern":"core","muscles":[],"equipment":["mat"],
               "locations":["home"],"level":"beginner","impact":"low","kneeFriendly":true,"backFriendly":true,
               "wristFriendly":false,"cues":[],"media":{},"camera":"side"}],
             "programs":[],"meals":[],"storefront":[]}
        """.trimIndent()
        val p = ContentPack.parse(text)
        assertEquals(1, p.version)
        assertEquals("a", p.exercises.single().id)
        assertNull(p.exercises.single().media[Gender.FEMALE])
    }

    @Test fun mediaStillFieldsDefault() {
        val m = ContentJson.decodeFromString(MediaRef.serializer(), """{"loop":null,"still":"s.jpg","bytes":0,"sha256":""}""")
        assertEquals(0L, m.stillBytes)
        assertEquals("", m.stillSha256)
    }

    @Test fun exerciseLookupById() {
        assertEquals(squat, pack.exercise("bodyweight_squat"))
        assertNull(pack.exercise("nope"))
    }

    @Test fun stationPortionAndDietAreOptional() {
        val p = ContentPack.parse(
            """
            {"version":1,"createdAt":"x",
             "exercises":[{"id":"a","name":"A","category":"core","pattern":"core","muscles":[],"equipment":["mat"],
               "locations":["home"],"level":"beginner","impact":"low","kneeFriendly":true,"backFriendly":true,
               "wristFriendly":false,"cues":[],"media":{}}],
             "programs":[],
             "meals":[{"id":"m","name":"M","meal":"lunch","kcal":1,"proteinG":1,"carbsG":1,"fatG":1,"tags":[],"prepMin":1}],
             "storefront":[]}
            """.trimIndent(),
        )
        assertNull(p.exercises.single().station)
        assertNull(p.meals.single().portionGrams)
        assertEquals(emptySet<String>(), p.meals.single().diet)
    }

    @Test fun stationPortionAndDietRoundTrip() {
        val withFields = pack.copy(
            exercises = listOf(squat.copy(station = "free")),
            meals = pack.meals.map { it.copy(portionGrams = 250, diet = setOf("vegan")) },
        )
        val text = ContentJson.encodeToString(ContentPack.serializer(), withFields)
        assertTrue(text, "\"station\":\"free\"" in text)
        assertTrue(text, "\"portionGrams\":250" in text)
        assertEquals(withFields, ContentPack.parse(text))
    }

    @Test fun cardioProgrammesAreOptional() {
        val old = ContentJson.encodeToString(ContentPack.serializer(), pack).replace(",\"cardioProgrammes\":[]", "")
        assertTrue(old, "cardioProgrammes" !in old)
        assertEquals(emptyList<CardioProgramme>(), ContentPack.parse(old).cardioProgrammes)
    }

    private val steady = CardioProgramme(
        "steady_walk_20", "Steady walk", CardioProgramme.TREADMILL,
        listOf(CardioSegment(180, 2.5, "Warm-up"), CardioSegment(840, 4.0, "Steady"), CardioSegment(180, 2.5, "Cool-down")), 20,
    )

    @Test fun cardioProgrammesRoundTrip() {
        val withCardio = pack.copy(cardioProgrammes = listOf(steady))
        val text = ContentJson.encodeToString(ContentPack.serializer(), withCardio)
        assertTrue(text, "\"kind\":\"treadmill\"" in text && "\"durationSec\":180" in text && "\"speedKmh\":2.5" in text)
        assertEquals(withCardio, ContentPack.parse(text))
        assertEquals(1200, steady.totalSec)
    }

    @Test fun halfMinutesRoundUpAsTheBuilderDoes() {
        assertEquals(2, CardioProgramme.minutesOf(90))
        assertEquals(3, CardioProgramme.minutesOf(150))
        assertEquals(2, CardioProgramme.minutesOf(144))
        assertTrue(steady.copy(segments = listOf(CardioSegment(150, 3.0, "Walk")), minutes = 3).isValid())
    }

    @Test fun onlyValidCardioProgrammesAreOffered() {
        val bad = listOf(
            steady.copy(id = "Bad id!"),
            steady.copy(id = "empty", segments = emptyList(), minutes = 0),
            steady.copy(id = "too_fast", segments = listOf(CardioSegment(600, 30.0, "Sprint")), minutes = 10),
            steady.copy(id = "zero_time", segments = listOf(CardioSegment(0, 3.0, "Nothing")), minutes = 0),
            steady.copy(id = "wrong_minutes", minutes = 25),
            steady.copy(id = "nan", segments = listOf(CardioSegment(600, Double.NaN, "What")), minutes = 10),
            steady.copy(id = "blank_label", segments = listOf(CardioSegment(600, 3.0, " ")), minutes = 10),
            steady.copy(id = "bike", kind = "bike"),
        )
        val p = pack.copy(cardioProgrammes = bad + steady)
        assertEquals(listOf(steady), p.cardio(CardioProgramme.TREADMILL))
        assertTrue(bad.take(7).none { it.isValid() })
        assertTrue(steady.isValid())
    }
}
