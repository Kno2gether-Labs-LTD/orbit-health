package dev.avijit.orbithealth.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.avijit.orbithealth.coach.BatteryAlerts
import dev.avijit.orbithealth.coach.RingBatteryStatus
import androidx.compose.ui.unit.sp
import dev.avijit.orbithealth.bleprofiles.SensorKind
import dev.avijit.orbithealth.sensors.FoundSensor
import dev.avijit.orbithealth.ui.design.GlassButton
import dev.avijit.orbithealth.ui.design.HeroCard
import dev.avijit.orbithealth.ui.design.InsetStat
import dev.avijit.orbithealth.ui.design.LightPill
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.content.StorefrontItem
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachLine
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.LinkGroup
import dev.avijit.orbithealth.ui.design.LinkRow
import dev.avijit.orbithealth.ui.design.ScreenHeader
import dev.avijit.orbithealth.ui.you.StorefrontCard

data class DevicesFacts(
    val ringPaired: Boolean = false,
    val ringName: String? = null,
    /** The battery as shown (RingBatteryStatus): a level only when current, else when it was last seen. */
    val ringBattery: RingBatteryStatus.Shown = RingBatteryStatus.Shown(null, false, RingBatteryStatus.NO_READING, "Battery unknown"),
    /** "Connected · synced 2 min ago" only while linked; otherwise "Not connected · last synced 3 hr ago" (RingBatteryStatus). */
    val ringStatus: String = "Not synced yet",
    val hrIntervalMin: Int? = null,
    val spo2Overnight: Boolean = false,
    val scalePaired: Boolean = false,
    val scaleName: String? = null,
    val lastWeighIn: String? = null,
    val storefront: List<StorefrontItem> = emptyList(),
    val lowBatteryAt: Int = 25,
    /** Me › Reminders › Low battery alerts. */
    val batteryAlerts: Boolean = true,
    /** SyncEngine holds a link to the ring now (only then is the status drawn in the success colour). */
    val ringLinked: Boolean = false,
    /** EXCLUSIVE: the app alone reaches for the ring, so the flat-ring alert works. With the ring's own app it doesn't. */
    val ringMode: dev.avijit.orbithealth.sync.SyncMode = dev.avijit.orbithealth.sync.SyncMode.COEXISTENCE,
)

/** What the ring's battery alerts really do, in plain sentences for Devices. */
object DevicesCopy {
    /**
     * The flat-ring alert works only while the app alone reaches for the ring ([mode] EXCLUSIVE): with the ring's own
     * app installed a ring that can't be reached may just be busy, so that alert is off and never promised.
     */
    fun batteryLine(alertsOn: Boolean, lowAt: Int, mode: dev.avijit.orbithealth.sync.SyncMode): String {
        if (!alertsOn) return "Battery alerts are off. Turn them on in Me › Reminders to be reminded to charge your ring."
        val upTo = BatteryAlerts.flatPct(lowAt)
        val bedtime = "About 90 minutes before bedtime (earlier if your quiet hours start first), I'll remind you to charge your ring " +
            "if its last reading was $upTo% or less."
        return if (mode == dev.avijit.orbithealth.sync.SyncMode.EXCLUSIVE) {
            "$bedtime I'll also tell you when it reaches $lowAt%, and if it stops connecting for half an hour while it's at $upTo% or less."
        } else {
            "$bedtime I'll also tell you when it reaches $lowAt%. While the ring's own app is installed I can't tell a flat ring " +
                "from a busy one, so there's no warning when it can't be reached."
        }
    }
}

class DevicesLinks(
    val syncNow: () -> Unit,
    val ringSettings: () -> Unit,
    val pairRing: () -> Unit,
    val weighIn: () -> Unit,
    val addScale: () -> Unit,
    val healthConnect: () -> Unit,
    val openUrl: (String) -> Unit,
)

/** The strap and cuff actions (permission is asked by the route before a scan or a cuff reading). */
class SensorLinks(
    val scan: (SensorKind) -> Unit,
    val stopScan: () -> Unit,
    val pair: (FoundSensor) -> Unit,
    val unpair: (String) -> Unit,
    val readCuff: () -> Unit,
    val bloodPressure: () -> Unit,
) {
    companion object {
        val NONE = SensorLinks({}, {}, {}, {}, {}, {})
    }
}

/**
 * Your devices (DevicesHub.dc.html): the ring and scale you have, standard Bluetooth sensors (heart-rate strap,
 * blood-pressure cuff; a standard scale pairs through Weigh in), ways to add one, and the storefront.
 */
@Composable
fun DevicesHubContent(
    f: DevicesFacts,
    go: DevicesLinks,
    onBack: () -> Unit,
    sensors: SensorsUi = SensorsUi(),
    sensorGo: SensorLinks = SensorLinks.NONE,
    scanKind: SensorKind? = null,
    /** The treadmill's card, scan and place offer (ui/treadmill); null shows nothing. */
    treadmill: (@Composable () -> Unit)? = null,
    /** Add device › Treadmill; null hides the tile (one is paired). */
    addTreadmill: (() -> Unit)? = null,
) {
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            ScreenHeader("Devices", onBack, Modifier.padding(top = 18.dp))
            if (f.ringPaired) {
                HeroCard(Color(0xFF1D3A44), Modifier.padding(top = 16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(f.ringName ?: "Smart ring", style = CoachType.BodyStrong.copy(fontSize = 17.sp), modifier = Modifier.semantics { heading() })
                        Text(f.ringStatus, style = CoachType.Small.copy(color = ringStatusColor(f.ringLinked)))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BatteryStat(f.ringBattery, Modifier.weight(1f))
                        InsetStat("Heart rate", f.hrIntervalMin?.let { "every $it min" } ?: "—", Modifier.weight(1f))
                        InsetStat("SpO₂", if (f.spo2Overnight) "overnight" else "off", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton("Sync now", go.syncNow, Modifier.weight(1f))
                        GlassButton("Ring settings", go.ringSettings, Modifier.weight(1f))
                    }
                }
            }
            if (f.scalePaired) {
                CoachCard(Modifier.padding(top = 12.dp), radius = 24.dp, padding = 16.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(f.scaleName ?: "Body scale", style = CoachType.BodyStrong.copy(fontSize = 16.sp))
                            Text(f.lastWeighIn?.let { "Last weigh-in $it" } ?: "Paired", style = CoachType.Small)
                        }
                        LightPill("Weigh in", go.weighIn)
                    }
                }
            }
            sensors.paired.sortedBy { it.kind.ordinal }.forEach { p ->
                PairedSensorCard(
                    p, sensors.readingCuff, onUnpair = { sensorGo.unpair(p.address) }, onReadCuff = sensorGo.readCuff,
                    onBloodPressure = sensorGo.bloodPressure, modifier = Modifier.padding(top = 12.dp),
                )
            }
            treadmill?.let { Column(Modifier.padding(top = 12.dp)) { it() } }
            sensors.message?.let { CoachLine(it, Modifier.padding(top = 12.dp)) }
            if (scanKind != null) {
                SensorScanCard(sensors, scanKind, sensorGo.pair, sensorGo.stopScan, onRetry = { sensorGo.scan(scanKind) }, modifier = Modifier.padding(top = 12.dp))
            }
            GroupLabel("Add a device")
            LinkGroup {
                if (!f.ringPaired) LinkRow("Smart ring", "TK5 and compatible", go.pairRing, symbol = OrbitSymbol.Me)
                if (!f.scalePaired) LinkRow("Body scale", "Renpho, QN and standard Bluetooth scales", go.addScale, symbol = OrbitSymbol.Gauge)
                if (sensors.pairedOf(SensorKind.HEART_RATE) == null) {
                    LinkRow("Heart-rate strap", "Any standard Bluetooth strap", { sensorGo.scan(SensorKind.HEART_RATE) }, symbol = OrbitSymbol.Body)
                }
                if (!sensors.cuffPaired) {
                    LinkRow("Blood-pressure cuff", "Standard Bluetooth cuffs", { sensorGo.scan(SensorKind.BLOOD_PRESSURE) }, symbol = OrbitSymbol.Gauge)
                }
                addTreadmill?.let { LinkRow("Treadmill", "Walking pads and FTMS treadmills", it, symbol = OrbitSymbol.Steps) }
                LinkRow("Health Connect", "Share with other apps", go.healthConnect, symbol = OrbitSymbol.Shield)
            }
            if (sensors.cuffPaired) {
                GroupLabel("Readings")
                LinkGroup { LinkRow("Blood pressure", "Your cuff's readings over time", sensorGo.bloodPressure, symbol = OrbitSymbol.Body) }
            }
            if (f.storefront.isNotEmpty()) {
                GroupLabel("Works with Orbit")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { f.storefront.sortedByDescending { it.tier }.forEach { StorefrontCard(it, go.openUrl) } }
            }
            if (f.ringPaired) CoachLine(DevicesCopy.batteryLine(f.batteryAlerts, f.lowBatteryAt, f.ringMode), Modifier.padding(top = 20.dp))
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** The ring's status line: the success colour only while it is connected. */
internal fun ringStatusColor(linked: Boolean): Color = if (linked) CoachColors.MintText else CoachColors.Soft

/**
 * [InsetStat]'s look for the ring's battery: the level when current; otherwise "Last seen 20% · 3 hr ago" on up to
 * three smaller lines. TalkBack hears the same words.
 */
@Composable
private fun BatteryStat(b: RingBatteryStatus.Shown, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color(0x730B0A1F)).padding(10.dp)
            .clearAndSetSemantics { contentDescription = b.spoken },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text("Battery", style = CoachType.Tiny.copy(fontSize = 11.sp))
        if (b.current || b.pct == null) Text(b.text, style = CoachType.BodyStrong.copy(fontSize = 16.sp), maxLines = 1)
        else Text(b.text, style = CoachType.Small, maxLines = 3)
    }
}
