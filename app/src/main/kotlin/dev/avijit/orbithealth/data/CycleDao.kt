package dev.avijit.orbithealth.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Whether protection is on, and whether exercise is confirmed. */
data class CareRow(val on: Boolean, val cleared: Boolean)

/**
 * The cycle state and pregnancy answer, read together so they always match. [state] is null if there's no row.
 * [recorded] means there are pregnancy dates or the "I'm pregnant" switch is on. [switchOn] is the switch alone: false
 * with no answer saved, and null if it can't be read.
 */
data class CycleStateRow(
    @Embedded val state: CycleStateEntity?,
    val recorded: Boolean,
    val switchOn: Boolean?,
    @Embedded(prefix = "care_") val care: CareRow,
) {
    /** What to edit and save. It uses [care], so saving can't turn an unreadable value into "not protected". */
    val current: CycleStateEntity
        get() = (state ?: CycleStateEntity()).copy(careMode = care.on, exerciseCleared = care.cleared)
}

// How protection is read. Room reads text in a number column as 0, so check for a real 0 here: anything else means on.
private const val FROM = " FROM (SELECT 1) LEFT JOIN cycle_state s ON s.id = 1 LEFT JOIN coach_mode m ON m.id = 1"

private const val RECORDED =
    "(s.dueDay IS NOT NULL OR (m.id IS NOT NULL AND (typeof(m.pregnant) != 'integer' OR m.pregnant != 0)))"

/** The switch alone. Null if it can't be read, which [RECORDED] counts as on. */
private const val SWITCH =
    "(CASE WHEN m.id IS NULL THEN 0 WHEN typeof(m.pregnant) = 'integer' THEN m.pregnant != 0 ELSE NULL END)"

/** A recorded pregnancy is always protected. With neither row (a new install), protection is off. */
private const val CARE_ON =
    "($RECORDED OR (s.id IS NOT NULL AND (typeof(s.careMode) != 'integer' OR s.careMode != 0)))"

/** Only a real 1 counts as confirmed. */
private const val CARE_CLEARED = "(s.id IS NOT NULL AND typeof(s.exerciseCleared) = 'integer' AND s.exerciseCleared = 1)"

private const val SELECT_ROW = "SELECT s.*, $RECORDED AS recorded, $SWITCH AS switchOn, $CARE_ON AS care_on, $CARE_CLEARED AS care_cleared$FROM"
private const val SELECT_CARE = "SELECT $CARE_ON AS `on`, $CARE_CLEARED AS cleared$FROM"

@Dao
interface CycleDao {
    @Query("SELECT * FROM cycle_days WHERE day >= :from ORDER BY day")
    fun days(from: Long): Flow<List<CycleDayEntity>>

    @Upsert
    suspend fun saveDay(day: CycleDayEntity)

    @Query("DELETE FROM cycle_days WHERE day = :day")
    suspend fun deleteDay(day: Long)

    @Query(SELECT_ROW)
    fun row(): Flow<CycleStateRow>

    @Query(SELECT_ROW)
    suspend fun rowNow(): CycleStateRow

    @Query(SELECT_CARE)
    fun care(): Flow<CareRow>

    @Query(SELECT_CARE)
    suspend fun careNow(): CareRow

    /** Saves the whole row. Edit a copy of [CycleStateRow.current], in the same transaction as the read. */
    @Upsert
    suspend fun saveState(state: CycleStateEntity)

    /** Only through [stopSharingWeek], which also clears the week from what she last sent. */
    @Query("UPDATE partner_links SET shareWeek = 0")
    suspend fun turnOffWeekChoice()

    // ---- partner links (Task 8). Never log these rows: they hold the key. ----

    @Query("SELECT * FROM partner_links WHERE role = :role")
    fun link(role: String): Flow<PartnerLinkEntity?>

    @Query("SELECT * FROM partner_links WHERE role = :role")
    suspend fun linkNow(role: String): PartnerLinkEntity?

    @Upsert
    suspend fun saveLink(link: PartnerLinkEntity)

    @Query("DELETE FROM partner_links WHERE role = :role")
    suspend fun deleteLink(role: String)
}

/**
 * Turns off sharing the week, and clears the week from the update she last sent, so her phone stops showing it straight
 * away. Every change that ends sharing the week uses this, in the same transaction as the change.
 *
 * When a week is actually cleared, her lastSentAsOf is cleared too: a marker that her partner may still have it until
 * that update expires. Sending the next update sets it again.
 */
internal suspend fun CycleDao.stopSharingWeek() {
    turnOffWeekChoice()
    for (role in OWNER_ROLES) {
        val link = linkNow(role) ?: continue
        val text = link.lastUpdate ?: continue
        val cleared = dev.avijit.orbithealth.cycle.StoredUpdate.withoutWeek(text)
        if (cleared != text) saveLink(link.copy(lastUpdate = cleared, lastSentAsOf = null))
    }
}

/** Her confirmed link, and an invite waiting to be confirmed. */
internal val OWNER_ROLES = listOf(PartnerRoles.OWNER, PartnerRoles.INVITE)

object PartnerRoles {
    const val OWNER = "OWNER"
    /** An invite waiting for her to confirm that her partner scanned it. It never sends updates. */
    const val INVITE = "INVITE"
    const val PARTNER = "PARTNER"
}

/** Moving the due date further than this counts as a new pregnancy. It's a judgement, not a clinical number. */
private const val SAME_PREGNANCY_DAYS = 42L

/**
 * Whether saving [newDue] keeps the same pregnancy, and so her exercise confirmation and week sharing. Null means no
 * date. [recorded] is whether one is recorded now.
 */
internal fun samePregnancy(recorded: Boolean, oldDue: Long?, newDue: Long?): Boolean =
    recorded && (newDue == null || oldDue == null || newDue - oldDue in -SAME_PREGNANCY_DAYS..SAME_PREGNANCY_DAYS)

/*
 * The cycle side of starting, ending or removing a pregnancy. CycleRepository and the "I'm pregnant" switch
 * (RoomModeStore) share these so they can't differ. Call these in a transaction, then save the switch's answer in the same one.
 * The order matters: a recorded pregnancy reads as protected, so these save protection as on before it's cleared.
 */

/**
 * Turns protection on. Null [dueDay] keeps any recorded dates. A new pregnancy asks again about exercise and sharing the
 * week; adding or correcting the dates of the same one doesn't.
 */
internal suspend fun CycleDao.savePregnancyStart(dueDay: Long?, fromScan: Boolean) {
    val row = rowNow()
    val old = row.current
    val oldDue = old.dueDay
    val same = samePregnancy(row.recorded, oldDue, dueDay)
    saveState(
        old.copy(
            dueDay = dueDay ?: oldDue,
            dueFromScan = if (dueDay == null) old.dueFromScan else fromScan,
            careMode = true,
            exerciseCleared = old.exerciseCleared && same,
            tryingSince = null,
        ),
    )
    if (!same) stopSharingWeek()
}

/**
 * Keeps protection as it is, and pauses estimates until she picks the first day of her first period. Nothing before
 * [today] is used in them again.
 */
internal suspend fun CycleDao.savePregnancyEnd(today: Long) {
    saveState(
        rowNow().current.copy(
            dueDay = null, dueFromScan = false, exerciseCleared = false, tryingSince = null,
            fertileEstimates = false, paused = true, ignoreBefore = today, pregnancyEndedOn = today, declaredLastStart = null,
        ),
    )
    stopSharingWeek()
}

/**
 * For a pregnancy recorded by mistake. Keeps protection on, and unlike [savePregnancyEnd], leaves estimates and the
 * periods they use alone. Never call it unless she chose this: after a real pregnancy, bleeding could count as a period.
 */
internal suspend fun CycleDao.savePregnancyRemoved() {
    saveState(rowNow().current.copy(dueDay = null, dueFromScan = false, exerciseCleared = false, tryingSince = null))
    stopSharingWeek()
}

/** [PartnerLinkEntity] isn't a data class (so the key can't reach a log through toString), so this copies it. */
internal fun PartnerLinkEntity.copy(
    role: String = this.role,
    confirmed: Boolean = this.confirmed,
    shareFertile: Boolean = this.shareFertile,
    sharePeriod: Boolean = this.sharePeriod,
    shareWeek: Boolean = this.shareWeek,
    seq: Long = this.seq,
    lastUpdate: String? = this.lastUpdate,
    lastSentAsOf: Long? = this.lastSentAsOf,
    lastSentExpires: Long? = this.lastSentExpires,
    reminder: Boolean = this.reminder,
) = PartnerLinkEntity(
    role, linkId, secretKey, name, confirmed, shareFertile, sharePeriod, shareWeek, seq, lastUpdate, lastSentAsOf,
    lastSentExpires, reminder,
)
