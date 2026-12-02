package dev.avijit.orbithealth.ui.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.MoveMeal
import dev.avijit.orbithealth.coach.engine.Program
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.coach.engine.TodayPlan
import dev.avijit.orbithealth.coach.platform.CoachSetup
import dev.avijit.orbithealth.coach.platform.MemoryFact
import dev.avijit.orbithealth.coach.platform.ProposalStatus
import dev.avijit.orbithealth.coach.platform.StoredProposal
import dev.avijit.orbithealth.coach.platform.status
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.MealTemplate
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlanUi(
    val loaded: Boolean = false,
    /** Only for showing: checked against protection, so never save it. */
    val program: Program? = null,
    val today: TodayPlan? = null,
    val date: LocalDate = LocalDate.EPOCH,
    val pack: ContentPack = ContentPack.EMPTY,
    val setup: CoachSetup? = null,
    val pending: List<StoredProposal> = emptyList(),
    val mealMoves: List<MoveMeal> = emptyList(),
    val facts: List<MemoryFact> = emptyList(),
    /** Next loads for the session being previewed, by exercise id. */
    val loads: Map<String, Double?> = emptyMap(),
    val building: Boolean = false,
    /** Diet codes ("vegetarian", "halal", "allergy:peanuts") from Food you love. */
    val diet: Set<String> = emptySet(),
    /** Saved places, so a kit suggestion names the place it changes. */
    val places: List<dev.avijit.orbithealth.coach.engine.Place> = emptyList(),
    val care: CareStatus = CareStatus.OFF,
) {
    val week: Int? get() = program?.weekOf(date)
    /** This week's sessions in day order, with their dates. */
    val thisWeek: List<Pair<LocalDate, SessionPlan>> get() {
        val p = program ?: return emptyList()
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return (0L..6L).mapNotNull { i -> val d = monday.plusDays(i); p.sessionOn(d)?.let { d to it } }
    }
    fun session(id: String): SessionPlan? = today?.session?.takeIf { it.id == id } ?: program?.session(id)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProgramViewModel(private val deps: CoachUiDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope = scope ?: viewModelScope
    private val p = deps.platform
    private val date = LocalDate.now(deps.clock)
    private val extra = MutableStateFlow(Pair<Map<String, Double?>, Boolean>(emptyMap(), false))

    /** Follows the date (midnight, time-zone changes): the week and today's session move on by themselves. */
    private val base = deps.today.flatMapLatest { day ->
        val shown = combine(p.training.activeProgram, p.training.care.states) { prog, c -> p.training.care.shown(prog, c) to c.status }
        combine(shown, p.training.today(day), deps.pack, p.setupStore.setup, deps.diet) { (prog, care), today, pack, setup, diet ->
            // Today's plan may still be from before protection changed.
            PlanUi(true, prog, today?.takeIf { it.care == care }, day, pack, setup, diet = diet, care = care)
        }
    }
    val state: StateFlow<PlanUi> = combine(base, p.proposals.pending, p.proposals.recent, p.memory.facts, extra) { b, pending, recent, facts, (loads, building) ->
        b.copy(
            pending = pending,
            mealMoves = recent.filter { it.status == ProposalStatus.APPLIED }.mapNotNull { it.proposal as? MoveMeal },
            facts = facts, loads = if (b.care == CareStatus.OFF) loads else emptyMap(), building = building,
        )
    }.let { st -> combine(st, deps.places?.places ?: kotlinx.coroutines.flow.flowOf(emptyList())) { s, pl -> s.copy(places = pl) } }
        .stateIn(this.scope, SharingStarted.Eagerly, PlanUi(date = date))

    /** Fills [PlanUi.loads] for [sessionId] (the preview's "16 kg"). Not during protection: the check sets the loads. */
    fun loadsFor(sessionId: String) = scope.launch {
        val s = state.first { it.loaded && it.program != null }.takeIf { it.care == CareStatus.OFF }?.session(sessionId) ?: return@launch
        val loads = s.items.associate { it.exerciseId to (runCatching { p.training.nextLoad(s.id, it.exerciseId) }.getOrNull() ?: it.loadKg) }
        extra.update { it.copy(first = loads) }
    }

    fun build() = scope.launch {
        extra.update { it.copy(second = true) }
        runCatching { p.training.buildProgram() }
        extra.update { it.copy(second = false) }
    }

    fun accept(id: String) = scope.launch { p.proposals.accept(id) }
    fun decline(id: String) = scope.launch { p.proposals.decline(id) }
}

/** One slot of the day's meal plan. */
data class MealSlot(val meal: String, val time: LocalTime, val template: MealTemplate?, val note: String? = null)

/**
 * The meal plan from the pack's [MealTemplate]s: one per slot per day, picked steadily for the date (so a day keeps its
 * meals), filtered by what memory says about diet ("vegetarian", "no pork"), protein-first when the goal needs it, and
 * replaced by applied MoveMeal proposals. [swaps] moves a slot to its next option.
 */
object MealPlanner {
    /** A slot the diet rules emptied (spec call 3). */
    const val ASK_COACH = "Ask your coach for an idea"
    val SLOTS = listOf("breakfast" to LocalTime.of(7, 45), "lunch" to LocalTime.of(13, 0), "snack" to LocalTime.of(16, 0), "dinner" to LocalTime.of(19, 30))

    /** Tags every meal must carry, from remembered facts. */
    fun requiredTags(facts: List<MemoryFact>): Set<String> {
        val text = facts.joinToString(" ") { it.text.lowercase() }
        return buildSet {
            if (Regex("""\b(vegetarian|vegan|no meat|don'?t eat meat)\b""").containsMatchIn(text)) add("vegetarian")
            if (Regex("""\b(no pork|don'?t eat pork|halal|kosher)\b""").containsMatchIn(text)) add("no_pork")
        }
    }

    fun options(all: List<MealTemplate>, meal: String, required: Set<String>, preferProtein: Boolean, diet: Set<String> = emptySet()): List<MealTemplate> =
        all.filter { it.meal == meal && it.tags.containsAll(required) && dev.avijit.orbithealth.coach.engine.mealAllowed(it, diet) }
            .sortedWith(compareBy({ if (preferProtein && "high_protein" !in it.tags) 1 else 0 }, { it.id }))

    fun day(
        all: List<MealTemplate>, date: LocalDate, facts: List<MemoryFact>, moves: List<MoveMeal>,
        swaps: Map<String, Int> = emptyMap(), preferProtein: Boolean = true, diet: Set<String> = emptySet(),
    ): List<MealSlot> {
        val required = requiredTags(facts)
        return SLOTS.map { (meal, time) ->
            val moved = moves.lastOrNull { it.date == date && it.meal == meal }?.let { m -> all.firstOrNull { it.id == m.mealTemplateId } }
            // A meal the coach moved in still has to pass the diet rules (else the plan's own pick stands).
            if (moved != null && dev.avijit.orbithealth.coach.engine.mealAllowed(moved, diet)) {
                val notes = listOf("Moved in by your coach") + dev.avijit.orbithealth.coach.engine.mealNotes(moved, diet)
                return@map MealSlot(meal, time, moved, notes.joinToString(" · "))
            }
            val opts = options(all, meal, required, preferProtein, diet)
            if (opts.isEmpty()) return@map MealSlot(meal, time, null, if (diet.isNotEmpty()) ASK_COACH else null)
            val pool = opts.take(maxOf(3, opts.size / 2))
            val i = ((date.toEpochDay() % pool.size + pool.size) % pool.size + (swaps["$date/$meal"] ?: 0)).toInt() % pool.size
            MealSlot(meal, time, pool[i], dev.avijit.orbithealth.coach.engine.mealNotes(pool[i], diet).joinToString(" · ").ifEmpty { null })
        }
    }
}

/** One shopping-list line: an ingredient and how many of the week's meals use it. */
data class ShoppingItem(val name: String, val meals: Int)

/**
 * The week's shopping list from its [MealTemplate]s (MealPlan.dc.html "Shopping list"): each meal's name split into
 * ingredients ("Chicken, rice and greens box" → chicken, rice, greens), counted across the week and grouped by aisle.
 * Templates carry no ingredient lists, so this is a guide, labelled as such on screen.
 */
object ShoppingList {
    val AISLES = listOf("Meat and fish", "Dairy and eggs", "Fruit and veg", "Bread, grains and pasta", "Tins and cupboard", "Other")

    private val AISLE_WORDS: Map<String, List<String>> = mapOf(
        "Meat and fish" to listOf("chicken", "beef", "turkey", "pork", "lamb", "ham", "bacon", "salmon", "tuna", "cod", "prawn", "kofta", "meatball", "jerky", "rasher"),
        "Dairy and eggs" to listOf("egg", "yoghurt", "cheese", "halloumi", "skyr", "milk", "cream", "mayo", "raita"),
        "Fruit and veg" to listOf("berries", "banana", "apple", "pineapple", "avocado", "veg", "greens", "spinach", "salad", "potato", "peas", "sweetcorn", "chilli", "edamame", "cauliflower", "veggie"),
        "Bread, grains and pasta" to listOf("oats", "porridge", "toast", "bread", "bagel", "wrap", "pitta", "rice", "noodle", "pasta", "grain", "rice cakes", "burrito"),
        "Tins and cupboard" to listOf("lentil", "bean", "chickpea", "hummus", "falafel", "honey", "walnut", "nuts", "peanut butter", "teriyaki", "curry", "tofu", "shake", "protein"),
    )

    private val DROP = setOf("with", "and", "on", "a", "of", "two", "three", "three-egg", "handful", "lighter", "full", "english", "box", "bowl", "pot", "traybake", "soup", "sandwich", "stir-fry", "jacket", "grilled", "baked", "smoked", "lean", "red", "black", "new", "boiled", "mixed", "sticks", "chop", "mash")

    /** The ingredients a meal name mentions (lower case, plain words). */
    fun ingredients(mealName: String): List<String> =
        mealName.lowercase(Locale.UK).replace(Regex("[()]"), ",").split(Regex(",| and | with | on ")).map { it.trim() }
            .map { part -> part.split(' ').filter { it.isNotBlank() && it !in DROP }.joinToString(" ") }
            .filter { it.isNotBlank() }

    fun aisleOf(ingredient: String): String =
        AISLE_WORDS.entries.firstOrNull { (_, words) -> words.any { ingredient.contains(it) } }?.key ?: "Other"

    /** Aisle → items (most used first), aisles in shop order, empty aisles left out. */
    fun build(meals: List<MealTemplate>): List<Pair<String, List<ShoppingItem>>> {
        val counts = meals.flatMap { m -> ingredients(m.name).distinct() }.groupingBy { it }.eachCount()
        val byAisle = counts.entries.groupBy({ aisleOf(it.key) }, { ShoppingItem(it.key.replaceFirstChar(Char::uppercase), it.value) })
        return AISLES.mapNotNull { a -> byAisle[a]?.sortedWith(compareByDescending<ShoppingItem> { it.meals }.thenBy { it.name })?.let { a to it } }
    }

    /** The week's planned meals (Monday to Sunday of [date]'s week) as [MealPlanner] picks them. */
    fun week(all: List<MealTemplate>, date: LocalDate, facts: List<MemoryFact>, moves: List<MoveMeal>, swaps: Map<String, Int> = emptyMap()): List<MealTemplate> {
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return (0L..6L).flatMap { i -> MealPlanner.day(all, monday.plusDays(i), facts, moves, swaps).mapNotNull { it.template } }
    }
}
