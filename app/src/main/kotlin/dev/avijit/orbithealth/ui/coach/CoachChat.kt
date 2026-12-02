package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxWidth as fullWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.platform.MemoryFact
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.StoredProposal
import dev.avijit.orbithealth.ui.ask.AskConnection
import dev.avijit.orbithealth.ui.ask.AskMessage
import dev.avijit.orbithealth.ui.ask.AskUiState
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.PillButton
import dev.avijit.orbithealth.ui.design.SquareButton
import dev.avijit.orbithealth.ui.design.StatusChip
import dev.avijit.orbithealth.ui.orb.Orb
import dev.avijit.orbithealth.ui.orb.OrbState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

/** Proposals and memory beside the chat (ProposalStore, MemoryStore). */
data class CoachSideState(
    val pending: List<StoredProposal> = emptyList(),
    /** Applied ones (Undo) and the last few answered. */
    val recent: List<StoredProposal> = emptyList(),
    val remembered: List<MemoryFact> = emptyList(),
    val problem: String? = null,
    /** Applied ids Undo would take now; others show no Undo. */
    val undoable: Set<String> = emptySet(),
    /** Saved places, so a kit card names the place it changes. */
    val places: List<dev.avijit.orbithealth.coach.engine.Place> = emptyList(),
)

/**
 * The last applied changes, for the chat's chips. None show during protection, because their text can name blocked
 * exercises. They stay saved and show again afterwards.
 */
fun visibleChanges(recent: List<StoredProposal>, care: Boolean): List<StoredProposal> =
    if (care) emptyList() else recent.filter { it.status == ProposalStatus.APPLIED }.take(5)

/** Plain words for a store failure (the store's own reasons are developer-facing). */
fun friendlyProblem(action: String, e: Throwable?): String = when {
    e?.message?.contains("changed since") == true -> "A later change came after this one, so it can't be undone on its own."
    e?.message?.contains("Already answered") == true -> "That suggestion was already answered."
    action == "undo" -> "That change can't be undone now."
    action == "accept" -> "That change couldn't be made. Your plan is as it was."
    else -> "That didn't work. Try again in a moment."
}

class CoachChatViewModel(private val deps: CoachUiDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val problem = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val state: StateFlow<CoachSideState> = combine(
        deps.platform.proposals.pending,
        combine(deps.platform.proposals.recent, deps.platform.training.care.gate.state) { r, c -> visibleChanges(r, c.careMode) },
        deps.platform.memory.facts, problem, deps.platform.proposals.undoable,
    ) { p, r, f, e, u ->
        CoachSideState(p, r, f.filter { it.source == "chat" || it.source == "brain" }.take(3), e, u)
    }.let { side -> combine(side, deps.places?.places ?: kotlinx.coroutines.flow.flowOf(emptyList())) { s, pl -> s.copy(places = pl) } }.stateIn(this.scope, SharingStarted.Eagerly, CoachSideState())

    private var clearJob: kotlinx.coroutines.Job? = null

    /** Shows [msg] for a few seconds, then clears it. */
    private fun show(msg: String) {
        problem.value = msg
        clearJob?.cancel()
        clearJob = scope.launch { kotlinx.coroutines.delay(PROBLEM_MS); problem.value = null }
    }

    fun accept(id: String) = scope.launch { deps.platform.proposals.accept(id).onFailure { show(friendlyProblem("accept", it)) } }
    fun decline(id: String) = scope.launch { deps.platform.proposals.decline(id).onFailure { show(friendlyProblem("decline", it)) } }
    fun undo(id: String) = scope.launch { deps.platform.proposals.undo(id).onFailure { show(friendlyProblem("undo", it)) } }
    fun dismissProblem() { problem.value = null }

    companion object {
        const val PROBLEM_MS = 5_000L
    }
}

/** What the composer's mic shows (voice is optional: no recogniser, no mic). */
data class MicUi(
    val available: Boolean,
    val denied: Boolean = false,
    val listening: Boolean = false,
    val partial: String = "",
    val error: String? = null,
)

val CoachSuggestions = listOf("How am I doing this week?", "Plan my meals", "Swap today's session")

/**
 * Coach chat (Coach.dc.html): the agent on the user's server, with proposal chips (Accept / Decline, Undo once
 * applied), "Remembered" chips linking to Memory, suggestions, and a composer with the mic.
 */
@Composable
fun CoachChatContent(
    ask: AskUiState,
    side: CoachSideState,
    mic: MicUi,
    orb: OrbState,
    voiceName: String?,
    onSend: (String) -> Unit,
    onMic: () -> Unit,
    onAccept: (String) -> Unit,
    onDecline: (String) -> Unit,
    onUndo: (String) -> Unit,
    onMemory: () -> Unit,
    onVoicePicker: (() -> Unit)?,
    onSetUpServer: () -> Unit,
    modifier: Modifier = Modifier,
    onRetry: (AskMessage.Problem) -> Unit = {},
    onNewConversation: () -> Unit = {},
    /** Room for the tab bar under the composer (dropped while the keyboard is up). */
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
    /** A line to start the composer with ("Tell your coach" from Not feeling right?); [onDraftUsed] once it is in. */
    draft: String? = null,
    onDraftUsed: () -> Unit = {},
    /** 0.9 proactive coach: the coach's moments, in the same thread. */
    moments: List<dev.avijit.orbithealth.coach.moments.CoachMoment> = emptyList(),
    today: java.time.LocalDate = java.time.LocalDate.now(),
    nowMs: Long = System.currentTimeMillis(),
    onReply: (momentId: String, replyId: String) -> Unit = { _, _ -> },
    onSnooze: (String) -> Unit = {},
    onLess: (String) -> Unit = {},
    /** Scroll to this moment once (a tapped notification); [onFocused] when done. */
    focus: String? = null,
    onFocused: () -> Unit = {},
    /** Typing works without a server while a get-to-know question is open (the answer is kept on this phone). */
    localReply: Boolean = false,
    /** The moment typed text replies to ([replyTarget]): its question shows above the composer, with a cancel. */
    replyingTo: String? = null,
    onCancelReply: () -> Unit = {},
) {
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(draft) { if (draft != null) { text = draft; onDraftUsed() } }
    val paired = ask.connection == AskConnection.PAIRED
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(mic.denied) { if (mic.denied) runCatching { focusRequester.requestFocus() } }
    val list = rememberLazyListState()
    val timeline = remember(ask.messages, moments, nowMs) { chatTimeline(ask.messages, moments, nowMs) }
    val header = (if (ask.connection == AskConnection.NOT_PAIRED) 1 else 0) + (if (timeline.isEmpty() && ask.connection == AskConnection.PAIRED) 1 else 0)
    val count = timeline.size + side.pending.size + side.recent.size + side.remembered.size +
        moments.count { it.answered } // a collapse grows the row
    LaunchedEffect(count) { if (count > 0 && focus == null) list.animateScrollToItem(count + 1) }
    LaunchedEffect(focus, timeline.size) {
        val at = focus?.let { f -> timeline.indexOfFirst { it is ChatRow.Moment && it.moment.id == f } } ?: return@LaunchedEffect
        if (at >= 0) { list.scrollToItem(header + at); onFocused() }
    }
    val canSend = paired || localReply
    CoachGround(modifier) {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Orb(orb, size = 40.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Orbit", style = CoachType.H2, modifier = Modifier.semantics { heading() })
                    Text(
                        when (ask.connection) {
                            AskConnection.PAIRED -> "Your coach · on your server"
                            AskConnection.NOT_PAIRED -> "Your coach · on this phone"
                            AskConnection.LOADING -> "Your coach"
                        },
                        style = CoachType.Tiny.copy(color = if (ask.connection == AskConnection.PAIRED) CoachColors.Mint else CoachColors.Muted),
                    )
                }
                if (onVoicePicker != null) {
                    Row(
                        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(18.dp)).background(CoachColors.Bubble)
                            .border(1.dp, CoachColors.BorderStrong, RoundedCornerShape(18.dp)).clickable(onClick = onVoicePicker).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Symbol(OrbitSymbol.Breath, size = 14.dp, strokeWidth = 1.8f, tint = CoachColors.Lilac)
                        Text("Voice: ${voiceName ?: "default"}", style = CoachType.Tiny.copy(color = CoachColors.Ink2))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(CoachColors.Violet.copy(alpha = 0.08f)))
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = list,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (ask.connection == AskConnection.NOT_PAIRED) item("offline") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoachBubble("Your plan, workouts and voice commands all work on this phone. To chat with me about your data, connect your own Orbit Server.")
                        PillButton("Connect your server", onSetUpServer, filled = true)
                    }
                }
                if (timeline.isEmpty() && ask.connection == AskConnection.PAIRED) item("hello") {
                    CoachBubble("Ask me anything about your training, food or sleep. I'll suggest changes, and you decide.")
                }
                items(timeline, key = { it.key }) { row ->
                    if (row is ChatRow.Moment) {
                        val mo = row.moment
                        MomentBubble(mo, today, onReply = { onReply(mo.id, it) }, onSnooze = { onSnooze(mo.id) }, onLess = { onLess(mo.id) })
                        return@items
                    }
                    when (val m = (row as ChatRow.Turn).message) {
                        is AskMessage.User -> UserBubble(m.text)
                        is AskMessage.Agent -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            CoachBubble(m.text + (m.provenance?.let { "\n\n$it" } ?: ""))
                            dev.avijit.orbithealth.ui.design.SuggestionNote(Modifier.padding(start = 6.dp))
                        }
                        is AskMessage.Problem -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CoachBubble(m.problem.message)
                            when {
                                m.problem.needsSetup -> PillButton("Set up your server", onSetUpServer, filled = true)
                                m.problem.needsNewConversation -> PillButton("New conversation", onNewConversation, filled = true)
                                else -> PillButton("Retry", { onRetry(m) }, filled = true)
                            }
                        }
                    }
                }
                if (ask.sending) item("thinking") { Text("Orbit is thinking…", style = CoachType.Small) }
                items(side.pending, key = { "p${it.id}" }) { p ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val kit = p.proposal as? dev.avijit.orbithealth.coach.engine.UpdateKit
                        if (kit != null) {
                            // A kit change is a one-tap question: "Add Treadmill to Home?" Yes / Not now.
                            val q = KitCopy.question(kit, side.places)
                            StatusChip(q, mint = false, modifier = Modifier.semantics { contentDescription = "Suggestion: $q" }) {
                                ChipAction("Yes", { onAccept(p.id) }, color = CoachColors.Mint, underline = false)
                                ChipAction("Not now", { onDecline(p.id) }, color = CoachColors.Muted, underline = false)
                            }
                        } else StatusChip(p.proposal.summary, mint = false, modifier = Modifier.semantics { contentDescription = "Suggestion: ${p.proposal.summary}" }) {
                            ChipAction("Accept", { onAccept(p.id) }, color = CoachColors.Mint, underline = false)
                            ChipAction("Decline", { onDecline(p.id) }, color = CoachColors.Muted, underline = false)
                        }
                        dev.avijit.orbithealth.ui.design.SuggestionNote(Modifier.padding(start = 6.dp))
                    }
                }
                items(side.recent, key = { "a${it.id}" }) { p ->
                    // A remembered fact shows the text as stored (cleaned), not the proposal's wording.
                    val label = (p.proposal as? dev.avijit.orbithealth.coach.engine.RememberFact)?.let { f -> "Remembered: ${dev.avijit.orbithealth.coach.engine.cleanText(f.text) ?: f.text}" }
                        ?: (p.proposal as? dev.avijit.orbithealth.coach.engine.UpdateKit)?.let { KitCopy.done(it) } ?: p.proposal.summary
                    StatusChip(label, mint = true) { if (p.id in side.undoable) ChipAction("Undo", { onUndo(p.id) }) }
                }
                items(side.remembered, key = { "f${it.uid}" }) { f ->
                    StatusChip("Remembered: ${f.text}", mint = false) { ChipAction("See", onMemory, color = CoachColors.Violet, underline = false) }
                }
                side.problem?.let { item("problem") { Text(it, style = CoachType.Small.copy(color = CoachColors.PinkText)) } }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Unpaired: a suggestion fills the composer (kept for later) instead of sending into nothing.
                CoachSuggestions.forEach { s -> PillButton(s, { if (paired) onSend(s) else text = s }, height = 38.dp, filled = true) }
            }
            if (mic.denied) {
                Text(MIC_DENIED_COPY, style = CoachType.Small.copy(color = CoachColors.PinkText), modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp))
            } else if (mic.error != null && !mic.listening) {
                Text(mic.error, style = CoachType.Small, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp))
            }
            if (!paired && ask.connection != AskConnection.LOADING) {
                Row(Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Chat needs your Orbit Server. What you type is kept.", style = CoachType.Small, modifier = Modifier.weight(1f))
                    ChipAction("Set up your server", onSetUpServer, color = CoachColors.Violet, underline = false)
                }
            }
            if (replyingTo != null) ReplyingTo(replyingTo, onCancelReply, Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp))
            CoachComposer(
                value = if (mic.listening && mic.partial.isNotEmpty()) mic.partial else text,
                onValue = { text = it },
                onSend = { if (canSend) { onSend(text); text = "" } },
                mic = mic, onMic = onMic, focus = focusRequester, sendEnabled = canSend,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp + if (imeUp()) 0.dp else bottomInset),
            )
        }
    }
}

@Composable
fun CoachComposer(
    value: String,
    onValue: (String) -> Unit,
    onSend: () -> Unit,
    mic: MicUi,
    onMic: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier = Modifier,
    /** False while no server is paired: the text stays, Send is hidden. */
    sendEnabled: Boolean = true,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        val shape = RoundedCornerShape(18.dp)
        Row(
            Modifier.weight(1f).heightIn(min = 52.dp).clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Violet.copy(alpha = 0.16f), shape).padding(start = 16.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(if (mic.listening) "Listening…" else "Message Orbit", style = CoachType.Body.copy(color = CoachColors.Faint))
                BasicTextField(
                    value, onValue, textStyle = CoachType.Body, cursorBrush = SolidColor(CoachColors.Violet),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { if (value.isNotBlank() && sendEnabled) onSend() }),
                    modifier = Modifier.fullWidth().focusRequester(focus).semantics { contentDescription = "Message Orbit" },
                )
            }
            if (value.isNotBlank() && !mic.listening && sendEnabled) {
                Box(Modifier.size(44.dp).clickable(onClick = onSend).semantics { contentDescription = "Send" }, contentAlignment = Alignment.Center) {
                    Symbol(OrbitSymbol.Send, size = 20.dp, strokeWidth = 1.8f, tint = CoachColors.Violet)
                }
            }
        }
        if (mic.available) {
            SquareButton(
                if (mic.listening) OrbitSymbol.Close else OrbitSymbol.Mic,
                if (mic.listening) "Stop listening" else if (mic.denied) "Microphone off, type instead" else "Talk to Orbit",
                onMic, size = 60.dp, circle = true, gradient = !mic.denied,
            )
        }
    }
}

@Composable
fun CoachBubble(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth()) {
        Text(
            text, style = CoachType.Body.copy(lineHeight = 22.sp),
            modifier = Modifier.widthIn(max = 330.dp).clip(RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp)).background(CoachColors.Bubble).padding(horizontal = 15.dp, vertical = 13.dp),
        )
    }
}

@Composable
fun UserBubble(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Text(
            text, style = CoachType.Body.copy(lineHeight = 21.sp),
            modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)).background(CoachColors.UserBubble).padding(horizontal = 15.dp, vertical = 12.dp),
        )
    }
}

/** The installed voices (VoicePicker): tap to hear and choose. */
@Composable
fun VoicePickerContent(voices: List<VoiceOption>, selected: String?, onPick: (String) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Your coach's voice", style = CoachType.H2)
        if (voices.isEmpty()) Text("$NO_OFFLINE_VOICE, so replies aren't read aloud. You can add one in Android settings › Text-to-speech.", style = CoachType.Small)
        voices.forEach { v ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (v.id == selected) CoachColors.Selected else CoachColors.Card).clickable { onPick(v.id) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(v.label, style = CoachType.BodyStrong)
                    Text(v.detail, style = CoachType.Tiny)
                }
                if (v.id == selected) Symbol(OrbitSymbol.Check, size = 18.dp, strokeWidth = 2f, tint = CoachColors.Mint)
            }
        }
        Spacer(Modifier.height(4.dp))
        GradientButton("Done", onClose, Modifier.fillMaxWidth())
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun imeUp(): Boolean = androidx.compose.foundation.layout.WindowInsets.isImeVisible

/** How a kit change reads in the chat, from its ids (never the model's wording): "Add Treadmill to Home?". */
object KitCopy {
    private fun names(ids: List<String>, catalog: dev.avijit.orbithealth.content.EquipmentCatalog) = ids.map(catalog::nameOf).let { n ->
        when (n.size) {
            0 -> ""
            1 -> n[0]
            else -> n.dropLast(1).joinToString(", ") + " and " + n.last()
        }
    }

    private fun place(k: dev.avijit.orbithealth.coach.engine.PlaceKind) = PlaceCopy.kindName(k).let { if (k == dev.avijit.orbithealth.coach.engine.PlaceKind.GYM) "the gym" else it }

    /**
     * The question, naming the place apply will change ([dev.avijit.orbithealth.coach.engine.kitTarget]): "Add
     * Treadmill to Home?", or "Create a new Home place with Treadmill?" when there is no place of that kind yet.
     */
    fun question(
        p: dev.avijit.orbithealth.coach.engine.UpdateKit, places: List<dev.avijit.orbithealth.coach.engine.Place>,
        catalog: dev.avijit.orbithealth.content.EquipmentCatalog = dev.avijit.orbithealth.content.EquipmentCatalog.BUILT_IN,
    ): String {
        val add = names(p.add, catalog)
        val remove = names(p.remove, catalog)
        val target = dev.avijit.orbithealth.coach.engine.kitTarget(places, p)
            ?: return "Create a new ${PlaceCopy.kindName(p.placeKind)} place with ${add.ifEmpty { "no kit" }}?"
        val where = target.name
        return when {
            p.remove.isEmpty() -> "Add $add to $where?"
            p.add.isEmpty() -> "Remove $remove from $where?"
            else -> "Add $add and remove $remove at $where?"
        }
    }

    fun done(p: dev.avijit.orbithealth.coach.engine.UpdateKit, catalog: dev.avijit.orbithealth.content.EquipmentCatalog = dev.avijit.orbithealth.content.EquipmentCatalog.BUILT_IN): String {
        val parts = listOfNotNull(
            names(p.add, catalog).takeIf { it.isNotEmpty() }?.let { "added $it" },
            names(p.remove, catalog).takeIf { it.isNotEmpty() }?.let { "removed $it" },
        )
        return "Kit at ${place(p.placeKind)}: " + parts.joinToString(", ")
    }
}
