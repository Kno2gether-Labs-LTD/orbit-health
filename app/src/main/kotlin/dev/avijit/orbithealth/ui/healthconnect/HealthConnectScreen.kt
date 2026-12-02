package dev.avijit.orbithealth.ui.healthconnect

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.avijit.orbithealth.AppGraph
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.healthconnect.AndroidHealthConnect
import dev.avijit.orbithealth.healthconnect.HcAvailability
import dev.avijit.orbithealth.healthconnect.HcGroup
import dev.avijit.orbithealth.healthconnect.HcType
import dev.avijit.orbithealth.ui.coach.CoachLabel
import dev.avijit.orbithealth.ui.coach.CoachScaffold
import dev.avijit.orbithealth.ui.components.GhostButton
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Health Connect wired to the app's graph. */
fun appHealthConnectDeps(graph: AppGraph) = HealthConnectDeps(
    availability = graph.healthConnect::availability,
    granted = graph.healthConnect::granted,
    prefs = graph.healthConnect.prefs,
    setEnabled = graph.healthConnect::setEnabled,
    exportNow = { graph.healthConnect.exportNow() },
    readPrefs = graph.healthConnectReader.prefs.values,
    setReadEnabled = graph.healthConnectReader::setEnabled,
    readNow = { graph.healthConnectReader.readNow() },
    phoneStepsAvailable = { graph.phoneSteps.available },
    phoneStepsOn = graph.phoneSteps.enabled,
    setPhoneSteps = { on -> graph.phoneSteps.setEnabled(on); if (on) graph.phoneSteps.sample() },
)

@Composable
private fun rememberHealthConnectViewModel(): HealthConnectViewModel {
    val graph = (LocalContext.current.applicationContext as OrbitApp).graph
    return viewModel(factory = viewModelFactory { initializer { HealthConnectViewModel(appHealthConnectDeps(graph)) } })
}

/**
 * Health Connect set-up in one step, for embedding (onboarding): what Orbit can share, the three most useful types
 * switched on to start with, and one button that asks Health Connect for exactly those. [onDone] runs after the
 * answer, after "Not now", or straight away when Health Connect can't be used here (with a note and the Play link
 * when it just needs installing). Never crashes when Health Connect is missing.
 */
@Composable
fun HealthConnectSetup(onDone: () -> Unit, modifier: Modifier = Modifier) {
    val vm = rememberHealthConnectViewModel()
    val st by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var chosen by rememberSaveable { mutableStateOf(HcType.RECOMMENDED.map { it.key }.toSet()) }
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        vm.onPermissionResult(chosen.mapNotNull(HcType::fromKey).toSet(), granted)
        onDone()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    Column(modifier) {
        Text(HealthConnectCopy.INTRO, style = OrbitTypography.Lead)
        when (st.availability) {
            HcAvailability.AVAILABLE -> {
                ListCard(Modifier.padding(top = 16.dp)) {
                    HcType.entries.forEachIndexed { i, t ->
                        val on = t.key in chosen
                        ListRow(
                            t.label, first = i == 0, caption = t.caption,
                            onClick = { chosen = if (on) chosen - t.key else chosen + t.key },
                            trailing = { OrbitToggle(on, onCheckedChange = { v -> chosen = if (v) chosen + t.key else chosen - t.key }) },
                        )
                    }
                }
                Text(HealthConnectCopy.NEVER, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp))
                WarmButton(
                    "Connect to Health Connect",
                    {
                        val types = chosen.mapNotNull(HcType::fromKey).toSet()
                        val missing = vm.missing(types)
                        if (missing.isEmpty()) { vm.onPermissionResult(types, emptySet()); onDone() }
                        else safeLaunch { launcher.launch(missing) }
                    },
                    Modifier.padding(top = 18.dp).fillMaxWidth(), enabled = chosen.isNotEmpty(),
                )
                GhostButton("Not now", onDone, Modifier.padding(top = 8.dp).fillMaxWidth())
            }
            HcAvailability.NEEDS_INSTALL -> {
                NeedsInstall(context, Modifier.padding(top = 16.dp))
                GhostButton("Not now", onDone, Modifier.padding(top = 8.dp).fillMaxWidth())
            }
            HcAvailability.UNSUPPORTED -> {
                Text(HealthConnectCopy.UNSUPPORTED, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 12.dp))
                WarmButton("Continue", onDone, Modifier.padding(top = 18.dp).fillMaxWidth())
            }
        }
    }
}

/** Me › Health Connect: one switch per type, asked for just in time. */
@Composable
fun HealthConnectScreen(onBack: () -> Unit) {
    val vm = rememberHealthConnectViewModel()
    val st by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var asking by remember { mutableStateOf<HcType?>(null) }
    var privacy by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        asking?.let { vm.onPermissionResult(setOf(it), granted) }
        asking = null
    }
    var askingRead by remember { mutableStateOf<dev.avijit.orbithealth.healthconnect.HcReadType?>(null) }
    val readLauncher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        askingRead?.let { vm.onReadPermissionResult(setOf(it), granted) }
        askingRead = null
    }
    // ACTIVITY_RECOGNITION, asked for when the phone step counter is switched on.
    val stepsLauncher = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        vm.setPhoneSteps(true, ok)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    if (privacy) { HealthConnectPrivacy(onClose = { privacy = false }); return }

    CoachScaffold("Me", "Health ", "Connect", onBack = onBack) {
        Text(HealthConnectCopy.INTRO, style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp))
        when (st.availability) {
            HcAvailability.NEEDS_INSTALL -> NeedsInstall(context, Modifier.padding(top = 16.dp))
            HcAvailability.UNSUPPORTED -> Text(HealthConnectCopy.UNSUPPORTED, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 12.dp))
            HcAvailability.AVAILABLE -> {
                for (g in HcGroup.entries) {
                    CoachLabel(g.label)
                    ListCard {
                        HcType.entries.filter { it.group == g }.forEachIndexed { i, t ->
                            val on = t in st.on
                            val flip = { v: Boolean ->
                                val ask = vm.toggle(t, v)
                                if (ask.isNotEmpty()) { asking = t; safeLaunch { launcher.launch(ask) } }
                            }
                            ListRow(
                                t.label, first = i == 0,
                                caption = if (t in st.revoked) "Allowed again in Health Connect to resume" else t.caption,
                                onClick = { flip(!on) },
                                trailing = { OrbitToggle(on, onCheckedChange = { flip(it) }) },
                            )
                        }
                    }
                }
                Text(HealthConnectCopy.NEVER, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp))
                if (st.on.isNotEmpty()) {
                    WarmButton("Write now", vm::exportNow, Modifier.padding(top = 18.dp).fillMaxWidth(), busy = st.busy, busyText = "Writing…")
                }
                HealthConnectCopy.status(st.lastExportMs, st.lastResult)?.let {
                    Text(it, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 8.dp))
                }
                CoachLabel("Read into Orbit")
                ListCard {
                    dev.avijit.orbithealth.healthconnect.HcReadType.entries.forEachIndexed { i, t ->
                        val on = t in st.readOn
                        val flip = { v: Boolean ->
                            val ask = vm.toggleRead(t, v)
                            if (ask.isNotEmpty()) { askingRead = t; safeLaunch { readLauncher.launch(ask) } }
                        }
                        ListRow(
                            t.label, first = i == 0,
                            caption = if (t in st.readRevoked) "Allowed again in Health Connect to resume" else t.caption,
                            onClick = { flip(!on) },
                            trailing = { OrbitToggle(on, onCheckedChange = { flip(it) }) },
                        )
                    }
                }
                Text(HealthConnectCopy.READ, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp))
                st.readResult?.let { Text(it, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp)) }
            }
        }
        if (st.phoneStepsAvailable) {
            CoachLabel("On this phone")
            ListCard {
                val flip = { v: Boolean ->
                    if (!v) vm.setPhoneSteps(false, true)
                    else if (context.checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED) vm.setPhoneSteps(true, true)
                    else safeLaunch { stepsLauncher.launch(android.Manifest.permission.ACTIVITY_RECOGNITION) }
                }
                ListRow(
                    "Phone step counter", first = true, caption = HealthConnectCopy.PHONE_STEPS,
                    onClick = { flip(!st.phoneStepsOn) },
                    trailing = { OrbitToggle(st.phoneStepsOn, onCheckedChange = { flip(it) }) },
                )
            }
        }
        GhostButton("How Orbit uses Health Connect", { privacy = true }, Modifier.padding(top = 16.dp).fillMaxWidth())
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun NeedsInstall(context: Context, modifier: Modifier) {
    TintedCard(OrbitPalette.Attention, modifier.fillMaxWidth(), amount = 0.10f, contentPadding = PaddingValues(16.dp)) {
        Text("Health Connect isn't installed", style = OrbitTypography.BodyStrong)
        Text(HealthConnectCopy.INSTALL, style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp))
    }
    WarmButton("Get Health Connect", { openPlayStore(context) }, Modifier.padding(top = 14.dp).fillMaxWidth())
}

private fun openPlayStore(context: Context) {
    try {
        context.startActivity(AndroidHealthConnect.playStoreIntent())
    } catch (e: ActivityNotFoundException) {
        try { context.startActivity(AndroidHealthConnect.webIntent()) } catch (e2: ActivityNotFoundException) { /* no store, no browser */ }
    }
}

/** The permission screen may be missing on a broken install; never crash for it. */
private inline fun safeLaunch(block: () -> Unit) {
    try { block() } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
}

/** The privacy policy for Health Connect data (also the system's permission-rationale page). */
@Composable
fun HealthConnectPrivacy(onClose: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(OrbitPalette.Base0, OrbitPalette.Base1)))
            .verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(24.dp),
    ) {
        Text("Health Connect and your privacy", style = OrbitTypography.Title)
        for (p in HealthConnectCopy.PRIVACY) Text(p, style = OrbitTypography.Body, modifier = Modifier.padding(top = 14.dp))
        WarmButton("Close", onClose, Modifier.padding(top = 24.dp).fillMaxWidth())
    }
}

/** Health Connect's words (tests read them from here). */
object HealthConnectCopy {
    const val INTRO = "Share what Orbit Health records with Health Connect, so other apps you choose can use it. " +
        "Each kind of data has its own switch; nothing is shared until you turn one on."
    const val NEVER = "Never shared: blood pressure (your ring only estimates it), stress, and sleep the phone estimated."
    const val READ = "Orbit reads only the kinds you switch on here and keeps them on this phone. Nothing is counted twice: " +
        "where your ring measured the same minutes, the ring's numbers are used."
    const val PHONE_STEPS = "Counts steps with your phone while no ring is paired. Uses the phone's physical-activity permission."
    const val INSTALL = "On this version of Android, Health Connect is a separate app from Google Play. Install it, then come back."
    const val UNSUPPORTED = "This phone can't run Health Connect, so there's nothing to set up. Your data stays in Orbit Health."

    val PRIVACY = listOf(
        "Orbit Health writes to Health Connect only the kinds of data you switch on in Me › Health Connect: weight, body fat, " +
            "lean body mass and basal metabolic rate from your scale; meals (kcal and macros) and water from your food log; " +
            "and sleep, heart rate and blood oxygen from your ring.",
        "It never writes blood pressure, stress or estimated sleep, because Health Connect has no way to mark a number as an " +
            "estimate.",
        "Reading is separate and also opt-in, one switch per kind (steps, heart rate, resting heart rate, sleep, weight, body " +
            "fat, workouts). What Orbit reads stays on this phone: it is not sent to your Orbit Server or written back to " +
            "Health Connect, and where your ring measured the same minutes the ring's numbers win.",
        "Each record is written once per entry in Orbit Health and updated in place. When you delete a weigh-in or a food " +
            "entry in Orbit Health, its copy in Health Connect is removed too.",
        "Nothing is sent to us: Orbit Health has no servers of its own, no analytics and no ads. What you share with Health " +
            "Connect stays on this phone, where you control which apps can read it in Health Connect's own settings.",
        "Turning a switch off stops new writes. To remove what was already shared, or Orbit Health's access, use Health Connect's settings.",
    )

    private val fmt = DateTimeFormatter.ofPattern("d MMM, HH:mm")

    fun status(lastExportMs: Long?, lastResult: String?): String? {
        val at = lastExportMs?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(fmt) }
        return when {
            at != null && lastResult != null -> "Last written $at · $lastResult"
            at != null -> "Last written $at"
            else -> lastResult
        }
    }
}
