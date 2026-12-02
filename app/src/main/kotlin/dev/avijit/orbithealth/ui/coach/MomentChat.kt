package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.moments.CoachMoment
import dev.avijit.orbithealth.coach.moments.MomentLimits
import dev.avijit.orbithealth.ui.ask.AskMessage
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.PillButton
import dev.avijit.orbithealth.ui.design.SuggestionNote
import java.time.LocalDate

/** One row of the coach thread: a chat turn, or a coach moment. */
sealed interface ChatRow {
    val key: String
    data class Turn(val message: AskMessage) : ChatRow { override val key get() = "m${message.id}" }
    data class Moment(val moment: CoachMoment) : ChatRow { override val key get() = "c${moment.id}" }
}

private val AskMessage.at: Long get() = when (this) {
    is AskMessage.User -> at
    is AskMessage.Agent -> at
    is AskMessage.Problem -> at
}

/** Moments for the chat. Hidden ones stay saved, and answered ones always show. */
fun visibleMoments(moments: List<CoachMoment>, limits: MomentLimits): List<CoachMoment> =
    moments.filter { it.answered || !limits.hides(it.kind, it.facts) }

/**
 * The one ongoing thread: chat turns and coach moments in time order (turns from before 0.9 have no time and come
 * first; equal times keep the turns' order). A snoozed moment is hidden until its hour is up.
 */
fun chatTimeline(messages: List<AskMessage>, moments: List<CoachMoment>, nowMs: Long): List<ChatRow> {
    val rows = messages.map { ChatRow.Turn(it) to it.at } +
        moments.filter { (it.snoozedUntil ?: 0) <= nowMs }.map { ChatRow.Moment(it) to it.createdAt }
    return rows.sortedBy { it.second }.map { it.first }
}

/**
 * The moment typed text replies to: only the newest row of the thread, when it is a moment still open today and the
 * user hasn't cancelled "Replying to" for it. Anything said after it (a question, an answer) ends the reply.
 */
fun replyTarget(timeline: List<ChatRow>, today: LocalDate, cancelled: String?): CoachMoment? =
    (timeline.lastOrNull() as? ChatRow.Moment)?.moment?.takeIf { it.open(today) && it.id != cancelled }

/** "Replying to: <question> ×" above the composer. */
@Composable
fun ReplyingTo(text: String, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Replying to: $text", style = CoachType.Small.copy(color = CoachColors.Lilac), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Box(
            Modifier.size(44.dp).clickable(onClick = onCancel).semantics { contentDescription = "Stop replying to this message" },
            contentAlignment = Alignment.Center,
        ) { Text("×", style = CoachType.Body.copy(color = CoachColors.Muted)) }
    }
}

/**
 * A coach moment as a coach bubble: reply chips while it can be answered, "Snooze 1 h" and "Less of this" in its
 * overflow menu; once answered it collapses to the chosen reply (and what changed). The SuggestionNote stays.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MomentBubble(
    m: CoachMoment,
    today: LocalDate,
    onReply: (String) -> Unit,
    onSnooze: () -> Unit,
    onLess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.weight(1f)) { CoachBubble(m.text) }
            if (m.open(today)) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    Box(
                        Modifier.size(44.dp).clickable { menu = true }.semantics { contentDescription = "More for this message" },
                        contentAlignment = Alignment.Center,
                    ) { Text("•••", style = CoachType.Small.copy(color = CoachColors.Muted)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = CoachColors.Card) {
                        DropdownMenuItem(text = { Text("Snooze 1 h", style = CoachType.Body) }, onClick = { menu = false; onSnooze() })
                        DropdownMenuItem(text = { Text("Less of this", style = CoachType.Body) }, onClick = { menu = false; onLess() })
                    }
                }
            }
        }
        when {
            m.answeredReply != null -> {
                UserBubble(m.answeredReply.label)
                m.outcome?.let { Text(it, style = CoachType.Small.copy(color = CoachColors.Mint), modifier = Modifier.padding(start = 6.dp)) }
            }
            m.open(today) -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                m.replies.forEach { r -> PillButton(r.label, { onReply(r.id) }, height = 40.dp, filled = true) }
            }
        }
        SuggestionNote(Modifier.padding(start = 6.dp))
    }
}
