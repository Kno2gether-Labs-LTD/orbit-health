package dev.avijit.orbithealth.ui.treadmill

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.treadmill.FoundTreadmill
import dev.avijit.orbithealth.treadmill.PairedTreadmill
import dev.avijit.orbithealth.treadmill.Phase
import dev.avijit.orbithealth.treadmill.TreadmillState
import dev.avijit.orbithealth.treadmill.TreadmillText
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The kit id pairing offers to add to a place. */
const val TREADMILL_KIT = "treadmill"

/** What pairing needs from AppGraph (the treadmill feature and the place store), so tests can fake it. */
interface TreadmillPairDeps {
    fun scan(): Flow<FoundTreadmill>
    suspend fun pair(found: FoundTreadmill)
    val places: Flow<List<Place>>
    /** Adds [TREADMILL_KIT] to the place's kit (through AppGraph.savePlace / PlaceStore). */
    suspend fun addToPlace(placeId: String)
}

data class TreadmillPairUi(
    val scanning: Boolean = false,
    /** The scan card is shown (from the Treadmill tile until paired or closed). */
    val open: Boolean = false,
    val found: List<FoundTreadmill> = emptyList(),
    val nothingFound: Boolean = false,
    /** After pairing: places whose kit has no treadmill yet ("Add it to a place?"). */
    val offerPlaces: List<Place> = emptyList(),
    val message: String? = null,
)

/** Devices › Add device › Treadmill: scan for 0x1826 (up to [scanMs]), list by name, pair, then offer a place. */
class TreadmillPairViewModel(private val deps: TreadmillPairDeps, scope: CoroutineScope? = null, private val scanMs: Long = SCAN_MS) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val _state = MutableStateFlow(TreadmillPairUi())
    val state: StateFlow<TreadmillPairUi> = _state.asStateFlow()
    private var job: Job? = null

    fun scan() {
        job?.cancel()
        _state.update { it.copy(open = true, scanning = true, found = emptyList(), nothingFound = false, offerPlaces = emptyList(), message = null) }
        job = scope.launch {
            try {
                withTimeoutOrNull(scanMs) {
                    deps.scan().collect { f ->
                        _state.update { s -> s.copy(found = (s.found.filterNot { it.address == f.address } + f).sortedByDescending { it.rssi }) }
                    }
                }
                _state.update { it.copy(scanning = false, nothingFound = it.found.isEmpty()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(scanning = false, message = "Bluetooth isn't available. Check it's on and try again.") }
            }
        }
    }

    fun stop() {
        job?.cancel()
        _state.update { it.copy(scanning = false) }
    }

    fun close() {
        job?.cancel()
        _state.update { it.copy(open = false, scanning = false, found = emptyList(), nothingFound = false) }
    }

    fun pair(found: FoundTreadmill) {
        job?.cancel()
        scope.launch {
            deps.pair(found)
            val offer = deps.places.first().filter { TREADMILL_KIT !in it.kit }
            _state.update { it.copy(open = false, scanning = false, found = emptyList(), offerPlaces = offer, message = "${found.name} paired.") }
        }
    }

    fun addToPlace(place: Place) {
        scope.launch {
            deps.addToPlace(place.id)
            _state.update { it.copy(offerPlaces = emptyList(), message = "Added the treadmill to ${place.name}.") }
        }
    }

    fun skipPlace() = _state.update { it.copy(offerPlaces = emptyList()) }

    companion object {
        const val SCAN_MS = 20_000L
    }
}

/** The paired treadmill in the Devices hub: status, speed, and its actions. */
@Composable
fun TreadmillHubCard(
    paired: PairedTreadmill, session: TreadmillState, onOpen: () -> Unit, onForget: () -> Unit, modifier: Modifier = Modifier,
    onStop: () -> Unit = {}, onClearStuck: () -> Unit = {},
) {
    CoachCard(modifier, radius = 24.dp, padding = 16.dp) {
        val status = when {
            // Honest when it can't be reached: never "Connected", never an old speed.
            session.unreachable && !session.linkLost -> TreadmillText.UNREACHABLE
            session.linkLost -> "Disconnected"
            session.active -> "${TreadmillText.title(session)} · ${TreadmillText.kmh(session.beltKmh)}"
            session.linkUp && (session.phase == Phase.READY || session.phase == Phase.ENDED) -> "Connected · ${TreadmillText.kmh(session.beltKmh)}"
            session.phase == Phase.CONNECTING -> "Connecting…"
            else -> "Not connected"
        }
        HubCardHeader(paired.name, status, ok = session.phase != Phase.DISCONNECTED && !session.linkLost)
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Stop wherever the treadmill shows while its belt may be moving.
            if (session.showStop) OptionButton("Stop", false, onStop, height = 48.dp)
            OptionButton("Treadmill", false, onOpen, Modifier.weight(1f), height = 48.dp)
            // Never while the belt may be moving or a Stop is pending: Forget would take this card (and its Stop) away.
            if (session.canForget) OptionButton("Forget", false, onForget, height = 48.dp)
        }
        if (session.canClearStuck) ClearStuckButton(onClearStuck, Modifier.padding(top = 8.dp))
    }
}

/** "I've stopped it at the console", asking "Only if the belt has stopped. Clear?" first. */
@Composable
fun ClearStuckButton(onClear: () -> Unit, modifier: Modifier = Modifier) {
    var asking by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    OptionButton(TreadmillText.CLEAR_STUCK, false, { asking = true }, modifier.fillMaxWidth(), height = 44.dp)
    if (asking) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(TreadmillText.CLEAR_STUCK) },
            text = { Text(TreadmillText.CLEAR_STUCK_CONFIRM) },
            confirmButton = { androidx.compose.material3.TextButton({ asking = false; onClear() }) { Text("Clear") } },
            dismissButton = { androidx.compose.material3.TextButton({ asking = false }) { Text("Cancel") } },
        )
    }
}

/** The treadmill scan: what was found (strongest first), or that nothing was. */
@Composable
fun TreadmillScanCard(s: TreadmillPairUi, onPair: (FoundTreadmill) -> Unit, onStop: () -> Unit, onRetry: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    CoachCard(modifier, radius = 24.dp, padding = 16.dp, color = CoachColors.CardDeep) {
        Text("Treadmill", style = CoachType.BodyStrong, modifier = Modifier.semantics { heading() })
        Text(
            when {
                s.scanning -> "Looking nearby. Switch the treadmill on and close its own app."
                s.nothingFound -> "Nothing found. Check it's on and not connected to another app."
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
                PillButton("Connect", { onPair(f) }, filled = true)
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.scanning) OptionButton("Stop", false, onStop, Modifier.weight(1f), height = 44.dp)
            else OptionButton("Search again", false, onRetry, Modifier.weight(1f), height = 44.dp)
            OptionButton("Close", false, onClose, height = 44.dp)
        }
    }
}

/** After pairing: "Add the treadmill to a place?" so the coach can plan with it. */
@Composable
fun TreadmillPlaceOffer(places: List<Place>, onAdd: (Place) -> Unit, onSkip: () -> Unit, modifier: Modifier = Modifier) {
    CoachCard(modifier, radius = 24.dp, padding = 16.dp) {
        Text("Where is it?", style = CoachType.BodyStrong, modifier = Modifier.semantics { heading() })
        Text("Add the treadmill to a place's kit so your coach can plan walks there.", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            places.take(3).forEach { p -> OptionButton(p.name, false, { onAdd(p) }, Modifier.weight(1f), height = 44.dp) }
            OptionButton("Not now", false, onSkip, height = 44.dp)
        }
    }
}

/** Everything treadmill in the Devices hub: the paired card, or the scan, then the place offer and a message. */
@Composable
fun TreadmillDevicesSection(
    paired: PairedTreadmill?,
    session: TreadmillState,
    pair: TreadmillPairUi,
    vm: TreadmillPairActions,
    onOpen: () -> Unit,
    onForget: () -> Unit,
    modifier: Modifier = Modifier,
    onStop: () -> Unit = {},
    onClearStuck: () -> Unit = {},
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (paired != null) TreadmillHubCard(paired, session, onOpen, onForget, onStop = onStop, onClearStuck = onClearStuck)
        else if (pair.open) TreadmillScanCard(pair, vm.pair, vm.stop, vm.retry, vm.close)
        if (pair.offerPlaces.isNotEmpty()) TreadmillPlaceOffer(pair.offerPlaces, vm.addToPlace, vm.skipPlace)
        pair.message?.let { Text(it, style = CoachType.Small.copy(color = CoachColors.MintText), modifier = Modifier.padding(horizontal = 4.dp)) }
    }
}

class TreadmillPairActions(
    val pair: (FoundTreadmill) -> Unit,
    val stop: () -> Unit,
    val retry: () -> Unit,
    val close: () -> Unit,
    val addToPlace: (Place) -> Unit,
    val skipPlace: () -> Unit,
)
