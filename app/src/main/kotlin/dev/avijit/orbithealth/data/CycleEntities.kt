package dev.avijit.orbithealth.data

import androidx.room.Entity
import androidx.room.PrimaryKey

// v10: cycle, pregnancy and partner data. It stays in this database: never log, sync or export these rows. Days are
// epoch days.

/** One logged day. [flow] and [test] are enum names and [symptoms] is a comma-separated list of them. */
@Entity(tableName = "cycle_days")
data class CycleDayEntity(
    @PrimaryKey val day: Long,
    val flow: String?,
    val symptoms: String,
    val bleedingBetween: Boolean,
    val test: String?,
    val temperatureC: Double?,
    val note: String?,
)

/**
 * Cycle settings, pregnancy dates and protection, in a single row ([id] always [SINGLE]). With no row (a new install),
 * these defaults apply. Fertile estimates are off until she sets them up.
 *
 * [ignoreBefore] hides earlier days from estimates. It's the day the last pregnancy ended, then the first period she
 * chooses. [pregnancyEndedOn] stays the day it ended, so she can correct that choice to any day since. Only
 * [savePregnancyEnd] sets it.
 *
 * Only use [careMode] and [exerciseCleared] through [CycleStateRow.current], which treats unreadable values as
 * protected. [dismissedPrompts] is a comma-separated list of `GpPrompt=day`. [reminderSentFor] is the estimated start
 * the period reminder was last sent for, so it doesn't repeat.
 */
@Entity(tableName = "cycle_state")
data class CycleStateEntity(
    @PrimaryKey val id: Int = SINGLE,
    val enabled: Boolean = false,
    val goal: String = "TRACK",
    val tryingSince: Long? = null,
    val usualLength: Int? = null,
    val declaredLastStart: Long? = null,
    val fertileEstimates: Boolean = false,
    val ignoreBefore: Long? = null,
    val pregnancyEndedOn: Long? = null,
    val paused: Boolean = false,
    val periodReminder: Boolean = false,
    val coachConsent: Boolean = false,
    val suggestionDismissed: Boolean = false,
    val dueDay: Long? = null,
    val dueFromScan: Boolean = false,
    val careMode: Boolean = false,
    val exerciseCleared: Boolean = false,
    val dismissedPrompts: String = "",
    val reminderSentFor: Long? = null,
) {
    companion object { const val SINGLE = 1 }
}

/**
 * One end of a partner link. [role] is OWNER (she shares) or PARTNER (he receives). An invite waiting to be confirmed
 * can use its own role, so it doesn't replace the confirmed link.
 *
 * [seq] is the last number made (hers) or accepted (his), and is kept after [lastUpdate]'s content is deleted. On her
 * side, [lastUpdate], [lastSentAsOf] and [lastSentExpires] change only when she shares an update, not when it's made.
 * [lastSentExpires] is the latest expiry of any update sent, because an update with the week expires sooner than an
 * earlier one without it.
 *
 * Not a data class, so the key can't end up in a log through toString().
 */
@Entity(tableName = "partner_links")
class PartnerLinkEntity(
    @PrimaryKey val role: String,
    val linkId: ByteArray,
    val secretKey: ByteArray,
    val name: String,
    val confirmed: Boolean,
    val shareFertile: Boolean,
    val sharePeriod: Boolean,
    val shareWeek: Boolean,
    val seq: Long,
    val lastUpdate: String?,
    val lastSentAsOf: Long?,
    val lastSentExpires: Long?,
    val reminder: Boolean,
)
