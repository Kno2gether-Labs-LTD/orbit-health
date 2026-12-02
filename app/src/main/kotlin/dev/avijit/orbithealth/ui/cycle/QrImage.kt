package dev.avijit.orbithealth.ui.cycle

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dev.avijit.orbithealth.ui.design.CoachType

/**
 * The QR code's pixels for [text], black on white: its width (it's square) and its ARGB pixels. A 4-module quiet zone
 * (the standard's) and medium error correction. [qrBitmap] draws exactly these, and [qrReadsBack] reads them.
 */
fun qrPixels(text: String, size: Int = 600): Pair<Int, IntArray> {
    val hints = mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    return matrix.width to IntArray(matrix.width * matrix.height) { i ->
        if (matrix.get(i % matrix.width, i / matrix.width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
}

/**
 * Whether zxing finds and reads [text]'s code the way a phone camera's scanner does (no "pure barcode" shortcut). About
 * 1 code in 100 has a pattern in its data that the scanner takes for a corner, so it never finds the code.
 */
fun qrReadsBack(text: String): Boolean = runCatching {
    val (width, pixels) = qrPixels(text)
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, width, pixels)))).text == text
}.getOrDefault(false)

/** A QR code for [text], black on white so any scanner reads it, in both themes. Made on the phone with zxing. */
fun qrBitmap(text: String, size: Int = 600): ImageBitmap {
    val (width, pixels) = qrPixels(text, size)
    return Bitmap.createBitmap(pixels, width, width, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
fun QrImage(text: String, description: String, modifier: Modifier = Modifier) {
    val bitmap = remember(text) { qrBitmap(text) }
    Image(
        bitmap, contentDescription = description, filterQuality = FilterQuality.None,
        modifier = modifier.size(280.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(8.dp),
    )
}

/**
 * A QR code that hides as soon as she leaves the app, until she chooses to show it again. [hidden] lives in the view
 * model (memory only, never saved state), so a fold or a rotation while she's away doesn't show it again. Put it inside
 * a [SecureScreen] or [SecureDialog], which block screenshots.
 */
@Composable
fun HidingQr(text: String, description: String, hidden: Boolean, onHide: () -> Unit, onShow: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val hide by rememberUpdatedState(onHide)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) hide() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (hidden) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(PartnerCopy.CODE_HIDDEN, style = CoachType.Body)
            PageButton(PartnerCopy.SHOW_AGAIN, onShow)
        }
    } else {
        QrImage(text, description)
    }
}
