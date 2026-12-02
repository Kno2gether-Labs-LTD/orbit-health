package dev.avijit.orbithealth.food

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class PhotoPrepTest {
    /** A minimal JPEG layout: SOI, APP0 (JFIF), APP1 (EXIF with a GPS-looking payload), COM, DQT, SOS + data, EOI. */
    private fun jpegWithExif(): ByteArray {
        val o = ByteArrayOutputStream()
        fun seg(marker: Int, payload: ByteArray) { o.write(0xFF); o.write(marker); val n = payload.size + 2; o.write(n shr 8); o.write(n and 0xFF); o.write(payload) }
        o.write(0xFF); o.write(0xD8)
        seg(0xE0, "JFIF\u0000\u0001\u0002\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        seg(0xE1, ("Exif\u0000\u0000" + "GPSLatitude 51.5074 N GPSLongitude 0.1278 W Model Pixel 9").toByteArray(Charsets.ISO_8859_1))
        seg(0xFE, "Sam's kitchen".toByteArray())
        seg(0xDB, ByteArray(65) { 1 })
        o.write(0xFF); o.write(0xDA); o.write(0); o.write(2)
        o.write(byteArrayOf(0x12, 0x34, 0xFF.toByte(), 0x00, 0x56))
        o.write(0xFF); o.write(0xD9)
        return o.toByteArray()
    }

    @Test fun stripRemovesExifAndCommentsButKeepsTheImage() {
        val src = jpegWithExif()
        assertTrue(JpegMetadata.hasExif(src))
        val out = JpegMetadata.strip(src)
        assertFalse(JpegMetadata.hasExif(out))
        val text = String(out, Charsets.ISO_8859_1)
        assertFalse(text.contains("GPS")); assertFalse(text.contains("Pixel 9")); assertFalse(text.contains("kitchen"))
        assertTrue("JFIF kept", text.contains("JFIF"))
        // The scan data and the end marker are copied byte for byte.
        val tail = src.copyOfRange(src.size - 9, src.size)
        assertArrayEquals(tail, out.copyOfRange(out.size - 9, out.size))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), out.copyOfRange(0, 2))
    }

    @Test fun notAJpegIsLeftAlone() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        assertArrayEquals(png, JpegMetadata.strip(png))
    }

    @Test fun targetSizeFitsTheLongEdge() {
        assertEquals(1024 to 768, PhotoPrep.targetSize(4032, 3024))
        assertEquals(576 to 1024, PhotoPrep.targetSize(2268, 4032))
        assertEquals(800 to 600, PhotoPrep.targetSize(800, 600))
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun encodedPhotoIsAJpegWithoutExif() {
        val bmp = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 120, 40)) }
        val out = PhotoPrep.encode(bmp)
        assertEquals(0xFF.toByte(), out[0]); assertEquals(0xD8.toByte(), out[1])
        assertFalse(JpegMetadata.hasExif(out))
        assertFalse(String(out, Charsets.ISO_8859_1).contains("Exif"))
    }
}
