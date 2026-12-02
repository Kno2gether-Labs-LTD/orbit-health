package dev.avijit.orbithealth.ui.cycle

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.avijit.orbithealth.security.LocalLockPrivacy
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachType
import java.util.WeakHashMap

/**
 * The only code that changes an activity's FLAG_SECURE, because private screens and the app lock (API 31–32) both use
 * it. It stays on while either needs it. Main thread only.
 */
object SecureFlag {
    /** [others] is whether anything except a private screen wants the flag: the app lock, or code that set it itself. */
    private class Uses(var screens: Int = 0, var others: Boolean = false)

    private val windows = WeakHashMap<Window, Uses>()

    fun enter(window: Window) {
        val uses = windows.getOrPut(window) { Uses() }
        if (uses.screens == 0) uses.others = window.attributes.flags and FLAG_SECURE != 0
        uses.screens++
        apply(window, uses)
    }

    fun leave(window: Window) {
        val uses = windows[window] ?: return
        uses.screens--
        apply(window, uses)
    }

    fun setAppLock(window: Window, on: Boolean) {
        val uses = windows.getOrPut(window) { Uses() }
        uses.others = on
        apply(window, uses)
    }

    private fun apply(window: Window, uses: Uses) {
        if (uses.others || uses.screens > 0) window.addFlags(FLAG_SECURE) else window.clearFlags(FLAG_SECURE)
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Blocks screenshots and recents previews while [content] is shown, even if two of these overlap during a transition. */
@Composable
fun SecureScreen(content: @Composable () -> Unit) {
    val window = LocalContext.current.activity()?.window
    DisposableEffect(window) {
        window?.let(SecureFlag::enter)
        onDispose { window?.let(SecureFlag::leave) }
    }
    content()
}

/**
 * A private dialog. It's a separate window, so it needs its own screenshot block, and it hides while the app is locked
 * because it would be above the lock screen. Everything scrolls together, buttons last, so at any text size she
 * reaches the buttons only after all the text.
 *
 * [dismissible] false: back and taps outside don't close it, so only its own buttons can (for something that can't be
 * shown again).
 */
@Composable
fun SecureDialog(title: String, onDismiss: () -> Unit, dismissible: Boolean = true, content: @Composable ColumnScope.() -> Unit) = SecureScreen {
    if (LocalLockPrivacy.current.locked) return@SecureScreen
    Dialog(
        onDismiss,
        DialogProperties(
            dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible, securePolicy = SecureFlagPolicy.SecureOn,
            usePlatformDefaultWidth = false,
        ),
    ) {
        val shape = RoundedCornerShape(26.dp)
        Column(
            Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().clip(shape).background(CoachColors.Raised)
                .border(1.dp, CoachColors.BorderStrong, shape).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, style = CoachType.H2, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}
