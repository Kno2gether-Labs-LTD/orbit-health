package dev.avijit.orbithealth.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import dev.avijit.orbithealth.data.ExternalMetric
import dev.avijit.orbithealth.data.ExternalSampleDao
import dev.avijit.orbithealth.data.ExternalSampleEntity
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** One read of the phone's step counter: steps since boot at [atMs]; [bootCount]: Settings.Global.BOOT_COUNT then. */
data class StepReading(val counter: Long, val atMs: Long, val bootCount: Int? = null)

/** The step-counter arithmetic (pure). */
object StepCounterMath {
    /** More steps than this per minute of gap is not walking (a clock jump or a broken sensor). */
    const val MAX_STEPS_PER_MIN = 300
    const val SOURCE = "phone"

    /**
     * The steps walked between [prev] and [now] as one interval sample, or null: the first reading (baseline only),
     * no new steps, a ring paired (the ring counts; Orbit never double counts), or an implausible jump. A counter
     * lower than before, or a different boot count, means the phone restarted: what it shows now was walked since.
     */
    fun sample(prev: StepReading?, now: StepReading, ringPaired: Boolean): ExternalSampleEntity? {
        if (prev == null || ringPaired || now.atMs <= prev.atMs) return null
        val rebooted = (prev.bootCount != null && now.bootCount != null && prev.bootCount != now.bootCount) || now.counter < prev.counter
        val steps = if (rebooted) now.counter else now.counter - prev.counter
        val minutes = (now.atMs - prev.atMs) / 60_000.0
        if (steps <= 0 || steps > maxOf(1.0, minutes) * MAX_STEPS_PER_MIN) return null
        return ExternalSampleEntity(
            metric = ExternalMetric.STEPS.name, epochMs = prev.atMs, endMs = now.atMs, minute = prev.atMs / 60_000,
            value = steps.toDouble(), source = SOURCE,
        )
    }

    /**
     * [sample], split at each local midnight in [zone] with the steps shared in proportion to the time on each side
     * (whole steps, nothing lost to rounding), so a gap across midnight never lands all on one day.
     */
    fun samples(prev: StepReading?, now: StepReading, ringPaired: Boolean, zone: ZoneId): List<ExternalSampleEntity> {
        val whole = sample(prev, now, ringPaired) ?: return emptyList()
        val start = whole.epochMs
        val end = whole.endMs!!
        val cuts = ArrayList<Long>()
        var day = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().plusDays(1)
        while (true) {
            val m = day.atStartOfDay(zone).toInstant().toEpochMilli()
            if (m >= end) break
            if (m > start) cuts += m
            day = day.plusDays(1)
        }
        if (cuts.isEmpty()) return listOf(whole)
        val edges = listOf(start) + cuts + end
        val total = whole.value.toLong()
        val span = (end - start).toDouble()
        var given = 0L
        return edges.zipWithNext().mapIndexedNotNull { i, (a, b) ->
            val upTo = if (i == edges.size - 2) total else Math.round(total * (b - start) / span)
            val n = upTo - given
            given = upTo
            if (n <= 0) null else whole.copy(epochMs = a, endMs = b, minute = a / 60_000, value = n.toDouble())
        }
    }
}

/**
 * The phone's own step counter (TYPE_STEP_COUNTER) as a fallback when no ring is paired: opt-in, with the
 * ACTIVITY_RECOGNITION permission asked for when the user switches it on. Each [sample] reads the counter once and
 * stores the steps since the last read; nothing is stored while a ring is paired (the baseline still moves on, so
 * unpairing later never back-fills a huge gap).
 */
class PhoneSteps(
    private val context: Context,
    private val external: ExternalSampleDao,
    private val clock: Clock,
    private val ringPaired: suspend () -> Boolean,
    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.applicationContext.preferencesDataStoreFile("phone_steps") }),
) {
    val enabled: Flow<Boolean> = store.data.map { it[ENABLED] == true }

    /** Whether this phone has a step counter at all. */
    val available: Boolean get() = sensorManager()?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

    fun permissionGranted(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    suspend fun setEnabled(on: Boolean) {
        store.edit { p ->
            p[ENABLED] = on
            if (!on) { p.remove(COUNTER); p.remove(AT) } // a fresh baseline next time
        }
    }

    /** Reads the counter once and stores the steps since the last read; returns them (0 when nothing was stored). */
    suspend fun sample(): Int {
        if (!enabled.first() || !permissionGranted()) return 0
        val counter = readCounter() ?: return 0
        val now = StepReading(counter, clock.millis(), bootCount())
        val p = store.data.first()
        val prev = p[COUNTER]?.let { c -> p[AT]?.let { StepReading(c, it, p[BOOT]?.toInt()) } }
        val rows = StepCounterMath.samples(prev, now, ringPaired(), ZoneId.systemDefault())
        if (rows.isNotEmpty()) external.insertAll(rows)
        store.edit { e -> e[COUNTER] = now.counter; e[AT] = now.atMs; now.bootCount?.let { e[BOOT] = it.toLong() } ?: e.remove(BOOT) }
        return rows.sumOf { it.value }.toInt()
    }

    private fun bootCount(): Int? = try {
        android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT)
    } catch (e: Exception) {
        null
    }

    private fun sensorManager() = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private suspend fun readCounter(): Long? {
        val sm = sensorManager() ?: return null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return null
        return withTimeoutOrNull(READ_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        sm.unregisterListener(this)
                        if (cont.isActive) cont.resume(event.values.firstOrNull()?.toLong())
                    }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
                }
                sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                cont.invokeOnCancellation { sm.unregisterListener(listener) }
            }
        }
    }

    private companion object {
        val ENABLED = booleanPreferencesKey("enabled")
        val COUNTER = longPreferencesKey("last_counter")
        val AT = longPreferencesKey("last_at_ms")
        val BOOT = longPreferencesKey("last_boot_count")
        const val READ_TIMEOUT_MS = 5_000L
    }
}
