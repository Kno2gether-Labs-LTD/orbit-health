package dev.avijit.orbithealth.ui.coach

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.coach.engine.Kit
import dev.avijit.orbithealth.coach.engine.Limits
import dev.avijit.orbithealth.coach.engine.PlaceKind
import dev.avijit.orbithealth.coach.engine.exercisesAddedBy
import dev.avijit.orbithealth.coach.engine.where
import dev.avijit.orbithealth.content.EquipmentCatalog
import dev.avijit.orbithealth.content.EquipmentDef
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.ChipAction
import dev.avijit.orbithealth.ui.design.ChoiceChip
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GroupLabel

/**
 * The kit picker's logic, kept out of Compose so it can be tested: which items show, search, custom items and the
 * "+3 exercises" labels. Bodyweight and a mat are always assumed, so they are never offered.
 */
object EquipmentPicking {
    /** What the picker lists: the catalogue (minus what is always assumed), or only the ids in [only] (pre-session). */
    fun offered(catalog: EquipmentCatalog, only: Set<String>?): List<EquipmentDef> {
        val base = catalog.items.filter { it.id !in Kit.ALWAYS }
        if (only == null) return base
        val known = base.filter { it.id in only }
        val extra = (only - known.map { it.id }.toSet() - Kit.ALWAYS).sorted().map { EquipmentDef(it, catalog.nameOf(it), "Your own", order = Int.MAX_VALUE) }
        return known + extra
    }

    fun results(catalog: EquipmentCatalog, query: String, only: Set<String>?): List<EquipmentDef> = catalog.search(query, offered(catalog, only))

    /** "Add '<query>' as your own": the custom id offered when nothing matches [query], or null. */
    fun customOffer(catalog: EquipmentCatalog, query: String, only: Set<String>?): String? {
        if (only != null || query.isBlank() || results(catalog, query, null).isNotEmpty()) return null
        return EquipmentCatalog.customId(query)
    }

    fun toggle(selected: Set<String>, id: String): Set<String> = if (id in selected) selected - id else selected + id

    /** The label beside an item: "+3 exercises", "+1 exercise", or "Coach will know" when it adds none yet. */
    fun countLabel(n: Int): String = when {
        n <= 0 -> "Coach will know"
        n == 1 -> "+1 exercise"
        else -> "+$n exercises"
    }

    /** Per offered item, how many catalogue exercises it adds at a place of [kind] with [kit] and [limits]. */
    fun counts(items: Collection<String>, kit: Set<String>, exercises: List<ExerciseDef>, kind: PlaceKind, limits: Limits): Map<String, Int> =
        exercisesAddedBy(items, kit, exercises, kind.where(), limits)

    /** Selected items in catalogue order, then custom ones by name. */
    fun selectedInOrder(catalog: EquipmentCatalog, selected: Set<String>): List<String> {
        val known = catalog.items.map { it.id }.filter { it in selected && it !in Kit.ALWAYS }
        return known + (selected - known.toSet() - Kit.ALWAYS).sortedBy { catalog.nameOf(it) }
    }

    fun kindWire(kind: PlaceKind) = when (kind) {
        PlaceKind.GYM -> "gym"
        PlaceKind.HOME, PlaceKind.HOTEL -> "home"
        PlaceKind.OUTDOOR -> "outdoor"
    }
}

/**
 * The one kit picker (onboarding, You › Coach › Places, the pre-session "what's free today"): what's ticked at the
 * top with ×, quick chips of what's popular at this kind of place, a search over names and synonyms, the full list
 * under group headings, and "Add '<query>' as your own" when nothing matches. Each item says how many catalogue
 * exercises it adds here ("+3 exercises", or "Coach will know"). With [only], just those items are offered
 * (pre-session: the place's own kit), with no popular chips and no custom items.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EquipmentPicker(
    selected: Set<String>,
    onChange: (Set<String>) -> Unit,
    catalog: EquipmentCatalog,
    kind: PlaceKind,
    exercises: List<ExerciseDef>,
    limits: Limits,
    modifier: Modifier = Modifier,
    only: Set<String>? = null,
    key: String = "",
) {
    var query by rememberSaveable(key) { mutableStateOf("") }
    var showAll by rememberSaveable(key) { mutableStateOf(false) }
    val offered = remember(catalog, only) { EquipmentPicking.offered(catalog, only) }
    val counts = remember(offered, selected, exercises, kind, limits) { EquipmentPicking.counts(offered.map { it.id }, selected, exercises, kind, limits) }
    fun toggle(id: String) = onChange(EquipmentPicking.toggle(selected, id))

    Column(modifier.fillMaxWidth()) {
        if (only == null) {
            val chosen = EquipmentPicking.selectedInOrder(catalog, selected)
            if (chosen.isEmpty()) {
                Text("Nothing ticked yet: bodyweight only.", style = CoachType.Small, modifier = Modifier.padding(horizontal = 4.dp))
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    chosen.forEach { id -> SelectedKitChip(catalog.nameOf(id), { toggle(id) }) }
                }
            }
            val popular = catalog.popular(EquipmentPicking.kindWire(kind)).filter { it.id !in selected && it.id !in Kit.ALWAYS }
            if (popular.isNotEmpty()) {
                GroupLabel("Popular at ${PlaceCopy.kindName(kind).lowercase().let { if (kind == PlaceKind.OUTDOOR) "a park" else "a $it" }}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    popular.forEach { e -> ChoiceChip("+ ${e.name}", false, { toggle(e.id) }) }
                }
            }
        }
        CoachField(
            query, { query = it }, if (only == null) "Search kit, e.g. kettlebell" else "Search this place's kit", "Search kit",
            Modifier.fillMaxWidth().padding(top = 14.dp), imeAction = ImeAction.Search,
        )
        if (query.isNotBlank()) {
            val hits = EquipmentPicking.results(catalog, query, only)
            hits.take(MAX_HITS).forEach { e -> KitRow(e.name, e.id in selected, EquipmentPicking.countLabel(counts[e.id] ?: 0)) { toggle(e.id) } }
            EquipmentPicking.customOffer(catalog, query, only)?.let { id ->
                ChipAction("Add '${query.trim()}' as your own", { onChange(selected + id); query = "" }, color = CoachColors.Violet, underline = false)
            }
            if (hits.isEmpty() && only != null) Text("Not at this place.", style = CoachType.Small, modifier = Modifier.padding(top = 8.dp, start = 4.dp))
        } else if (only != null || showAll) {
            EquipmentPicking.offered(catalog, only).let { list ->
                catalog.grouped(list).forEach { (group, items) ->
                    GroupLabel(group)
                    items.forEach { e -> KitRow(e.name, e.id in selected, EquipmentPicking.countLabel(counts[e.id] ?: 0)) { toggle(e.id) } }
                }
            }
            if (only == null) ChipAction("Show less", { showAll = false }, color = CoachColors.Violet, underline = false)
        } else {
            ChipAction("Show all kit", { showAll = true }, color = CoachColors.Violet, underline = false)
        }
    }
}

private const val MAX_HITS = 12

@Composable
private fun SelectedKitChip(name: String, onRemove: () -> Unit) {
    val shape = RoundedCornerShape(21.dp)
    Row(
        Modifier.heightIn(min = 42.dp).clip(shape).background(CoachColors.Selected).border(1.5.dp, CoachColors.Violet, shape).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = CoachType.Body.copy(color = CoachColors.Ink), maxLines = 1)
        BackButton(onRemove, symbol = OrbitSymbol.Close, label = "Remove $name")
    }
}

@Composable
private fun KitRow(name: String, on: Boolean, detail: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 52.dp).clip(shape)
            .background(if (on) CoachColors.Selected else CoachColors.Card)
            .border(if (on) 1.5.dp else 1.dp, if (on) CoachColors.Violet else CoachColors.Hairline, shape)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .semantics { selected = on; contentDescription = "$name, $detail" }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = CoachType.Body)
            Text(detail, style = CoachType.Tiny)
        }
        Text(if (on) "✓" else "", style = CoachType.BodyStrong.copy(color = CoachColors.Violet))
    }
}
