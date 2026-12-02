package dev.avijit.orbithealth.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.bleprofiles.SensorKind
import dev.avijit.orbithealth.sensors.FoundSensor
import dev.avijit.orbithealth.sensors.PairedSensor
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.OptionButton
import dev.avijit.orbithealth.ui.design.PillButton
import dev.avijit.orbithealth.ui.you.HubCardHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the Devices hub needs from `AppGraph.sensors` (StandardSensors), so tests can fake it. */
interface SensorDeps {
    val paired: Flow<List<PairedSensor>>
    fun kindOf(familyId: String): SensorKind?
    fun scan(): Flow<FoundSensor>
    suspend fun pair(found: FoundSensor)
    suspend fun unpair(address: String)
    /** New cuff readings stored (0 without a cuff or when it sent nothing). */
    suspend fun readCuff(): Int
}

data class PairedSensorUi(val kind: SensorKind, val name: String, val address: String)

data class SensorsUi(
    val paired: List<PairedSensorUi> = emptyList(),
    /** The kind being scanned for, or null. */
    val scanning: SensorKind? = null,
    val found: List<FoundSensor> = emptyList(),
    /** The scan ended and found nothing of that kind. */
    val nothingFound: Boolean = false,
    val readingCuff: Boolean = false,
    val message: String? = null,
) {
    fun pairedOf(kind: SensorKind): PairedSensorUi? = paired.firstOrNull { it.kind == kind }
    val cuffPaired: Boolean get() = pairedOf(SensorKind.BLOOD_PRESSURE) != null
}

/**
 * Standard Bluetooth straps and cuffs in the Devices hub: scan for one kind (up to [scanMs]), pair, unpair, and read the
 * cuff. The caller asks for Bluetooth permission before [scan] and [readCuff] (just in time).
 */
class SensorsViewModel(private val deps: SensorDeps, scope: CoroutineScope? = null, private val scanMs: Long = SCAN_MS) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val _state = MutableStateFlow(SensorsUi())
    val state: StateFlow<SensorsUi> = _state.asStateFlow()
    private var scanJob: Job? = null

    init {
        this.scope.launch {
            deps.paired.collect { list ->
                val ui = list.mapNotNull { p -> deps.kindOf(p.familyId)?.let { PairedSensorUi(it, p.name, p.address) } }
                _state.update { it.copy(paired = ui) }
            }
        }
    }

    fun scan(kind: SensorKind) {
        scanJob?.cancel()
        _state.update { it.copy(scanning = kind, found = emptyList(), nothingFound = false, message = null) }
        scanJob = scope.launch {
            try {
                withTimeoutOrNull(scanMs) {
                    deps.scan().collect { f ->
                        if (f.kind != kind) return@collect
                        _state.update { s ->
                            val rest = s.found.filterNot { it.address.equals(f.address, ignoreCase = true) }
                            s.copy(found = (rest + f).sortedByDescending { it.rssi })
                        }
                    }
                }
                _state.update { it.copy(scanning = null, nothingFound = it.found.isEmpty()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(scanning = null, message = "Bluetooth isn't available. Check it's on and try again.") }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _state.update { it.copy(scanning = null) }
    }

    fun pair(found: FoundSensor) {
        scanJob?.cancel()
        scope.launch {
            deps.pair(found)
            _state.update { it.copy(scanning = null, found = emptyList(), nothingFound = false, message = "${found.name} paired.") }
        }
    }

    fun unpair(address: String) {
        scope.launch { deps.unpair(address) }
    }

    fun readCuff() {
        if (_state.value.readingCuff) return
        _state.update { it.copy(readingCuff = true, message = null) }
        scope.launch {
            val msg = try {
                when (val n = deps.readCuff()) {
                    0 -> "No new reading. Start a measurement on the cuff, then try again."
                    1 -> "1 reading saved."
                    else -> "$n readings saved."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't reach the cuff. Keep it close and switched on."
            }
            _state.update { it.copy(readingCuff = false, message = msg) }
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    companion object {
        const val SCAN_MS = 20_000L

        fun label(kind: SensorKind): String = when (kind) {
            SensorKind.HEART_RATE -> "Heart-rate strap"
            SensorKind.BLOOD_PRESSURE -> "Blood-pressure cuff"
        }
    }
}

/** A paired strap or cuff: name, what it is for, and its actions. */
@Composable
internal fun PairedSensorCard(
    sensor: PairedSensorUi,
    readingCuff: Boolean,
    onUnpair: () -> Unit,
    onReadCuff: () -> Unit,
    onBloodPressure: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CoachCard(modifier, radius = 24.dp, padding = 16.dp) {
        val status = when (sensor.kind) {
            SensorKind.HEART_RATE -> "Live heart rate during workouts"
            SensorKind.BLOOD_PRESSURE -> "Readings from the cuff, not a diagnosis"
        }
        HubCardHeader(sensor.name, status, ok = true)
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sensor.kind == SensorKind.BLOOD_PRESSURE) {
                OptionButton(if (readingCuff) "Listening…" else "Take a reading", false, onReadCuff, Modifier.weight(1f), height = 48.dp)
                OptionButton("Blood pressure", false, onBloodPressure, Modifier.weight(1f), height = 48.dp)
            }
            OptionButton("Forget", false, onUnpair, if (sensor.kind == SensorKind.BLOOD_PRESSURE) Modifier else Modifier.weight(1f), height = 48.dp)
        }
    }
}

/** The scan for one kind: what was found (strongest first), or that nothing was. */
@Composable
internal fun SensorScanCard(s: SensorsUi, kind: SensorKind, onPair: (FoundSensor) -> Unit, onStop: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    CoachCard(modifier, radius = 24.dp, padding = 16.dp, color = CoachColors.CardDeep) {
        Text(SensorsViewModel.label(kind), style = CoachType.BodyStrong, modifier = Modifier.semantics { heading() })
        Text(
            when {
                s.scanning == kind -> "Looking nearby. Wake the device: put the strap on, or switch the cuff on."
                s.nothingFound -> "Nothing found. Check it's awake and not connected to another app."
                else -> "Pick yours."
            },
            style = CoachType.Small, modifier = Modifier.padding(top = 4.dp),
        )
        s.found.forEach { f ->
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = CoachType.Body)
                    Text(if (f.rssi > -70) "Close by" else "Further away", style = CoachType.Tiny)
                }
                PillButton("Pair", { onPair(f) }, filled = true)
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.scanning == kind) OptionButton("Stop", false, onStop, Modifier.weight(1f), height = 44.dp)
            else OptionButton("Search again", false, onRetry, Modifier.weight(1f), height = 44.dp)
        }
    }
}
