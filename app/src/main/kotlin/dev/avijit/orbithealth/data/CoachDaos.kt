package dev.avijit.orbithealth.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface TrainingDao {
    @Query("SELECT * FROM programs WHERE active = 1 ORDER BY updatedAtMs DESC LIMIT 1")
    fun activeProgram(): Flow<ProgramEntity?>

    @Query("SELECT * FROM programs WHERE active = 1 ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun activeProgramNow(): ProgramEntity?

    @Query("SELECT COUNT(*) FROM programs")
    suspend fun programCount(): Int

    /** The highest version any stored programme has had (versions only grow, across rebuilds too). */
    @Query("SELECT MAX(version) FROM programs")
    suspend fun maxVersion(): Int?

    @Upsert
    suspend fun upsertProgram(p: ProgramEntity)

    @Query("UPDATE programs SET active = 0 WHERE id != :keep AND active = 1")
    suspend fun deactivateOthers(keep: String)

    @Upsert
    suspend fun upsertSession(s: WorkoutSessionEntity)

    @Query("SELECT * FROM workout_sessions WHERE uid = :uid")
    suspend fun session(uid: String): WorkoutSessionEntity?

    @Query("SELECT * FROM workout_sessions ORDER BY startedAtMs DESC LIMIT :limit")
    fun recentSessions(limit: Int): Flow<List<WorkoutSessionEntity>>

    @Query("SELECT * FROM workout_sessions WHERE startedAtMs >= :fromMs ORDER BY startedAtMs")
    suspend fun sessionsSince(fromMs: Long): List<WorkoutSessionEntity>

    @Upsert
    suspend fun upsertSet(s: WorkoutSetEntity)

    @Query("SELECT * FROM workout_sets WHERE sessionUid = :sessionUid ORDER BY setIndex, loggedAtMs")
    fun setsFor(sessionUid: String): Flow<List<WorkoutSetEntity>>

    @Query("SELECT * FROM workout_sets WHERE exerciseId = :exerciseId ORDER BY loggedAtMs")
    fun setsOf(exerciseId: String): Flow<List<WorkoutSetEntity>>

    @Query("SELECT * FROM workout_sets WHERE exerciseId = :exerciseId ORDER BY loggedAtMs")
    suspend fun setsOfNow(exerciseId: String): List<WorkoutSetEntity>

    @Query("SELECT * FROM workout_sets WHERE loggedAtMs >= :fromMs ORDER BY loggedAtMs")
    suspend fun setsSince(fromMs: Long): List<WorkoutSetEntity>

    /** The RPE of the latest finished session's sets (planToday's "felt very hard" rule). */
    @Query(
        "SELECT MAX(rpe) FROM workout_sets WHERE sessionUid = (SELECT uid FROM workout_sessions WHERE endedAtMs IS NOT NULL " +
            "ORDER BY endedAtMs DESC LIMIT 1)",
    )
    suspend fun lastSessionMaxRpe(): Int?

    // Server push: rows changed since a cursor (updatedAtMs, then uid for ties).
    @Query("SELECT * FROM workout_sessions WHERE updatedAtMs > :afterMs ORDER BY updatedAtMs, uid LIMIT :limit")
    suspend fun sessionsChangedAfter(afterMs: Long, limit: Int): List<WorkoutSessionEntity>

    @Query("SELECT * FROM workout_sets WHERE updatedAtMs > :afterMs ORDER BY updatedAtMs, uid LIMIT :limit")
    suspend fun setsChangedAfter(afterMs: Long, limit: Int): List<WorkoutSetEntity>

    @Query("SELECT MAX(endedAtMs) FROM workout_sessions")
    suspend fun lastWorkoutMs(): Long?

    @Query("SELECT COUNT(*) FROM workout_sessions")
    suspend fun sessionCount(): Int
}

@Dao
interface ProposalDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(p: ProposalEntity): Long

    @Upsert
    suspend fun upsert(p: ProposalEntity)

    @Query("SELECT * FROM proposals WHERE id = :id")
    suspend fun byId(id: String): ProposalEntity?

    @Query("SELECT * FROM proposals WHERE status = 'PENDING' ORDER BY createdAtMs DESC")
    fun pending(): Flow<List<ProposalEntity>>

    @Query("SELECT * FROM proposals ORDER BY updatedAtMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<ProposalEntity>>

    /** Statuses still to be acknowledged on the server, oldest first. */
    @Query("SELECT * FROM proposals WHERE ackPending IS NOT NULL ORDER BY updatedAtMs LIMIT :limit")
    suspend fun unacked(limit: Int): List<ProposalEntity>

    @Query("UPDATE proposals SET ackPending = NULL WHERE id = :id AND ackPending = :status")
    suspend fun acked(id: String, status: String)

    /** The applied proposal that produced programme [version], if any (Undo of the latest change). */
    @Query("SELECT * FROM proposals WHERE status = 'APPLIED' AND appliedVersion = :version ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun appliedAt(version: Int): ProposalEntity?

    @Query("SELECT * FROM proposals WHERE status = 'APPLIED' AND kind = :kind AND updatedAtMs >= :sinceMs")
    suspend fun appliedOfKindSince(kind: String, sinceMs: Long): List<ProposalEntity>

    /** The newest change still applied to programme [programId] (the only one Undo may take back). */
    @Query("SELECT * FROM proposals WHERE status = 'APPLIED' AND appliedProgramId = :programId ORDER BY updatedAtMs DESC, appliedVersion DESC LIMIT 1")
    suspend fun latestApplied(programId: String): ProposalEntity?
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM coach_memory WHERE forgotten = 0 ORDER BY updatedAtMs DESC")
    fun active(): Flow<List<CoachMemoryEntity>>

    @Query("SELECT * FROM coach_memory WHERE forgotten = 0")
    suspend fun activeNow(): List<CoachMemoryEntity>

    @Query("SELECT * FROM coach_memory WHERE uid = :uid")
    suspend fun byUid(uid: String): CoachMemoryEntity?

    @Upsert
    suspend fun upsert(f: CoachMemoryEntity)

    @Query("SELECT * FROM coach_memory WHERE dirty = 1 ORDER BY updatedAtMs LIMIT :limit")
    suspend fun dirty(limit: Int): List<CoachMemoryEntity>

    /** Marks [uid] pushed, unless it changed again after [updatedAtMs] was read. */
    @Query("UPDATE coach_memory SET dirty = 1 WHERE forgotten = 0")
    suspend fun markAllDirty()

    @Query("UPDATE coach_memory SET dirty = 0 WHERE uid = :uid AND updatedAtMs = :updatedAtMs")
    suspend fun pushed(uid: String, updatedAtMs: Long)
}

@Dao
interface CheckInDao {
    @Query("SELECT * FROM checkins WHERE day = :day")
    fun forDay(day: Long): Flow<CheckInEntity?>

    @Upsert
    suspend fun upsert(c: CheckInEntity)
}

@Dao
interface ExternalSampleDao {
    /** Returns each row id, or -1 where (metric, epochMs, source) already existed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<ExternalSampleEntity>): List<Long>

    /** A reading the source changed (Health Connect update): same metric, time and source, new value. */
    @Query("UPDATE external_samples SET value = :value, endMs = :endMs WHERE metric = :metric AND epochMs = :epochMs AND source = :source")
    suspend fun updateValue(metric: String, epochMs: Long, source: String, value: Double, endMs: Long?)

    @Query("SELECT * FROM external_samples WHERE metric = :metric AND epochMs BETWEEN :fromMs AND :toMs ORDER BY epochMs")
    fun between(metric: String, fromMs: Long, toMs: Long): Flow<List<ExternalSampleEntity>>

    @Query("SELECT * FROM external_samples WHERE metric = :metric AND epochMs BETWEEN :fromMs AND :toMs ORDER BY epochMs")
    suspend fun betweenNow(metric: String, fromMs: Long, toMs: Long): List<ExternalSampleEntity>

    @Query("SELECT * FROM external_samples WHERE metric = :metric ORDER BY epochMs DESC LIMIT 1")
    suspend fun latest(metric: String): ExternalSampleEntity?

    @Query("DELETE FROM external_samples WHERE source LIKE :sourcePrefix || '%'")
    suspend fun deleteSource(sourcePrefix: String): Int

    @Query("SELECT COUNT(*) FROM external_samples")
    suspend fun count(): Int
}

// ---- 0.9 coach modes, places and the behaviour record ----

@Dao
interface CoachModeDao {
    @Query("SELECT * FROM coach_mode WHERE id = 1")
    fun row(): Flow<CoachModeEntity?>

    @Query("SELECT * FROM coach_mode WHERE id = 1")
    suspend fun rowNow(): CoachModeEntity?

    @Upsert
    suspend fun upsert(row: CoachModeEntity)

    /** Changes only this answer. Returns 0 if there's no row yet. */
    @Query("UPDATE coach_mode SET eatingDisorderHistory = :yes, updatedAtMs = :nowMs WHERE id = 1")
    suspend fun saveEatingDisorder(yes: Boolean, nowMs: Long): Int

    /** Changes only the "I'm pregnant" answer. Returns 0 if there's no row yet. */
    @Query("UPDATE coach_mode SET pregnant = :yes, updatedAtMs = :nowMs WHERE id = 1")
    suspend fun savePregnant(yes: Boolean, nowMs: Long): Int
}

@Dao
interface PlaceDao {
    @Query("SELECT * FROM places ORDER BY sortOrder, createdAtMs")
    fun all(): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM places ORDER BY sortOrder, createdAtMs")
    suspend fun allNow(): List<PlaceEntity>

    @Query("SELECT COUNT(*) FROM places")
    suspend fun count(): Int

    @Upsert
    suspend fun upsert(place: PlaceEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(places: List<PlaceEntity>): List<Long>

    @Query("DELETE FROM places WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM machine_settings WHERE placeId = :placeId AND exerciseId = :exerciseId")
    fun setting(placeId: String, exerciseId: String): Flow<MachineSettingEntity?>

    @Upsert
    suspend fun upsertSetting(s: MachineSettingEntity)

    @Query("DELETE FROM machine_settings WHERE placeId = :placeId AND exerciseId = :exerciseId")
    suspend fun deleteSetting(placeId: String, exerciseId: String)

    @Query("DELETE FROM machine_settings WHERE placeId = :placeId")
    suspend fun deleteSettingsOf(placeId: String)

    @Insert
    suspend fun insertBusy(e: BusyEventEntity): Long

    @Query("SELECT * FROM busy_events WHERE placeId = :placeId AND atMs >= :fromMs ORDER BY atMs")
    suspend fun busySince(placeId: String, fromMs: Long): List<BusyEventEntity>
}

@Dao
interface ProofDao {
    @Upsert
    suspend fun upsert(p: ProofEntity)

    @Query("SELECT * FROM proofs WHERE date = :date ORDER BY createdAt")
    fun forDate(date: String): Flow<List<ProofEntity>>

    @Query("SELECT * FROM proofs WHERE date = :date ORDER BY createdAt")
    suspend fun forDateNow(date: String): List<ProofEntity>
}

@Dao
interface InsightDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(e: InsightEventEntity): Long

    @Query("SELECT * FROM insight_events ORDER BY atMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<InsightEventEntity>>

    @Query("SELECT * FROM insight_events WHERE synced = 0 ORDER BY atMs, uid LIMIT :limit")
    suspend fun unsynced(limit: Int): List<InsightEventEntity>

    @Query("UPDATE insight_events SET synced = 1 WHERE uid IN (:uids)")
    suspend fun markSynced(uids: List<String>)

    @Query("SELECT COUNT(*) FROM insight_events")
    suspend fun count(): Int
}

@Dao
interface DietPrefsDao {
    @Query("SELECT * FROM diet_prefs WHERE id = 1")
    fun row(): Flow<DietPrefsEntity?>

    @Query("SELECT * FROM diet_prefs WHERE id = 1")
    suspend fun rowNow(): DietPrefsEntity?

    @Upsert
    suspend fun upsert(row: DietPrefsEntity)
}
