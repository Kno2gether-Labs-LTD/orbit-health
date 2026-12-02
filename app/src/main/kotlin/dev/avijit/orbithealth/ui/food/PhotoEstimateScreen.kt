package dev.avijit.orbithealth.ui.food

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.coach.Meal
import dev.avijit.orbithealth.food.PhotoPrep
import dev.avijit.orbithealth.ui.coach.ChoicePill
import dev.avijit.orbithealth.ui.coach.CoachField
import dev.avijit.orbithealth.ui.coach.CoachLabel
import dev.avijit.orbithealth.ui.coach.CoachScaffold
import dev.avijit.orbithealth.ui.components.EstimateBadge
import dev.avijit.orbithealth.ui.design.CoachSecondary
import dev.avijit.orbithealth.ui.components.ListCard
import dev.avijit.orbithealth.ui.components.ListRow
import dev.avijit.orbithealth.ui.components.OrbitSheet
import dev.avijit.orbithealth.ui.components.OrbitToggle
import dev.avijit.orbithealth.ui.components.TintedCard
import dev.avijit.orbithealth.ui.design.CoachPrimary
import dev.avijit.orbithealth.ui.theme.OrbitPalette
import dev.avijit.orbithealth.ui.theme.OrbitTypography
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Food log › Photo: a short guided flow. Take or pick a photo (shrunk and stripped of metadata on the phone), then
 * 1 "Here's what I see" (keep, rename or remove foods, hidden fats as toggles, the clarifying question as chips),
 * 2 "How much?" (grams pre-filled with the best guess; steppers, typing, ½× 1× 1.5×, "I weighed it"),
 * 3 the result ("about 640 kcal · 520–780", or "from your weights") and "Log to Lunch". Back steps through the flow;
 * nothing is saved before Log. Without a paired server or a model, a sheet explains and offers manual entry.
 */
@Composable
fun PhotoEstimateScreen(
    vm: PhotoEstimateViewModel, onBack: () -> Unit, onManual: () -> Unit, onSetUpServer: () -> Unit,
    /** 0.9 modes: "Use this photo as proof" on the result (the same photo, judged on the user's server). Null hides it. */
    onProve: ((ByteArray, Meal) -> Unit)? = null,
) {
    val st by vm.state.collectAsStateWithLifecycle()
    val back = { if (!vm.back()) onBack() }
    BackHandler(onBack = back)
    val capture = rememberPhotoSources(onPhoto = vm::onPhoto, onFailed = vm::onPhotoFailed)

    val text = st.source == EstimateSource.TEXT
    val (title, italic) = when (st.step) {
        PhotoStep.CAPTURE, PhotoStep.SENDING -> (if (text) "Describe your " else "Photo your ") to "meal"
        PhotoStep.SEE -> "Here's what " to "I see"
        PhotoStep.HOW_MUCH -> "How " to "much?"
        PhotoStep.RESULT -> "Your " to "${st.meal.label.lowercase()}"
    }
    CoachScaffold("Food log", title, italic, onBack = back, bottom = { Bottom(st, vm, onDone = onBack, onProve = onProve) }) {
        st.photo?.let { Thumbnail(it, Modifier.padding(top = 16.dp)) }
        when (st.step) {
            PhotoStep.CAPTURE -> if (text) DescribeStep(st, vm) else CaptureStep(st, vm, capture)
            PhotoStep.SENDING -> Text(if (text) "Reading your description…" else "Looking at your meal…", style = OrbitTypography.Lead, modifier = Modifier.padding(top = 18.dp))
            PhotoStep.SEE -> SeeStep(st, vm)
            PhotoStep.HOW_MUCH -> HowMuchStep(st, vm)
            PhotoStep.RESULT -> ResultStep(st, vm)
        }
        st.error?.let { Text(it, style = OrbitTypography.Meta.copy(color = OrbitPalette.Attention), modifier = Modifier.padding(top = 12.dp)) }
        Spacer(Modifier.height(8.dp))
    }

    st.blocker?.let { b ->
        val (t, body) = EstimateCopy.blocker(b, st.source)
        OrbitSheet(title = t, onDismiss = onManual) {
            Text(body, style = OrbitTypography.Lead)
            CoachPrimary("Type it in instead", onManual, Modifier.padding(top = 18.dp).fillMaxWidth())
            if (b == PhotoBlocker.NOT_PAIRED) CoachSecondary("Set up Orbit Server", onSetUpServer, Modifier.padding(top = 8.dp).fillMaxWidth())
        }
    }
}

internal class PhotoSources(val camera: () -> Unit, val gallery: () -> Unit)

/** The system camera (TakePicture into the app's cache) and the photo picker; both prepared off the main thread. */
@Composable
internal fun rememberPhotoSources(onPhoto: (ByteArray) -> Unit, onFailed: () -> Unit): PhotoSources {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun handle(uri: Uri?, cleanup: Boolean) {
        if (uri == null) { if (cleanup) PhotoPrep.clearCaptures(context); return }
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try { PhotoPrep.prepare(context, uri) } catch (e: Exception) { null } finally { if (cleanup) PhotoPrep.clearCaptures(context) }
            }
            if (bytes != null) onPhoto(bytes) else onFailed()
        }
    }
    val captureUri = remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> handle(captureUri.value.takeIf { ok }, cleanup = true) }
    val launchCamera = {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.photos", PhotoPrep.captureFile(context))
        captureUri.value = uri
        camera.launch(uri)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) launchCamera() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> handle(uri, cleanup = false) }
    return remember(context) {
        PhotoSources(
            camera = {
                if (hasCamera(context)) launchCamera() else permission.launch(Manifest.permission.CAMERA)
            },
            gallery = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        )
    }
}

private fun hasCamera(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun Thumbnail(jpeg: ByteArray, modifier: Modifier = Modifier) {
    val bmp = remember(jpeg) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap() } ?: return
    Image(
        bmp, contentDescription = "Your meal photo", contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxWidth().height(168.dp).clip(RoundedCornerShape(20.dp)),
    )
}

@Composable
private fun CaptureStep(st: PhotoUiState, vm: PhotoEstimateViewModel, sources: PhotoSources) {
    Text(
        "Your Orbit agent names the foods and estimates the grams. You check them before anything is logged.",
        style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp),
    )
    CoachLabel("Anything it should know? (optional)")
    CoachField(st.hint, vm::setHint, "e.g. home-made, cooked in olive oil", "Hint for the estimate", Modifier.fillMaxWidth(), imeAction = ImeAction.Done)
    CoachPrimary("Take a photo", sources.camera, Modifier.padding(top = 16.dp).fillMaxWidth())
    CoachSecondary("Choose from gallery", sources.gallery, Modifier.padding(top = 8.dp).fillMaxWidth())
    Text(
        "The photo is shrunk and stripped of location and camera details on this phone, then sent only to your Orbit " +
            "Server, which passes it to the model you chose and keeps nothing.",
        style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp),
    )
}

/** "Describe it": a few words instead of a photo; the same three steps follow. */
@Composable
private fun DescribeStep(st: PhotoUiState, vm: PhotoEstimateViewModel) {
    Text(
        "Say what you ate and roughly how much. Your Orbit agent lists the foods and estimates the grams; you check them before anything is logged.",
        style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp),
    )
    CoachLabel("What did you have?")
    CoachField(
        st.description, vm::setDescription, "e.g. two eggs on toast with butter and a latte", "Describe your meal",
        Modifier.fillMaxWidth(), imeAction = ImeAction.Done,
    )
    CoachPrimary("Estimate", vm::describe, Modifier.padding(top = 16.dp).fillMaxWidth(), enabled = st.description.isNotBlank())
    Text(
        "Only these words go to your Orbit Server, which passes them to the model you chose and keeps nothing.",
        style = OrbitTypography.Meta, modifier = Modifier.padding(top = 10.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeeStep(st: PhotoUiState, vm: PhotoEstimateViewModel) {
    if (st.imageQuality != "ok") {
        Text(
            when (st.imageQuality) {
                "not_food" -> if (st.source == EstimateSource.TEXT) "I couldn't find a food in that description. Add what you ate below, or go back and try other words."
                    else "I couldn't see any food in that photo. Add what you ate below, or go back and try another."
                "dark" -> "The photo is quite dark, so check these carefully."
                else -> "The photo is a little blurry, so check these carefully."
            },
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 12.dp),
        )
    }
    CoachLabel("Foods")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in st.visibleItems) key(item.key) { FoodNameRow(item, vm) }
    }
    AddMissing(vm::add)
    if (st.hiddenItems.isNotEmpty()) {
        CoachLabel("Hidden extras")
        ListCard {
            st.hiddenItems.forEachIndexed { i, h ->
                ListRow(
                    h.name, first = i == 0, caption = "Often in a dish like this",
                    onClick = { vm.toggleHidden(h.key) },
                    trailing = { OrbitToggle(h.included, onCheckedChange = { vm.toggleHidden(h.key) }) },
                )
            }
        }
    }
    st.question?.let { q ->
        CoachLabel(q)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            st.options.forEach { o -> ChoicePill(o, st.answer == o, { vm.answer(o) }, hue = OrbitPalette.ActivityB) }
        }
    }
}

@Composable
private fun key(k: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

/** A food: rename in place, remove with a swipe or the ×. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FoodNameRow(item: PhotoItem, vm: PhotoEstimateViewModel) {
    val swipe = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
        if (v != SwipeToDismissBoxValue.Settled) vm.remove(item.key)
        true
    })
    SwipeToDismissBox(swipe, backgroundContent = {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoachField(item.name, { vm.rename(item.key, it) }, "Food name", "Food name", Modifier.weight(1f))
            Text(
                "×", style = OrbitTypography.NumMd.copy(color = OrbitPalette.Ink2),
                modifier = Modifier.padding(start = 6.dp).size(44.dp).clickable { vm.remove(item.key) }
                    .semantics { contentDescription = "Remove ${item.name}" }.padding(top = 4.dp, start = 14.dp),
            )
        }
    }
}

@Composable
private fun AddMissing(onAdd: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    if (!open) {
        CoachSecondary("+ Add something I missed", { open = true }, Modifier.padding(top = 10.dp).fillMaxWidth())
    } else {
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            CoachField(name, { name = it }, "What else was there?", "Add a food", Modifier.weight(1f), imeAction = ImeAction.Done)
            Spacer(Modifier.width(8.dp))
            CoachSecondary("Add", { onAdd(name); name = ""; open = false }, enabled = name.isNotBlank(), contentPadding = 16.dp)
        }
    }
}

@Composable
private fun HowMuchStep(st: PhotoUiState, vm: PhotoEstimateViewModel) {
    Text("Best guesses are filled in. Tap Confirm if they look about right.", style = OrbitTypography.Lead, modifier = Modifier.padding(top = 14.dp))
    for (item in st.counted) key(item.key) { GramsCard(item, vm, Modifier.padding(top = 12.dp)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GramsCard(item: PhotoItem, vm: PhotoEstimateViewModel, modifier: Modifier) {
    dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.ActivityA, modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
        Text(item.name, style = OrbitTypography.BodyStrong)
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            CoachSecondary("−", { vm.step(item.key, -STEP_G) }, contentPadding = 22.dp)
            var text by remember(item.key) { mutableStateOf(fmt(item.grams)) }
            LaunchedEffect(item.grams) { if (text.replace(',', '.').toDoubleOrNull() != item.grams) text = fmt(item.grams) }
            CoachField(text, { text = it; vm.typeGrams(item.key, it) }, "grams", "${item.name} in grams", Modifier.weight(1f).padding(horizontal = 8.dp), numeric = true, imeAction = ImeAction.Done)
            CoachSecondary("+", { vm.step(item.key, STEP_G) }, contentPadding = 22.dp)
        }
        Text(
            listOfNotNull(item.likely, if (item.basis == GramsBasis.WEIGHED) "weighed" else null).joinToString(" · ").ifEmpty { "grams" },
            style = OrbitTypography.Meta, modifier = Modifier.padding(top = 6.dp),
        )
        if (item.estimatedGrams != null) {
            FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, f) in PORTIONS) {
                    val on = item.basis != GramsBasis.WEIGHED && Math.abs(item.grams - item.estimatedGrams * f) < 0.5
                    ChoicePill(label, on, { vm.portion(item.key, f) }, hue = OrbitPalette.ActivityB)
                }
            }
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("I weighed it", style = OrbitTypography.Body, modifier = Modifier.weight(1f))
            OrbitToggle(item.weighing, onCheckedChange = { vm.setWeighing(item.key, it) })
        }
        if (item.per100g == null) {
            CoachField(item.manualKcal, { vm.setManualKcal(item.key, it) }, "kcal for this amount", "Calories for ${item.name}", Modifier.padding(top = 10.dp).fillMaxWidth(), numeric = true)
            Text("Orbit has no values for this one, so type its kcal.", style = OrbitTypography.Meta, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultStep(st: PhotoUiState, vm: PhotoEstimateViewModel) {
    val t = PhotoMath.totals(st.items)
    dev.avijit.orbithealth.ui.design.CoachTintCard(OrbitPalette.ActivityA, Modifier.padding(top = 16.dp).fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (t.allWeighed) "From your weights" else if (st.source == EstimateSource.TEXT) "Estimated from description" else "Estimated from photo", style = OrbitTypography.Label, modifier = Modifier.weight(1f))
            if (!t.allWeighed) EstimateBadge()
        }
        Text(PhotoMath.headline(t), style = OrbitTypography.NumMd, modifier = Modifier.padding(top = 6.dp))
        Text(
            "Protein ${fmt1(t.proteinG)} g · Carbs ${fmt1(t.carbsG)} g · Fat ${fmt1(t.fatG)} g",
            style = OrbitTypography.Meta.copy(fontFeatureSettings = "tnum", color = OrbitPalette.Ink), modifier = Modifier.padding(top = 10.dp),
        )
    }
    ListCard(Modifier.padding(top = 12.dp)) {
        st.counted.forEachIndexed { i, item ->
            ListRow(item.name, first = i == 0, caption = "${item.grams.roundToInt()} g", value = "${PhotoMath.nutrition(item).kcal.roundToInt()} kcal")
        }
    }
    CoachLabel("Log to")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Meal.BREAKFAST, Meal.LUNCH, Meal.DINNER, Meal.SNACK).forEach { m -> ChoicePill(m.label, st.meal == m, { vm.chooseMeal(m) }, hue = OrbitPalette.ActivityB) }
    }
}

@Composable
private fun Bottom(st: PhotoUiState, vm: PhotoEstimateViewModel, onDone: () -> Unit, onProve: ((ByteArray, Meal) -> Unit)? = null) {
    val photo = st.photo
    if (st.step == PhotoStep.RESULT && onProve != null && photo != null) {
        CoachSecondary("Use this photo as proof", { onProve(photo, st.meal) }, Modifier.fillMaxWidth().padding(bottom = 8.dp))
    }
    when (st.step) {
        PhotoStep.SEE -> CoachPrimary("Looks right", vm::looksRight, Modifier.fillMaxWidth(), enabled = st.items.any { it.included }, busy = st.busy, busyText = "Checking…")
        PhotoStep.HOW_MUCH -> CoachPrimary("Confirm", vm::confirm, Modifier.fillMaxWidth(), enabled = st.canConfirm)
        PhotoStep.RESULT -> CoachPrimary("Log to ${st.meal.label}", { vm.log(onDone) }, Modifier.fillMaxWidth(), busy = st.busy, busyText = "Logging…")
        else -> Unit
    }
}

private const val STEP_G = 10.0
private val PORTIONS = listOf("½×" to 0.5, "1×" to 1.0, "1.5×" to 1.5)
private fun fmt(g: Double): String = g.roundToInt().toString()
private fun fmt1(v: Double): String = if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(java.util.Locale.UK, v)

/** The estimate flow's explanation sheets (tests read them from here). */
object EstimateCopy {
    fun blocker(b: PhotoBlocker, source: EstimateSource): Pair<String, String> {
        val what = if (source == EstimateSource.TEXT) "Meal estimates" else "Photo estimates"
        return when (b) {
            PhotoBlocker.NOT_PAIRED -> "Pair your Orbit Server" to
                "$what run on your own Orbit Server, and none is paired with this phone. Pair one in Me › Agent & sync, or type the food in."
            PhotoBlocker.NO_MODEL -> "Choose a model first" to
                "Your Orbit Server has no model set up. Choose one in its dashboard (Agent), or type the food in."
            PhotoBlocker.NO_VISION -> "This model can't see photos" to
                "Your server's model doesn't accept images. Set a vision model in its dashboard (Agent), or type the food in."
            PhotoBlocker.OFFLINE -> "Can't reach your Orbit Server" to
                "$what run on your own Orbit Server, and it can't be reached right now. Check it's running and you're online, or type the food in."
            PhotoBlocker.SERVER_OUTDATED -> "Update your Orbit Server" to
                "Your Orbit Server is too old to estimate a meal from a description (it needs version 0.3 or later). Update it, or type the food in."
        }
    }
}
