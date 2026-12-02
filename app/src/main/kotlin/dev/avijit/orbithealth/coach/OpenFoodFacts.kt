package dev.avijit.orbithealth.coach

import dev.avijit.orbithealth.data.FoodItem
import dev.avijit.orbithealth.data.NetworkLogEntity
import dev.avijit.orbithealth.server.NetworkRecorder
import java.io.IOException
import java.time.Clock
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * The Food log's one optional network call: an Open Food Facts product lookup by barcode, made only when the user
 * taps "Scan barcode" (the button says so). Sends the barcode and a generic app User-Agent, nothing else; logged in
 * Data & privacy like every request. HTTPS to world.openfoodfacts.org only, no redirects followed.
 */
class OpenFoodFacts(private val http: OkHttpClient, private val netLog: NetworkRecorder, private val clock: Clock, private val userAgent: String) {
    sealed interface Lookup {
        data class Found(val item: FoodItem, val barcode: String) : Lookup
        data object NotFound : Lookup
        data object Failed : Lookup
    }

    suspend fun lookup(barcode: String): Lookup {
        val code = barcode.trim()
        if (!isBarcode(code)) return Lookup.NotFound
        val request = Request.Builder()
            .url("https://$HOST/api/v2/product/$code.json?fields=product_name,brands,serving_size,nutriments")
            .header("User-Agent", userAgent)
            .build()
        var up = 0L
        var down = 0L
        var ok = false
        try {
            return withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { r ->
                    up = request.headers.byteCount()
                    down = r.headers.byteCount()
                    if (r.code == 404) { ok = true; return@use Lookup.NotFound }
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val source = r.body?.source() ?: throw IOException("no body")
                    if (source.request(MAX_BYTES + 1)) throw IOException("too large")
                    val text = source.buffer.readUtf8()
                    down += text.length
                    ok = true
                    parse(text)?.let { Lookup.Found(it, code) } ?: Lookup.NotFound
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Lookup.Failed
        } finally {
            val entry = NetworkLogEntity(atMs = clock.millis(), host = HOST, purpose = "food_lookup", bytesUp = up, bytesDown = down, ok = ok)
            try { withContext(NonCancellable) { netLog.record(entry) } } catch (_: Exception) { }
        }
    }

    companion object {
        const val HOST = "world.openfoodfacts.org"
        private const val MAX_BYTES = 256L * 1024

        /** EAN-8, UPC-A, EAN-13 or GTIN-14 digits. */
        fun isBarcode(s: String): Boolean = s.length in 8..14 && s.all { it in '0'..'9' }

        /**
         * The product as a food: per serving when Open Food Facts has a serving size and per-serving values, else per
         * 100 g. Null when it has no name.
         */
        fun parse(json: String): FoodItem? {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
            if (root.optInt("status", 1) == 0) return null
            val p = root.optJSONObject("product") ?: return null
            // optString turns a JSON null into "null": check isNull first.
            fun text(key: String): String = if (p.isNull(key)) "" else p.optString(key).trim()
            val name = text("product_name").ifEmpty { return null }
            val brand = text("brands").split(',').firstOrNull()?.trim().orEmpty()
            val n = p.optJSONObject("nutriments") ?: JSONObject()
            fun num(key: String): Double? = if (n.has(key) && !n.isNull(key)) n.optDouble(key).takeIf { !it.isNaN() && it >= 0 } else null
            val serving = text("serving_size")
            val perServing = serving.isNotEmpty() && num("energy-kcal_serving") != null
            val sfx = if (perServing) "_serving" else "_100g"
            fun r1(d: Double?) = d?.let { (it * 10).roundToInt() / 10.0 }
            return FoodItem(
                name = if (brand.isNotEmpty() && !name.contains(brand, ignoreCase = true)) "$name ($brand)" else name,
                portion = if (perServing) serving else "100 g",
                kcal = num("energy-kcal$sfx")?.roundToInt(),
                proteinG = r1(num("proteins$sfx")),
                carbsG = r1(num("carbohydrates$sfx")),
                fatG = r1(num("fat$sfx")),
            )
        }
    }
}
