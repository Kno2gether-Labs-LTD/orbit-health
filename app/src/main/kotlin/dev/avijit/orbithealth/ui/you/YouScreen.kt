package dev.avijit.orbithealth.ui.you

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.platform.WorkoutSessionRow
import dev.avijit.orbithealth.content.StorefrontItem
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.orbitBottomClearance
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachMark
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.LinkGroup
import dev.avijit.orbithealth.ui.cycle.PregnancyCopy
import dev.avijit.orbithealth.ui.design.LinkRow
import dev.avijit.orbithealth.ui.design.PillButton
import dev.avijit.orbithealth.ui.design.ScreenHeader
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One-line summaries for the You hub's rows (null hides the detail). */
data class YouFacts(
    val name: String? = null,
    val headline: String? = null,
    val remembered: Int = 0,
    val sleep: String? = null,
    val heart: String? = null,
    val weight: String? = null,
    val food: String? = null,
    val workouts: Int = 0,
    val devices: String? = null,
    val server: String? = null,
    val version: String? = null,
)

/** Where each You row goes: every screen of the app stays reachable from here. */
class YouLinks(
    val memory: () -> Unit,
    val health: () -> Unit,
    val sleep: () -> Unit,
    val heart: () -> Unit,
    val weight: () -> Unit,
    val food: () -> Unit,
    val workouts: () -> Unit,
    val breathing: () -> Unit,
    val devices: () -> Unit,
    val coach: () -> Unit,
    val goals: () -> Unit,
    val server: () -> Unit,
    val reminders: () -> Unit,
    val healthConnect: () -> Unit,
    val privacy: () -> Unit,
    val developer: () -> Unit,
    val cycle: () -> Unit,
)

/** You (More.dc.html): who you are, what Orbit knows, your health screens, setup and the app itself. */
@Composable
fun YouContent(f: YouFacts, go: YouLinks) {
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(Modifier.padding(top = 22.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(CoachColors.Raised).border(1.dp, CoachColors.BorderStrong, CircleShape), contentAlignment = Alignment.Center) {
                    Text(f.name?.firstOrNull()?.uppercase() ?: "•", style = CoachType.H2)
                }
                Column(Modifier.padding(start = 14.dp)) {
                    Text(f.name ?: "You", style = CoachType.Title, modifier = Modifier.semantics { heading() })
                    f.headline?.let { Text(it, style = CoachType.Small) }
                }
            }
            Row(
                Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CoachColors.Row)
                    .border(1.dp, CoachColors.Violet.copy(alpha = 0.22f), RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = go.memory).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CoachMark(size = 30.dp)
                Column(Modifier.weight(1f)) {
                    Text("What Orbit knows about you", style = CoachType.BodyStrong)
                    Text("Goals, preferences, ${f.remembered} ${if (f.remembered == 1) "thing" else "things"} remembered", style = CoachType.Small)
                }
            }
            GroupLabel("Your health")
            LinkGroup {
                LinkRow("Health overview", "Readiness, sleep, heart, stress and measure now", go.health, symbol = OrbitSymbol.Today)
                LinkRow("Sleep", f.sleep, go.sleep, symbol = OrbitSymbol.Sleep)
                LinkRow("Heart and HRV", f.heart, go.heart, symbol = OrbitSymbol.Hrv)
                LinkRow("Weight and body", f.weight, go.weight, symbol = OrbitSymbol.Gauge)
                LinkRow("Food log", f.food, go.food, symbol = OrbitSymbol.Bowl)
                LinkRow("Workout history", "${f.workouts} ${if (f.workouts == 1) "session" else "sessions"}", go.workouts, symbol = OrbitSymbol.Dumbbell)
                LinkRow("Night breathing", "Overnight oxygen estimates", go.breathing, symbol = OrbitSymbol.Breath)
                // The same for everyone: anyone nearby can see this screen, so the row never shows her state or dates.
                LinkRow(PregnancyCopy.PAGE, null, go.cycle, symbol = OrbitSymbol.Sync)
            }
            GroupLabel("Setup")
            LinkGroup {
                LinkRow("Devices", f.devices, go.devices, symbol = OrbitSymbol.Battery)
                LinkRow("Coach", "Kit, limits, athlete, days and changes", go.coach, symbol = OrbitSymbol.Chat)
                LinkRow("Your goals", null, go.goals, symbol = OrbitSymbol.Flame)
                LinkRow("Orbit Server and sharing", f.server, go.server, symbol = OrbitSymbol.Agent)
                LinkRow("Reminders and quiet hours", null, go.reminders, symbol = OrbitSymbol.Sync)
                LinkRow("Health Connect", "Share with other apps", go.healthConnect, symbol = OrbitSymbol.Shield)
            }
            GroupLabel("App")
            LinkGroup {
                LinkRow("Privacy, app lock and updates", f.version, go.privacy, symbol = OrbitSymbol.Lock)
                LinkRow("Developer tools", "Mac bridge, sample data, diagnostics", go.developer, symbol = OrbitSymbol.Doc)
            }
            Spacer(Modifier.height(orbitBottomClearance()))
        }
    }
}

/** Workout history: past sessions, newest first. */
@Composable
fun WorkoutHistoryContent(sessions: List<WorkoutSessionRow>, onBack: () -> Unit) {
    val fmt = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.UK)
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
            ScreenHeader("Workout history", onBack)
            if (sessions.isEmpty()) Text("No workouts yet. Your first one shows here when it's done.", style = CoachType.Small, modifier = Modifier.padding(top = 20.dp))
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sessions.forEach { s ->
                    CoachCard(radius = 18.dp, padding = 14.dp) {
                        Text(s.name, style = CoachType.BodyStrong)
                        val mins = s.endedAt?.let { java.time.Duration.between(s.startedAt, it).toMinutes() }
                        Text(
                            fmt.format(s.startedAt.atZone(ZoneId.systemDefault())) + " · ${CoachCopy.whereName(s.where)}" +
                                (mins?.let { " · $it min" } ?: " · not finished") + (s.feeling?.let { " · felt $it" } ?: ""),
                            style = CoachType.Small,
                        )
                    }
                }
            }
        }
    }
}

/** A storefront card (content pack): an Orbit device or the partner list, opened in the browser. */
@Composable
fun StorefrontCard(item: StorefrontItem, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, RoundedCornerShape(20.dp)).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.title, style = CoachType.BodyStrong)
            Text(item.subtitle, style = CoachType.Small)
        }
        Spacer(Modifier.width(8.dp))
        PillButton(if (item.tier == 2) "Get one" else "See list", { onOpen(item.url) }, filled = true)
    }
}

@Composable
internal fun HubCardHeader(title: String, status: String, ok: Boolean) {
    Column(Modifier.heightIn(min = 44.dp)) {
        Text(title, style = CoachType.H2)
        Text(status, style = CoachType.Small.copy(color = if (ok) CoachColors.Mint else CoachColors.Muted))
    }
}
