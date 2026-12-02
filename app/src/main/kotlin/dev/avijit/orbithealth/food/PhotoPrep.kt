package dev.avijit.orbithealth.food

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Meal photos before they leave the phone: decoded with the camera's orientation applied, downscaled so the long edge
 * is at most [MAX_EDGE] px, re-encoded as JPEG quality [QUALITY] (a fresh encode carries no EXIF, so no GPS, time or
 * camera model), and then run through [JpegMetadata.strip] as a second guard. The original file is never sent.
 */
object PhotoPrep {
    const val MAX_EDGE = 1024
    const val QUALITY = 80

    /** The size that fits [w]×[h] inside [maxEdge] on its long edge, keeping the aspect ratio (never upscaled). */
    fun targetSize(w: Int, h: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        val long = max(w, h)
        if (long <= maxEdge || long <= 0) return w to h
        val k = maxEdge.toDouble() / long
        return (w * k).roundToInt().coerceAtLeast(1) to (h * k).roundToInt().coerceAtLeast(1)
    }

    /** The photo at [uri] as a small metadata-free JPEG. Runs on the caller's thread: call it off the main thread. */
    fun prepare(context: Context, uri: Uri): ByteArray {
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val (w, h) = targetSize(info.size.width, info.size.height)
            decoder.setTargetSize(w, h)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return try {
            encode(bmp)
        } finally {
            bmp.recycle()
        }
    }

    fun encode(bmp: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        check(bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) { "could not encode the photo" }
        return JpegMetadata.strip(out.toByteArray())
    }

    /** A private, not-backed-up file for the camera to write into (shared through the app's FileProvider). */
    fun captureFile(context: Context): File =
        File(context.cacheDir, "photos").apply { mkdirs() }.let { File(it, "meal.jpg") }

    /** Deletes any capture left behind (called once the photo has been read, or abandoned). */
    fun clearCaptures(context: Context) {
        File(context.cacheDir, "photos").listFiles()?.forEach { it.delete() }
    }
}

/**
 * Removes metadata segments from a JPEG: every APPn other than APP0 (JFIF), so APP1 (EXIF with GPS, XMP), APP2 (ICC
 * profile, FlashPix) and the rest, plus COM comments. The image data is copied unchanged. Anything that does not
 * parse as a JPEG is returned as is.
 */
object JpegMetadata {
    fun strip(jpeg: ByteArray): ByteArray {
        if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return jpeg
        val out = ByteArrayOutputStream(jpeg.size)
        out.write(jpeg, 0, 2)
        var i = 2
        while (i + 4 <= jpeg.size) {
            if (jpeg[i] != 0xFF.toByte()) return jpeg
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA) { // start of scan: the rest is image data
                out.write(jpeg, i, jpeg.size - i)
                return out.toByteArray()
            }
            val len = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (len < 2 || i + 2 + len > jpeg.size) return jpeg
            val metadata = (marker in 0xE1..0xEF) || marker == 0xFE
            if (!metadata) out.write(jpeg, i, 2 + len)
            i += 2 + len
        }
        return jpeg
    }

    /** True when [jpeg] carries an EXIF block (APP1 starting "Exif\0\0"). */
    fun hasExif(jpeg: ByteArray): Boolean {
        var i = 2
        while (i + 10 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA) return false
            val len = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            if (marker == 0xE1 && String(jpeg, i + 4, 4, Charsets.ISO_8859_1) == "Exif") return true
            i += 2 + len
        }
        return false
    }
}
