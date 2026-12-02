package dev.avijit.orbit.server.api

import dev.avijit.orbithealth.sync.BodyEstimatesDto
import dev.avijit.orbithealth.sync.BodySection
import dev.avijit.orbithealth.sync.BreathingNightDto
import dev.avijit.orbithealth.sync.BreathingSection
import dev.avijit.orbithealth.sync.CoachGoalsDto
import dev.avijit.orbithealth.sync.CoachSection
import dev.avijit.orbithealth.sync.CompletionDto
import dev.avijit.orbithealth.sync.FoodEntryDto
import dev.avijit.orbithealth.sync.IngestBatch
import dev.avijit.orbithealth.sync.IngestResult
import dev.avijit.orbithealth.sync.NutritionSection
import dev.avijit.orbithealth.sync.ScopesUpdate
import dev.avijit.orbithealth.sync.StateResponse
import dev.avijit.orbithealth.sync.StreakDto
import dev.avijit.orbithealth.sync.WaistDto
import dev.avijit.orbithealth.sync.WeighInDto
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Sam's synthetic weigh-ins, meals, plan and nights against the protocol-2 sections of `/v1/ingest`. */
class Protocol2IngestTest {
    private val day = LocalDate.parse("2026-05-28") // T0's UTC day
    private val est = BodyEstimatesDto("open-bia-2", "IMPEDANCE", 23.4, 22.0, 16.0, 56.7, 56.6, 31.0, 1640.0, 0.48)
    private fun weigh(ms: Long, kg: Double = 72.7) = WeighInDto(ms, kg, 480, source = "LIVE", estimates = est)
    private fun food(d: LocalDate, name: String, kcal: Int?, meal: String = "LUNCH", source: String = "MANUAL") =
        FoodEntryDto(d.toString(), T0 - 1_000, meal, name, "1 portion", kcal, 10.0, 30.0, 5.0, source = source)

    private suspend fun ApiEnv.ingestOk(b: IngestBatch, token: String): IngestResult {
        val r = postJson("/v1/ingest", testJson.encodeToString(b), bearer = token)
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
        return testJson.decodeFromString(r.bodyAsText())
    }

    private suspend fun ApiEnv.grant(token: String, vararg scopes: String) {
        val r = client.patch("/v1/devices/me/scopes") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(testJson.encodeToString(ScopesUpdate(scopes.toSet())))
        }
        assertEquals(r.bodyAsText(), HttpStatusCode.OK, r.status)
    }

    private suspend fun ApiEnv.state(token: String): StateResponse =
        testJson.decodeFromString(client.get("/v1/state") { header(HttpHeaders.Authorization, "Bearer $token") }.bodyAsText())

    private val original = arrayOf("heart", "sleep", "activity", "stress", "spo2", "profile")

    @Test fun anExistingPairingKeepsItsScopesAndNewSectionsAreDropped() = withApi {
        val dev = pairedDevice()
        val r = ingestOk(
            IngestBatch(
                emptyList(), emptyList(),
                body = BodySection(0, Long.MAX_VALUE, listOf(weigh(T0 - 60_000))),
                nutrition = NutritionSection(day.toString(), day.toString(), listOf(food(day, "Soup", 200))),
                coach = CoachSection(T0, CoachGoalsDto(listOf("LOSE_FAT"))),
                breathing = BreathingSection(T0, 3, 10),
            ),
            dev.deviceToken,
        )
        assertEquals(0, r.weighInsStored); assertEquals(0, r.foodStored)
        assertEquals(6, r.extrasSkipped) // four sections, one weigh-in, one food entry
        assertEquals(0, store.weighInCount()); assertEquals(0, store.foodCount())
        assertNull(store.snapshot("coach")); assertNull(store.snapshot("breathing"))
        val s = state(dev.deviceToken)
        assertEquals(2, s.protocol)
        assertTrue("body" in s.supportedScopes && "breathing" in s.supportedScopes)
        assertNull(s.lastWeighInMs)
        assertEquals(original.toSet(), store.device(dev.deviceId)!!.scopes)
    }

    @Test fun oldAppJsonWithoutNewKeysStillIngests() = withApi {
        val dev = pairedDevice()
        val r = postJson("/v1/ingest", """{"samples":[{"metric":"HEART_RATE","epochMs":${T0 - 1000},"value":61.0,"source":"HISTORY"}],"sleep":[]}""", dev.deviceToken)
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(1, testJson.decodeFromString<IngestResult>(r.bodyAsText()).samplesNew)
    }

    @Test fun bodyReplacesItsRangeSoPhoneDeletionsCarryOver() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, *original, "body")
        val a = T0 - 3 * 86_400_000L; val b = T0 - 86_400_000L; val c = T0 - 3_600_000L
        val first = ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(0, Long.MAX_VALUE, listOf(weigh(a, 73.1), weigh(b, 72.9), weigh(c)), WaistDto(day.toString(), 84.5))), dev.deviceToken)
        assertEquals(3, first.weighInsStored)
        assertEquals(c, state(dev.deviceToken).lastWeighInMs)
        assertEquals(listOf(day to 84.5), store.waists(day, day))

        // The phone deleted [b] and re-sends its last two days: [a] stays, [b] goes.
        val second = ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(T0 - 2 * 86_400_000L, Long.MAX_VALUE, listOf(weigh(c)))), dev.deviceToken)
        assertEquals(1, second.weighInsStored)
        assertEquals(listOf(a, c), store.weighIns(0, Long.MAX_VALUE).map { it.epochMs })
        assertEquals(est, store.weighIns(c, c).single().estimates)
    }

    @Test fun implausibleWeighInsAreSkippedAndBadEstimatesDropped() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, "body")
        val r = ingestOk(
            IngestBatch(
                emptyList(), emptyList(),
                body = BodySection(
                    0, Long.MAX_VALUE,
                    listOf(
                        weigh(T0 - 1_000, 400.0), // too heavy
                        weigh(T0 + 2 * 86_400_000L), // in the future
                        weigh(T0 - 2_000).copy(estimates = est.copy(fatPct = 95.0)), // kept, estimates dropped
                    ),
                    WaistDto("not-a-date", 80.0),
                ),
            ),
            dev.deviceToken,
        )
        assertEquals(1, r.weighInsStored)
        assertEquals(3, r.extrasSkipped)
        assertNull(store.weighIns(0, Long.MAX_VALUE).single().estimates)
    }

    @Test fun nutritionReplacesWholeDaysAndCleansText() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, "nutrition")
        val y = day.minusDays(1)
        ingestOk(
            IngestBatch(emptyList(), emptyList(), nutrition = NutritionSection(y.toString(), day.toString(), listOf(
                food(y, "Porridge", 320, "BREAKFAST"),
                food(day, "  Chicken\u0000 salad  ", 450, source = "PHOTO_ESTIMATE"),
                FoodEntryDto(day.toString(), T0 - 500, "WATER", "Water", "250 ml", waterMl = 250),
                food(day, "Mystery", 100, meal = "BRUNCH"), // unknown meal
            ))),
            dev.deviceToken,
        ).also { assertEquals(3, it.foodStored); assertEquals(1, it.extrasSkipped) }
        val today = store.food(day, day)
        assertEquals(listOf("Chicken salad", "Water"), today.map { it.name })
        assertEquals("PHOTO_ESTIMATE", today.first().source)
        assertEquals(day.toString(), state(dev.deviceToken).lastFoodDate)

        // Today re-sent without the salad: yesterday is untouched, today loses it.
        ingestOk(IngestBatch(emptyList(), emptyList(), nutrition = NutritionSection(day.toString(), day.toString(), listOf(food(day, "Soup", 200)))), dev.deviceToken)
        assertEquals(listOf("Porridge"), store.food(y, y).map { it.name })
        assertEquals(listOf("Soup"), store.food(day, day).map { it.name })
    }

    @Test fun coachAddsCompletionsAndReplacesTheSnapshot() = withApi {
        val dev = pairedDevice()
        grant(dev.deviceToken, "coach", "breathing")
        val section = CoachSection(
            T0, CoachGoalsDto(listOf("LOSE_FAT", "MOVE_MORE"), 70.0, 2100, 8000, 450, "23:00", "07:00"),
            listOf(CompletionDto("STEPS", day.toString(), T0), CompletionDto("STEPS", day.minusDays(1).toString(), T0), CompletionDto("bad kind", day.toString(), T0)),
            listOf(StreakDto("STEPS", 2, 5, day.toString())),
        )
        assertEquals(2, ingestOk(IngestBatch(emptyList(), emptyList(), coach = section), dev.deviceToken).completionsNew)
        assertEquals(0, ingestOk(IngestBatch(emptyList(), emptyList(), coach = section), dev.deviceToken).completionsNew)
        assertEquals(2, store.completions(day.minusDays(7), day).size)
        val snap = testJson.decodeFromString<CoachSection>(store.snapshot("coach")!!.first)
        assertEquals(2100, snap.goals!!.kcalTarget)
        assertEquals(1, snap.streaks.size)

        ingestOk(IngestBatch(emptyList(), emptyList(), breathing = BreathingSection(T0, 12, 10, 95.6, 89.0, 0.02, 1, true, listOf(BreathingNightDto(T0 - 30_000_000, 94.0, 89.0, 14, true)))), dev.deviceToken)
        assertEquals(1, store.breathingNights(0, Long.MAX_VALUE).size)
        val s = state(dev.deviceToken)
        assertEquals(day.toString(), s.lastCompletionDate)
        assertNotNull(s.coachUpdatedMs); assertNotNull(s.breathingComputedMs)
    }

    @Test fun tooManyExtraItemsIsRefusedWhole() = withApi(limits = dev.avijit.orbit.server.Limits(maxExtraItems = 2)) {
        val dev = pairedDevice()
        grant(dev.deviceToken, "body")
        val r = postJson("/v1/ingest", testJson.encodeToString(IngestBatch(emptyList(), emptyList(), body = BodySection(0, Long.MAX_VALUE, (1..3).map { weigh(T0 - it * 1000L) }))), dev.deviceToken)
        assertEquals(HttpStatusCode.PayloadTooLarge, r.status)
    }

    // ---- per-device keys (review fixes) ----

    @Test fun aFreshPhoneAgainstAServerWithDataLosesNothing() = withApi {
        val old = pairedDevice("Old Pixel")
        grant(old.deviceToken, "body", "nutrition")
        ingestOk(IngestBatch(emptyList(), emptyList(),
            body = BodySection(0, T0, listOf(weigh(T0 - 86_400_000L).copy(uid = "old-weigh-0001"))),
            nutrition = NutritionSection(day.toString(), day.toString(), listOf(food(day, "Porridge", 320).copy(uid = "old-food-00001"))),
        ), old.deviceToken)
        // A reinstalled phone pairs again (a new device) and sends empty replace windows over everything.
        val fresh = pairedDevice("New Pixel")
        grant(fresh.deviceToken, "body", "nutrition")
        ingestOk(IngestBatch(emptyList(), emptyList(),
            body = BodySection(0, Long.MAX_VALUE, emptyList()),
            nutrition = NutritionSection("1970-01-01", "9999-12-31", emptyList()),
        ), fresh.deviceToken)
        assertEquals(1, store.weighInCount())
        assertEquals(listOf("Porridge"), store.food(day, day).map { it.name })
    }

    @Test fun twoDevicesDoNotEraseEachOther() = withApi {
        val a = pairedDevice("Pixel"); val b = pairedDevice("Tablet")
        for (d in listOf(a, b)) grant(d.deviceToken, "body", "nutrition")
        val from = T0 - 7 * 86_400_000L
        ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(from, T0, listOf(weigh(T0 - 3_600_000L, 72.0).copy(uid = "aaaa-0000-1"))),
            nutrition = NutritionSection(day.toString(), day.toString(), listOf(food(day, "Soup", 200).copy(uid = "aaaa-food-1")))), a.deviceToken)
        ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(from, T0, listOf(weigh(T0 - 7_200_000L, 72.3).copy(uid = "bbbb-0000-1"))),
            nutrition = NutritionSection(day.toString(), day.toString(), listOf(food(day, "Toast", 150).copy(uid = "bbbb-food-1")))), b.deviceToken)
        // Each re-sends its own window: the other's rows stay.
        ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(from, T0, listOf(weigh(T0 - 3_600_000L, 72.1).copy(uid = "aaaa-0000-1"))),
            nutrition = NutritionSection(day.toString(), day.toString(), listOf(food(day, "Soup", 210).copy(uid = "aaaa-food-1")))), a.deviceToken)
        assertEquals(listOf(72.3, 72.1), store.weighIns(0, Long.MAX_VALUE).map { it.weightKg })
        assertEquals(setOf("Soup", "Toast"), store.food(day, day).map { it.name }.toSet())
        assertEquals("upserted, not duplicated", 210, store.food(day, day).single { it.name == "Soup" }.kcal)
    }

    @Test fun additiveSectionsNeverDeleteAndTombstonesDeleteOnlyTheirOwnRow() = withApi {
        val a = pairedDevice("Pixel"); val b = pairedDevice("Tablet")
        grant(a.deviceToken, "body", "nutrition"); grant(b.deviceToken, "body")
        ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(0, T0, listOf(weigh(T0 - 5_000).copy(uid = "same-uid-0001")))), a.deviceToken)
        ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(0, T0, listOf(weigh(T0 - 6_000).copy(uid = "same-uid-0001")))), b.deviceToken)
        ingestOk(IngestBatch(emptyList(), emptyList(), body = BodySection(0, T0, emptyList(), additive = true)), a.deviceToken)
        assertEquals(2, store.weighInCount())
        val r = ingestOk(IngestBatch(emptyList(), emptyList(), deletions = listOf(
            dev.avijit.orbithealth.sync.DeletionDto("weigh_in", "same-uid-0001"),
            dev.avijit.orbithealth.sync.DeletionDto("food", "no-such-entry-1"),
        )), a.deviceToken)
        assertEquals(1, r.deletionsApplied)
        assertEquals(listOf(T0 - 6_000), store.weighIns(0, Long.MAX_VALUE).map { it.epochMs })
        // Without the scope a tombstone is skipped.
        val skipped = ingestOk(IngestBatch(emptyList(), emptyList(), deletions = listOf(dev.avijit.orbithealth.sync.DeletionDto("food", "bbbb-food-1"))), b.deviceToken)
        assertEquals(0, skipped.deletionsApplied); assertEquals(1, skipped.extrasSkipped)
    }
}
