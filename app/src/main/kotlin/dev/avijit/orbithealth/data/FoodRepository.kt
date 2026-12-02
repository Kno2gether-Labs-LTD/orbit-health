package dev.avijit.orbithealth.data

import dev.avijit.orbithealth.coach.Meal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Something to eat, as logged, re-logged from recents and favourites, or found by barcode. */
data class FoodItem(
    val name: String,
    val portion: String,
    val kcal: Int? = null,
    val proteinG: Double? = null,
    val carbsG: Double? = null,
    val fatG: Double? = null,
)

/** One Food log row. [waterMl] is set for water, and then the nutrition fields are null. */
data class FoodEntry(
    val id: Long,
    val day: LocalDate,
    val at: Instant,
    val meal: Meal,
    val item: FoodItem,
    val waterMl: Int?,
    val barcode: String?,
    /** MANUAL, BARCODE or PHOTO_ESTIMATE. */
    val source: String = FoodEntryEntity.MANUAL,
    val grams: Double? = null,
    val gramsBasis: String? = null,
) {
    /** The kcal was guessed (a photo or description estimate kept, or a manual entry saved without kcal). */
    val estimated: Boolean get() = gramsBasis == FoodRepository.ESTIMATED
}

/**
 * One confirmed item from a photo estimate: [grams] as logged, [basis] ESTIMATED / EDITED / WEIGHED, and the model's
 * [estimatedGrams] (null for an item the user added).
 */
data class PhotoLogItem(val item: FoodItem, val grams: Double, val basis: String, val estimatedGrams: Double?)

/** The Food log in the encrypted database, on the phone; sent to the paired server only with the nutrition scope. */
class FoodRepository(
    private val dao: FoodDao,
    private val clock: Clock,
    private val tombstones: TombstoneDao? = null,
    /** Called with a deleted row's uid (Health Connect removes its copy). */
    private val onDeleted: suspend (uid: String) -> Unit = {},
) {
    fun day(d: LocalDate): Flow<List<FoodEntry>> = dao.days(d.toEpochDay(), d.toEpochDay()).map { l -> l.map { it.toDomain() } }

    suspend fun dayNow(d: LocalDate): List<FoodEntry> = dao.daysNow(d.toEpochDay(), d.toEpochDay()).map { it.toDomain() }

    /** The latest distinct foods (water excluded), newest first. */
    fun recents(limit: Int = 8): Flow<List<FoodItem>> = dao.recent(limit).map { l -> l.map { it.item() } }

    fun favourites(): Flow<List<FoodItem>> = dao.favourites().map { l ->
        l.map { FoodItem(it.name, it.portion, it.kcal, it.proteinG, it.carbsG, it.fatG) }
    }

    /**
     * Logs [item] as [meal] on [day]; the name and portion are trimmed and must not be blank. [estimated]: the kcal and
     * macros were guessed for the user (no kcal typed), marked the way photo estimates are (gramsBasis ESTIMATED).
     */
    suspend fun log(item: FoodItem, meal: Meal, day: LocalDate, at: Instant = clock.instant(), barcode: String? = null, estimated: Boolean = false): Long {
        require(meal != Meal.WATER) { "use addWater" }
        val name = item.name.trim()
        require(name.isNotEmpty()) { "a food needs a name" }
        return dao.insert(
            FoodEntryEntity(
                day = day.toEpochDay(), atMs = at.toEpochMilli(), meal = meal.name, name = name.take(MAX_TEXT),
                portion = item.portion.trim().take(MAX_TEXT), kcal = item.kcal?.coerceIn(0, 10_000),
                proteinG = item.proteinG?.coerceIn(0.0, 1000.0), carbsG = item.carbsG?.coerceIn(0.0, 1000.0),
                fatG = item.fatG?.coerceIn(0.0, 1000.0), waterMl = null, barcode = barcode,
                source = if (barcode != null) FoodEntryEntity.BARCODE else FoodEntryEntity.MANUAL,
                gramsBasis = if (estimated && item.kcal != null) ESTIMATED else null,
            ),
        )
    }

    /**
     * Logs a confirmed photo estimate: one row per item, all with source PHOTO_ESTIMATE and their grams' basis. Nothing
     * is written before the user taps Log, and then all of it at once.
     */
    suspend fun logPhoto(items: List<PhotoLogItem>, meal: Meal, day: LocalDate, at: Instant = clock.instant()): List<Long> {
        require(meal != Meal.WATER) { "use addWater" }
        val rows = items.filter { it.item.name.isNotBlank() }.map { p ->
            val i = p.item
            FoodEntryEntity(
                day = day.toEpochDay(), atMs = at.toEpochMilli(), meal = meal.name, name = i.name.trim().take(MAX_TEXT),
                portion = i.portion.trim().take(MAX_TEXT), kcal = i.kcal?.coerceIn(0, 10_000),
                proteinG = i.proteinG?.coerceIn(0.0, 1000.0), carbsG = i.carbsG?.coerceIn(0.0, 1000.0),
                fatG = i.fatG?.coerceIn(0.0, 1000.0), waterMl = null, barcode = null, source = FoodEntryEntity.PHOTO_ESTIMATE,
                grams = p.grams.coerceIn(0.0, 3000.0), gramsBasis = p.basis, estimatedGrams = p.estimatedGrams?.coerceIn(0.0, 3000.0),
            )
        }
        return dao.insertAll(rows)
    }

    suspend fun addWater(ml: Int, day: LocalDate, at: Instant = clock.instant()): Long {
        require(ml in 1..5000) { "implausible amount" }
        return dao.insert(
            FoodEntryEntity(
                day = day.toEpochDay(), atMs = at.toEpochMilli(), meal = Meal.WATER.name, name = "Water", portion = "$ml ml",
                kcal = null, proteinG = null, carbsG = null, fatG = null, waterMl = ml, barcode = null,
            ),
        )
    }

    /** Deletes the row and leaves a tombstone, so the deletion reaches the paired server however old the row is. */
    suspend fun delete(id: Long): Boolean {
        val uid = dao.uidOf(id)
        val gone = dao.delete(id) > 0
        if (gone && !uid.isNullOrEmpty()) {
            tombstones?.insert(SyncTombstoneEntity(kind = dev.avijit.orbithealth.sync.DeletionDto.FOOD, uid = uid, deletedAtMs = clock.millis()))
            runCatching { onDeleted(uid) }
        }
        return gone
    }

    suspend fun setFavourite(item: FoodItem, on: Boolean) {
        if (on) {
            dao.upsertFavourite(
                FoodFavouriteEntity(
                    name = item.name.trim(), portion = item.portion.trim(), kcal = item.kcal, proteinG = item.proteinG,
                    carbsG = item.carbsG, fatG = item.fatG, createdAtMs = clock.millis(),
                ),
            )
        } else dao.deleteFavourite(item.name.trim(), item.portion.trim())
    }

    /** Days with at least one food logged since [from]. */
    suspend fun loggedDays(from: LocalDate): Set<LocalDate> = dao.loggedDays(from.toEpochDay()).map(LocalDate::ofEpochDay).toSet()

    companion object {
        const val MAX_TEXT = 80
        /** The gramsBasis that marks a guessed entry (photo flow's GramsBasis.ESTIMATED). */
        const val ESTIMATED = "ESTIMATED"
        const val GLASS_ML = 250
    }
}

private fun FoodEntryEntity.item() = FoodItem(name, portion, kcal, proteinG, carbsG, fatG)

private fun FoodEntryEntity.toDomain() = FoodEntry(
    id, LocalDate.ofEpochDay(day), Instant.ofEpochMilli(atMs), Meal.of(meal) ?: Meal.SNACK, item(), waterMl, barcode, source, grams, gramsBasis,
)

/** Day totals for the Food log header. */
data class FoodTotals(val kcal: Int, val proteinG: Double, val carbsG: Double, val fatG: Double, val waterMl: Int, val withoutKcal: Int) {
    companion object {
        fun of(entries: List<FoodEntry>): FoodTotals {
            val food = entries.filter { it.meal != Meal.WATER }
            return FoodTotals(
                kcal = food.sumOf { it.item.kcal ?: 0 },
                proteinG = food.sumOf { it.item.proteinG ?: 0.0 },
                carbsG = food.sumOf { it.item.carbsG ?: 0.0 },
                fatG = food.sumOf { it.item.fatG ?: 0.0 },
                waterMl = entries.sumOf { it.waterMl ?: 0 },
                withoutKcal = food.count { it.item.kcal == null },
            )
        }
    }
}
