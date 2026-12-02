package dev.avijit.orbithealth.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Where
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.content.Impact
import dev.avijit.orbithealth.content.Level
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.ScreenHeader
import dev.avijit.orbithealth.ui.design.Segmented
import dev.avijit.orbithealth.ui.workout.ExerciseMedia

/** The library's filters (Library.dc.html). All are ANDed; [muscle] is one of [ExerciseLibrary.MUSCLES]. */
data class LibraryFilter(
    val query: String = "",
    val where: Where? = null,
    val myKit: Boolean = false,
    val knee: Boolean = false,
    val back: Boolean = false,
    val wrist: Boolean = false,
    val muscle: String? = null,
    val lowImpact: Boolean = false,
)

object ExerciseLibrary {
    /** Muscle chips and the catalogue muscles each covers. */
    val MUSCLES: Map<String, Set<String>> = linkedMapOf(
        "Legs" to setOf("quads", "glutes", "hamstrings", "calves", "adductors", "legs", "hips", "hip flexors", "ankles"),
        "Chest" to setOf("chest", "upper chest"),
        "Back" to setOf("back", "upper back", "lower back", "traps", "rear delts"),
        "Core" to setOf("core", "abs", "lower abs", "obliques", "spine"),
        "Shoulders" to setOf("shoulders", "rear delts"),
        "Arms" to setOf("biceps", "triceps", "forearms", "grip"),
    )

    /** The exercises that pass [f]; "my kit only" uses the kit for [LibraryFilter.where], or any place when unset. */
    fun filter(all: List<ExerciseDef>, f: LibraryFilter, kit: Kit): List<ExerciseDef> {
        val q = f.query.trim().lowercase()
        return all.filter { e ->
            (q.isEmpty() || e.name.lowercase().contains(q) || e.muscles.any { it.contains(q) } || e.pattern.replace('_', ' ').contains(q)) &&
                (f.where == null || f.where.wire in e.locations) &&
                (!f.myKit || fitsKit(e, f.where, kit)) &&
                (!f.knee || e.kneeFriendly) && (!f.back || e.backFriendly) && (!f.wrist || e.wristFriendly) &&
                (!f.lowImpact || e.impact == Impact.LOW) &&
                (f.muscle == null || MUSCLES[f.muscle].orEmpty().let { group -> e.muscles.any { it in group } })
        }.sortedBy { it.name }
    }

    fun fitsKit(e: ExerciseDef, where: Where?, kit: Kit): Boolean {
        val places = where?.let { listOf(it) } ?: Where.entries.filter { it.wire in e.locations }
        return places.any { w -> w.wire in e.locations && kit.at(w).containsAll(e.equipment) }
    }

    fun levelName(l: Level) = l.name.lowercase().replaceFirstChar { it.uppercase() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryContent(
    all: List<ExerciseDef>,
    kit: Kit,
    athlete: Gender,
    onBack: (() -> Unit)?,
    onOpen: (String) -> Unit,
    care: dev.avijit.orbithealth.ui.coach.CareScreen,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var where by rememberSaveable { mutableStateOf<Where?>(null) }
    var myKit by rememberSaveable { mutableStateOf(false) }
    var knee by rememberSaveable { mutableStateOf(false) }
    var back by rememberSaveable { mutableStateOf(false) }
    var wrist by rememberSaveable { mutableStateOf(false) }
    var muscle by rememberSaveable { mutableStateOf<String?>(null) }
    var low by rememberSaveable { mutableStateOf(false) }
    val f = LibraryFilter(query, where, myKit, knee, back, wrist, muscle, low)
    val shown = ExerciseLibrary.filter(all, f, kit)
    CoachGround {
        LazyVerticalGrid(
            GridCells.Fixed(2), Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(2) }) {
                Column {
                    ScreenHeader("Exercises", onBack)
                    val shape = RoundedCornerShape(16.dp)
                    Row(
                        Modifier.padding(top = 14.dp).fillMaxWidth().height(46.dp).clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, shape).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Symbol(OrbitSymbol.Search, size = 18.dp, strokeWidth = 1.8f, tint = CoachColors.Faint)
                        Box(Modifier.weight(1f)) {
                            if (query.isEmpty()) Text("Search ${all.size} exercises", style = CoachType.Small.copy(color = CoachColors.Faint))
                            BasicTextField(
                                query, { query = it }, singleLine = true, textStyle = CoachType.Body, cursorBrush = SolidColor(CoachColors.Violet),
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search exercises" },
                            )
                        }
                    }
                    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(Where.GYM to "At the gym", Where.HOME to "At home", Where.OUTDOOR to "Outdoors").forEach { (w, label) ->
                            ChoiceChip(label, where == w, { where = if (where == w) null else w }, height = 36.dp)
                        }
                        ChoiceChip("My kit only", myKit, { myKit = !myKit }, height = 36.dp)
                        ChoiceChip("Knee-friendly", knee, { knee = !knee }, pink = true, height = 36.dp)
                        ChoiceChip("Back-friendly", back, { back = !back }, pink = true, height = 36.dp)
                        ChoiceChip("Wrist-friendly", wrist, { wrist = !wrist }, pink = true, height = 36.dp)
                        ExerciseLibrary.MUSCLES.keys.forEach { m -> ChoiceChip(m, muscle == m, { muscle = if (muscle == m) null else m }, height = 36.dp) }
                        ChoiceChip("Low impact", low, { low = !low }, height = 36.dp)
                    }
                    Text("${shown.size} match", style = CoachType.Small, modifier = Modifier.padding(start = 4.dp, top = 14.dp))
                }
            }
            items(shown, key = { it.id }) { e ->
                Column(
                    Modifier.clip(RoundedCornerShape(20.dp)).background(CoachColors.Card).clickable(role = Role.Button) { onOpen(e.id) },
                ) {
                    ExerciseMedia(e.id, athlete, Modifier.fillMaxWidth().height(150.dp), loop = false, orbSize = 56.dp)
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(e.name, style = CoachType.BodyStrong.copy(fontSize = CoachType.Small.fontSize.times(1.08f)), maxLines = 2)
                        Text(CoachCopy.libraryCaption(e), style = CoachType.Tiny, maxLines = 1)
                        dev.avijit.orbithealth.ui.coach.CareCopy.badge(e.id, care)?.let { Tag(it, pink = true) }
                    }
                }
            }
        }
    }
}

/** Exercise detail (ExerciseDetail.dc.html): the live loop with a female / male switch, tags, muscles and cues. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExerciseDetailContent(
    e: ExerciseDef?,
    initialAthlete: Gender,
    onBack: () -> Unit,
    /** "Add to a workout": suggests swapping it into the next session (null hides the button). */
    onAdd: ((ExerciseDef) -> Unit)? = null,
    /** What happened after Add (suggested, applied, or why not). */
    addResult: String? = null,
    care: dev.avijit.orbithealth.ui.coach.CareScreen,
) {
    var athlete by rememberSaveable { mutableStateOf(initialAthlete) }
    CoachGround {
        if (e == null) {
            Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
                ScreenHeader("Exercise", onBack)
                Text("This exercise isn't in your content pack any more.", style = CoachType.Body, modifier = Modifier.padding(top = 24.dp))
            }
            return@CoachGround
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().height(440.dp)) {
                ExerciseMedia(e.id, athlete, Modifier.fillMaxSize(), description = "${e.name} demonstration loop")
                BackButton(onBack, Modifier.statusBarsPadding().padding(16.dp), translucent = true)
                Segmented(
                    listOf("Female", "Male"), if (athlete == Gender.FEMALE) 0 else 1, { athlete = if (it == 0) Gender.FEMALE else Gender.MALE },
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp).width(200.dp),
                )
            }
            Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(e.name, style = CoachType.H1, modifier = Modifier.semantics { heading() })
                dev.avijit.orbithealth.ui.coach.CareCopy.badge(e.id, care)?.let { Tag(it, pink = true) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tag(e.locations.sortedBy { listOf("gym", "home", "outdoor").indexOf(it) }.joinToString(" · ") { it.replaceFirstChar(Char::uppercase).replace("Outdoor", "Outdoors") })
                    e.equipment.filter { it != "none" }.ifEmpty { listOf("none") }.forEach { Tag(CoachCopy.equipmentName(it)) }
                    Tag(ExerciseLibrary.levelName(e.level))
                    if (e.kneeFriendly) Tag("Knee-friendly", pink = true)
                    if (e.backFriendly) Tag("Back-friendly", pink = true)
                    if (e.wristFriendly) Tag("Wrist-friendly", pink = true)
                    if (e.impact == Impact.LOW) Tag("Low impact")
                }
                if (e.muscles.isNotEmpty()) Text(e.muscles.joinToString(", ").replaceFirstChar(Char::uppercase), style = CoachType.Body.copy(color = CoachColors.Soft))
                e.cues.forEachIndexed { i, cue ->
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(28.dp).clip(CircleShape).background(CoachColors.Selected), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", style = CoachType.Small.copy(color = CoachColors.Lilac))
                        }
                        Text(cue, style = CoachType.Body, modifier = Modifier.weight(1f))
                    }
                }
                if (onAdd != null) {
                    // Adding changes the saved plan, so it's off during protection, even for approved exercises.
                    val canAdd = care.status == dev.avijit.orbithealth.coach.engine.CareStatus.OFF
                    dev.avijit.orbithealth.ui.design.GradientButton("Add to a workout", { onAdd(e) }, Modifier.fillMaxWidth().padding(top = 10.dp), height = 56.dp, enabled = canAdd)
                    if (!canAdd && care.read) Text(dev.avijit.orbithealth.ui.coach.CareCopy.NO_PLAN_CHANGES, style = CoachType.Small)
                    else if (canAdd) addResult?.let { dev.avijit.orbithealth.ui.design.CoachLine(it) }
                }
                Spacer(Modifier.heightIn(min = 16.dp))
            }
        }
    }
}

/**
 * "Add to a workout" as a proposal: [exercise] replaces the same-pattern exercise in the next session that has one
 * (today first), never one already in that session. Null when no session has an exercise of that pattern to swap.
 */
fun addToWorkoutProposal(
    program: dev.avijit.orbithealth.coach.engine.Program?, today: java.time.LocalDate, exercise: ExerciseDef, catalog: List<ExerciseDef>, id: String,
): dev.avijit.orbithealth.coach.engine.ReplaceExercise? {
    program ?: return null
    val byId = catalog.associateBy { it.id }
    for (d in 0L..6L) {
        val s = program.sessionOn(today.plusDays(d)) ?: continue
        if (s.items.any { it.exerciseId == exercise.id }) continue
        val from = s.items.firstOrNull { byId[it.exerciseId]?.pattern == exercise.pattern } ?: continue
        val name = today.plusDays(d).dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK)
        return dev.avijit.orbithealth.coach.engine.ReplaceExercise(id, "Swap ${byId[from.exerciseId]?.name ?: "an exercise"} for ${exercise.name} on $name", s.id, from.exerciseId, exercise.id)
    }
    return null
}

@Composable
private fun Tag(text: String, pink: Boolean = false) {
    val shape = RoundedCornerShape(14.dp)
    Text(
        text, style = CoachType.Tiny.copy(color = if (pink) CoachColors.PinkText else CoachColors.Lilac),
        modifier = Modifier.clip(shape).background(if (pink) CoachColors.PinkSelected else CoachColors.Selected).padding(horizontal = 12.dp, vertical = 7.dp),
    )
}
