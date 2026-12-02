package dev.avijit.orbit.server

import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.SampleDto
import dev.avijit.orbithealth.sync.WeighInDto
import dev.avijit.orbithealth.sync.WorkoutSessionDto
import dev.avijit.orbithealth.sync.WorkoutSetDto
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schema v5: Sam's workouts, sets, coach memory and proposals. */
class CoachStoreTest {
    private fun <T> withStore(block: (Store) -> T): T = withTempDir { dir -> Store(ServerHome(dir).dbFile).use(block) }

    private fun device(id: String) = DeviceRow(id, "Pixel $id", "hash-$id", setOf("training"), 1_000, null, false)
    private fun session(uid: String, start: Long) = WorkoutSessionDto(uid, start, start + 3_000_000, "p1", "s1", "HOME", "GOOD")
    private fun set(uid: String, session: String, i: Int, load: Double? = 12.0) = WorkoutSetDto(uid, session, "goblet_squat", i, 10, load, 7)

    @Test fun workoutsArePerDeviceAndTombstonesOnlyTouchTheirOwnRows() = withStore { s ->
        s.insertDevice(device("a")); s.insertDevice(device("b"))
        assertEquals(1 to 2, s.syncWorkouts("a", listOf(session("sam-sess-0001", 10_000)), listOf(set("sam-set-0001", "sam-sess-0001", 0), set("sam-set-0002", "sam-sess-0001", 1))))
        // Phone b happens to use the same uid: a separate row, never an overwrite.
        s.syncWorkouts("b", listOf(session("sam-sess-0001", 20_000)), listOf(set("sam-set-0001", "sam-sess-0001", 0)))
        // A re-send updates in place.
        s.syncWorkouts("a", listOf(session("sam-sess-0001", 10_000).copy(feeling = "HARD")), listOf(set("sam-set-0001", "sam-sess-0001", 0, 14.0)))
        val sessions = s.workoutSessions(0, Long.MAX_VALUE)
        assertEquals(2, sessions.size)
        assertEquals("HARD", sessions.first { it.startedAt == 10_000L }.feeling)
        assertEquals(3, s.workoutSets(0, Long.MAX_VALUE).size)
        assertEquals(14.0, s.workoutSets(0, 15_000).first { it.setIndex == 0 }.loadKg!!, 0.0)
        assertEquals(20_000L, s.lastWorkoutMs())

        assertTrue(s.deleteWorkoutSession("a", "sam-sess-0001")) // its sets go with it
        assertEquals(listOf(20_000L), s.workoutSessions(0, Long.MAX_VALUE).map { it.startedAt })
        assertEquals(1, s.workoutSets(0, Long.MAX_VALUE).size)
        assertFalse(s.deleteWorkoutSet("a", "sam-set-0001"))
        assertTrue(s.deleteWorkoutSet("b", "sam-set-0001"))
        assertEquals(0, s.workoutSets(0, Long.MAX_VALUE).size)
    }

    @Test fun memoryIsSharedNewestWinsAndForgettingWipesTheText() = withStore { s ->
        s.insertDevice(device("a"))
        val fact = MemoryFactDto("sam-fact-0001", "Knees dislike jumping", MemoryFactDto.LIMITATION, MemoryFactDto.SOURCE_USER, 100, 100)
        assertTrue(s.upsertMemory(fact, "a"))
        assertFalse(s.upsertMemory(fact.copy(text = "older edit", updatedAt = 50), "a")) // stale
        assertTrue(s.upsertMemory(fact.copy(text = "Knees dislike deep jumps", updatedAt = 200), "a"))
        s.upsertMemory(MemoryFactDto("sam-fact-0002", "Trains before work", MemoryFactDto.SCHEDULE, MemoryFactDto.SOURCE_CHAT, 150, 150), null)
        assertEquals(listOf("Knees dislike deep jumps", "Trains before work"), s.activeMemory(40).map { it.text })
        assertEquals(1, s.activeMemory(1).size)
        assertEquals(1, s.activeMemoryCount("a"))
        val seq = s.memorySeq()!!
        assertEquals(3L, seq) // one server change sequence, whatever the phones' clocks say

        assertTrue(s.forgetMemory("sam-fact-0001", 300))
        assertFalse(s.forgetMemory("sam-fact-0001", 301)) // already forgotten
        val forgotten = s.memoryFacts(seq).single()
        assertTrue(forgotten.forgotten)
        assertEquals("", forgotten.text)
        assertEquals(seq + 1, forgotten.seq)
        assertEquals(listOf("Trains before work"), s.activeMemory(40).map { it.text })
        // A late re-send of the forgotten fact, even with a far newer timestamp, cannot bring it back.
        assertFalse(s.upsertMemory(fact.copy(updatedAt = Long.MAX_VALUE / 2), "a"))
        assertEquals(1, s.forgetAllMemory(400))
        assertTrue(s.activeMemory(40).isEmpty())
    }

    @Test fun tombstonesAlwaysWinWhateverTheTimestamps() = withStore { s ->
        val fact = MemoryFactDto("sam-fact-0009", "Likes rowing", MemoryFactDto.PREFERENCE, MemoryFactDto.SOURCE_USER, 100, 900)
        s.upsertMemory(fact, null)
        // A phone with a slow clock forgets it: the tombstone still wins over the newer edit.
        assertTrue(s.upsertMemory(fact.copy(text = "", forgotten = true, updatedAt = 200), null))
        assertTrue(s.memoryFact("sam-fact-0009")!!.forgotten)
        // Forgetting a uid the server never saw leaves a tombstone, so its delayed first send is refused.
        assertTrue(s.forgetMemory("sam-fact-late1", 1_000))
        assertFalse(s.upsertMemory(MemoryFactDto("sam-fact-late1", "Hates burpees", "OTHER", "USER", 500, 500), null))
        assertTrue(s.activeMemory(40).isEmpty())
    }

    @Test fun tombstonesPerDeviceAreBoundedAndRealFactsNeverPruned() = withTempDir { dir ->
        Store(ServerHome(dir).dbFile, maxTombstonesPerDevice = 3).use { s ->
            s.insertDevice(device("a")); s.insertDevice(device("b"))
            s.upsertMemory(MemoryFactDto("sam-real-0001", "Trains before work", "SCHEDULE", "USER", 1, 1), "a")
            s.forgetMemory("sam-real-0002", 5, "a") // a forgotten fact of b's... any device's tombstone counts for its writer
            for (i in 1..5) s.forgetMemory("sam-junk-000$i", 100L + i, "a") // unknown uids via DELETE
            // and forgotten facts pushed in ingest
            s.upsertMemory(MemoryFactDto("sam-junk-0006", "", "OTHER", "USER", 200, 200, forgotten = true), "a")
            s.forgetMemory("sam-b-000001", 50, "b")
            assertEquals(3, s.tombstoneCount("a"))
            assertEquals(1, s.tombstoneCount("b")) // another device is untouched
            // the newest three of a's tombstones survive; the real fact is never pruned
            assertEquals(setOf("sam-junk-0004", "sam-junk-0005", "sam-junk-0006"),
                s.allMemory().filter { it.forgotten && it.uid.startsWith("sam-junk") || it.uid == "sam-real-0002" }.map { it.uid }.toSet())
            assertEquals(listOf("Trains before work"), s.activeMemory(40).map { it.text })
        }
        assertEquals(2_000, Store.MAX_TOMBSTONES_PER_DEVICE)
    }

    @Test fun proposalsAreStoredAndAckedNeverApplied() = withStore { s ->
        val p = ProposalDto("pr-1", ProposalDto.ADD_REST_DAY, "Take Thursday off", false, buildJsonObject { put("date", "2026-11-26") }, 1_000)
        s.insertProposal(p, null)
        assertEquals(p.copy(seq = 1), s.proposal("pr-1"))
        assertEquals(1, s.proposals(0).size)
        assertEquals(1, s.pendingProposalCount())
        assertTrue(s.hasPendingProposal(ProposalDto.ADD_REST_DAY, p.payload.toString()))
        assertEquals(Store.Ack.CONFLICT, s.ackProposal("pr-1", ProposalDto.UNDONE, 1_500)) // not applied yet
        assertEquals(Store.Ack.CHANGED, s.ackProposal("pr-1", ProposalDto.APPLIED, 2_000))
        assertEquals(Store.Ack.UNCHANGED, s.ackProposal("pr-1", ProposalDto.APPLIED, 2_500))
        assertEquals(Store.Ack.CONFLICT, s.ackProposal("pr-1", ProposalDto.DECLINED, 2_600))
        assertEquals(ProposalDto.APPLIED, s.proposal("pr-1")!!.status)
        assertEquals(2_000L, s.proposal("pr-1")!!.updatedAt)
        assertEquals(2L, s.proposalsSeq())
        assertEquals(1, s.proposals(1).size)
        assertEquals(0, s.proposals(2).size)
        assertEquals(Store.Ack.CHANGED, s.ackProposal("pr-1", ProposalDto.UNDONE, 3_000))
        assertEquals(Store.Ack.CONFLICT, s.ackProposal("pr-1", ProposalDto.APPLIED, 3_100))
        assertFalse(s.hasPendingProposal(ProposalDto.ADD_REST_DAY, p.payload.toString()))
        assertEquals(Store.Ack.UNKNOWN, s.ackProposal("nope", ProposalDto.APPLIED, 3_000))
        s.insertProposal(p.copy(id = "pr-2", kind = ProposalDto.REMEMBER_FACT), null)
        assertEquals(listOf("pr-1"), s.proposals(0, hidden = setOf(ProposalDto.REMEMBER_FACT)).map { it.id })
    }

    @Test fun anEarlyV5DatabaseGetsTheChangeSequence() = withTempDir { dir ->
        val file = ServerHome(dir).dbFile
        Store(file).use { s ->
            s.upsertMemory(MemoryFactDto("sam-fact-0001", "a", "OTHER", "USER", 1, 10), null)
            s.upsertMemory(MemoryFactDto("sam-fact-0002", "b", "OTHER", "USER", 1, 5), null)
        }
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { st ->
                st.execute("DROP INDEX coach_memory_seq"); st.execute("ALTER TABLE coach_memory DROP COLUMN seq"); st.execute("DELETE FROM seq_counters")
            }
        }
        Store(file).use { s ->
            assertEquals(listOf("sam-fact-0002", "sam-fact-0001"), s.memoryFacts(0).map { it.uid }) // numbered in time order
            s.forgetMemory("sam-fact-0002", 20)
            assertEquals(3L, s.memorySeq()) // the counter continues after the backfill
        }
    }

    @Test fun schema4DatabaseUpgradesToV5WithoutLosingData() = withTempDir { dir ->
        val file = ServerHome(dir).dbFile
        Store(file).use { s ->
            s.insertDevice(device("a"))
            s.insertSamples(listOf(SampleDto("HEART_RATE", 1_000, 60.0, "HISTORY")), "a")
            s.syncWeighIns("a", 0, Long.MAX_VALUE, listOf(WeighInDto(1_000, 72.0, uid = "sam-weigh-0001")), replace = false)
        }
        // Make it a schema-4 database: none of the v5 tables, user_version 4.
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { st ->
                for (t in Store.V5_TABLES) st.execute("DROP TABLE $t")
                st.execute("PRAGMA user_version = 4")
            }
        }
        repeat(2) { // and opening twice is a no-op (idempotent)
            Store(file).use { s ->
                assertEquals(listOf(60.0), s.samples("HEART_RATE", 0, 10_000).map { it.value })
                assertEquals(1, s.weighInCount())
                assertEquals(setOf("training"), s.device("a")!!.scopes)
                assertEquals(it, s.workoutSessions(0, Long.MAX_VALUE).size) // the first open's row survives the second
                if (it == 0) assertNull(s.lastWorkoutMs())
                assertNull(s.memorySeq())
                s.syncWorkouts("a", listOf(session("sam-sess-000$it", 5_000L + it)), emptyList())
            }
        }
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { rs -> rs.next(); assertEquals(5, rs.getInt(1)) } }
        }
        assertEquals(5, Store.SCHEMA_VERSION)
    }

    @Test fun anEarlyV5DatabaseGainsTheModeTablesIdempotently() = withTempDir { dir ->
        val file = ServerHome(dir).dbFile
        Store(file).use { s ->
            s.insertDevice(device("a"))
            s.syncWorkouts("a", listOf(session("sam-sess-0001", 5_000L)), emptyList())
        }
        // A v5 database from before the 0.9 modes build: no mode tables.
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { st -> for (t in Store.V5_MODE_TABLES) st.execute("DROP TABLE $t") }
        }
        repeat(2) {
            Store(file).use { s ->
                assertEquals(1, s.workoutSessions(0, Long.MAX_VALUE).size)
                assertEquals(it, s.proofJudgements(0, Long.MAX_VALUE).size)
                s.insertProofJudgement(ProofJudgementRow("a", 6_000L + it, "MEAL", false, "UNCLEAR", 0.0, null))
            }
        }
        java.sql.DriverManager.getConnection("jdbc:sqlite:$file").use { c ->
            c.createStatement().use { st -> st.executeQuery("PRAGMA user_version").use { rs -> rs.next(); assertEquals(5, rs.getInt(1)) } }
        }
    }
}
