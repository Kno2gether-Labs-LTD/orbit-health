package dev.avijit.orbithealth.ui.coach

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.data.FoodEntry
import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.ui.components.DangerButton
import dev.avijit.orbithealth.ui.components.EstimateBadge
import dev.avijit.orbithealth.ui.design.CoachSecondary
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitSheet
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.Symbol
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.design.CoachPrimary
import dev.avijit.orbithealth.ui.components.livingEnter
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.delay

private val nf = NumberFormat.getIntegerInstance(Locale.UK)

/**
 * Food log: today's kcal against the guide (labelled a guide) and water, the meal picker (pre-chosen by the time
 * or the reminder), one-tap re-log from favourites and recents, then the add form (a name is enough; numbers are
 * optional) with an opt-in barcode lookup, and today's entries by meal.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FoodScreen(
    vm: FoodViewModel,
    /** Null on the Food tab (no Back). */
    onBack: (() -> Unit)?,
    /**
     * SLOT for the food-photo lane: "Snap your plate" opens its PhotoEstimateScreen. Null hides the tile until that
     * lane wires it in OrbitNavHost (`onPhoto = { navController.navigate(...) }`).
     */
    onPhoto: (() -> Unit)? = null,
    /** "Describe it": the same estimate flow from a few words (no photo). Null hides the tile. */
    onDescribe: (() -> Unit)? = null,
    /** 0.9 modes: "Prove this meal" for the chosen meal (a proof photo judged on the user's server). Null hides it. */
    onProve: ((dev.avijit.orbithealth.coach.Meal) -> Unit)? = null,
) {
    val st by vm.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<FoodEntry?>(null) }
    var numbers by rememberSaveable { mutableStateOf(false) }
    val scan = rememberBarcodeScanner(onResult = { it?.let(vm::lookUp) })
    LaunchedEffect(st.toast) { if (st.toast != null) { delay(2200); vm.clearToast() } }

    CoachScaffold("Food", "Your ", "plate", onBack = onBack, asTab = onBack == null) {
        if (!st.loaded) return@CoachScaffold
        // The lazy thumb: the three fastest ways to log, first and big.
        Row(Modifier.padding(top = 16.dp).fillMaxWidth().livingEnter(20), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // ── SLOT: "Snap your plate" (food-photo lane). Keep this tile first; it calls onPhoto. ──
            if (onPhoto != null) {
                QuickTile(OrbitSymbol.Camera, "Snap your plate", OrbitPalette.Pink, onPhoto, Modifier.weight(1f))
            }
            if (onDescribe != null) {
                QuickTile(OrbitSymbol.Doc, "Describe it", OrbitPalette.Pink, onDescribe, Modifier.weight(1f))
            }
            // ── end SLOT ──
            QuickTile(OrbitSymbol.Barcode, "Scan barcode", OrbitPalette.ActivityB, scan, Modifier.weight(1f))
            QuickTile(OrbitSymbol.Drop, "Glass of water", OrbitPalette.Spo2A, vm::water, Modifier.weight(1f))
        }
        TotalsCard(st, vm::water, Modifier.padding(top = 14.dp).livingEnter(40))

        CoachLabel("Log to")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Meal.BREAKFAST, Meal.LUNCH, Meal.DINNER, Meal.SNACK).forEach { m ->
                ChoicePill(m.label, st.meal == m, { vm.chooseMeal(m) }, hue = OrbitPalette.ActivityB)
            }
        }

        AnimatedVisibility(st.toast != null) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol(OrbitSymbol.Check, size = 16.dp, strokeWidth = 2f, tint = OrbitPalette.Optimal)
                Spacer(Modifier.width(8.dp))
                Text(st.toast.orEmpty(), style = OrbitTypography.Meta.copy(color = OrbitPalette.Optimal))
            }
        }

        if (st.favourites.isNotEmpty() || st.recents.isNotEmpty()) {
            CoachLabel("One tap to log again")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val favKeys = st.favourites.map { it.name to it.portion }.toSet()
                (st.favourites + st.recents.filter { (it.name to it.portion) !in favKeys }).take(10).forEach { i ->
                    ChoicePill((if ((i.name to i.portion) in favKeys) "★ " else "") + i.name, false, { vm.relog(i) })
                }
            }
        }

        CoachLabel("Something new")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CoachField(st.draft.name, { vm.edit(st.draft.copy(name = it)) }, "What was it?", "Food name", Modifier.fillMaxWidth())
            CoachField(st.draft.portion, { vm.edit(st.draft.copy(portion = it)) }, "Portion, e.g. 1 bowl", "Portion", Modifier.fillMaxWidth(), imeAction = ImeAction.Done)
            GuessLine(st.guess, onEdit = { vm.useGuess(); numbers = true })
            if (numbers || st.draft.kcal.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CoachField(st.draft.kcal, { vm.edit(st.draft.copy(kcal = it)) }, "kcal", "Calories", Modifier.weight(1f), numeric = true)
                    CoachField(st.draft.protein, { vm.edit(st.draft.copy(protein = it)) }, "Protein g", "Protein in grams", Modifier.weight(1f), numeric = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CoachField(st.draft.carbs, { vm.edit(st.draft.copy(carbs = it)) }, "Carbs g", "Carbohydrate in grams", Modifier.weight(1f), numeric = true)
                    CoachField(st.draft.fat, { vm.edit(st.draft.copy(fat = it)) }, "Fat g", "Fat in grams", Modifier.weight(1f), numeric = true, imeAction = ImeAction.Done)
                }
            } else {
                CoachSecondary("Add kcal and macros (optional)", { numbers = true }, Modifier.fillMaxWidth())
            }
        }
        CoachPrimary(
            "Log to ${st.meal.label.lowercase()}", vm::save, Modifier.padding(top = 12.dp).fillMaxWidth(),
            enabled = st.draft.canSave, busy = st.saving, busyText = "Guessing kcal…",
        )
        if (onProve != null && st.meal != dev.avijit.orbithealth.coach.Meal.WATER) {
            CoachSecondary("Prove this meal", { onProve(st.meal) }, Modifier.padding(top = 8.dp).fillMaxWidth())
        }

        // The only network call in the coach, and only on the Scan barcode tile's tap.
        Text(
            when (val l = st.lookup) {
                LookupStatus.Idle -> "Scanning looks the barcode up on Open Food Facts. Only the barcode is sent."
                LookupStatus.Looking -> "Asking Open Food Facts…"
                is LookupStatus.Found -> "Found “${l.name}”. Check the portion, then log it."
                LookupStatus.NotFound -> "Open Food Facts doesn't know that one. Type it in instead."
                LookupStatus.Failed -> "Couldn't reach Open Food Facts. Type it in instead."
            },
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp),
        )
        // Photo with your Orbit agent: its own guided flow (ui/food/PhotoEstimateScreen), self-contained.
        if (onPhoto != null) {
            CoachSecondary("Photo with your Orbit agent", onPhoto, Modifier.padding(top = 10.dp).fillMaxWidth())
        }

        if (st.entries.isNotEmpty()) {
            CoachLabel("Today")
            ListCard {
                st.entries.filter { it.meal != Meal.WATER }.sortedBy { it.meal.ordinal }.forEachIndexed { i, e ->
                    ListRow(
                        e.item.name, first = i == 0, caption = "${e.meal.label} · ${e.item.portion}",
                        value = e.item.kcal?.let { (if (e.estimated) "≈ " else "") + "${nf.format(it)} kcal" } ?: "—", chevron = true,
                    ) { open = e }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    open?.let { e ->
        val fav = st.favourites.any { it.name == e.item.name && it.portion == e.item.portion }
        OrbitSheet(title = e.item.name, kicker = "${e.meal.label} · ${e.item.portion}", onDismiss = { open = null }) {
            Text(FoodCopy.macros(e.item), style = OrbitTypography.Lead)
            CoachPrimary("Log again to ${st.meal.label.lowercase()}", { vm.relog(e.item); open = null }, Modifier.padding(top = 18.dp).fillMaxWidth())
            CoachSecondary(if (fav) "Remove from favourites" else "Add to favourites", { vm.favourite(e.item, !fav); open = null }, Modifier.padding(top = 8.dp).fillMaxWidth())
            DangerButton("Delete this entry", { vm.delete(e); open = null }, Modifier.padding(top = 8.dp).fillMaxWidth())
        }
    }
}

/** The kcal guess under the form while kcal is empty: "≈ 420 kcal · estimate" with Edit, or why there is none. */
@Composable
private fun GuessLine(guess: GuessState, onEdit: () -> Unit) {
    when (guess) {
        GuessState.None -> Unit
        GuessState.Guessing -> Text("Guessing kcal…", style = OrbitTypography.Meta, modifier = Modifier.padding(horizontal = 4.dp))
        GuessState.Unknown -> Text(FoodViewModel.UNKNOWN, style = OrbitTypography.Meta, modifier = Modifier.padding(horizontal = 4.dp))
        is GuessState.Guessed -> Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(guess.guess.label, style = OrbitTypography.BodyStrong, modifier = Modifier.weight(1f))
            Text(
                "Edit", style = OrbitTypography.BodyStrong.copy(color = OrbitPalette.Ink),
                modifier = Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Edit the estimated kcal", onClick = onEdit)
                    .heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
    }
}

/** A square quick action: a glowing glyph disc over a short label, at least 96dp tall. */
@Composable
private fun QuickTile(symbol: OrbitSymbol, label: String, hue: androidx.compose.ui.graphics.Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)
    Column(
        modifier
            .clip(shape)
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(hue.copy(alpha = 0.18f), hue.copy(alpha = 0.05f))))
            .border(1.dp, hue.copy(alpha = 0.35f), shape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .heightIn(min = 96.dp)
            .padding(horizontal = 10.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(androidx.compose.ui.graphics.Brush.radialGradient(listOf(hue.copy(alpha = 0.45f), hue.copy(alpha = 0.10f)))),
            contentAlignment = Alignment.Center,
        ) { Symbol(symbol, size = 20.dp, strokeWidth = 1.8f, tint = OrbitPalette.Ink) }
        Text(label, style = OrbitTypography.Label.copy(color = OrbitPalette.Ink), textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun TotalsCard(st: FoodUiState, onWater: () -> Unit, modifier: Modifier) {
    dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.ActivityA, modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Today", style = OrbitTypography.Label, modifier = Modifier.weight(1f))
            if (st.guide != null) EstimateBadge()
        }
        Text(
            buildAnnotatedString {
                append(nf.format(st.totals.kcal))
                withStyle(OrbitTypography.Unit.toSpanStyle()) { append(st.guide?.let { " of ~${nf.format(it.kcal)} kcal guide" } ?: " kcal") }
            },
            style = OrbitTypography.NumMd, modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            st.guide?.let { "A guide, not a rule: ${it.why}." } ?: "Add your height and age in Me to see a daily kcal guide.",
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp),
        )
        if (st.totals.withoutKcal > 0) {
            Text("${st.totals.withoutKcal} logged without kcal: still counts for your streak.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 2.dp))
        }
        Text(
            "Protein ${FoodMath.fmt(st.totals.proteinG).ifEmpty { "0" }} g · Carbs ${FoodMath.fmt(st.totals.carbsG).ifEmpty { "0" }} g · Fat ${FoodMath.fmt(st.totals.fatG).ifEmpty { "0" }} g",
            style = OrbitTypography.Meta.copy(fontFeatureSettings = "tnum", color = OrbitPalette.Ink), modifier = Modifier.padding(top = 10.dp),
        )
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol(OrbitSymbol.Drop, size = 18.dp, strokeWidth = 1.7f, tint = OrbitPalette.Spo2A)
            Spacer(Modifier.width(8.dp))
            Text("${nf.format(st.totals.waterMl)} ml water", style = OrbitTypography.BodyStrong, modifier = Modifier.weight(1f))
            // The glass itself is the "Glass of water" quick tile above (one water button, not two).
        }
    }
}

object FoodCopy {
    fun macros(i: FoodItem): String {
        val parts = listOfNotNull(
            i.kcal?.let { "${nf.format(it)} kcal" },
            i.proteinG?.let { "${FoodMath.fmt(it)} g protein" },
            i.carbsG?.let { "${FoodMath.fmt(it)} g carbs" },
            i.fatG?.let { "${FoodMath.fmt(it)} g fat" },
        )
        return if (parts.isEmpty()) "No numbers logged. That's fine: the log is for noticing, not counting." else parts.joinToString(" · ")
    }
}

/** A product-barcode scanner (EAN/UPC), asking for the camera only on the tap. Decoded on the phone. */
@Composable
private fun rememberBarcodeScanner(onResult: (String?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val options = remember {
        ScanOptions().setDesiredBarcodeFormats(ScanOptions.EAN_13, ScanOptions.EAN_8, ScanOptions.UPC_A, ScanOptions.UPC_E)
            .setPrompt("Point at the product's barcode").setBeepEnabled(false).setOrientationLocked(false)
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r -> onResult(r.contents) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) scanner.launch(options) }
    return remember(context) {
        {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanner.launch(options)
            else permission.launch(Manifest.permission.CAMERA)
        }
    }
}

