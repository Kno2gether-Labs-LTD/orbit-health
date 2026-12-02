package dev.avijit.orbit.server.agent

import dev.avijit.orbit.server.AccessLog
import dev.avijit.orbit.server.DeviceRow
import dev.avijit.orbit.server.ServerHome
import dev.avijit.orbit.server.Store
import dev.avijit.orbit.server.api.MutableClock
import dev.avijit.orbit.server.api.T0
import dev.avijit.orbit.server.coach.CoachBrain
import dev.avijit.orbit.server.content.ContentStore
import dev.avijit.orbit.server.content.TestPacks
import dev.avijit.orbit.server.withTempDir
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level
import dev.avijit.orbithealth.content.MediaRef
import dev.avijit.orbithealth.sync.Scope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.ZoneOffset

/** `find_exercises`: the coach's read-only search over the installed exercise catalogue. */
class FindExercisesTest {
    private fun media(f: Boolean, m: Boolean) = buildMap {
        put(Gender.FEMALE, MediaRef(if (f) "media/x__female.mp4" else null, "media/x__female.jpg", 1, "", 1, ""))
        put(Gender.MALE, MediaRef(if (m) "media/x__male.mp4" else null, "media/x__male.jpg", 1, "", 1, ""))
    }

    private fun ex(
        id: String, name: String, pattern: String, muscles: List<String>, equipment: Set<String>, locations: Set<String> = setOf("gym", "home"),
        level: Level = Level.BEGINNER, impact: Impact = Impact.LOW, knee: Boolean = true, back: Boolean = true, wrist: Boolean = true,
        f: Boolean = true, m: Boolean = false,
    ) = ExerciseDef(id, name, "strength", pattern, muscles, equipment, locations, level, impact, knee, back, wrist, listOf("Start", "Move", "Return"), media(f, m))

    private val catalog = listOf(
        ex("goblet_squat", "Goblet squat", "squat", listOf("quads", "glutes"), setOf("dumbbell"), f = true, m = true),
        ex("leg_press", "Leg press", "squat", listOf("quads", "glutes"), setOf("leg_press"), locations = setOf("gym"), f = false, m = false),
        ex("glute_bridge", "Glute bridge", "hinge", listOf("glutes", "hamstrings"), setOf("mat"), f = false, m = true),
        ex("box_jump", "Box jump", "plyo", listOf("quads"), setOf("box"), level = Level.ADVANCED, impact = Impact.HIGH, knee = false),
        ex("push_up", "Push-up", "push", listOf("chest", "triceps"), setOf("none"), wrist = false),
    )

    private fun ids(r: ExerciseSearch.Result) = r.matches.map { it.id }

    @Test fun queryRanksNameHitsAboveMuscleHits() {
        val r = ExerciseSearch.search(catalog, ExerciseSearch.Filter(query = "glute"))
        assertEquals("glute_bridge", r.matches.first().id) // name hit
        assertTrue(ids(r).containsAll(listOf("goblet_squat", "leg_press"))) // muscle hits
        assertFalse("push_up" in ids(r))
    }

    @Test fun equipmentMeansNothingBeyondThisKitWithBodyweightAndMatFree() {
        val r = ExerciseSearch.search(catalog, ExerciseSearch.Filter(equipment = setOf("Dumbbell")))
        assertEquals(listOf("glute_bridge", "goblet_squat", "push_up"), ids(r))
    }

    @Test fun filtersCombine() {
        val r = ExerciseSearch.search(catalog, ExerciseSearch.Filter(pattern = "squat", location = "home"))
        assertEquals(listOf("goblet_squat"), ids(r))
        val safe = ExerciseSearch.search(catalog, ExerciseSearch.Filter(lowImpact = true, kneeFriendly = true, wristFriendly = true, maxLevel = Level.INTERMEDIATE))
        assertEquals(listOf("glute_bridge", "goblet_squat", "leg_press"), ids(safe))
    }

    @Test fun limitIsClampedAndTotalCountsEverything() {
        val r = ExerciseSearch.search(catalog, ExerciseSearch.Filter(limit = 2))
        assertEquals(2, r.matches.size); assertEquals(5, r.total)
        assertEquals(5, ExerciseSearch.search(catalog, ExerciseSearch.Filter(limit = 999)).matches.size)
        assertEquals(1, ExerciseSearch.search(catalog, ExerciseSearch.Filter(limit = 0)).matches.size)
    }

    @Test fun videoSaysWhichAthletesHaveADemo() {
        assertEquals(listOf("both", "none", "male", "female"), catalog.take(4).map(ExerciseSearch::video))
    }

    private fun tools(store: Store, scopes: Set<String>) = CoachTools(
        store, AccessLog(store, MutableClock(T0)), Caller("Pixel 9", scopes), "d1", CoachBrain(store, MutableClock(T0)), ZoneOffset.UTC, MutableClock(T0),
        catalog = { catalog },
    )

    private fun env(scopes: Set<String>, block: (Store, CoachTools) -> Unit) = withTempDir { dir ->
        Store(ServerHome(dir).dbFile).use { store ->
            store.insertDevice(DeviceRow("d1", "Pixel 9", "h", scopes, 1, null, false))
            block(store, tools(store, scopes))
        }
    }

    private fun JsonObject.list() = this["exercises"]!!.jsonArray.map { it.jsonObject }

    @Test fun offeredWithoutTrainingButNeverRevealsTheEligibleList() = env(Scope.PAIRING_DEFAULT_WIRE) { _, t ->
        assertTrue(t.specs.any { it.name == "find_exercises" })
        val out = t.run("find_exercises", buildJsonObject { put("query", "squat") })
        val first = out.list().first()
        assertEquals("goblet_squat", first["id"]!!.jsonPrimitive.content)
        assertEquals(3, first["cues"]!!.jsonArray.size)
        assertEquals("both", first["video"]!!.jsonPrimitive.content)
        assertNull("no training scope: no eligibility", first["in_your_list"])
    }

    @Test fun withTrainingEachResultSaysWhetherTheAppWillAcceptIt() = env(Scope.PAIRING_DEFAULT_WIRE + "training") { store, t ->
        CoachBrain(store, MutableClock(T0)).rememberEligible(setOf("goblet_squat"))
        val out = t.run("find_exercises", buildJsonObject { put("pattern", "squat") }).list()
        assertEquals(mapOf("goblet_squat" to true, "leg_press" to false), out.associate { it["id"]!!.jsonPrimitive.content to it["in_your_list"]!!.jsonPrimitive.content.toBoolean() })
    }

    @Test fun badArgumentsAreIgnoredNotThrown() = env(Scope.PAIRING_DEFAULT_WIRE) { _, t ->
        val out = t.run("find_exercises", buildJsonObject {
            put("location", "moon"); put("max_level", "godlike"); put("equipment", JsonArray(listOf(JsonPrimitive("dumbbell"))))
        })
        assertEquals(3, out["matched"]!!.jsonPrimitive.content.toInt())
        val none = t.run("find_exercises", buildJsonObject { put("query", "zzz") })
        assertTrue(none["note"]!!.jsonPrimitive.content.contains("Nothing matches"))
    }

    @Test fun theContentStoreServesTheInstalledPacksExercises() = withTempDir { dir ->
        val store = ContentStore(dir.resolve("content"))
        assertTrue(store.exercises().isEmpty())
        store.import(TestPacks.write(Files.createDirectories(dir.resolve("p3")), 3))
        assertEquals(listOf("squat"), store.exercises().map { it.id })
        assertEquals("cached per pack", store.exercises(), ContentStore(dir.resolve("content")).exercises())
    }
}
