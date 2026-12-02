package dev.avijit.orbithealth.ui.cycle

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.cycle.CycleDay
import dev.avijit.orbithealth.cycle.DayRange
import dev.avijit.orbithealth.cycle.Flow as Bleeding
import dev.avijit.orbithealth.cycle.OvulationTest
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * How a logged day is drawn. Each has its own shape as well as a colour: dots for bleeding (more dots for more),
 * a hollow ring for spotting, and a small square for anything else logged. [None] is a day with nothing logged.
 */
enum class DayMark(val shape: String) {
    SPOTTING("hollow ring"),
    LIGHT("1 dot"),
    MEDIUM("2 dots"),
    HEAVY("3 dots"),
    OTHER("small square"),
}

/** How an estimate is drawn: never filled, so it can't look like a logged day. */
enum class EstimateMark(val shape: String, val meaning: String) {
    PERIOD("dashed outline", "your period may start"),
    FERTILE("dotted line underneath", "likely fertile"),
    TRY("double line underneath", "good day to try"),
}

/** Only what she logged that day. The calendar never draws `CycleView.periods`, so it never calls a day a period. */
fun dayMark(day: CycleDay?): DayMark? = when {
    day == null -> null
    day.flow == Bleeding.SPOTTING -> DayMark.SPOTTING
    day.flow == Bleeding.LIGHT -> DayMark.LIGHT
    day.flow == Bleeding.MEDIUM -> DayMark.MEDIUM
    day.flow == Bleeding.HEAVY -> DayMark.HEAVY
    else -> DayMark.OTHER
}

/** Ranges come from [CalendarMarks], which is empty whenever estimates are off. */
fun estimateMark(date: LocalDate, marks: CalendarMarks): EstimateMark? = when {
    marks.fertile?.has(date) == true -> if (marks.tryDays) EstimateMark.TRY else EstimateMark.FERTILE
    marks.nextPeriod?.has(date) == true -> EstimateMark.PERIOD
    else -> null
}

private fun DayRange.has(date: LocalDate) = date >= from && date <= to

private val LABEL_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)
private val LABEL_DATE_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK)

/**
 * What TalkBack reads for a day: the date, then exactly what was logged, then any estimate. [withYear] for lists, where
 * no month heading says the year.
 */
fun dayLabel(date: LocalDate, day: CycleDay?, today: LocalDate, marks: CalendarMarks, withYear: Boolean = false): String {
    val parts = mutableListOf((if (withYear) LABEL_DATE_YEAR else LABEL_DATE).format(date))
    if (date == today) parts += "today"
    if (day == null) {
        parts += "nothing logged"
    } else {
        day.flow?.let { parts += if (it == Bleeding.SPOTTING) "spotting" else "${CycleCopy.flowName(it).lowercase()} bleeding" }
        if (day.bleedingBetween) parts += "bleeding between periods"
        if (day.symptoms.isNotEmpty()) parts += day.symptoms.sorted().joinToString(", ") { CycleCopy.symptomName(it).lowercase() }
        day.test?.let { parts += "ovulation test ${if (it == OvulationTest.POSITIVE) "positive" else "negative"}" }
        if (day.temperatureC != null) parts += "temperature logged"
        if (day.note != null) parts += "note"
    }
    estimateMark(date, marks)?.let { parts += "estimate: ${it.meaning}" }
    if (date > today) parts += "can't be logged yet"
    return parts.joinToString(", ")
}

/**
 * A month, Monday first. Every day has a TalkBack label; future days can't be tapped. [legend] is the estimate marks
 * that can show, for the key.
 *
 * R109: it's drawn edge to edge, 12 dp from each side of the screen and with no card padding, so each day is at least
 * 48 dp wide from 360 dp up. On narrower screens the quick log's "Log another day" is the full-size route.
 */
@Composable
fun CycleCalendar(
    month: YearMonth,
    today: LocalDate,
    days: Map<LocalDate, CycleDay>,
    marks: CalendarMarks,
    legend: List<EstimateMark>,
    onMonth: (YearMonth) -> Unit,
    onDay: (LocalDate) -> Unit,
) = CoachCard(Modifier.widen(CALENDAR_BLEED), padding = 0.dp) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            MonthButton("‹", CycleCopy.PREVIOUS) { onMonth(month.minusMonths(1)) }
            Text(
                CycleCopy.MONTH.format(month), style = CoachType.H2, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            MonthButton("›", CycleCopy.NEXT) { onMonth(month.plusMonths(1)) }
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
            DayOfWeek.entries.forEach {
                Text(it.getDisplayName(TextStyle.NARROW, Locale.UK), style = CoachType.Small, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            }
        }
        val first = month.atDay(1)
        val blanks = first.dayOfWeek.value - 1
        val cells = List(blanks) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { date ->
                    Box(Modifier.weight(1f)) {
                        if (date != null) DayCell(date, days[date], today, marks, onDay)
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Legend(legend)
    }
}

/** The page's side padding is 16 dp; the calendar uses 12. */
private val CALENDAR_BLEED = 4.dp

/** Lays this out [by] wider on each side than its parent allows, centred on it. */
private fun Modifier.widen(by: Dp) = layout { measurable, constraints ->
    val extra = (by * 2).roundToPx()
    val width = constraints.maxWidth + extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-by.roundToPx(), 0) }
}

@Composable
private fun MonthButton(text: String, description: String, action: () -> Unit) {
    Box(
        Modifier.size(48.dp).clickable(role = Role.Button, onClick = action).clearAndSetSemantics {
            contentDescription = description
            role = Role.Button
            onClick { action(); true }
        },
        contentAlignment = Alignment.Center,
    ) { Text(text, style = CoachType.H2) }
}

@Composable
private fun DayCell(date: LocalDate, day: CycleDay?, today: LocalDate, marks: CalendarMarks, onDay: (LocalDate) -> Unit) {
    val future = date > today
    val mark = dayMark(day)
    val estimate = estimateMark(date, marks)
    val label = dayLabel(date, day, today, marks)
    val shape = RoundedCornerShape(12.dp)
    // The whole cell is the target; the outline and marks are drawn inside its padding.
    Box(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).aspectRatio(0.85f)
            .then(if (future) Modifier else Modifier.clickable(role = Role.Button) { onDay(date) })
            .clearAndSetSemantics {
                contentDescription = label
                if (future) {
                    disabled()
                } else {
                    role = Role.Button
                    onClick { onDay(date); true }
                }
            }
            .padding(2.dp)
            .then(if (date == today) Modifier.border(2.dp, CoachColors.Ink, shape) else Modifier)
            .drawBehind { drawEstimate(estimate) },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            DayNumber(date.dayOfMonth, future)
            Canvas(Modifier.size(width = 30.dp, height = 10.dp)) { drawMark(mark) }
        }
    }
}

/** The day of the month, always on one line, even at 200% text in the narrowest cell. */
@Composable
internal fun DayNumber(day: Int, future: Boolean) = Text(
    day.toString(),
    style = CoachType.Body.copy(color = if (future) CoachColors.Faint else CoachColors.Ink),
    maxLines = 1,
    softWrap = false,
)

/** Bleeding marks: not pink (spec §6, R111). The shapes carry the meaning. */
internal val BLEEDING_MARK: Color = CoachColors.Lilac

private fun DrawScope.drawMark(mark: DayMark?) {
    val r = size.height / 2.6f
    val y = size.height / 2
    fun dots(n: Int) {
        val gap = r * 2.6f
        val start = size.width / 2 - gap * (n - 1) / 2
        repeat(n) { drawCircle(BLEEDING_MARK, r, Offset(start + gap * it, y)) }
    }
    when (mark) {
        null -> Unit
        DayMark.SPOTTING -> drawCircle(BLEEDING_MARK, r, Offset(size.width / 2, y), style = Stroke(width = r / 1.8f))
        DayMark.LIGHT -> dots(1)
        DayMark.MEDIUM -> dots(2)
        DayMark.HEAVY -> dots(3)
        DayMark.OTHER -> drawRect(CoachColors.Violet, Offset(size.width / 2 - r, y - r), Size(r * 2, r * 2))
    }
}

private fun DrawScope.drawEstimate(estimate: EstimateMark?) {
    val inset = 3.dp.toPx()
    val stroke = 1.5.dp.toPx()
    val line = { yy: Float, effect: PathEffect?, color: Color ->
        drawLine(color, Offset(inset * 2, yy), Offset(size.width - inset * 2, yy), strokeWidth = stroke, pathEffect = effect)
    }
    when (estimate) {
        null -> Unit
        EstimateMark.PERIOD -> drawRoundRect(
            CoachColors.Violet, Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2), CornerRadius(10.dp.toPx()),
            style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
        )
        EstimateMark.FERTILE -> line(size.height - inset, PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 3.dp.toPx())), CoachColors.Mint)
        EstimateMark.TRY -> {
            line(size.height - inset, null, CoachColors.Mint)
            line(size.height - inset - stroke * 2.5f, null, CoachColors.Mint)
        }
    }
}

/** The key, in words, so no meaning depends on colour. Only the estimate marks that can show are listed. */
@Composable
private fun Legend(estimates: List<EstimateMark>) {
    val logged = DayMark.entries.joinToString("; ") { "${it.shape}: ${legendName(it)}" }
    Column(Modifier.padding(top = 6.dp, start = 14.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(CycleCopy.LEGEND, style = CoachType.BodyStrong)
        Text("Logged: $logged.", style = CoachType.Small)
        if (estimates.isEmpty()) {
            Text("A solid outline is today.", style = CoachType.Small)
        } else {
            Text("Estimates: ${estimates.joinToString("; ") { "${it.shape}: ${it.meaning}" }}. A solid outline is today.", style = CoachType.Small)
        }
    }
}

private fun legendName(m: DayMark) = when (m) {
    DayMark.SPOTTING -> "spotting"
    DayMark.LIGHT -> "light bleeding"
    DayMark.MEDIUM -> "medium bleeding"
    DayMark.HEAVY -> "heavy bleeding"
    DayMark.OTHER -> "anything else logged"
}
