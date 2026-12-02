package dev.avijit.orbithealth.coach

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import java.time.LocalDate
import java.time.ZoneId

/**
 * Commander's screen-time rule (spec call 8): whole-device foreground time for the previous local day, read each
 * morning from Android usage access (never from photos). Without usage access the reader says so and the rule is off.
 */
interface ScreenTime {
    fun hasAccess(): Boolean
    /** Foreground minutes on the day before [today], or null without usage access (or when Android gives nothing). */
    fun previousDayMinutes(today: LocalDate, zone: ZoneId): Int?

    companion object {
        /** Whole minutes from per-app foreground totals (ms); negative or missing totals count as none. */
        fun totalMinutes(foregroundMsByPackage: Map<String, Long>): Int = (foregroundMsByPackage.values.sumOf { it.coerceAtLeast(0L) } / 60_000L).toInt()

    }
}

/** [ScreenTime] over [UsageStatsManager] (needs PACKAGE_USAGE_STATS, granted in Settings › Usage access). */
class AndroidScreenTime(context: Context) : ScreenTime {
    private val app = context.applicationContext

    override fun hasAccess(): Boolean {
        val ops = app.getSystemService(AppOpsManager::class.java) ?: return false
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED
    }

    override fun previousDayMinutes(today: LocalDate, zone: ZoneId): Int? {
        if (!hasAccess()) return null
        val usage = app.getSystemService(UsageStatsManager::class.java) ?: return null
        val from = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = today.atStartOfDay(zone).toInstant().toEpochMilli()
        return try {
            // Android's own per-app totals for the day window (what Settings › Digital wellbeing shows).
            val stats = usage.queryAndAggregateUsageStats(from, to) ?: return null
            ScreenTime.totalMinutes(stats.mapValues { it.value.totalTimeInForeground })
        } catch (e: SecurityException) {
            null
        }
    }

    companion object {
        /** Opens Settings › Usage access, where the user grants it. */
        fun accessSettings(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
