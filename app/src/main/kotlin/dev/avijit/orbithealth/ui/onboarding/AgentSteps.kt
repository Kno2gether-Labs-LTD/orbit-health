package dev.avijit.orbithealth.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.server.ServerInfo
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.ui.agent.AgentBusy
import dev.avijit.orbithealth.ui.agent.AgentSyncCopy
import dev.avijit.orbithealth.ui.agent.AgentSyncUiState
import dev.avijit.orbithealth.ui.agent.AgentSyncViewModel
import dev.avijit.orbithealth.ui.agent.hostOf
import dev.avijit.orbithealth.ui.agent.rememberQrScanner
import dev.avijit.orbithealth.ui.components.EstimateBadge
import dev.avijit.orbithealth.ui.components.GhostButton
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListGroupLabel
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.TintedCardDefaults
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.sky.Sky
import dev.avijit.orbithealth.ui.sky.SkyKind
import dev.avijit.orbithealth.ui.theme.OrbitAccent
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import dev.avijit.orbithealth.update.GitHubUpdateSource
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

/** Links into the server guide (docs/server.md on GitHub), opened in the browser only on a tap. */
object ServerDocs {
    private const val BASE = "https://github.com/${GitHubUpdateSource.REPO}/blob/main/docs/server.md"
    fun url(anchor: String = ""): String = if (anchor.isEmpty()) BASE else "$BASE#$anchor"
    const val INSTALL = "install"
    const val VPS = "vps-with-a-domain-recommended"
    const val TAILSCALE = "private-server-on-tailscale"
    const val PASSWORD = "4-set-the-admin-password"
    const val PAIR = "pair-a-phone"
    const val MODEL = "choose-a-model"
    const val FOOD_PHOTOS = "food-photo-estimates"
}

/** Opens [url] in the browser (the user tapped a link); nothing happens when no browser is installed. */
internal fun openLink(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** What a paired Orbit Server unlocks, for the agent step. */
internal object AgentUnlocks {
    val rows = listOf(
        Triple(OrbitSymbol.Ask, "Ask about your health", "\"How did I sleep this week?\" Answers from your own data, with what they're based on."),
        Triple(OrbitSymbol.Camera, "Food-photo calorie estimates", "Snap your plate; your server's vision model drafts the foods and grams."),
        Triple(OrbitSymbol.Doc, "Weekly summaries and insights", "Patterns across sleep, heart, weight and food, in plain words."),
        Triple(OrbitSymbol.Shield, "A backup on your own server", "Your readings, weigh-ins and food log, kept on a machine you control."),
        Triple(OrbitSymbol.Agent, "Your other agents (MCP)", "Claude, Cursor or your scripts can read what you allow, each with its own token."),
    )
}

/** The agent step's three ways forward. */
enum class AgentChoice { SET_UP, PAIR, LATER }

/** One-word scope names, as Me › Orbit agent & sync shows them. */
internal fun scopeLabel(scope: Scope): String = when (scope) {
    Scope.HEART -> "Heart"
    Scope.SLEEP -> "Sleep"
    Scope.ACTIVITY -> "Activity"
    Scope.STRESS -> "Stress"
    Scope.SPO2 -> "SpO₂"
    Scope.PROFILE -> "Ring & profile"
    Scope.BODY -> "Body"
    Scope.NUTRITION -> "Food"
    Scope.COACH -> "Goals & streaks"
    Scope.BREATHING -> "Night breathing"
    Scope.TRAINING -> "Training"
    Scope.COACH_MEMORY -> "Coach memory"
    Scope.INSIGHTS -> "Coach record"
}

/**
 * Step 5, "Meet your Orbit **agent**": what the agent is (your own private AI on your own Orbit Server, reading only
 * what you allow), what a server unlocks, then Set up my server now / I already have one / Later. Paired already: the
 * server, what it receives, and the newer groups to switch on (off until the user does).
 */
@Composable
fun AgentStepScreen(
    state: AgentSyncUiState,
    onSetUp: () -> Unit,
    onPair: () -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    toggleScope: (Scope, Boolean) -> Unit,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.AGENT.number,
) {
    val server = state.server
    var choice by rememberSaveable { mutableStateOf(AgentChoice.LATER) }
    StepFrame(
        step = step, eyebrow = "Optional · your own AI", title = "Meet your Orbit ", italic = "agent",
        lead = if (server != null) "Your agent lives on your Orbit Server. Here's what it receives." else
            "A private AI of your own. It runs on your own Orbit Server and reads only what you allow.",
        onBack = onBack, onLater = onLater,
        bottom = {
            if (server != null || !state.loaded) {
                WarmButton("Continue", onNext, Modifier.fillMaxWidth(), enabled = state.loaded)
            } else {
                WarmButton(
                    when (choice) {
                        AgentChoice.SET_UP -> "Show me how"
                        AgentChoice.PAIR -> "Pair my server"
                        AgentChoice.LATER -> "Not now"
                    },
                    when (choice) {
                        AgentChoice.SET_UP -> onSetUp
                        AgentChoice.PAIR -> onPair
                        AgentChoice.LATER -> onNext
                    },
                    Modifier.fillMaxWidth(),
                )
                Footer(if (choice == AgentChoice.LATER) "Everything else works without it. Find it later in Me › Orbit agent & sync." else "Nothing is shared until you pair and choose what to send.")
            }
        },
    ) {
        if (!state.loaded) return@StepFrame
        if (server != null) {
            PairedServerCard(server, state, Modifier.livingEnter(140))
            ScopeStepContent(state, server, toggleScope)
            return@StepFrame
        }
        AgentSkyCard(Modifier.padding(top = 12.dp).livingEnter(140))
        ListGroupLabel("What you unlock with your server", Modifier.livingEnter(180), gutter = 0.dp)
        ListCard(Modifier.livingEnter(180)) {
            AgentUnlocks.rows.forEachIndexed { i, (sym, t, d) ->
                ListRow(t, first = i == 0, caption = d, leading = { Symbol(sym, size = 20.dp, strokeWidth = 1.7f, tint = OrbitPalette.Violet) })
            }
        }
        ListGroupLabel("Do you have one?", Modifier.livingEnter(240), gutter = 0.dp)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.livingEnter(240)) {
            FeelingCard(
                "Set up my server now", "Five short steps, on your Mac, a home server or a small VPS.", OrbitPalette.Violet,
                choice == AgentChoice.SET_UP, { choice = AgentChoice.SET_UP }, symbol = OrbitSymbol.Agent, role = Role.RadioButton,
            )
            FeelingCard(
                "I already have one: pair", "Scan the code from its dashboard.", OrbitPalette.SleepB,
                choice == AgentChoice.PAIR, { choice = AgentChoice.PAIR }, symbol = OrbitSymbol.Camera, role = Role.RadioButton,
            )
            FeelingCard(
                "Later", "Orbit Health works fully on this phone without it.", OrbitPalette.ReadinessA,
                choice == AgentChoice.LATER, { choice = AgentChoice.LATER }, symbol = OrbitSymbol.Lotus, role = Role.RadioButton,
            )
        }
    }
}

/** The promise on a night sky: your agent, on a machine you control. */
@Composable
private fun AgentSkyCard(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().heightIn(min = 132.dp).clip(RoundedCornerShape(24.dp))) {
        Sky(SkyKind.NIGHT, Modifier.matchParentSize(), stars = 18, starSeed = 61)
        Column(Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
            Text(
                buildAnnotatedString { append("Your agent, on a machine "); withStyle(OrbitAccent) { append("you") }; append(" control.") },
                style = OrbitTypography.H2,
            )
            Text(
                "Orbit Server runs at home or on a server you rent. The phone sends it only the kinds of data you switch on, and you can see every read in its access log.",
                style = OrbitTypography.Meta.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** "Connected to <host>": the paired server at a glance. */
@Composable
private fun PairedServerCard(server: ServerInfo, state: AgentSyncUiState, modifier: Modifier = Modifier) {
    AlreadySetCard(
        "Connected to ${hostOf(server.url)}",
        listOf(
            "Server" to server.name,
            "Receives" to Scope.entries.filter { it in server.scopes }.joinToString(", ") { scopeLabel(it) }.ifEmpty { "Nothing yet" },
            "Last sync" to state.lastSync,
        ),
        modifier,
    )
}

/**
 * The scope step once paired: the newer groups (all of them, each in its current state, off by default) and what the
 * server receives (switchable), each with a one-line reason, and the vision-model note for food photos.
 */
@Composable
private fun ScopeStepContent(state: AgentSyncUiState, server: ServerInfo, toggleScope: (Scope, Boolean) -> Unit) {
    val context = LocalContext.current
    // Every newer group, always, with its current state: one switched on stays listed (after Back, a fold or a
    // rotation too) and can be switched off again.
    ListGroupLabel("Newer groups · off until you switch them on", gutter = 0.dp)
    ScopeCard(SetupScopes.optInRows(server), state.scopes, toggleScope)
    ListGroupLabel("Shared with your server", gutter = 0.dp)
    ScopeCard(Scope.entries.filter { !it.optIn }, state.scopes, toggleScope)
    state.notice?.let { Text(it, style = OrbitTypography.Meta.copy(color = OrbitPalette.Attention), modifier = Modifier.padding(top = 10.dp)) }
    VisionNote(onOpen = { openLink(context, server.url) }, Modifier.padding(top = 14.dp))
}

@Composable
private fun ScopeCard(scopes: List<Scope>, on: Set<Scope>, toggleScope: (Scope, Boolean) -> Unit) {
    ListCard {
        scopes.forEachIndexed { i, sc ->
            val checked = sc in on
            ListRow(
                scopeLabel(sc), first = i == 0, caption = SetupScopes.reason(sc),
                onClick = { toggleScope(sc, !checked) },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (sc == Scope.STRESS || sc == Scope.BODY) EstimateBadge()
                        OrbitToggle(checked, onCheckedChange = { toggleScope(sc, it) })
                    }
                },
            )
        }
    }
}

/** Food photos need a vision model on the server: say so, with the way there. */
@Composable
private fun VisionNote(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    TintedCard(OrbitPalette.SleepB, modifier.fillMaxWidth(), amount = 0.10f, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Symbol(OrbitSymbol.Camera, size = 20.dp, strokeWidth = 1.7f, tint = OrbitPalette.Violet)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Food photos need a vision model", style = OrbitTypography.BodyStrong)
                Text(
                    "Choose one in your server's dashboard, under Agent. Text questions work with any model.",
                    style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        GhostButton("Open the dashboard", onOpen, Modifier.padding(top = 12.dp).fillMaxWidth(), contentPadding = 12.dp)
    }
}

/** One page of the server guide: a title, plain steps (with optional commands) and the docs section it condenses. */
internal data class GuidePage(val eyebrow: String, val title: String, val accent: String, val steps: List<String>, val command: String?, val anchor: String, val more: String)

internal object ServerGuide {
    val pages = listOf(
        GuidePage(
            "Where it lives", "Pick a ", "home",
            listOf(
                "A Mac or home server you already leave on: private, and nothing to rent.",
                "Or a small VPS with your own domain: reachable from anywhere, with a real certificate.",
                "Only your own devices should reach it? Use Tailscale, and it never touches the public internet.",
            ),
            null, "", "Read the full guide",
        ),
        GuidePage(
            "Step 1 of 4", "Install Orbit ", "Server",
            listOf(
                "On that machine, get the Orbit Health code from GitHub.",
                "Build the server once. On a VPS, the Compose bundle in deploy/ runs it with Docker.",
            ),
            "./gradlew :server:installDist", ServerDocs.INSTALL, "Install, in the guide",
        ),
        GuidePage(
            "Step 2 of 4", "Make it ", "reachable",
            listOf(
                "VPS: point an A record at it, open ports 80 and 443, then start it. Caddy fetches the certificate by itself.",
                "Tailscale: turn on MagicDNS and HTTPS certificates, then start it with the Tailscale override.",
            ),
            "cd deploy && docker compose up -d --build", ServerDocs.VPS, "VPS with Caddy, in the guide",
        ),
        GuidePage(
            "Step 3 of 4", "Set the admin ", "password",
            listOf(
                "There's no default password. On its first start the server prints a one-time setup code.",
                "Open your server's address in a browser, enter the code and choose a password of at least 10 characters.",
            ),
            "docker compose logs --tail 30 orbit", ServerDocs.PASSWORD, "Admin password, in the guide",
        ),
        GuidePage(
            "Step 4 of 4", "Pair this ", "phone",
            listOf(
                "In the dashboard, open Pair a phone. A QR code appears.",
                "Tap Scan the code below and point the camera at it. Codes work once, for 10 minutes.",
                "Then choose a model under Agent (a vision model if you want food photos).",
            ),
            null, ServerDocs.PAIR, "Pairing, in the guide",
        ),
    )
}

/**
 * "Set up my server now": docs/server.md condensed into five short pages with a progress bar. Back steps through the
 * pages before leaving; the last page's button goes on to pairing.
 */
@Composable
fun ServerGuideScreen(onScan: () -> Unit, onBack: () -> Unit, onLater: (() -> Unit)? = null, step: Int = SetupStep.AGENT.number) {
    val context = LocalContext.current
    var page by rememberSaveable { mutableIntStateOf(0) }
    val pages = ServerGuide.pages
    val p = pages[page]
    val back: () -> Unit = { if (page > 0) page -= 1 else onBack() }
    BackHandler(onBack = back)
    StepFrame(
        step = step, eyebrow = "Your server · ${p.eyebrow}", title = p.title, italic = p.accent,
        lead = "Plain steps; the full guide has every detail.",
        onBack = back, onLater = onLater,
        bottom = {
            GuideProgress(page, pages.size, Modifier.padding(bottom = 14.dp))
            WarmButton(if (page < pages.lastIndex) "Next" else "Scan the code", { if (page < pages.lastIndex) page++ else onScan() }, Modifier.fillMaxWidth())
        },
    ) {
        AnimatedContent(page, transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(160)) }, label = "guide") { i ->
            val g = pages[i]
            Column(Modifier.padding(top = 12.dp)) {
                g.steps.forEachIndexed { n, line ->
                    Row(Modifier.padding(top = if (n == 0) 0.dp else 14.dp), verticalAlignment = Alignment.Top) {
                        Box(
                            Modifier.padding(top = 1.dp).width(26.dp).height(26.dp).clip(RoundedCornerShape(13.dp))
                                .background(Brush.linearGradient(listOf(OrbitPalette.Violet.copy(alpha = 0.35f), OrbitPalette.Pink.copy(alpha = 0.18f)))),
                            contentAlignment = Alignment.Center,
                        ) { Text("${n + 1}", style = OrbitTypography.Label.copy(color = OrbitPalette.Ink)) }
                        Spacer(Modifier.width(12.dp))
                        Text(line, style = OrbitTypography.Body.copy(color = OrbitPalette.InkSky2), modifier = Modifier.weight(1f))
                    }
                }
                g.command?.let { cmd ->
                    Text(
                        cmd,
                        style = OrbitTypography.Meta.copy(fontFamily = FontFamily.Monospace, color = OrbitPalette.Ink),
                        modifier = Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(OrbitPalette.Ink.copy(alpha = 0.06f)).border(1.dp, OrbitPalette.Hairline, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
                Text(
                    "${g.more} ›",
                    style = OrbitTypography.BodyStrong.copy(color = OrbitPalette.Violet),
                    modifier = Modifier.padding(top = 18.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { openLink(context, ServerDocs.url(g.anchor)) }
                        .heightIn(min = 48.dp).padding(vertical = 14.dp),
                )
            }
        }
    }
}

/** A thin bar split into [count] segments, the first [index] + 1 lit violet → pink. */
@Composable
internal fun GuideProgress(index: Int, count: Int, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics { contentDescription = "Page ${index + 1} of $count" }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            val lit by animateFloatAsState(if (i <= index) 1f else 0f, tween(300), label = "seg")
            Box(
                Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))
                    .background(OrbitPalette.Ink.copy(alpha = 0.12f)),
            ) {
                Box(
                    Modifier.fillMaxWidth(lit).height(4.dp)
                        .background(Brush.horizontalGradient(listOf(OrbitPalette.Violet, OrbitPalette.Pink))),
                )
            }
        }
    }
}

/**
 * Pairing inside setup: before pairing, the groups pairing would share (switchable) and Scan pairing code (the same QR
 * or, in debug builds, pasted-link flow as Me › Orbit agent & sync); once paired, the scope step, then Continue.
 */
@Composable
fun AgentPairScreen(
    vm: AgentSyncViewModel,
    allowPastedLink: Boolean,
    onDone: () -> Unit,
    onBack: () -> Unit,
    onLater: (() -> Unit)? = null,
    step: Int = SetupStep.AGENT.number,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val scan = rememberQrScanner(onResult = vm::onScanned, onCameraDenied = { vm.showNotice(AgentSyncCopy.CAMERA_DENIED) })
    val server = state.server
    StepFrame(
        step = step, eyebrow = "Your server", title = if (server == null) "Pair your " else "Choose what to ", italic = if (server == null) "server" else "share",
        lead = if (server == null) "In your server's dashboard open Pair a phone, then scan the code it shows."
        else "Each kind of data is a switch. Your server and its agents only ever see what's on.",
        onBack = onBack, onLater = onLater,
        bottom = {
            if (server == null) {
                WarmButton(
                    "Scan pairing code", scan, Modifier.fillMaxWidth(), enabled = state.loaded && state.canPair,
                    busy = state.busy == AgentBusy.PAIRING, busyText = "Pairing…",
                )
                Footer("The camera is used only to read the code.")
            } else {
                WarmButton("Continue", onDone, Modifier.fillMaxWidth())
            }
        },
    ) {
        if (!state.loaded) return@StepFrame
        if (server != null) {
            PairedServerCard(server, state, Modifier.livingEnter(120))
            ScopeStepContent(state, server, vm::toggleScope)
            return@StepFrame
        }
        state.notice?.let {
            TintedCard(OrbitPalette.Attention, Modifier.padding(top = 12.dp).fillMaxWidth(), amount = 0.10f) {
                Text(it, style = OrbitTypography.Body)
            }
        }
        ListGroupLabel("Pairing will share", gutter = 0.dp)
        ScopeCard(Scope.entries.filter { !it.optIn }, state.scopes, vm::toggleScope)
        Text(
            "Weigh-ins, food, goals and night breathing come next, off until you switch them on. " + AgentSyncCopy.ZONE_NOTE,
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp),
        )
        if (allowPastedLink) {
            var link by remember { mutableStateOf("") }
            ListGroupLabel("Debug · paste a pairing link", gutter = 0.dp)
            TintedCard(OrbitPalette.Ink, Modifier.fillMaxWidth(), amount = TintedCardDefaults.NeutralAmount, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                BasicTextField(
                    value = link, onValueChange = { link = it.take(2_000) }, singleLine = true,
                    textStyle = OrbitTypography.Meta.copy(color = OrbitPalette.Ink), cursorBrush = SolidColor(OrbitPalette.Violet),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Pairing link" },
                    decorationBox = { field ->
                        if (link.isEmpty()) Text("orbit://pair?…", style = OrbitTypography.Meta)
                        field()
                    },
                )
            }
            GhostButton("Pair with link", { vm.pair(link) }, Modifier.fillMaxWidth().padding(top = 10.dp), enabled = link.isNotBlank() && state.canPair)
        }
    }
}
