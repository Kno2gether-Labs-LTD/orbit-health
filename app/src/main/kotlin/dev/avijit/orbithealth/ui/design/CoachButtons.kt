package dev.avijit.orbithealth.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The coach primary with the older WarmButton's contract (busy text, a leading icon), so screens moved to the coach
 * look keep their behaviour: the gradient, radius 18, the dark label, at least 56 dp tall (grows with large fonts).
 */
@Composable
fun CoachPrimary(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    busyText: String? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(18.dp)
    val on = enabled && !busy
    Row(
        modifier.heightIn(min = 56.dp).clip(shape)
            .background(if (enabled) CoachColors.Primary else Brush.horizontalGradient(listOf(CoachColors.Track, CoachColors.Track)))
            .alpha(if (busy) 0.85f else 1f)
            .clickable(enabled = on, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = CoachColors.Ground, strokeWidth = 1.8.dp) else leading?.invoke(this)
        Text(
            if (busy) busyText ?: text else text, textAlign = TextAlign.Center, maxLines = 2,
            style = CoachType.Button.copy(color = if (enabled) CoachColors.Ground else CoachColors.Muted),
        )
    }
}

/** The coach secondary with GhostButton's contract: the card fill and a violet hairline, at least 48 dp tall. */
@Composable
fun CoachSecondary(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: Dp = 20.dp,
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier.heightIn(min = 48.dp).clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Border, shape)
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = contentPadding, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke(this)
        Text(text, style = CoachType.BodyStrong.copy(color = CoachColors.Ink), textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
fun CoachSecondaryPair(first: String, onFirst: () -> Unit, second: String, onSecond: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CoachSecondary(first, onFirst, Modifier.weight(1f), contentPadding = 12.dp)
        CoachSecondary(second, onSecond, Modifier.weight(1f), contentPadding = 12.dp)
    }
}

/**
 * The coach card with the older TintedCard's contract: the night card, its [hue] as a soft wash from the top and a
 * tinted hairline (the mockups' hero and notice cards), so a screen keeps each card's meaning while taking the look.
 */
@Composable
fun CoachTintCard(
    hue: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    amount: Float = 0.12f,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(24.dp),
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(18.dp),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    androidx.compose.foundation.layout.Column(
        modifier.clip(shape)
            .background(CoachColors.Card)
            .background(Brush.verticalGradient(listOf(hue.copy(alpha = (amount * 1.6f).coerceAtMost(0.35f)), androidx.compose.ui.graphics.Color.Transparent)))
            .border(1.dp, hue.copy(alpha = 0.28f), shape)
            .padding(contentPadding),
        content = content,
    )
}
