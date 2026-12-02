package dev.avijit.orbithealth.ui.food

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.data.PhotoLogItem
import dev.avijit.orbithealth.server.ModelError
import dev.avijit.orbithealth.server.ModelTimeout
import dev.avijit.orbithealth.server.NoLookup
import dev.avijit.orbithealth.server.NoModel
import dev.avijit.orbithealth.server.NoVision
import dev.avijit.orbithealth.server.NotPaired
import dev.avijit.orbithealth.server.RateLimited
import dev.avijit.orbithealth.server.ServerOutdated
import dev.avijit.orbithealth.server.ServerUnreachable
import dev.avijit.orbithealth.sync.FoodEstimateResponse
import dev.avijit.orbithealth.sync.FoodLookupResponse
import dev.avijit.orbithealth.sync.Per100gDto
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the photo flow needs: the paired server and the food log. Faked in tests. */
class PhotoEstimateDeps(
    /** True when an Orbit Server is paired. */
    val paired: suspend () -> Boolean,
    /** Sends the prepared JPEG (no EXIF) with the hint and meal; throws the server's errors (NoModel, NoVision, ...). */
    val estimate: suspend (jpeg: ByteArray, hint: String?, meal: Meal) -> FoodEstimateResponse,
    /** "Describe it": sends a meal description (no photo); throws the same errors, plus ServerOutdated. */
    val estimateText: suspend (description: String, meal: Meal) -> FoodEstimateResponse = { _, _ -> throw ServerOutdated() },
    /** Per-100 g values for a renamed or added item (only when the estimate said lookups are available). */
    val lookup: suspend (name: String) -> FoodLookupResponse,
    /** Saves the confirmed items; called once, on Log. */
    val log: suspend (List<PhotoLogItem>, Meal, LocalDate) -> Unit,
    val clock: Clock,
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** The guided flow: take or pick a photo, then what I see → how much → the result, then Log. */
enum class PhotoStep { CAPTURE, SENDING, SEE, HOW_MUCH, RESULT }

/** Why the flow can't go on; each one offers manual entry instead (no dead end). */
enum class PhotoBlocker { NOT_PAIRED, NO_MODEL, NO_VISION, OFFLINE, SERVER_OUTDATED }

/** Where the estimate starts from: a photo ("Snap your plate") or a few words ("Describe it"). */
enum class EstimateSource { PHOTO, TEXT }

/** How an item's grams were decided; saved on each entry so estimate error can be learned later. */
enum class GramsBasis { ESTIMATED, EDITED, WEIGHED }

/**
 * One food in the flow. [per100g] null: an added item with no database match, so the user types its [manualKcal].
 * [hidden]: a fat or sauce the dish implies (shown as a toggle, [included] says whether it counts).
 */
data class PhotoItem(
    val key: Int,
    val name: String,
    val originalName: String,
    val hidden: Boolean = false,
    val included: Boolean = true,
    val per100g: Per100gDto?,
    val per100gSource: String,
    val estimatedGrams: Double?,
    val low: Double?,
    val high: Double?,
    val grams: Double,
    val basis: GramsBasis = GramsBasis.ESTIMATED,
    /** "I weighed it": the grams field takes an exact weight. */
    val weighing: Boolean = false,
    val manualKcal: String = "",
    val added: Boolean = false,
) {
    val renamed: Boolean get() = !added && name.trim() != originalName
    /** "likely 110–200 g" */
    val likely: String? get() = if (low != null && high != null && high > low) "likely ${low.roundToInt()}–${high.roundToInt()} g" else null
}

data class PhotoUiState(
    val step: PhotoStep = PhotoStep.CAPTURE,
    val source: EstimateSource = EstimateSource.PHOTO,
    /** "Describe it": what the user typed ("two eggs on toast with butter and a latte"). */
    val description: String = "",
    val meal: Meal = Meal.LUNCH,
    val hint: String = "",
    /** The prepared photo, for the thumbnail (memory only; never written to disk). */
    val photo: ByteArray? = null,
    val items: List<PhotoItem> = emptyList(),
    val question: String? = null,
    val options: List<String> = emptyList(),
    val answer: String? = null,
    val imageQuality: String = "ok",
    val lookupAvailable: Boolean = false,
    val blocker: PhotoBlocker? = null,
    val error: String? = null,
    val busy: Boolean = false,
    val logged: Boolean = false,
) {
    val visibleItems: List<PhotoItem> get() = items.filter { !it.hidden }
    val hiddenItems: List<PhotoItem> get() = items.filter { it.hidden }
    val counted: List<PhotoItem> get() = items.filter { it.included }
    /** Step 2 can be confirmed once every counted item has a way to get its kcal. */
    val canConfirm: Boolean get() = counted.isNotEmpty() && counted.all { it.per100g != null || PhotoMath.manualKcal(it) != null }
}

/** The numbers, computed on the phone from per-100 g × grams (no second model call). */
object PhotoMath {
    data class Nutrition(val kcal: Double, val proteinG: Double?, val carbsG: Double?, val fatG: Double?)
    data class Totals(val kcal: Int, val low: Int, val high: Int, val proteinG: Double, val carbsG: Double, val fatG: Double, val allWeighed: Boolean)

    fun manualKcal(i: PhotoItem): Int? = i.manualKcal.trim().toIntOrNull()?.takeIf { it in 0..10_000 }

    fun nutrition(i: PhotoItem): Nutrition {
        val p = i.per100g ?: return Nutrition((manualKcal(i) ?: 0).toDouble(), null, null, null)
        val k = i.grams / 100
        return Nutrition(p.kcal * k, p.proteinG * k, p.carbsG * k, p.fatG * k)
    }

    /**
     * The best guess and its range over the counted items: a weighed item or a typed kcal is exact; a kept estimate
     * uses the model's gram bounds; an edited one keeps the same relative bounds around the new grams.
     */
    fun totals(items: List<PhotoItem>): Totals {
        val counted = items.filter { it.included }
        var kcal = 0.0; var low = 0.0; var high = 0.0
        for (i in counted) {
            val n = nutrition(i).kcal
            kcal += n
            val p = i.per100g
            val est = i.estimatedGrams
            if (p == null || i.basis == GramsBasis.WEIGHED || est == null || est <= 0 || i.low == null || i.high == null) {
                low += n; high += n
            } else {
                val lowG = i.grams * (i.low / est); val highG = i.grams * (i.high / est)
                low += p.kcal * lowG / 100; high += p.kcal * highG / 100
            }
        }
        return Totals(
            kcal.roundToInt(), low.roundToInt(), high.roundToInt(),
            counted.sumOf { nutrition(it).proteinG ?: 0.0 }, counted.sumOf { nutrition(it).carbsG ?: 0.0 }, counted.sumOf { nutrition(it).fatG ?: 0.0 },
            allWeighed = counted.isNotEmpty() && counted.all { it.basis == GramsBasis.WEIGHED || it.per100g == null },
        )
    }

    /** "about 640 kcal · 520–780", or "640 kcal · from your weights" when everything was weighed. */
    fun headline(t: Totals): String =
        if (t.allWeighed || t.low == t.high) "${t.kcal} kcal · from your weights" else "about ${t.kcal} kcal · ${t.low}–${t.high}"

    /** What gets saved for an item. */
    fun logItem(i: PhotoItem): PhotoLogItem {
        val n = nutrition(i)
        val g = i.grams.roundToInt()
        return PhotoLogItem(
            FoodItem(i.name.trim(), "$g g", n.kcal.roundToInt(), n.proteinG?.r1(), n.carbsG?.r1(), n.fatG?.r1()),
            i.grams, i.basis.name, i.estimatedGrams,
        )
    }

    private fun Double.r1() = Math.round(this * 10) / 10.0
}

/**
 * The photo flow. Nothing is saved until [log]; back steps through the flow. Grams start at the model's best guess so
 * the paved path is "Looks right" → "Confirm" → "Log". Renamed and added items are looked up on the server when it has
 * a food database; otherwise a renamed item keeps the model's values and an added one asks for its kcal.
 */
class PhotoEstimateViewModel(
    private val deps: PhotoEstimateDeps,
    meal: Meal,
    scope: CoroutineScope? = null,
    source: EstimateSource = EstimateSource.PHOTO,
) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope
    private val ui = MutableStateFlow(PhotoUiState(meal = meal.takeIf { it != Meal.WATER } ?: Meal.SNACK, source = source))
    val state: StateFlow<PhotoUiState> = ui.asStateFlow()
    private var nextKey = 0

    init {
        this.scope.launch {
            val paired = runCatching { deps.paired() }.getOrDefault(false)
            if (!paired) ui.update { it.copy(blocker = PhotoBlocker.NOT_PAIRED) }
        }
    }

    fun setHint(h: String) = ui.update { it.copy(hint = h.take(300)) }

    /** A prepared photo (see PhotoPrep): sends it for an estimate. */
    fun onPhoto(jpeg: ByteArray) {
        ui.update { it.copy(photo = jpeg, step = PhotoStep.SENDING, error = null) }
        send(jpeg, ui.value.hint)
    }

    fun onPhotoFailed() = ui.update { it.copy(step = PhotoStep.CAPTURE, error = "Couldn't read that photo. Try another one.") }

    fun setDescription(d: String) = ui.update { it.copy(description = d.take(MAX_DESCRIPTION)) }

    /** "Describe it": sends the description for an estimate (the same three steps follow, without a photo). */
    fun describe() {
        val d = ui.value.description.trim()
        if (d.isEmpty() || ui.value.step == PhotoStep.SENDING) return
        ui.update { it.copy(step = PhotoStep.SENDING, error = null) }
        sendText(d)
    }

    private fun send(jpeg: ByteArray, hint: String?) = request { deps.estimate(jpeg, hint?.trim()?.ifEmpty { null }, ui.value.meal) }

    private fun sendText(description: String) = request { deps.estimateText(description, ui.value.meal) }

    private fun request(call: suspend () -> FoodEstimateResponse) {
        scope.launch {
            try {
                val r = call()
                apply(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = ui.value.source == EstimateSource.TEXT
                val blocker = when (e) {
                    is NoModel -> PhotoBlocker.NO_MODEL
                    is NoVision -> PhotoBlocker.NO_VISION
                    is NotPaired -> PhotoBlocker.NOT_PAIRED
                    is ServerOutdated -> PhotoBlocker.SERVER_OUTDATED
                    // Describing is quick to redo by hand: offline goes straight to the manual-entry sheet.
                    is ServerUnreachable -> if (text) PhotoBlocker.OFFLINE else null
                    else -> null
                }
                ui.update { it.copy(step = PhotoStep.CAPTURE, blocker = blocker, error = if (blocker == null) errorText(e) else null, busy = false) }
            }
        }
    }

    private fun apply(r: FoodEstimateResponse) {
        val items = r.items.map { i ->
            PhotoItem(
                key = nextKey++, name = i.name, originalName = i.name, hidden = !i.visible, per100g = i.per100g, per100gSource = i.per100gSource,
                estimatedGrams = i.grams, low = i.gramsLow, high = i.gramsHigh, grams = i.grams,
            )
        }
        ui.update {
            it.copy(
                step = PhotoStep.SEE, items = items, question = r.clarifyingQuestion?.text, options = r.clarifyingQuestion?.options.orEmpty(),
                answer = null, imageQuality = r.imageQuality, lookupAvailable = r.lookupAvailable, error = null, busy = false,
            )
        }
    }

    // ---- step 1: what I see ----

    fun rename(key: Int, name: String) = edit(key) { it.copy(name = name.take(80)) }
    fun remove(key: Int) = ui.update { s -> s.copy(items = s.items.filterNot { it.key == key }) }
    fun toggleHidden(key: Int) = edit(key) { it.copy(included = !it.included) }

    /** "+ add something I missed": no estimate, 100 g to start, values from the lookup or typed kcal. */
    fun add(name: String) {
        val n = name.trim().take(80)
        if (n.isEmpty()) return
        ui.update { s ->
            s.copy(items = s.items + PhotoItem(nextKey++, n, n, per100g = null, per100gSource = "manual", estimatedGrams = null, low = null, high = null, grams = 100.0, added = true))
        }
    }

    /** A clarifying answer is sent back with the hint (or the description) for one more estimate. */
    fun answer(option: String) {
        val s = ui.value
        if (s.source == EstimateSource.TEXT) {
            val d = listOfNotNull(s.description.trim().ifEmpty { null }, s.question?.let { "$it $option" }).joinToString(". ").take(MAX_DESCRIPTION)
            ui.update { it.copy(answer = option, step = PhotoStep.SENDING) }
            sendText(d)
            return
        }
        val photo = s.photo ?: return
        val hint = listOfNotNull(s.hint.trim().ifEmpty { null }, s.question?.let { "$it $option" }).joinToString(". ")
        ui.update { it.copy(answer = option, step = PhotoStep.SENDING) }
        send(photo, hint)
    }

    /** "Looks right": looks renamed and added items up (when the server can), then step 2. */
    fun looksRight() {
        val s = ui.value
        if (s.counted.isEmpty() && s.items.isEmpty()) return
        val toLook = s.items.filter { it.renamed || (it.added && it.per100g == null) }
        if (!s.lookupAvailable || toLook.isEmpty()) {
            ui.update { it.copy(step = PhotoStep.HOW_MUCH) }
            return
        }
        ui.update { it.copy(busy = true) }
        scope.launch {
            val found = coroutineScope {
                toLook.map { i -> async { i.key to runCatching { deps.lookup(i.name.trim()) }.getOrNull() } }.awaitAll()
            }.toMap()
            ui.update { st ->
                st.copy(
                    busy = false, step = PhotoStep.HOW_MUCH,
                    items = st.items.map { i ->
                        val r = found[i.key]?.takeIf { it.found && it.per100g != null } ?: return@map i
                        i.copy(per100g = r.per100g, per100gSource = "usda", originalName = if (i.renamed) i.name.trim() else i.originalName)
                    },
                )
            }
        }
    }

    // ---- step 2: how much ----

    fun step(key: Int, deltaG: Double) = edit(key) { it.copy(grams = (it.grams + deltaG).coerceIn(0.0, 3000.0), basis = edited(it)) }

    /** ½×, 1×, 1.5× of the model's guess (or of 100 g for an added item). */
    fun portion(key: Int, factor: Double) = edit(key) {
        val base = it.estimatedGrams ?: 100.0
        val g = (base * factor).coerceIn(0.0, 3000.0)
        it.copy(grams = g, basis = if (factor == 1.0 && it.estimatedGrams != null) GramsBasis.ESTIMATED else edited(it))
    }

    /** Typed grams; in "I weighed it" mode they are a measured weight. */
    fun typeGrams(key: Int, text: String) = edit(key) {
        val g = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { v -> v in 0.0..3000.0 } ?: return@edit it
        it.copy(grams = g, basis = if (it.weighing) GramsBasis.WEIGHED else GramsBasis.EDITED)
    }

    fun setWeighing(key: Int, on: Boolean) = edit(key) { it.copy(weighing = on, basis = if (!on && it.basis == GramsBasis.WEIGHED) GramsBasis.EDITED else it.basis) }

    fun setManualKcal(key: Int, text: String) = edit(key) { it.copy(manualKcal = text.filter(Char::isDigit).take(5)) }

    fun confirm() {
        if (ui.value.canConfirm) ui.update { it.copy(step = PhotoStep.RESULT) }
    }

    // ---- step 3 ----

    fun chooseMeal(m: Meal) { if (m != Meal.WATER) ui.update { it.copy(meal = m) } }

    /** Saves the counted items (source PHOTO_ESTIMATE, each with its grams' basis). The only write in the flow. */
    fun log(onDone: () -> Unit) {
        val s = ui.value
        if (s.busy || s.logged) return
        ui.update { it.copy(busy = true) }
        scope.launch {
            try {
                deps.log(s.counted.map(PhotoMath::logItem), s.meal, deps.clock.instant().atZone(deps.zone).toLocalDate())
                ui.update { it.copy(busy = false, logged = true) }
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(busy = false, error = "Couldn't save. Try again.") }
            }
        }
    }

    /** Back: one step at a time. False when the flow should close. */
    fun back(): Boolean {
        val s = ui.value
        val prev = when (s.step) {
            PhotoStep.RESULT -> PhotoStep.HOW_MUCH
            PhotoStep.HOW_MUCH -> PhotoStep.SEE
            PhotoStep.SEE -> PhotoStep.CAPTURE
            PhotoStep.SENDING, PhotoStep.CAPTURE -> return false
        }
        ui.update { it.copy(step = prev, items = if (prev == PhotoStep.CAPTURE) emptyList() else it.items, photo = if (prev == PhotoStep.CAPTURE) null else it.photo) }
        return true
    }

    fun dismissError() = ui.update { it.copy(error = null) }

    companion object {
        /** The server reads at most 300 characters of a description. */
        const val MAX_DESCRIPTION = 300
    }

    private fun edited(i: PhotoItem) = if (i.weighing) GramsBasis.WEIGHED else GramsBasis.EDITED

    private fun edit(key: Int, f: (PhotoItem) -> PhotoItem) = ui.update { s -> s.copy(items = s.items.map { if (it.key == key) f(it) else it }) }

    private fun errorText(e: Exception): String = when (e) {
        is ModelTimeout -> "Your server's model took too long. Try again in a moment."
        is ModelError -> if (e.hint != null) dev.avijit.orbithealth.ui.agent.AgentSyncCopy.MODEL_ERROR_ZDR
            else if (ui.value.source == EstimateSource.TEXT) "Your server's model couldn't estimate that. Try different words, or enter it by hand."
            else "Your server's model couldn't read that photo. Try again, or enter it by hand."
        is RateLimited -> if (ui.value.source == EstimateSource.TEXT) "That's a lot of estimates in a minute. Try again shortly."
            else "That's a lot of photos in a minute. Try again shortly."
        is ServerUnreachable -> "Can't reach your Orbit Server. Check it's running, or enter it by hand."
        is NoLookup -> "Your server has no food database."
        else -> "Something went wrong. Try again, or enter it by hand."
    }
}
