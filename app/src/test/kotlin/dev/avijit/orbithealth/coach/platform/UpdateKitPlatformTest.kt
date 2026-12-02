package dev.avijit.orbithealth.coach.platform

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.UpdateKit
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.cycle.FakeCareGate
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.ui.workout.FakePlaceStore
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** UPDATE_KIT on the phone: validated, never auto-applied, applied to the place store, undone. Synthetic ("Sam"). */
@RunWith(RobolectricTestRunner::class)
class UpdateKitPlatformTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(ctx, OrbitDatabase::class.java).allowMainThreadQueries().build()
    private val now = Instant.parse("2026-11-23T08:00:00Z")
    private val starter: ContentPack = ContentPack.parse(File("src/main/assets/content/starter.json").readText())

    private class FakeSetup(initial: CoachSetup) : CoachSetupStore {
        val state = MutableStateFlow(initial)
        override val setup: Flow<CoachSetup> = state
        override suspend fun save(setup: CoachSetup) { state.value = setup }
    }

    private val setup = FakeSetup(CoachSetupDefaults.of(male = false).copy(autoApplySmall = true, kit = Kit(gym = setOf("dumbbell"), home = setOf("band"))))
    private val places = FakePlaceStore(listOf(
        Place("gym", "Gym", PlaceKind.GYM, setOf("dumbbell")),
        Place("home", "Home", PlaceKind.HOME, setOf("band")),
    ))
    private val platform = RoomCoachPlatform(
        careGate = FakeCareGate(), db = db, setupStore = setup, pack = { starter }, goals = { CoachGoals(setOf(GoalKind.LOSE_FAT)) }, mayAutoBuild = { false },
        brain = { null }, scope = CoroutineScope(SupervisorJob() + Dispatchers.Default), clock = Clock.fixed(now, ZoneOffset.UTC), zone = { ZoneOffset.UTC },
        io = Dispatchers.Unconfined, places = { places },
    )

    @After fun close() { db.close() }

    private fun dto(id: String, payload: String) = ProposalDto(id, ProposalDto.UPDATE_KIT, "Add Treadmill to Home?", big = false, payload = Json.parseToJsonElement(payload).jsonObject, createdAt = now.toEpochMilli() - 1000)

    @Test fun aKitChangeWaitsForATapThenAppliesAndUndoes() = runBlocking {
        platform.receiveProposals(listOf(dto("prop-kit1", """{"placeKind":"home","add":["treadmill","kettlebell","custom:peloton_tread"],"remove":["band"]}""")))
        val pending = platform.proposals.pending.first().single()
        assertTrue("never auto-applied, whatever the setting", pending.big)
        assertTrue(pending.proposal is UpdateKit)
        assertEquals(setOf("band"), places.list.value.single { it.id == "home" }.kit)

        assertTrue(platform.proposals.accept("prop-kit1").isSuccess)
        assertEquals(setOf("treadmill", "kettlebell", "custom:peloton_tread"), places.list.value.single { it.id == "home" }.kit)
        assertEquals(setOf("treadmill", "kettlebell", "custom:peloton_tread"), setup.state.value.kit.home) // the setup's kit follows
        assertEquals(ProposalStatus.APPLIED, platform.proposals.recent.first().single().status)
        assertTrue("prop-kit1" in platform.proposals.undoable.first())

        assertTrue(platform.proposals.undo("prop-kit1").isSuccess)
        assertEquals(setOf("band"), places.list.value.single { it.id == "home" }.kit)
        assertEquals(setOf("band"), setup.state.value.kit.home)
        assertEquals(setOf("dumbbell"), places.list.value.single { it.id == "gym" }.kit)
    }

    @Test fun aNewKindOfPlaceIsCreatedAndUndoRemovesIt() = runBlocking {
        platform.receiveProposals(listOf(dto("prop-kit2", """{"placeKind":"OUTDOOR","add":["bar","jump_rope"]}""")))
        platform.proposals.accept("prop-kit2").getOrThrow()
        val park = places.list.value.single { it.kind == PlaceKind.OUTDOOR }
        assertEquals("Outdoors", park.name)
        assertEquals(setOf("bar", "jump_rope"), park.kit)
        platform.proposals.undo("prop-kit2").getOrThrow()
        assertEquals(listOf("gym", "home"), places.list.value.map { it.id }.sorted())
    }

    @Test fun aNamedPlaceIsChangedAndNothingElse() = runBlocking {
        places.save(Place("flat", "Sam's flat", PlaceKind.HOME, setOf("mat")))
        platform.receiveProposals(listOf(dto("prop-kit3", """{"placeId":"flat","placeKind":"HOME","add":["kettlebell"]}""")))
        val p = platform.proposals.pending.first().single().proposal as UpdateKit
        // The card names the place apply changes.
        assertEquals("Add Kettlebell to Sam's flat?", dev.avijit.orbithealth.ui.coach.KitCopy.question(p, places.list.value))
        platform.proposals.accept("prop-kit3").getOrThrow()
        assertEquals(setOf("mat", "kettlebell"), places.list.value.single { it.id == "flat" }.kit)
        assertEquals(setOf("band"), places.list.value.single { it.id == "home" }.kit)
        assertEquals(setOf("dumbbell"), places.list.value.single { it.id == "gym" }.kit)
    }

    @Test fun aPlaceIdOfAnotherKindOrUnknownIsRejected() = runBlocking {
        platform.receiveProposals(listOf(
            dto("prop-kit5", """{"placeId":"gym","placeKind":"HOME","add":["treadmill"]}"""),
            dto("prop-kit6", """{"placeId":"somewhere","placeKind":"HOME","add":["treadmill"]}"""),
        ))
        assertTrue(platform.proposals.pending.first().isEmpty())
        assertEquals(setOf("dumbbell"), places.list.value.single { it.id == "gym" }.kit)
        assertEquals(setOf("band"), places.list.value.single { it.id == "home" }.kit)
    }

    @Test fun theCardSaysWhenItWouldCreateAPlace() {
        val p = UpdateKit("k", "x", null, PlaceKind.HOTEL, listOf("band", "jump_rope"))
        assertEquals("Create a new Hotel place with Resistance band and Jump rope?", dev.avijit.orbithealth.ui.coach.KitCopy.question(p, places.list.value))
        assertEquals("Add Treadmill to Home?", dev.avijit.orbithealth.ui.coach.KitCopy.question(UpdateKit("k", "x", null, PlaceKind.HOME, listOf("treadmill")), places.list.value))
    }

    @Test fun unknownKitIsDeclined() = runBlocking {
        platform.receiveProposals(listOf(dto("prop-kit4", """{"placeKind":"HOME","add":["rocket_ship"]}""")))
        assertTrue(platform.proposals.pending.first().isEmpty())
        assertEquals(setOf("band"), places.list.value.single { it.id == "home" }.kit)
    }
}
