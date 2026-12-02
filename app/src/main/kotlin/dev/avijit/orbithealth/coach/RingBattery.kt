package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.sync.SyncState
import java.time.Duration
import java.time.Instant

/**
 * The one ring status Devices and the Me ring card share (rule: never call an old level current). "Connected" comes
 * only from SyncEngine.linked, never from a paired address. A level is current only while the ring is linked and the
 * reading is under [CURRENT_FOR] old; otherwise it is "Last seen 20% · 3 hr ago", with no filled battery arc.
 */
object RingBatteryStatus {
    val CURRENT_FOR: Duration = Duration.ofMinutes(60)

    /**
     * The battery as shown. [text] is what the screen says and [spoken] what TalkBack says (when not current, the same
     * words after "Battery", the tile's label). [current] alone may fill a battery arc.
     */
    data class Shown(val pct: Int?, val current: Boolean, val text: String, val spoken: String)

    /** Linked now, and the reading is under [CURRENT_FOR] old (an unknown or future time is never current). */
    fun isCurrent(linked: Boolean, at: Instant?, now: Instant): Boolean {
        if (!linked || at == null || at.isAfter(now)) return false
        return Duration.between(at, now) < CURRENT_FOR
    }

    fun battery(pct: Int?, at: Instant?, linked: Boolean, now: Instant): Shown = when {
        pct == null -> Shown(null, false, NO_READING, "Battery unknown")
        isCurrent(linked, at, now) -> Shown(pct, true, "$pct%", "Battery $pct percent")
        at == null || at.isAfter(now) -> lastSeen(pct, "Last seen $pct%")
        else -> lastSeen(pct, "Last seen $pct% · ${ago(at, now)}")
    }

    /**
     * The connection in words, capitalised: syncing, connected (only while linked), the vendor app holding the ring,
     * or "Not connected · last synced 3 hr ago".
     */
    fun connection(state: SyncState, linked: Boolean, lastSyncedAt: Instant?, now: Instant): String = when {
        state is SyncState.Syncing || state is SyncState.Connecting -> "Syncing"
        linked -> "Connected"
        state is SyncState.RingBusy -> "Ring busy"
        lastSyncedAt != null -> "Not connected · last synced ${ago(lastSyncedAt, now)}"
        else -> "Not synced yet"
    }

    const val NO_READING = "—"

    private fun lastSeen(pct: Int, text: String) = Shown(pct, false, text, "Battery, " + text.replaceFirstChar { it.lowercase() })

    /** "just now", "2 min ago", "3 hr ago", "1 day ago", "4 days ago". */
    fun ago(at: Instant, now: Instant): String {
        val min = Duration.between(at, now).toMinutes().coerceAtLeast(0)
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            min < 24 * 60 -> "${min / 60} hr ago"
            min < 48 * 60 -> "1 day ago"
            else -> "${min / (24 * 60)} days ago"
        }
    }
}

/**
 * The ring's battery history (`ring_battery`): on the phone only, never synced, exported or sent to the coach. At most
 * one row per [EVERY] unless the % changed; rows older than [KEEP] are deleted.
 */
object RingBatteryHistory {
    val EVERY: Duration = Duration.ofMinutes(15)
    val KEEP: Duration = Duration.ofDays(30)

    /** Whether a reading of [pct] at [atMs] is saved, given the newest saved row (null: none). */
    fun shouldStore(latestAtMs: Long?, latestPct: Int?, pct: Int, atMs: Long): Boolean {
        if (latestAtMs == null || latestPct == null) return true
        if (pct != latestPct) return true
        return kotlin.math.abs(atMs - latestAtMs) >= EVERY.toMillis()
    }

    /** Rows before this are deleted. */
    fun keepFromMs(nowMs: Long): Long = nowMs - KEEP.toMillis()
}
