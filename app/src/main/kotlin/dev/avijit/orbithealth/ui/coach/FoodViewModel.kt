package dev.avijit.orbithealth.ui.coach

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.KcalGuide
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.coach.OpenFoodFacts
import dev.avijit.orbithealth.data.FoodEntry
import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.data.FoodTotals
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import java.time.Clock
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import dev.avijit.orbithealth.food.FoodGuess
import dev.avijit.orbithealth.food.FoodGuesser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

class FoodDeps(
    val day: (LocalDate) -> Flow<List<FoodEntry>>,
    val recents: Flow<List<FoodItem>>,
    val favourites: Flow<List<FoodItem>>,
    val settings: Flow<SettingsSnapshot>,
    /** The latest weigh-in (kg), for the guide's BMR; null falls back to the profile. */
    val latestKg: Flow<Double?> = flowOf(null),
    /** Average daily steps over the last week, for the activity factor; null when unknown. */
    val avgSteps: suspend () -> Int? = { null },
    val log: suspend (FoodItem, Meal, LocalDate, String?) -> Unit,
    val addWater: suspend (Int, LocalDate) -> Unit,
    val delete: suspend (Long) -> Unit,
    val setFavourite: suspend (FoodItem, Boolean) -> Unit,
    /** Open Food Facts; called only from the user's "Scan barcode" tap. */
    val lookup: suspend (String) -> OpenFoodFacts.Lookup = { OpenFoodFacts.Lookup.Failed },
    val clock: Clock,
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Guesses kcal for an entry saved without any (paired server first, then the phone's own table). */
    val guesser: FoodGuesser = FoodGuesser(),
    /** Saves an entry whose kcal and macros were guessed (marked estimated). */
    val logEstimated: suspend (FoodItem, Meal, LocalDate) -> Unit = { i, m, d -> log(i, m, d, null) },
    /** Minute ticks: the Food tab's view model outlives midnight, so "today" follows them. */
    val now: Flow<java.time.Instant> = dev.avijit.orbithealth.ui.today.minuteTicks(clock),
    /** Where a save runs: one that outlives the screen (the app's scope), so leaving mid-guess still logs the food. */
    val outlive: kotlinx.coroutines.CoroutineScope? = null,
)

/** The add form. Numbers are typed text; only the name is required. */
data class FoodDraft(
    val name: String = "",
    val portion: String = "",
    val kcal: String = "",
    val protein: String = "",
    val carbs: String = "",
    val fat: String = "",
    val barcode: String? = null,
    /** The guess "Edit" copied into the number fields; saved as an estimate while its kcal is left as it was. */
    val estimate: FoodGuess? = null,
) {
    val canSave: Boolean get() = name.isNotBlank()
    fun toItem() = FoodItem(
        name.trim(), portion.trim().ifEmpty { "1 portion" },
        FoodMath.int(kcal), FoodMath.num(protein), FoodMath.num(carbs), FoodMath.num(fat),
    )

    companion object {
        fun of(i: FoodItem, barcode: String? = null) = FoodDraft(
            i.name, i.portion, i.kcal?.toString().orEmpty(), FoodMath.fmt(i.proteinG), FoodMath.fmt(i.carbsG), FoodMath.fmt(i.fatG), barcode,
        )
    }
}

/** The form's kcal guess while the kcal field is empty. [settled]: the server (if any) has had its say. */
sealed interface GuessState {
    data object None : GuessState
    data object Guessing : GuessState
    data class Guessed(val guess: FoodGuess, val settled: Boolean) : GuessState
    data object Unknown : GuessState
}

sealed interface LookupStatus {
    data object Idle : LookupStatus
    data object Looking : LookupStatus
    data class Found(val name: String) : LookupStatus
    data object NotFound : LookupStatus
    data object Failed : LookupStatus
}

data class FoodUiState(
    val loaded: Boolean = false,
    val today: LocalDate = LocalDate.EPOCH,
    val meal: Meal = Meal.SNACK,
    val entries: List<FoodEntry> = emptyList(),
    val totals: FoodTotals = FoodTotals(0, 0.0, 0.0, 0.0, 0, 0),
    val guide: KcalGuide.Guide? = null,
    val recents: List<FoodItem> = emptyList(),
    val favourites: List<FoodItem> = emptyList(),
    val draft: FoodDraft = FoodDraft(),
    val lookup: LookupStatus = LookupStatus.Idle,
    val guess: GuessState = GuessState.None,
    val saving: Boolean = false,
    /** Shown briefly after a one-tap re-log ("Porridge added to breakfast"). */
    val toast: String? = null,
)

object FoodMath {
    fun num(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0 }
    fun int(s: String): Int? = num(s)?.let { Math.round(it).toInt() }
    fun fmt(d: Double?): String = d?.let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.1f".format(java.util.Locale.UK, it) }.orEmpty()

    /** The kcal guide from settings, or null without a height (it needs one). */
    fun guide(s: SettingsSnapshot, latestKg: Double?, avgSteps: Int?, today: LocalDate): KcalGuide.Guide? {
        val p = s.profile ?: return null
        val age = s.birthDate?.let { Period.between(it, today).years } ?: p.age
        return KcalGuide.daily(latestKg ?: p.weightKg.toDouble(), p.heightCm.toDouble(), age, p.sex, avgSteps, s.coachGoals.kinds)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FoodViewModel(private val deps: FoodDeps, initialMeal: Meal?) : ViewModel() {
    /** The day right now: read at log time, so a screen kept open past midnight logs to the new day. */
    private fun today(): LocalDate = deps.clock.instant().atZone(deps.zone).toLocalDate()
    private val days = deps.now.onStart { emit(deps.clock.instant()) }.map { it.atZone(deps.zone).toLocalDate() }.distinctUntilChanged()
    private val ui = MutableStateFlow(
        FoodUiState(today = today(), meal = initialMeal?.takeIf { it != Meal.WATER } ?: Meal.SNACK),
    )
    private val avgSteps = MutableStateFlow<Int?>(null)
    private var mealChosen = initialMeal != null && initialMeal != Meal.WATER

    val state: StateFlow<FoodUiState> = combine(
        ui, days.flatMapLatest { d -> deps.day(d).map { d to it } }, combine(deps.recents, deps.favourites) { r, f -> r to f }, deps.settings, combine(deps.latestKg, avgSteps) { k, st -> k to st },
    ) { u, (today, entries), (recents, favs), s, (kg, steps) ->
        val meal = if (mealChosen) u.meal else Meal.around(deps.clock.instant().atZone(deps.zone).toLocalTime(), s.coachGoals.wakeTime)
        u.copy(
            loaded = true, today = today, meal = meal, entries = entries, totals = FoodTotals.of(entries),
            guide = FoodMath.guide(s, kg, steps, today), recents = recents, favourites = favs,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ui.value)

    init {
        viewModelScope.launch { avgSteps.value = runCatching { deps.avgSteps() }.getOrNull() }
    }

    fun chooseMeal(m: Meal) { if (m == Meal.WATER) return; mealChosen = true; ui.update { it.copy(meal = m) } }
    fun edit(d: FoodDraft) {
        val old = ui.value.draft
        ui.update { it.copy(draft = d) }
        if (d.name != old.name || d.portion != old.portion || d.kcal.isBlank() != old.kcal.isBlank()) refreshGuess(d)
    }

    private var guessJob: Job? = null

    /** The phone's guess at once, then (after a pause in typing) the server's, while the kcal field is empty. */
    private fun refreshGuess(d: FoodDraft) {
        guessJob?.cancel()
        if (d.name.isBlank() || d.kcal.isNotBlank()) { ui.update { it.copy(guess = GuessState.None) }; return }
        guessJob = viewModelScope.launch {
            val local = deps.guesser.local(d.name, d.portion)
            ui.update { it.copy(guess = local?.let { g -> GuessState.Guessed(g, settled = false) } ?: GuessState.Guessing) }
            delay(GUESS_PAUSE_MS)
            val server = deps.guesser.server(d.name, d.portion, state.value.meal)
            ui.update { s ->
                if (s.draft.name != d.name || s.draft.portion != d.portion || s.draft.kcal.isNotBlank()) s
                else s.copy(guess = (server ?: local)?.let { g -> GuessState.Guessed(g, settled = true) } ?: GuessState.Unknown)
            }
        }
    }

    /** "Edit" on the guess: its numbers go into the fields for the user to change. */
    fun useGuess() {
        val g = (ui.value.guess as? GuessState.Guessed)?.guess ?: return
        guessJob?.cancel()
        ui.update {
            val d = it.draft
            it.copy(
                guess = GuessState.None,
                draft = d.copy(
                    kcal = g.kcal.toString(), protein = d.protein.ifBlank { FoodMath.fmt(g.proteinG) },
                    carbs = d.carbs.ifBlank { FoodMath.fmt(g.carbsG) }, fat = d.fat.ifBlank { FoodMath.fmt(g.fatG) }, estimate = g,
                ),
            )
        }
    }

    /**
     * Logs the form. Typed kcal always wins; with none, the guess is saved and marked estimated (the form's settled
     * guess, or one made now); when nothing can be guessed the entry is saved without kcal.
     */
    fun save() {
        // The form lives in [ui] (the combined state can lag a keystroke behind); the meal in the combined state.
        val st = ui.value
        if (!st.draft.canSave || st.saving) return
        val d = st.draft
        val meal = state.value.meal
        ui.update { it.copy(saving = true) }
        // The day is fixed at the tap: a guess that takes a while (or a screen left meanwhile) still logs it there.
        val day = today()
        (deps.outlive ?: viewModelScope).launch {
            try {
                val typed = d.toItem()
                var guess: FoodGuess? = null
                val item = if (d.kcal.isNotBlank()) {
                    if (d.estimate != null && typed.kcal == d.estimate.kcal) guess = d.estimate
                    typed
                } else {
                    val ready = (st.guess as? GuessState.Guessed)?.takeIf { it.settled && it.guess.kcal > 0 }?.guess
                    guessJob?.cancel()
                    guess = ready ?: run {
                        ui.update { it.copy(guess = GuessState.Guessing) }
                        deps.guesser.guess(d.name, d.portion, meal)
                    }
                    guess?.let { g -> typed.copy(kcal = g.kcal, proteinG = typed.proteinG ?: g.proteinG, carbsG = typed.carbsG ?: g.carbsG, fatG = typed.fatG ?: g.fatG) } ?: typed
                }
                if (guess != null) deps.logEstimated(item, meal, day) else deps.log(item, meal, day, d.barcode)
                val added = "${item.name} added to ${meal.label.lowercase()}"
                val toast = when {
                    guess != null -> "$added · ${guess.label}"
                    item.kcal == null -> "$added. $UNKNOWN"
                    else -> added
                }
                ui.update { it.copy(draft = FoodDraft(), lookup = LookupStatus.Idle, guess = GuessState.None, toast = toast) }
            } finally {
                ui.update { it.copy(saving = false) }
            }
        }
    }

    /** One tap from recents or favourites: logged straight to the chosen meal. */
    fun relog(i: FoodItem) {
        val meal = state.value.meal
        viewModelScope.launch {
            deps.log(i, meal, today(), null)
            ui.update { it.copy(toast = "${i.name} added to ${meal.label.lowercase()}") }
        }
    }

    fun water() { viewModelScope.launch { deps.addWater(dev.avijit.orbithealth.data.FoodRepository.GLASS_ML, today()) } }
    fun delete(e: FoodEntry) { viewModelScope.launch { deps.delete(e.id) } }
    fun favourite(i: FoodItem, on: Boolean) { viewModelScope.launch { deps.setFavourite(i, on) } }
    companion object {
        /** How long typing must pause before the server is asked for a guess. */
        const val GUESS_PAUSE_MS = 900L
        const val UNKNOWN = "Couldn't guess this one — add kcal if you know it"
    }

    fun clearToast() { ui.update { it.copy(toast = null) } }

    /** After a scan: asks Open Food Facts about [barcode] (the user's explicit tap), filling the form when found. */
    fun lookUp(barcode: String) {
        if (!OpenFoodFacts.isBarcode(barcode.trim())) { ui.update { it.copy(lookup = LookupStatus.NotFound) }; return }
        ui.update { it.copy(lookup = LookupStatus.Looking) }
        viewModelScope.launch {
            when (val r = deps.lookup(barcode)) {
                is OpenFoodFacts.Lookup.Found -> ui.update { it.copy(draft = FoodDraft.of(r.item, r.barcode), lookup = LookupStatus.Found(r.item.name)) }
                OpenFoodFacts.Lookup.NotFound -> ui.update { it.copy(lookup = LookupStatus.NotFound, draft = it.draft.copy(barcode = barcode)) }
                OpenFoodFacts.Lookup.Failed -> ui.update { it.copy(lookup = LookupStatus.Failed) }
            }
        }
    }
}
