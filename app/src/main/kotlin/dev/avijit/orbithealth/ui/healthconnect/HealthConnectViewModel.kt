package dev.avijit.orbithealth.ui.healthconnect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.healthconnect.HcAvailability
import dev.avijit.orbithealth.healthconnect.HcPrefs
import dev.avijit.orbithealth.healthconnect.HcType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What Me › Health Connect and Setup need (faked in tests). */
class HealthConnectDeps(
    val availability: () -> HcAvailability,
    val granted: suspend () -> Set<String>,
    val prefs: Flow<HcPrefs>,
    val setEnabled: suspend (Set<HcType>) -> Unit,
    val exportNow: suspend () -> Unit,
    /** The write permission of a type (HealthPermission.getWritePermission; overridable so tests need no Android). */
    val permissionOf: (HcType) -> String = { it.permission },
    // ---- 0.9: reading into Orbit (opt-in per type) and the phone's step counter ----
    val readPrefs: Flow<dev.avijit.orbithealth.healthconnect.HcReadPrefs> = kotlinx.coroutines.flow.flowOf(dev.avijit.orbithealth.healthconnect.HcReadPrefs()),
    val setReadEnabled: suspend (Set<dev.avijit.orbithealth.healthconnect.HcReadType>) -> Unit = {},
    val readNow: suspend () -> Unit = {},
    /** The read permission of a type (HealthPermission.getReadPermission; overridable for tests). */
    val readPermissionOf: (dev.avijit.orbithealth.healthconnect.HcReadType) -> String = { it.permission },
    val phoneStepsAvailable: () -> Boolean = { false },
    val phoneStepsOn: Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    val setPhoneSteps: suspend (Boolean) -> Unit = {},
)

data class HealthConnectUiState(
    val loaded: Boolean = false,
    val availability: HcAvailability = HcAvailability.UNSUPPORTED,
    /** Switched on in Orbit and still permitted in Health Connect. */
    val on: Set<HcType> = emptySet(),
    /** Switched on in Orbit, but the permission was removed in Health Connect. */
    val revoked: Set<HcType> = emptySet(),
    val lastResult: String? = null,
    val lastExportMs: Long? = null,
    val busy: Boolean = false,
    /** Types read into Orbit (switched on and permitted), and switched on but no longer permitted. */
    val readOn: Set<dev.avijit.orbithealth.healthconnect.HcReadType> = emptySet(),
    val readRevoked: Set<dev.avijit.orbithealth.healthconnect.HcReadType> = emptySet(),
    val readResult: String? = null,
    val phoneStepsAvailable: Boolean = false,
    val phoneStepsOn: Boolean = false,
)

/**
 * The switches. Turning a type on asks Health Connect for just that permission (just in time); if it is already granted
 * the type turns on at once. Turning one off stops writing it (the permission itself is managed in Health Connect).
 */
class HealthConnectViewModel(private val deps: HealthConnectDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope
    private val ui = MutableStateFlow(HealthConnectUiState())
    val state: StateFlow<HealthConnectUiState> = ui.asStateFlow()
    private var granted: Set<String> = emptySet()

    init {
        refresh()
        this.scope.launch { deps.prefs.collect { p -> apply(p) } }
        this.scope.launch { deps.readPrefs.collect { p -> applyRead(p) } }
        this.scope.launch { deps.phoneStepsOn.collect { on -> ui.update { it.copy(phoneStepsOn = on) } } }
    }

    private fun applyRead(p: dev.avijit.orbithealth.healthconnect.HcReadPrefs) = ui.update {
        it.copy(
            readOn = p.enabled.filter { t -> deps.readPermissionOf(t) in granted }.toSet(),
            readRevoked = p.enabled.filter { t -> deps.readPermissionOf(t) !in granted }.toSet(),
            readResult = p.lastResult,
        )
    }

    /**
     * A "Read into Orbit" switch was flipped: like [toggle], returns the read permission to ask for (empty: done). A
     * type switched on is read at once.
     */
    fun toggleRead(type: dev.avijit.orbithealth.healthconnect.HcReadType, on: Boolean): Set<String> {
        if (!on) {
            scope.launch { deps.setReadEnabled(deps.readPrefs.first().enabled - type) }
            return emptySet()
        }
        val perm = deps.readPermissionOf(type)
        if (perm in granted) {
            scope.launch { deps.setReadEnabled(deps.readPrefs.first().enabled + type); deps.readNow() }
            return emptySet()
        }
        return setOf(perm)
    }

    fun onReadPermissionResult(requested: Set<dev.avijit.orbithealth.healthconnect.HcReadType>, nowGranted: Set<String>) {
        granted = granted + nowGranted
        val ok = requested.filter { deps.readPermissionOf(it) in granted }.toSet()
        scope.launch {
            if (ok.isNotEmpty()) { deps.setReadEnabled(deps.readPrefs.first().enabled + ok); deps.readNow() } else applyRead(deps.readPrefs.first())
        }
    }

    /** The phone step counter switch; [permitted]: ACTIVITY_RECOGNITION is held (the screen asks first when not). */
    fun setPhoneSteps(on: Boolean, permitted: Boolean) {
        scope.launch { deps.setPhoneSteps(on && permitted) }
    }

    /** Re-reads availability and permissions (on resume: the user may have installed Health Connect or changed access). */
    fun refresh() {
        scope.launch {
            val a = runCatching { deps.availability() }.getOrDefault(HcAvailability.UNSUPPORTED)
            granted = if (a == HcAvailability.AVAILABLE) runCatching { deps.granted() }.getOrDefault(emptySet()) else emptySet()
            ui.update { it.copy(availability = a, phoneStepsAvailable = runCatching { deps.phoneStepsAvailable() }.getOrDefault(false)) }
            apply(deps.prefs.first())
            applyRead(deps.readPrefs.first())
        }
    }

    private fun apply(p: HcPrefs) = ui.update {
        it.copy(
            loaded = true,
            on = p.enabled.filter { t -> deps.permissionOf(t) in granted }.toSet(),
            revoked = p.enabled.filter { t -> deps.permissionOf(t) !in granted }.toSet(),
            lastResult = p.lastResult, lastExportMs = p.lastExportMs,
        )
    }

    /**
     * A switch was flipped. Returns the permissions to ask Health Connect for (empty: nothing to ask, the change is
     * already made). The screen launches the request and reports back with [onPermissionResult].
     */
    fun toggle(type: HcType, on: Boolean): Set<String> {
        if (!on) {
            scope.launch { deps.setEnabled(currentEnabled() - type) }
            return emptySet()
        }
        val perm = deps.permissionOf(type)
        if (perm in granted) {
            scope.launch { deps.setEnabled(currentEnabled() + type) }
            return emptySet()
        }
        return setOf(perm)
    }

    /** The permissions for [types] that still have to be asked for (Setup asks for several at once). */
    fun missing(types: Set<HcType>): Set<String> = types.map(deps.permissionOf).filter { it !in granted }.toSet()

    /** Health Connect answered: every [requested] type whose permission is now granted turns on. */
    fun onPermissionResult(requested: Set<HcType>, nowGranted: Set<String>) {
        granted = granted + nowGranted
        val ok = requested.filter { deps.permissionOf(it) in granted }.toSet()
        scope.launch { if (ok.isNotEmpty()) deps.setEnabled(currentEnabled() + ok) else apply(deps.prefs.first()) }
    }

    fun exportNow() {
        if (ui.value.busy) return
        ui.update { it.copy(busy = true) }
        scope.launch {
            try { deps.exportNow() } finally { ui.update { it.copy(busy = false) } }
        }
    }

    private suspend fun currentEnabled(): Set<HcType> = deps.prefs.first().enabled
}
