package dev.avijit.orbithealth.ui.home

import androidx.compose.animation.AnimatedContent
import dev.avijit.orbithealth.ui.theme.OrbitAccent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.ui.components.BrandMark
import dev.avijit.orbithealth.ui.components.GhostButton
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.components.rememberHaptics
import dev.avijit.orbithealth.ui.components.HapticEvent
import dev.avijit.orbithealth.ui.components.rememberMotionEnabled
import dev.avijit.orbithealth.ui.sky.Sky
import dev.avijit.orbithealth.ui.sky.SkyKind
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.format.TextStyle
import java.util.Locale

private val CardShape = RoundedCornerShape(28.dp)
private val nf: NumberFormat = NumberFormat.getIntegerInstance(Locale.UK)

/** The brand glass for the new home cards: a violet → pink wash over the base, with a warm hairline. */
private fun Modifier.brandGlass(shape: androidx.compose.ui.graphics.Shape = CardShape): Modifier =
    clip(shape)
        .background(Brush.linearGradient(listOf(OrbitPalette.VioletDeep.copy(alpha = 0.20f), OrbitPalette.Pink.copy(alpha = 0.08f), OrbitPalette.Base1.copy(alpha = 0.4f))))
        .border(1.dp, OrbitPalette.HairlineWarm, shape)

/** "How do you feel, *Sam*?" with the name in italic. */
private fun question(name: String?) = buildAnnotatedString {
    if (name.isNullOrBlank()) {
        append("How do you ")
        withStyle(OrbitAccent) { append("feel") }
        append(" today?")
    } else {
        append("How do you feel, ")
        withStyle(OrbitAccent) { append(name) }
        append("?")
    }
}

/**
 * The daily check-in (the itch): five glowing orbs from Drained to Bright, one tap. Once answered it settles into the
 * chosen feeling with a line that changes by day (a small variable reward) and a way to change it.
 */
@Composable
fun CheckInCard(name: String?, mood: Mood?, streak: Int, today: java.time.LocalDate, onMood: (Mood) -> Unit, modifier: Modifier = Modifier) {
    val haptics = rememberHaptics()
    var editing by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    Column(modifier.fillMaxWidth().brandGlass().padding(horizontal = 20.dp, vertical = 18.dp)) {
        AnimatedContent(mood == null || editing, transitionSpec = { fadeIn(tween(320)) togetherWith fadeOut(tween(180)) }, label = "checkin") { asking ->
            if (asking) {
                Column {
                    Text(question(name), style = OrbitTypography.H2, modifier = Modifier.semantics { heading() })
                    Text("One tap. It tunes today's plan.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp))
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Mood.entries.forEach { m ->
                            MoodChoice(m, selected = m == mood, onClick = {
                                haptics.perform(HapticEvent.TabChange)
                                editing = false
                                onMood(m)
                            }, modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else if (mood != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MoodOrb(mood, 44.dp, breathing = true)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            buildAnnotatedString {
                                append("Feeling ")
                                withStyle(OrbitAccent) { append(mood.label.lowercase()) }
                            },
                            style = OrbitTypography.H2,
                        )
                        Text(CheckInCopy.response(mood, today), style = OrbitTypography.Meta.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(top = 3.dp))
                        CheckInCopy.milestone(streak)?.let {
                            Text(it, style = OrbitTypography.Meta.copy(color = OrbitPalette.Good), modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                    Box(
                        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(percent = 50))
                            .clickable(role = Role.Button, onClickLabel = "Change how you feel") { editing = true }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("Change", style = OrbitTypography.Label.copy(color = OrbitPalette.Violet)) }
                }
            }
        }
    }
}

@Composable
private fun MoodChoice(m: Mood, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (selected) 1.12f else 1f, spring(dampingRatio = 0.5f, stiffness = 400f), label = "moodScale")
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = selected; contentDescription = "Feeling ${m.label.lowercase()}" }
            .heightIn(min = 72.dp)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) { MoodOrb(m, 40.dp, breathing = false, ring = selected) }
        Text(m.label, style = OrbitTypography.Caption.copy(color = if (selected) OrbitPalette.Ink else OrbitPalette.Ink2), textAlign = TextAlign.Center)
    }
}

/** A small planet in the mood's colours, its halo brighter as the mood rises; breathes when [breathing]. */
@Composable
fun MoodOrb(m: Mood, size: Dp, breathing: Boolean, ring: Boolean = false, modifier: Modifier = Modifier) {
    val motion = rememberMotionEnabled() && breathing
    val pulse = if (motion) {
        val t = rememberInfiniteTransition(label = "orb")
        t.animateFloat(0.85f, 1.15f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "pulse").value
    } else 1f
    val haloAlpha = 0.25f + 0.12f * m.ordinal
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val c = center
        drawCircle(Brush.radialGradient(listOf(m.glow.copy(alpha = haloAlpha), Color.Transparent), c, r * 1.0f * pulse), r * pulse, c)
        drawCircle(
            Brush.radialGradient(listOf(Color.White.copy(alpha = 0.9f), m.core, m.glow), Offset(c.x - r * 0.22f, c.y - r * 0.25f), r * 0.75f),
            r * 0.52f, c,
        )
        if (ring) drawCircle(OrbitPalette.Ink.copy(alpha = 0.85f), r * 0.68f, c, style = Stroke(1.5.dp.toPx()))
    }
}

/**
 * "Your *orbit*" (the piggy bank): the check-in streak, plan progress today and the best running streak, over this
 * week's mood strip. Everything here grows with use.
 */
@Composable
fun OrbitProgressCard(
    home: HomeUiState,
    planDone: Int,
    planTotal: Int,
    bestStreak: Int,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                buildAnnotatedString { append("Your "); withStyle(OrbitAccent) { append("orbit") } },
                style = OrbitTypography.H2, modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.weight(1f))
            Text(
                when (home.totalCheckIns) {
                    0 -> "Starts with today's check-in"
                    1 -> "1 check-in so far"
                    else -> "${nf.format(home.totalCheckIns)} check-ins so far"
                },
                style = OrbitTypography.Meta,
            )
        }
        Column(Modifier.padding(top = 12.dp).fillMaxWidth().brandGlass(RoundedCornerShape(24.dp)).padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Stat(home.streak.toString(), if (home.streak == 1) "day in a row" else "days in a row", OrbitPalette.Pink, Modifier.weight(1f))
                Divider()
                Stat(if (planTotal > 0) "$planDone/$planTotal" else "–", "done today", OrbitPalette.Violet, Modifier.weight(1f))
                Divider()
                Stat(bestStreak.toString(), "best streak", OrbitPalette.Good, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                home.week.forEach { (day, m) ->
                    val isToday = day == home.today
                    Column(
                        Modifier.weight(1f).semantics(mergeDescendants = true) {
                            contentDescription = day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK) + ": " + (m?.label ?: "no check-in")
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                            if (m != null) MoodOrb(m, 26.dp, breathing = false)
                            else Box(Modifier.size(10.dp).border(1.dp, OrbitPalette.Ink.copy(alpha = 0.28f), CircleShape))
                        }
                        Text(
                            day.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.UK),
                            style = OrbitTypography.Caption.copy(color = if (isToday) OrbitPalette.Ink else OrbitPalette.Ink2),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        if (isToday) Box(Modifier.padding(top = 3.dp).size(4.dp).background(OrbitPalette.Pink, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, accent: Color, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = OrbitTypography.Value.copy(color = OrbitPalette.Ink), maxLines = 1)
        Box(Modifier.padding(top = 4.dp).width(16.dp).height(2.dp).background(accent, RoundedCornerShape(1.dp)))
        Text(label, style = OrbitTypography.Caption, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Divider() {
    Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 6.dp).background(OrbitPalette.Hairline))
}

/** No ring yet: one calm invitation under a small night sky, never a page of dashes. */
@Composable
fun RingInviteCard(onAddRing: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().clip(CardShape).border(1.dp, OrbitPalette.HairlineWarm, CardShape)) {
        Sky(SkyKind.NIGHT, Modifier.matchParentSize(), stars = 18, starSeed = 11)
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BrandMark(44.dp, glow = false)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Sleep and recovery", style = OrbitTypography.Eyebrow.copy(color = OrbitPalette.InkSky2))
                    Text(
                        buildAnnotatedString { append("Add a "); withStyle(OrbitAccent) { append("ring") } },
                        style = OrbitTypography.H2, modifier = Modifier.semantics { heading() },
                    )
                }
            }
            Text(
                "Heart rate, HRV, SpO₂, stress and sleep stages, read straight from the ring onto this phone.",
                style = OrbitTypography.Meta.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(top = 12.dp),
            )
            GhostButton("Connect a ring", onAddRing, Modifier.padding(top = 14.dp).fillMaxWidth())
        }
    }
}

/** Relative day of a weigh-in: "today", "yesterday", "3 days ago". */
internal fun daysAgo(at: Instant, now: Instant): String {
    val d = Duration.between(at, now).toDays()
    return when {
        d <= 0 -> "today"
        d == 1L -> "yesterday"
        else -> "$d days ago"
    }
}

/** The scale on Today: the latest weight (to Weight & body), or an invitation to step on and pair. */
@Composable
fun ScaleCard(home: HomeUiState, onWeight: () -> Unit, onWeighIn: () -> Unit, modifier: Modifier = Modifier, now: Instant = Instant.now()) {
    SmallCard(OrbitPalette.Optimal, OrbitSymbol.Gauge, "Weight", modifier, onClick = if (home.latestKg != null) onWeight else onWeighIn) {
        if (home.latestKg != null) {
            Text(
                buildAnnotatedString {
                    append(String.format(Locale.UK, "%.1f", home.latestKg))
                    withStyle(OrbitTypography.Unit.toSpanStyle()) { append(" kg") }
                },
                style = OrbitTypography.Value,
            )
            Text("Weighed ${home.latestWeighAt?.let { daysAgo(it, now) } ?: ""}", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp))
        } else {
            Text(if (home.scalePaired) "Step on" else "Got a scale?", style = OrbitTypography.BodyStrong)
            Text(
                if (home.scalePaired) "Your first weigh-in starts your trend." else "Step on it with Weigh in open to pair it.",
                style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        GhostButton("Weigh in", onWeighIn, Modifier.padding(top = 12.dp).fillMaxWidth(), contentPadding = 10.dp)
    }
}

/** Food on Today: kcal and meals so far and water, with a one-tap glass. Opens the Food tab. */
@Composable
fun FoodCard(home: HomeUiState, onFood: () -> Unit, onWater: () -> Unit, modifier: Modifier = Modifier) {
    SmallCard(OrbitPalette.ActivityB, OrbitSymbol.Bowl, "Food", modifier, onClick = onFood) {
        Text(
            buildAnnotatedString {
                append(nf.format(home.food.kcal))
                withStyle(OrbitTypography.Unit.toSpanStyle()) { append(" kcal") }
            },
            style = OrbitTypography.Value,
        )
        Text(
            (if (home.meals == 1) "1 meal" else "${home.meals} meals") + " · ${nf.format(home.food.waterMl)} ml water",
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.weight(1f))
        GhostButton(
            "Glass", onWater, Modifier.padding(top = 12.dp).fillMaxWidth(), contentPadding = 10.dp,
            leading = { Symbol(OrbitSymbol.Plus, size = 14.dp, strokeWidth = 2f, tint = OrbitPalette.Spo2A) },
        )
    }
}

@Composable
private fun SmallCard(
    hue: Color,
    symbol: OrbitSymbol,
    label: String,
    modifier: Modifier,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    TintedCard(
        hue,
        modifier.clip(dev.avijit.orbithealth.ui.components.TintedCardDefaults.Shape)
            .clickable(role = Role.Button, onClickLabel = "Open $label", onClick = onClick),
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Symbol(symbol, size = 18.dp, strokeWidth = 1.7f, tint = hue)
            Spacer(Modifier.width(8.dp))
            Text(label, style = OrbitTypography.Label, modifier = Modifier.weight(1f))
            Symbol(OrbitSymbol.Chev, size = 14.dp, strokeWidth = 1.7f, tint = OrbitPalette.Ink2)
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/** Ask Orbit, in Today's header: a small glowing star (the Ask glyph) in brand glass, 48dp. */
@Composable
fun AskOrbButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val motion = rememberMotionEnabled()
    val glow = if (motion) {
        val t = rememberInfiniteTransition(label = "ask")
        t.animateFloat(0.35f, 0.7f, infiniteRepeatable(tween(3000), RepeatMode.Reverse), label = "g").value
    } else 0.5f
    Box(
        modifier
            .size(48.dp)
            .drawBehind {
                drawCircle(Brush.radialGradient(listOf(OrbitPalette.Pink.copy(alpha = glow * 0.5f), Color.Transparent)), size.minDimension * 0.75f)
            }
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(OrbitPalette.VioletDeep.copy(alpha = 0.55f), OrbitPalette.Pink.copy(alpha = 0.35f))))
            .border(1.dp, OrbitPalette.Violet.copy(alpha = 0.5f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Ask Orbit" },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(OrbitSymbol.Ask, size = 22.dp, strokeWidth = 1.7f, tint = OrbitPalette.Ink)
    }
}

/** Upgraders, once: where things moved. */
@Composable
fun WhatsNewCard(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().brandGlass().padding(20.dp)) {
        Text("New in 0.8", style = OrbitTypography.Eyebrow.copy(color = OrbitPalette.Violet))
        Text(
            buildAnnotatedString { append("A calmer "); withStyle(OrbitAccent) { append("Orbit") } },
            style = OrbitTypography.H2, modifier = Modifier.padding(top = 2.dp).semantics { heading() },
        )
        listOf(
            "A one-tap check-in each day, and your progress in Your orbit.",
            "Food has its own tab, with barcode and water up top.",
            "Ask moved to the glowing star at the top of Today.",
        ).forEach { line ->
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 7.dp).size(5.dp).background(OrbitPalette.Pink, CircleShape))
                Spacer(Modifier.width(10.dp))
                Text(line, style = OrbitTypography.Meta.copy(color = OrbitPalette.InkSky2))
            }
        }
        // Ghost, so the one warm button on Today stays the next action.
        GhostButton("Got it", onDismiss, Modifier.padding(top = 16.dp).fillMaxWidth())
    }
}

/**
 * Setup was put off ("Finish later"): pick it up at the remembered step. Ghost, so Today's one warm button stays the
 * next action; it shows until setup is finished, and never blocks anything.
 */
@Composable
fun FinishSetupCard(step: Int, total: Int, onResume: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().brandGlass().padding(20.dp)) {
        Text("Finish setting up", style = OrbitTypography.Eyebrow.copy(color = OrbitPalette.Violet))
        Text(
            buildAnnotatedString { append("Step $step of $total, "); withStyle(OrbitAccent) { append("when you're ready") } },
            style = OrbitTypography.H2, modifier = Modifier.padding(top = 2.dp).semantics { heading() },
        )
        Text(
            "Your data stays exactly as it is. Each step shows what you already have.",
            style = OrbitTypography.Meta.copy(color = OrbitPalette.InkSky2), modifier = Modifier.padding(top = 8.dp),
        )
        dev.avijit.orbithealth.ui.onboarding.GuideProgress((step - 1).coerceAtLeast(0), total, Modifier.padding(top = 14.dp))
        GhostButton("Continue setup", onResume, Modifier.padding(top = 16.dp).fillMaxWidth())
    }
}
