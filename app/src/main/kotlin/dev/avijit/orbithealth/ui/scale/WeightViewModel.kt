package dev.avijit.orbithealth.ui.scale

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.data.BodyMeasurement
import dev.avijit.orbithealth.data.UnassignedWeighIn
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.prefs.PairedScale
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.scale.BodyComposition
import dev.avijit.orbithealth.scale.BodyCompositionModel
import dev.avijit.orbithealth.scale.OpenBiaModel
import dev.avijit.orbithealth.scale.RawWeighIn
import dev.avijit.orbithealth.scale.WeighInTrend
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One point of the weight trend: the 7-day medians and the body fat worked out from them. */
data class WeightPoint(val at: Instant, val rawKg: Double, val kg: Double, val fatPct: Double?, val outlier: Boolean)

data class WeightTrend(
    val points: List<WeightPoint> = emptyList(),
    /** Smoothed weight now against 7 days earlier (kg); null without readings in both weeks. */
    val weightChange: Double? = null,
    /** Mean body fat of the last 7 days against the 7 before (points); null without both. */
    val fatChange: Double? = null,
    /** Whether [fatChange] is above the noise floor between 7-day means. */
    val fatChangeMeaningful: Boolean = false,
)

/** Pure trend maths for the Weight screen. */
object WeightMath {
    fun trend(ms: List<BodyMeasurement>, profile: BodyProfile?, model: BodyCompositionModel, zone: ZoneId, now: Instant): WeightTrend {
        val smoothed = WeighInTrend.smooth(ms.map { RawWeighIn(it.at, it.kg, it.impedanceOhm) })
        val points = smoothed.map { s ->
            val fat = profile?.let { p ->
                model.estimate(p.input(s.kg, s.impedanceOhm?.let { Math.round(it).toInt() }, s.raw.at.atZone(zone).toLocalDate())).fatPct.value
            }
            WeightPoint(s.raw.at, s.raw.kg, s.kg, fat, s.outlier)
        }
        val good = points.filter { !it.outlier }
        val weekAgo = now.minus(Duration.ofDays(7))
        val twoWeeksAgo = now.minus(Duration.ofDays(14))
        val thisWeek = good.filter { it.at.isAfter(weekAgo) }
        val lastWeek = good.filter { it.at.isAfter(twoWeeksAgo) && !it.at.isAfter(weekAgo) }
        val weightChange = if (thisWeek.isNotEmpty() && lastWeek.isNotEmpty()) thisWeek.last().kg - lastWeek.last().kg else null
        val fatNow = thisWeek.mapNotNull { it.fatPct }.takeIf { it.isNotEmpty() }?.average()
        val fatBefore = lastWeek.mapNotNull { it.fatPct }.takeIf { it.isNotEmpty() }?.average()
        val fatChange = if (fatNow != null && fatBefore != null) fatNow - fatBefore else null
        return WeightTrend(
            points, weightChange, fatChange,
            fatChangeMeaningful = fatChange != null && WeighInTrend.meaningfulFatChange(fatChange, weekly = true),
        )
    }

    /** Signed, one decimal: "+0.4", "−1.2", "0.0". */
    fun signed(v: Double): String {
        val r = Math.round(v * 10) / 10.0
        return when {
            r > 0 -> "+%.1f".format(r)
            r < 0 -> "−%.1f".format(-r)
            else -> "0.0"
        }
    }
}

enum class WeightRange(val days: Long, val label: String) { MONTH(30, "30d"), QUARTER(90, "90d"), YEAR(365, "1y") }

data class WeightUiState(
    val loaded: Boolean = false,
    val range: WeightRange = WeightRange.MONTH,
    val latest: BodyMeasurement? = null,
    val latestComposition: BodyComposition? = null,
    val trend: WeightTrend = WeightTrend(),
    /** Newest first, for the list. */
    val history: List<BodyMeasurement> = emptyList(),
    val pairedScale: PairedScale? = null,
    val needsProfile: Boolean = false,
    val waistCm: Double? = null,
    val fatOffsetPct: Double = 0.0,
    val fatOffsetNote: String? = null,
    val eastAsian: Boolean = false,
    val athletic: Boolean = false,
    /** "Your scale's batteries are low…", or the failed-connections hint when the scale reports no usable level. */
    val batteryWarning: String? = null,
    /** Stored scale records that didn't fit your weight, newest first: "This was me" or "Not me". */
    val unassigned: List<UnassignedWeighIn> = emptyList(),
)

class WeightDeps(
    val settings: Flow<SettingsSnapshot>,
    val measurements: (Instant, Instant) -> Flow<List<BodyMeasurement>>,
    val delete: suspend (Long) -> Unit,
    val clock: Clock,
    val saveWaist: suspend (Double?) -> Unit = {},
    /** The additive body-fat calibration, how it was set and when. */
    val saveFatOffset: suspend (Double, String?, java.time.LocalDate?) -> Unit = { _, _, _ -> },
    val saveEastAsian: suspend (Boolean) -> Unit = {},
    val saveAthletic: suspend (Boolean) -> Unit = {},
    val zone: ZoneId = ZoneId.systemDefault(),
    val model: BodyCompositionModel = OpenBiaModel,
    val compute: CoroutineDispatcher = Dispatchers.Default,
    /** Whether a scale family's battery report is a real percentage (scale-core ScaleFamily.batteryIsPercent). */
    val batteryTrusted: (String?) -> Boolean = { false },
    val unassigned: Flow<List<UnassignedWeighIn>> = flowOf(emptyList()),
    /** "This was me": the record becomes yours. */
    val claim: suspend (Long) -> Unit = {},
    /** "Not me": the record is discarded (a tombstone keeps it from coming back). */
    val reject: suspend (Long) -> Unit = {},
)

/** Weight & body: the latest weigh-in with its estimates, the smoothed weight and body-fat trend, and the history. */
@OptIn(ExperimentalCoroutinesApi::class)
class WeightViewModel(private val deps: WeightDeps) : ViewModel() {
    private val range = MutableStateFlow(WeightRange.MONTH)

    val state: StateFlow<WeightUiState> = range.flatMapLatest { r ->
        val now = deps.clock.instant()
        // A week more than shown, so the first points' medians and the week-on-week change have history.
        val from = now.minus(Duration.ofDays(r.days + 14))
        combine(deps.settings, deps.measurements(from, now.plus(Duration.ofDays(1))), deps.unassigned) { s, ms, waiting ->
            val profile = BodyProfile.from(s)
            val trend = WeightMath.trend(ms, profile, deps.model, deps.zone, deps.clock.instant())
            val shownFrom = now.minus(Duration.ofDays(r.days))
            val latest = ms.lastOrNull()
            WeightUiState(
                loaded = true,
                range = r,
                latest = latest,
                latestComposition = if (latest != null && profile != null) {
                    deps.model.estimate(profile.input(latest.kg, latest.impedanceOhm, latest.at.atZone(deps.zone).toLocalDate()))
                } else null,
                trend = trend.copy(points = trend.points.filter { !it.at.isBefore(shownFrom) }),
                history = ms.filter { !it.at.isBefore(shownFrom) }.asReversed(),
                pairedScale = s.pairedScale,
                needsProfile = profile == null,
                waistCm = s.waistCm,
                fatOffsetPct = s.fatOffsetPct,
                fatOffsetNote = s.fatOffsetMethod?.let { m -> s.fatOffsetDate?.let { "$m · $it" } ?: m },
                eastAsian = s.fatEquationEastAsian,
                athletic = s.bmrAthletic,
                batteryWarning = s.pairedScale?.let {
                    dev.avijit.orbithealth.coach.BatteryAlerts.weightWarning(s.scaleBatteryPct, deps.batteryTrusted(it.familyId), s.scaleFailedConnects)
                },
                unassigned = waiting,
            )
        }.flowOn(deps.compute)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WeightUiState())

    fun selectRange(r: WeightRange) { range.value = r }

    fun delete(id: Long) { viewModelScope.launch { deps.delete(id) } }

    fun claim(id: Long) { viewModelScope.launch { deps.claim(id) } }

    fun reject(id: Long) { viewModelScope.launch { deps.reject(id) } }

    fun setWaist(cm: Double?) { viewModelScope.launch { deps.saveWaist(cm) } }

    /** [method]: how the user arrived at it ("DXA", "Manual"); dated today. */
    fun setFatOffset(pts: Double, method: String) {
        viewModelScope.launch { deps.saveFatOffset(pts, method, java.time.LocalDate.now(deps.clock.withZone(deps.zone))) }
    }

    fun setEastAsian(on: Boolean) { viewModelScope.launch { deps.saveEastAsian(on) } }

    fun setAthletic(on: Boolean) { viewModelScope.launch { deps.saveAthletic(on) } }
}
