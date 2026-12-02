package dev.avijit.orbithealth.ui.workout

import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.SoftChip
import dev.avijit.orbithealth.ui.orb.Orb
import dev.avijit.orbithealth.ui.orb.OrbState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Cached media for one exercise and athlete, held until [close] (the cache never evicts files in use). */
class OpenedMedia(val still: File?, val loop: File?, private val onClose: () -> Unit = {}) : AutoCloseable {
    override fun close() = onClose()
}

/** Opens an exercise's media (downloading it if needed); null when there is no content source at all. */
fun interface CoachMedia {
    /** [loop] false: the still only (thumbnails). */
    suspend fun open(exerciseId: String, gender: Gender, loop: Boolean): OpenedMedia?

    companion object {
        val NONE = CoachMedia { _, _, _ -> null }
    }
}

val LocalCoachMedia = compositionLocalOf { CoachMedia.NONE }

/** What a media slot ends up showing, in order of preference. */
enum class MediaShown { LOOP, STILL, ORB }

private data class Loaded(val media: OpenedMedia?, val still: ImageBitmap?)

/**
 * Stills decoded at about the size they are shown (a power-of-two sample size, never below [maxPx] on the long
 * side) and kept in a small LRU by bytes, so scrolling the library or the week doesn't decode full frames again.
 */
object StillCache {
    private const val CACHE_BYTES = 16 * 1024 * 1024
    private val cache = object : android.util.LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** The largest power-of-two sample size that keeps the long side at or above [maxPx]. */
    fun sampleSize(width: Int, height: Int, maxPx: Int): Int {
        var n = 1
        val long = maxOf(width, height)
        while (long / (n * 2) >= maxPx) n *= 2
        return n
    }

    fun load(file: File, maxPx: Int): ImageBitmap? {
        val key = "${file.path}|${file.lastModified()}|$maxPx"
        cache.get(key)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxPx) }
        val bmp = BitmapFactory.decodeFile(file.path, opts)?.asImageBitmap() ?: return null
        cache.put(key, bmp)
        return bmp
    }
}

/**
 * The athlete for [exerciseId]: the looping, muted demo when its file is cached ([loop] on); else the still with a
 * subtle "Video coming" chip; else the coach orb. Media are leased while shown and released when left.
 */
@Composable
fun ExerciseMedia(
    exerciseId: String,
    gender: Gender,
    modifier: Modifier = Modifier,
    loop: Boolean = true,
    chip: Boolean = true,
    orbSize: Dp = 96.dp,
    description: String? = null,
) {
    val source = LocalCoachMedia.current
    val loaded by produceState<Loaded?>(null, exerciseId, gender, source, loop) {
        val m = runCatching { source.open(exerciseId, gender, loop) }.getOrNull()
        // Thumbnails (no loop) are small; the player's still fills the header.
        val maxPx = if (loop) 1080 else 320
        val still = m?.still?.let { f -> withContext(Dispatchers.IO) { runCatching { StillCache.load(f, maxPx) }.getOrNull() } }
        value = Loaded(m, still)
        awaitDispose { m?.close() }
    }
    val shown = when {
        loaded == null -> null
        loop && loaded?.media?.loop?.exists() == true -> MediaShown.LOOP
        loaded?.still != null -> MediaShown.STILL
        else -> MediaShown.ORB
    }
    Box(
        modifier.background(Brush.radialGradient(listOf(androidx.compose.ui.graphics.Color(0xFF33278A), androidx.compose.ui.graphics.Color(0xFF120F35))))
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when (shown) {
            // Keyed by file: switching the athlete re-creates the view, so the new loop attaches and plays.
            MediaShown.LOOP -> loaded!!.media!!.loop!!.let { f -> androidx.compose.runtime.key(f) { LoopVideo(f, Modifier.fillMaxSize()) } }
            MediaShown.STILL -> {
                Image(loaded!!.still!!, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (chip && loop) SoftChip("Video coming", Modifier.align(Alignment.TopEnd).padding(12.dp))
            }
            MediaShown.ORB -> Orb(OrbState.IDLE, size = orbSize)
            null -> Unit
        }
    }
}

/**
 * A looping, muted demo from a cached file: [MediaPlayer] on a [TextureView] (it clips to the handoff's circle,
 * which a SurfaceView would not), scaled to cover like `object-fit: cover`. No ExoPlayer: loops are short local mp4s.
 */
@Composable
fun LoopVideo(file: File, modifier: Modifier = Modifier) {
    val holder = remember(file) { PlayerHolder(file) }
    DisposableEffect(holder) { onDispose { holder.release() } }
    AndroidView(factory = { ctx -> TextureView(ctx).also(holder::attach) }, modifier = modifier)
}

private class PlayerHolder(private val file: File) : TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var view: TextureView? = null

    fun attach(v: TextureView) {
        view = v
        v.surfaceTextureListener = this
        if (v.isAvailable) v.surfaceTexture?.let { start(it) }
    }

    private fun start(texture: SurfaceTexture) {
        if (player != null) return
        val s = Surface(texture).also { surface = it }
        player = runCatching {
            MediaPlayer().apply {
                setDataSource(file.path)
                setSurface(s)
                isLooping = true
                setVolume(0f, 0f)
                setOnVideoSizeChangedListener { _, w, h -> cover(w, h) }
                setOnPreparedListener { it.start() }
                setOnErrorListener { _, _, _ -> true }
                prepareAsync()
            }
        }.getOrNull()
    }

    private fun cover(videoW: Int, videoH: Int) {
        val v = view ?: return
        if (videoW <= 0 || videoH <= 0 || v.width <= 0 || v.height <= 0) return
        val vw = v.width.toFloat(); val vh = v.height.toFloat()
        val scale = maxOf(vw / videoW, vh / videoH)
        val sx = videoW * scale / vw; val sy = videoH * scale / vh
        v.setTransform(Matrix().apply { setScale(sx, sy, vw / 2f, vh * 0.4f) })
    }

    fun release() {
        runCatching { player?.release() }
        player = null
        surface?.release()
        surface = null
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) = start(st)
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        player?.let { cover(it.videoWidth, it.videoHeight) }
    }
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { release(); return true }
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
}
