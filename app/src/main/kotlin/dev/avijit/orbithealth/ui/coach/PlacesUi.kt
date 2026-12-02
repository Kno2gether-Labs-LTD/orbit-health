package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.Place
import dev.avijit.orbithealth.coach.engine.where
import dev.avijit.orbithealth.content.EquipmentCatalog
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.platform.InsightEvent
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.GroupLabel
import dev.avijit.orbithealth.ui.design.LinkRow
import dev.avijit.orbithealth.ui.design.ScreenHeader
import dev.avijit.orbithealth.ui.design.Segmented
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object PlaceCopy {
    val MINUTES = listOf(30, 45, 60, 90)
    /** Usual hours offered: morning, lunch, afternoon, evening, late. */
    val HOURS = listOf(6, 7, 8, 12, 17, 18, 19, 20)

    fun kindName(k: PlaceKind) = when (k) {
        PlaceKind.GYM -> "Gym"
        PlaceKind.HOME -> "Home"
        PlaceKind.OUTDOOR -> "Outdoors"
        PlaceKind.HOTEL -> "Hotel"
    }

    fun summary(p: Place) = listOfNotNull(
        kindName(p.kind), p.usualHour?.let { "usually %02d:00".format(it) }, "${p.usualMinutes} min",
        if (p.kit.isEmpty()) "no kit" else if (p.kit.size == 1) "1 kit item" else "${p.kit.size} kit items",
    ).joinToString(" · ")
}

/**
 * The place edits onboarding and You › Coach › Places make, as data: which places to save and which to remove.
 * There is always at least one place.
 */
object PlaceEdits {
    data class Change(val save: List<Place> = emptyList(), val delete: List<String> = emptyList())

    /** The kinds offered for "Where do you train?". */
    val KINDS = listOf(PlaceKind.GYM, PlaceKind.HOME, PlaceKind.OUTDOOR, PlaceKind.HOTEL)

    fun kindChoice(k: PlaceKind) = when (k) {
        PlaceKind.GYM -> "Gym"
        PlaceKind.HOME -> "Home"
        PlaceKind.OUTDOOR -> "Outdoor/park"
        PlaceKind.HOTEL -> "Hotel"
    }

    /**
     * Ticking [kind] on adds a place of that kind (named after it, [newId]); ticking it off removes its places, unless
     * that would leave none.
     */
    fun toggleKind(places: List<Place>, kind: PlaceKind, newId: () -> String): Change {
        val of = places.filter { it.kind == kind }
        if (of.isEmpty()) return Change(save = listOf(Place(newId(), PlaceCopy.kindName(kind), kind, emptySet(), usualMinutes = 45)))
        if (of.size == places.size) return Change()
        return Change(delete = of.map { it.id })
    }

    /** A place's kit set to [kit]. */
    fun setKit(place: Place, kit: Set<String>): Change = Change(save = listOf(place.copy(kit = kit)))

    /** Whether [id] may be removed (never the last place). */
    fun canDelete(places: List<Place>, id: String) = places.size > 1 && places.any { it.id == id }
}

/** One place's form: name, kind, its kit (the [EquipmentPicker]), the usual hour and the usual minutes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaceEditor(place: Place, equipment: EquipmentCatalog, exercises: List<ExerciseDef>, limits: Limits, onChange: (Place) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        GroupLabel("Name")
        CoachField(place.name, { onChange(place.copy(name = it.take(40))) }, "e.g. City Gym", "Place name", Modifier.fillMaxWidth())
        GroupLabel("Kind")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlaceKind.entries.forEach { k -> ChoiceChip(PlaceCopy.kindName(k), place.kind == k, { onChange(place.copy(kind = k)) }) }
        }
        GroupLabel("Kit here")
        EquipmentPicker(place.kit, { onChange(place.copy(kit = it)) }, equipment, place.kind, exercises, limits, key = place.id)
        PlaceTimes(place, onChange)
    }
}

/** The usual hour and minutes at a place (also on the setup's "Your places" step). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaceTimes(place: Place, onChange: (Place) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        GroupLabel("Usually at ${place.name}")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlaceCopy.HOURS.forEach { h -> ChoiceChip("%02d:00".format(h), place.usualHour == h, { onChange(place.copy(usualHour = if (place.usualHour == h) null else h)) }) }
        }
        Segmented(
            PlaceCopy.MINUTES.map { "$it min" }, PlaceCopy.MINUTES.indexOf(place.usualMinutes),
            { onChange(place.copy(usualMinutes = PlaceCopy.MINUTES[it])) }, Modifier.fillMaxWidth().padding(top = 10.dp),
        )
    }
}

/**
 * Onboarding's "Your places": where they train (several at once: Gym, Home, Outdoor/park, Hotel), which one most,
 * and for each place its kit and usual time. Saves go straight to the place store ([onSave], [onDelete]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlacesSetupEditor(
    places: List<Place>,
    mostly: dev.avijit.orbithealth.coach.engine.Where,
    onMostly: (dev.avijit.orbithealth.coach.engine.Where) -> Unit,
    equipment: EquipmentCatalog,
    exercises: List<ExerciseDef>,
    limits: Limits,
    newId: () -> String,
    onSave: (Place) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    fun run(c: PlaceEdits.Change) { c.save.forEach(onSave); c.delete.forEach(onDelete) }
    Column(modifier.fillMaxWidth()) {
        GroupLabel("Where do you train?")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlaceEdits.KINDS.forEach { k -> ChoiceChip(PlaceEdits.kindChoice(k), places.any { it.kind == k }, { run(PlaceEdits.toggleKind(places, k, newId)) }) }
        }
        val wheres = places.map { it.kind.where() }.distinct()
        if (wheres.size > 1) {
            GroupLabel("Where do you train most?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                wheres.forEach { w -> ChoiceChip(CoachCopy.whereName(w), mostly == w, { onMostly(w) }) }
            }
        }
        places.forEach { p ->
            CoachCard(Modifier.padding(top = 16.dp)) {
                Text("${p.name} · ${PlaceCopy.kindName(p.kind)}", style = CoachType.BodyStrong)
                EquipmentPicker(p.kit, { run(PlaceEdits.setKit(p, it)) }, equipment, p.kind, exercises, limits, Modifier.padding(top = 8.dp), key = p.id)
                PlaceTimes(p, onSave)
            }
        }
    }
}

/** You › Coach › Places: lists, adds, edits (name, kind, kit, usual time and minutes) and removes places. */
@Composable
fun PlacesContent(
    places: List<Place>,
    equipment: EquipmentCatalog,
    exercises: List<ExerciseDef>,
    limits: Limits,
    newId: () -> String,
    onSave: (Place) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
) {
    var editing by remember { mutableStateOf<Place?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader(if (editing == null) "Your places" else editing!!.name.ifBlank { "New place" }, { if (editing != null) editing = null else onBack() }, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                val e = editing
                if (e == null) {
                    Text("Your coach plans each workout for where you are and what's free there. You can also just tell your coach in chat.", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
                    places.forEach { p -> LinkRow(p.name, PlaceCopy.summary(p), { editing = p }, Modifier.padding(top = 10.dp)) }
                    ChipAction("Add a place", { editing = Place(newId(), "", PlaceKind.GYM, emptySet()) })
                } else {
                    PlaceEditor(e, equipment, exercises, limits, { editing = it })
                    if (PlaceEdits.canDelete(places, e.id)) ChipAction("Remove this place", { confirmDelete = true }, color = CoachColors.PinkText)
                }
                Spacer(Modifier.height(16.dp))
            }
            editing?.let { e -> GradientButton("Save", { onSave(e); editing = null }, Modifier.fillMaxWidth().padding(16.dp)) }
        }
    }
    val e = editing
    if (confirmDelete && e != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Remove ${e.name.ifBlank { "this place" }}?") },
            text = { Text("Its kit and machine settings go too. Your workouts and history stay.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(e.id); editing = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

/** The behaviour record grouped by ISO week, and its JSON export. */
object RecordMath {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    fun weeks(events: List<InsightEvent>, zone: ZoneId): List<Pair<LocalDate, Map<String, Int>>> =
        events.groupBy { it.at.atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
            .toSortedMap(compareByDescending { it })
            .map { (week, l) -> week to l.groupingBy { it.kind }.eachCount().toSortedMap() }

    /** The user's own record as JSON (the wire's InsightEventDto shape), oldest first. */
    fun export(events: List<InsightEvent>): String = json.encodeToString(
        ListSerializer(InsightEventDto.serializer()),
        events.sortedBy { it.at }.map { e -> InsightEventDto(e.uid, e.at.toEpochMilli(), e.kind, e.mode, JsonObject(e.attrs.mapValues { (_, v) -> JsonPrimitive(v) })) },
    )

    /** Writes the export to [cacheDir]/exports/orbit-coach-record.json (replacing the last one) for the share sheet. */
    fun writeExport(cacheDir: java.io.File, events: List<InsightEvent>): java.io.File {
        val dir = java.io.File(cacheDir, "exports").apply { mkdirs() }
        return java.io.File(dir, "orbit-coach-record.json").apply { writeText(export(events)) }
    }

    fun label(kind: String) = kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** You › Coach › Your record: this phone's own events by week, with counts and an export. */
@Composable
fun RecordContent(events: List<InsightEvent>, zone: ZoneId, onExport: () -> Unit, onBack: () -> Unit) {
    val fmt = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            ScreenHeader("Your record", onBack, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Text("What happened with your coach: counts and choices only, no words or photos. Kept on this phone; shared with your server only if you turn on Coach record.", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp))
                if (events.isEmpty()) Text("Nothing yet.", style = CoachType.Body, modifier = Modifier.padding(top = 16.dp))
                RecordMath.weeks(events, zone).forEach { (week, counts) ->
                    CoachCard(Modifier.padding(top = 12.dp)) {
                        Text("Week of ${fmt.format(week)}", style = CoachType.BodyStrong)
                        counts.forEach { (k, n) ->
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                Text(RecordMath.label(k), style = CoachType.Small, modifier = Modifier.weight(1f))
                                Text("$n", style = CoachType.Small)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            if (events.isNotEmpty()) GradientButton("Export as JSON", onExport, Modifier.fillMaxWidth().padding(16.dp))
        }
    }
}
