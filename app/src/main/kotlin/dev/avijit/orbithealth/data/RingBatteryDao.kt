package dev.avijit.orbithealth.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/** One ring battery reading. It stays on the phone, and isn't cycle data: deleting cycle data keeps it. */
@Entity(tableName = "ring_battery")
data class RingBatteryEntity(@PrimaryKey val atMs: Long, val pct: Int)

@Dao
interface RingBatteryDao {
    /** A second reading for the same moment replaces the first. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(reading: RingBatteryEntity)

    @Query("SELECT * FROM ring_battery ORDER BY atMs DESC LIMIT 1")
    suspend fun latest(): RingBatteryEntity?

    /** Readings at or after [fromMs], oldest first. */
    @Query("SELECT * FROM ring_battery WHERE atMs >= :fromMs ORDER BY atMs")
    suspend fun since(fromMs: Long): List<RingBatteryEntity>

    @Query("DELETE FROM ring_battery WHERE atMs < :beforeMs")
    suspend fun deleteBefore(beforeMs: Long)

    @Query("DELETE FROM ring_battery")
    suspend fun clear()
}
