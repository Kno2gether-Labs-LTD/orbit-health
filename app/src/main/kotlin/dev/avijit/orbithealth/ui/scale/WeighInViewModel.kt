package dev.avijit.orbithealth.ui.scale

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.ble.FoundScale
import dev.avijit.orbithealth.ble.ScaleConnection
import dev.avijit.orbithealth.ble.ScaleSource
import dev.avijit.orbithealth.data.StoredSaveResult
import dev.avijit.orbithealth.prefs.BodyProfile
import dev.avijit.orbithealth.prefs.PairedScale
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.scale.BodyComposition
import dev.avijit.orbithealth.scale.BodyCompositionModel
import dev.avijit.orbithealth.scale.OpenBiaModel
import dev.avijit.orbithealth.scale.ScaleEvent
import dev.avijit.orbithealth.scale.StoredWeighIn
import dev.avijit.orbithealth.scale.WeighInTrend
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the weigh-in uses, so its logic runs against fakes in tests. */
class WeighInDeps(
    val settings: Flow<SettingsSnapshot>,
    /** Real Bluetooth, or the developer simulator (decided when a weigh-in starts). */
    val source: suspend () -> ScaleSource,
    /** Stores a real weigh-in (simulator results are shown, never stored). */
    val saveFinal: suspend (ScaleEvent.Final, deviceId: String?) -> Long,
    /**
     * Stores records the scale kept offline: those that fit the owner's weight are theirs, the rest wait on Weight &
     * body for "This was me" / "Not me".
     */
    val saveStored: suspend (List<StoredWeighIn>, deviceId: String?) -> StoredSaveResult,
    val pairScale: suspend (PairedScale) -> Unit,
    val saveBattery: suspend (Int) -> Unit,
    /** Whether a real weigh-in's connection worked (false: failed or lost); feeds the "check the batteries" hint. */
    val onConnect: suspend (Boolean) -> Unit = {},
    val saveAboutYou: suspend (AboutYou) -> Unit,
    /** The latest weighed weight into the ring's profile. */
    val saveWeight: suspend (Double) -> Unit,
    /** The latest stored weight (the scale's base weight for telling users apart); null with none yet. */
    val latestKg: suspend () -> Double?,
    /** The scale vendor's app name when it is installed ("Renpho Health"), for the "may grab the scale" note. */
    val vendorApp: () -> String?,
    val clock: Clock,
    val zone: ZoneId = ZoneId.systemDefault(),
    val model: BodyCompositionModel = OpenBiaModel,
    val searchTimeoutMs: Long = SEARCH_TIMEOUT_MS,
    val sessionTimeoutMs: Long = SESSION_TIMEOUT_MS,
    /** How long the link stays open after the result, for records the scale still has to send. */
    val lingerMs: Long = LINGER_MS,
    /** With nothing paired: how long to keep listening after the first scale, so the most confident one is offered. */
    val pickWindowMs: Long = PICK_WINDOW_MS,
) {
    companion object {
        const val PICK_WINDOW_MS = 2_000L
        const val SEARCH_TIMEOUT_MS = 60_000L
        const val SESSION_TIMEOUT_MS = 90_000L
        const val LINGER_MS = 4_000L
    }
}

/** The short "About you" step's answers. */
data class AboutYou(val heightCm: Int, val birthDate: LocalDate, val sex: Sex)

/** The form behind the "About you" step (strings while typed). */
data class AboutYouForm(
    val height: String = "",
    val year: String = "",
    val month: String = "",
    val day: String = "",
    val sex: Sex = Sex.UNSPECIFIED,
    val error: String? = null,
)

sealed interface WeighInPhase {
    /** Height or birthday still needed. */
    data object NeedsProfile : WeighInPhase
    data class Searching(val paired: String?) : WeighInPhase
    /** A supported scale was found and none is paired yet: nothing is sent to it until the user taps to pair. */
    data class Confirm(val name: String, val experimental: Boolean = false) : WeighInPhase
    data class Connecting(val name: String) : WeighInPhase
    /** Linked: [kg] is null until the first reading. */
    data class Weighing(val kg: Double?, val stable: Boolean) : WeighInPhase
    data class Done(val result: WeighInResult) : WeighInPhase
    data class Failed(val message: String) : WeighInPhase
}

/** A finished weigh-in and its estimates. */
data class WeighInResult(
    val at: Instant,
    val kg: Double,
    val impedanceOhm: Int?,
    val composition: BodyComposition,
    val vendorBmi: Double?,
    val vendorFatPct: Double?,
    val simulated: Boolean,
)

data class WeighInUiState(
    val phase: WeighInPhase = WeighInPhase.Searching(null),
    val form: AboutYouForm = AboutYouForm(),
    /** Stored records the scale handed over this session. */
    val imported: Int = 0,
    /** Stored records that didn't fit the owner's weight: waiting on Weight & body. */
    val toCheck: Int = 0,
    val batteryPct: Int? = null,
    val vendorNote: String? = null,
    val tip: String = WeighInTrend.ROUTINE_TIP,
)

/**
 * Weigh in: makes sure the profile has what the estimates need, finds the scale (the paired one, or the first
 * supported scale, which is then paired), connects only for this session, shows the live weight, stores the final
 * result and any stored records, and lets go of the scale a few seconds after the result.
 */
class WeighInViewModel(private val deps: WeighInDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope
    private val _state = MutableStateFlow(WeighInUiState())
    val state: StateFlow<WeighInUiState> = _state.asStateFlow()
    private var job: Job? = null
    private var confirmed: CompletableDeferred<Boolean>? = null

    /**
     * Opens the screen: asks About you if needed, else starts looking for the scale. Does nothing while a weigh-in is
     * running or its result is showing, so a rotation, unfold or theme change never restarts or clears it.
     */
    fun open() {
        if (job?.isActive == true || _state.value.phase is WeighInPhase.Done || _state.value.phase is WeighInPhase.NeedsProfile) return
        job = scope.launch {
            val s = deps.settings.first()
            _state.update { it.copy(vendorNote = deps.vendorApp()?.let(WeighInCopy::vendorNote)) }
            if (BodyProfile.missing(s).isNotEmpty()) {
                val today = LocalDate.now(deps.clock.withZone(deps.zone))
                val b = BodyProfile.guessBirthDate(s, today)
                _state.update {
                    it.copy(
                        phase = WeighInPhase.NeedsProfile,
                        form = AboutYouForm(
                            height = s.profile?.heightCm?.toString().orEmpty(),
                            year = b.year.toString(), month = b.monthValue.toString(), day = b.dayOfMonth.toString(),
                            sex = s.profile?.sex ?: Sex.UNSPECIFIED,
                        ),
                    )
                }
            } else {
                runSession()
            }
        }
    }

    fun setForm(form: AboutYouForm) = _state.update { it.copy(form = form.copy(error = null)) }

    /** Validates and saves About you, then starts. */
    fun saveAboutYou() {
        val f = _state.value.form
        val h = f.height.trim().toIntOrNull()
        val date = runCatching { LocalDate.of(f.year.trim().toInt(), f.month.trim().toInt(), f.day.trim().toInt()) }.getOrNull()
        val today = LocalDate.now(deps.clock.withZone(deps.zone))
        val error = when {
            h == null || h !in 100..250 -> "Height should be between 100 and 250 cm."
            date == null -> "That date doesn't exist."
            date.isAfter(today.minusYears(10)) || date.isBefore(today.minusYears(110)) -> "Check the year of your birthday."
            else -> null
        }
        if (error != null) { _state.update { it.copy(form = f.copy(error = error)) }; return }
        job?.cancel()
        job = scope.launch {
            deps.saveAboutYou(AboutYou(h!!, date!!, f.sex))
            runSession()
        }
    }

    /** Starts (or restarts) a weigh-in. */
    fun start() {
        job?.cancel()
        job = scope.launch { runSession() }
    }

    /** "Found ES-CS20M · tap to pair": the user confirms (or declines) the first scale found. */
    fun confirmPair(yes: Boolean) { confirmed?.complete(yes) }

    /** Leaves the screen: stops looking and lets go of the scale. */
    fun stop() {
        job?.cancel()
        job = null
    }

    override fun onCleared() = stop()

    private fun phase(p: WeighInPhase) = _state.update { it.copy(phase = p) }

    private suspend fun runSession() {
        val s = deps.settings.first()
        val profile = BodyProfile.from(s) ?: run { phase(WeighInPhase.NeedsProfile); return }
        _state.update { it.copy(imported = 0, toCheck = 0, phase = WeighInPhase.Searching(s.pairedScale?.modelName ?: s.pairedScale?.let { "your scale" })) }
        val source = try { deps.source() } catch (e: CancellationException) { throw e } catch (e: Exception) {
            phase(WeighInPhase.Failed(WeighInCopy.BLUETOOTH)); return
        }
        val choosing = !source.simulated && s.pairedScale == null
        val found: FoundScale = try {
            withTimeoutOrNull(deps.searchTimeoutMs) {
                if (choosing) ScalePick.best(source.find(null), deps.pickWindowMs) else source.find(s.pairedScale).first()
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            ?: run { phase(WeighInPhase.Failed(WeighInCopy.notFound(deps.vendorApp()))); return }

        if (!source.simulated && s.pairedScale == null) {
            // Never connect (and so never send the handshake or ack anything) to a scale the user hasn't chosen.
            val answer = CompletableDeferred<Boolean>().also { confirmed = it }
            phase(WeighInPhase.Confirm(found.name, found.experimental))
            if (!answer.await()) { phase(WeighInPhase.Failed(WeighInCopy.NOT_MINE)); return }
        }
        phase(WeighInPhase.Connecting(found.name))
        val conn: ScaleConnection = try { source.open(found) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (!source.simulated) runCatching { deps.onConnect(false) }
            phase(WeighInPhase.Failed(WeighInCopy.connectFailed(deps.vendorApp()))); return
        }
        val deviceId = if (source.simulated) "simulated" else "${found.familyId}:${found.address}"
        try {
            phase(WeighInPhase.Weighing(null, false))
            var done = false
            var proven = false
            val user = profile.scaleUser(deps.latestKg())
            withTimeoutOrNull(deps.sessionTimeoutMs) {
                conn.driver.session(user).collect { e ->
                    // Paired only once the scale has answered in its family's protocol (for QN, a valid 0x12 frame
                    // before Ready), so a gadget that merely looked like a scale is never remembered.
                    if (!proven) {
                        proven = true
                        if (!source.simulated && s.pairedScale?.address != found.address) {
                            deps.pairScale(PairedScale(found.familyId, found.address, found.modelName))
                        }
                    }
                    when (e) {
                        is ScaleEvent.Live -> if (!done && e.kg >= MIN_KG) phase(WeighInPhase.Weighing(e.kg, e.stable))
                        is ScaleEvent.Final -> if (!done && e.kg >= MIN_KG && e.kg <= MAX_KG) {
                            done = true
                            if (!source.simulated) {
                                runCatching { deps.onConnect(true) }
                                deps.saveFinal(e, deviceId)
                                deps.saveWeight(e.kg)
                            }
                            val at = deps.clock.instant()
                            val today = at.atZone(deps.zone).toLocalDate()
                            val comp = deps.model.estimate(profile.input(e.kg, e.impedanceOhm, today))
                            phase(WeighInPhase.Done(WeighInResult(at, e.kg, e.impedanceOhm, comp, e.vendorBmi, e.vendorFatPct, source.simulated)))
                            // Stay a moment for records the scale still has to send, then let it go.
                            scope.launch { delay(deps.lingerMs); conn.close() }
                        }
                        is ScaleEvent.Stored -> {
                            // Saved first, acked after: if the save throws, the scale keeps the record.
                            val n = if (source.simulated) StoredSaveResult(e.records.size, 0) else deps.saveStored(e.records, deviceId)
                            e.ack()
                            _state.update { it.copy(imported = it.imported + n.assigned, toCheck = it.toCheck + n.unassigned) }
                        }
                        is ScaleEvent.Battery -> {
                            _state.update { it.copy(batteryPct = e.pct) }
                            if (!source.simulated) deps.saveBattery(e.pct)
                        }
                        ScaleEvent.Ready -> Unit
                    }
                }
            }
            if (!done) phase(WeighInPhase.Failed(WeighInCopy.NO_RESULT))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (_state.value.phase !is WeighInPhase.Done) {
                if (!source.simulated) runCatching { deps.onConnect(false) }
                phase(WeighInPhase.Failed(WeighInCopy.LOST))
            }
        } catch (e: Exception) {
            // e.g. a database error while saving: say so instead of crashing; unsaved records stay on the scale.
            if (_state.value.phase !is WeighInPhase.Done) phase(WeighInPhase.Failed(WeighInCopy.SAVE_FAILED))
        } finally {
            conn.close()
        }
    }

    companion object {
        /** Readings under this are the scale settling at zero, not a person; over [MAX_KG] a glitch. */
        const val MIN_KG = 2.0
        const val MAX_KG = 300.0
    }
}

/** The weigh-in's words (tests read them from here). */
object WeighInCopy {
    const val BLUETOOTH = "Turn Bluetooth on and allow Orbit Health to find nearby devices, then try again."
    const val NO_RESULT = "The scale went to sleep before it finished. Step on again and stand still until the number settles."
    const val LOST = "Lost the scale. Step on again to wake it."
    const val SAVE_FAILED = "Couldn't save this weigh-in on the phone. Try again; the scale keeps anything it stored."
    const val NOT_MINE = "Not paired. Step on your own scale and try again."

    fun confirm(name: String) = "Found $name · tap to pair"

    /** The pairing step's label for a scale family built from protocol notes only. */
    const val EXPERIMENTAL = "Experimental · untested with real hardware"
    const val EXPERIMENTAL_NOTE = "This kind of scale has only been tested with made-up data. If a number looks wrong, delete it from Weight & body."

    fun vendorNote(app: String) = "$app is on this phone. If it's open it may grab the scale first, so close it before weighing."

    fun notFound(vendor: String?) = "No scale found. Step on it to wake it up and keep the phone close." +
        (vendor?.let { " If $it is open, close it: it may be holding the scale." } ?: "")

    fun connectFailed(vendor: String?) = "Found the scale but couldn't connect. Step off, wait a moment and step on again." +
        (vendor?.let { " $it may be connected to it." } ?: "")
}

/** Picking the scale to offer when none is paired. */
object ScalePick {
    /**
     * Listens to [candidates] until the first one, then [windowMs] more, and returns the most confident (strongest
     * signal breaking ties): a nearby gadget that happens to look like a scale never beats the user's own scale just by
     * advertising first. Null when the flow ends with none.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    suspend fun best(candidates: Flow<FoundScale>, windowMs: Long): FoundScale? = kotlinx.coroutines.coroutineScope {
        val ch = candidates.produceIn(this)
        val seen = LinkedHashMap<String, FoundScale>()
        val first = ch.receiveCatching().getOrNull() ?: return@coroutineScope null
        seen[first.address] = first
        withTimeoutOrNull(windowMs) {
            for (f in ch) {
                val old = seen[f.address]
                if (old == null || f.confidence > old.confidence || (f.confidence == old.confidence && f.rssi > old.rssi)) seen[f.address] = f
            }
        }
        ch.cancel()
        seen.values.maxWith(compareBy<FoundScale>({ it.confidence }, { it.rssi }))
    }
}
