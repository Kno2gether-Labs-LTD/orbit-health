package dev.avijit.orbithealth.data

import dev.avijit.orbithealth.scale.RawWeighIn
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.StoredAssignment
import dev.avijit.orbithealth.scale.StoredWeighIn
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** One stored weigh-in (raw scale values; estimates are computed when shown). */
data class BodyMeasurement(
    val id: Long,
    val at: Instant,
    val kg: Double,
    val impedanceOhm: Int?,
    val vendorBmi: Double?,
    val vendorFatPct: Double?,
    val source: String,
    val deviceId: String?,
    val slot: Int?,
    val isOffline: Boolean,
)

/** A stored scale record waiting on Weight & body for "This was me" or "Not me". */
data class UnassignedWeighIn(val id: Long, val at: Instant, val kg: Double, val impedanceOhm: Int?, val slot: Int?)

/** What [BodyMeasurementRepository.saveStoredRecords] did: new records kept as the owner's, and new ones to check. */
data class StoredSaveResult(val assigned: Int, val unassigned: Int) {
    val total: Int get() = assigned + unassigned
}

/**
 * Weigh-ins in the encrypted database. Not part of the server push (yet). Simulator weigh-ins are never stored.
 * [measurements] only ever returns plausible weights, so a stray row can't break the estimates.
 */
class BodyMeasurementRepository(
    private val dao: BodyMeasurementDao,
    private val clock: Clock,
    private val tombstones: TombstoneDao? = null,
    private val unassignedDao: UnassignedWeighInDao? = null,
    /** Called with a deleted weigh-in's uid (Health Connect removes its copy). */
    private val onDeleted: suspend (uid: String) -> Unit = {},
    /** Runs a block in one database transaction (Room's withTransaction in the app; tests may run it directly). */
    private val transaction: suspend (suspend () -> Unit) -> Unit = { it() },
) {

    fun measurements(from: Instant, to: Instant): Flow<List<BodyMeasurement>> =
        dao.between(from.toEpochMilli(), to.toEpochMilli()).map { l -> l.filter { it.weightKg in KG_RANGE }.map { it.toDomain() } }

    fun latest(): Flow<BodyMeasurement?> = dao.latest().map { it?.takeIf { e -> e.weightKg in KG_RANGE }?.toDomain() }

    /** Stores a weigh-in the user just did; returns its id. */
    suspend fun saveFinal(f: ScaleEvent.Final, deviceId: String?, source: String = SOURCE_LIVE, at: Instant = clock.instant()): Long {
        require(f.kg in KG_RANGE) { "implausible weight" }
        return dao.insert(
            BodyMeasurementEntity(
                timestampMs = at.toEpochMilli(), weightKg = f.kg, impedanceOhm = f.impedanceOhm, vendorBmi = f.vendorBmi,
                vendorFatPct = f.vendorFatPct, source = source, deviceId = deviceId, slot = f.slot, isOffline = false, memberId = null,
            ),
        )
    }

    /** [saveStoredRecords]'s count of new records (kept or waiting). */
    suspend fun saveStored(records: List<StoredWeighIn>, deviceId: String?, profileKg: Double? = null): Int =
        saveStoredRecords(records, deviceId, profileKg).total

    /**
     * Stores records the scale kept offline. Skips rows outside [KG_RANGE] and any already stored, waiting or turned
     * down with "Not me": a duplicate has the same weight, impedance and slot within [DUPLICATE_WINDOW] (the scale's
     * "seconds ago" makes a resent record land a few seconds off; a "Not me" tombstone matches on weight and slot).
     * Two real weigh-ins of the same weight minutes apart are both kept.
     *
     * Each new record is the owner's only when it fits their weight (scale-core [StoredAssignment]: within 3 kg of the
     * recent smoothed weight or the 7-day trend, else of [profileKg] when there is no history); otherwise it waits in
     * the unassigned list. Without an unassigned store (tests, old callers) every record is the owner's.
     */
    suspend fun saveStoredRecords(records: List<StoredWeighIn>, deviceId: String?, profileKg: Double? = null): StoredSaveResult {
        val plausible = records.filter { it.kg in KG_RANGE }.sortedBy { it.at }
        if (plausible.isEmpty()) return StoredSaveResult(0, 0)
        val historyFrom = plausible.first().at.minus(HISTORY_WINDOW).toEpochMilli()
        val history = dao.from(historyFrom).filter { it.weightKg in KG_RANGE && it.memberId == null }
            .map { RawWeighIn(Instant.ofEpochMilli(it.timestampMs), it.weightKg, it.impedanceOhm) }.toMutableList()
        var assigned = 0
        var waiting = 0
        val w = DUPLICATE_WINDOW.toMillis()
        for (r in plausible) {
            val ms = r.at.toEpochMilli()
            val dupe = dao.near(ms - w, ms + w).any { abs(it.weightKg - r.kg) < 0.005 && it.impedanceOhm == r.impedanceOhm && it.slot == r.slot } ||
                (unassignedDao?.near(ms - w, ms + w).orEmpty()).any {
                    abs(it.weightKg - r.kg) < 0.005 && it.slot == r.slot &&
                        (it.status == UnassignedWeighInEntity.REJECTED || it.impedanceOhm == r.impedanceOhm)
                }
            if (dupe) continue
            val owner = unassignedDao == null || StoredAssignment.decide(r.at, r.kg, history, profileKg) == StoredAssignment.Decision.OWNER
            if (owner) {
                dao.insert(
                    BodyMeasurementEntity(
                        timestampMs = ms, weightKg = r.kg, impedanceOhm = r.impedanceOhm, vendorBmi = r.vendorBmi,
                        vendorFatPct = r.vendorFatPct, source = SOURCE_OFFLINE, deviceId = deviceId, slot = r.slot, isOffline = true,
                        memberId = null,
                    ),
                )
                history += RawWeighIn(r.at, r.kg, r.impedanceOhm)
                assigned++
            } else {
                unassignedDao!!.insert(
                    UnassignedWeighInEntity(
                        timestampMs = ms, weightKg = r.kg, impedanceOhm = r.impedanceOhm, vendorBmi = r.vendorBmi,
                        vendorFatPct = r.vendorFatPct, deviceId = deviceId, slot = r.slot,
                        status = UnassignedWeighInEntity.PENDING, receivedAtMs = clock.millis(),
                    ),
                )
                waiting++
            }
        }
        return StoredSaveResult(assigned, waiting)
    }

    /** Stored records waiting for the owner's answer, newest first. */
    fun unassigned(): Flow<List<UnassignedWeighIn>> = (unassignedDao?.pending() ?: kotlinx.coroutines.flow.flowOf(emptyList())).map { l ->
        l.map { UnassignedWeighIn(it.id, Instant.ofEpochMilli(it.timestampMs), it.weightKg, it.impedanceOhm, it.slot) }
    }

    /** "This was me": the waiting record becomes the owner's stored weigh-in. Returns false when it was gone. */
    suspend fun claim(id: Long): Boolean {
        val u = unassignedDao ?: return false
        var claimed = false
        // One transaction: the record is never in both lists, nor lost between them.
        transaction {
            val row = u.byId(id)?.takeIf { it.status == UnassignedWeighInEntity.PENDING } ?: return@transaction
            if (u.deletePending(id) == 0) return@transaction
            dao.insert(
                BodyMeasurementEntity(
                    timestampMs = row.timestampMs, weightKg = row.weightKg, impedanceOhm = row.impedanceOhm, vendorBmi = row.vendorBmi,
                    vendorFatPct = row.vendorFatPct, source = SOURCE_OFFLINE, deviceId = row.deviceId, slot = row.slot, isOffline = true,
                    memberId = null,
                ),
            )
            claimed = true
        }
        return claimed
    }

    /** "Not me": discards the record but keeps a tombstone, so a re-sync never brings it back. */
    suspend fun reject(id: Long): Boolean = (unassignedDao?.reject(id, clock.millis()) ?: 0) > 0

    /** Deletes the row and leaves a tombstone, so the deletion reaches the paired server however old the row is. */
    suspend fun delete(id: Long): Boolean {
        val uid = dao.uidOf(id)
        val gone = dao.delete(id) > 0
        if (gone && !uid.isNullOrEmpty()) {
            tombstones?.insert(SyncTombstoneEntity(kind = dev.avijit.orbithealth.sync.DeletionDto.WEIGH_IN, uid = uid, deletedAtMs = clock.millis()))
            runCatching { onDeleted(uid) }
        }
        return gone
    }

    companion object {
        const val SOURCE_LIVE = "LIVE"
        const val SOURCE_OFFLINE = "OFFLINE"
        val DUPLICATE_WINDOW: Duration = Duration.ofSeconds(15)
        /** How far back the owner's weigh-ins are read to decide whose a stored record is. */
        val HISTORY_WINDOW: Duration = Duration.ofDays(30)
        /** Plausible body weights; anything outside is a scale glitch and is never stored. */
        val KG_RANGE = 2.0..300.0
    }
}

private fun BodyMeasurementEntity.toDomain() = BodyMeasurement(
    id, Instant.ofEpochMilli(timestampMs), weightKg, impedanceOhm, vendorBmi, vendorFatPct, source, deviceId, slot, isOffline,
)
