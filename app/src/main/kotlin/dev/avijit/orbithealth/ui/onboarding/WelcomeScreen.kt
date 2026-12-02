package dev.avijit.orbithealth.ui.onboarding

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.avijit.orbithealth.ui.components.WarmButton
import dev.avijit.orbithealth.ui.components.livingEnter

/** Bluetooth runtime permissions onboarding needs; notifications are asked alongside but optional. */
internal object OnboardingPermissions {
    val bluetooth = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    val all: Array<String> =
        if (Build.VERSION.SDK_INT >= 33) bluetooth + Manifest.permission.POST_NOTIFICATIONS else bluetooth

    fun bluetoothGranted(context: Context) =
        bluetooth.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun bluetoothOn(context: Context): Boolean =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    fun appSettingsIntent(context: Context) =
        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Step 1, Welcome: the "Orbit Health" wordmark, the privacy promise (on your phone, nowhere else unless you say so) as
 * three quiet lines on the night-glass card, the sun resting on the horizon, and **Get started**. For an install that
 * already has data ([upgrade]) the same frame says Orbit Health has grown and that nothing will be lost, and offers
 * [onLater]. Nothing is asked for here: no ring, no permission.
 */
@Composable
fun WelcomeScreen(onStart: () -> Unit, upgrade: Boolean = false, onLater: (() -> Unit)? = null) {
    // Welcome.dc.html: the wordmark, the coach in its orbit, one promise, two quiet facts and one primary.
    dev.avijit.orbithealth.ui.design.CoachGround(glow = true) {
        androidx.compose.foundation.layout.Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 24.dp),
        ) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight(700))); append("Orbit"); pop()
                        pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight(300), color = dev.avijit.orbithealth.ui.design.CoachColors.Violet)); append(" Health"); pop()
                    },
                    style = dev.avijit.orbithealth.ui.design.CoachType.Section.copy(fontSize = 16.sp),
                    modifier = Modifier.weight(1f),
                )
                onLater?.let { later -> LaterButton(later, Modifier.widthIn(max = 160.dp)) }
            }
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 240.dp, max = 340.dp).aspectRatio(1.05f, matchHeightConstraintsFirst = false),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) { dev.avijit.orbithealth.ui.orb.Orb(dev.avijit.orbithealth.ui.orb.OrbState.IDLE, size = 190.dp) }
            Text(
                if (upgrade) "Orbit Health has grown into your coach" else "Meet Orbit, your personal health coach",
                style = dev.avijit.orbithealth.ui.design.CoachType.H1.copy(fontSize = 30.sp, lineHeight = 36.sp),
                modifier = Modifier.padding(top = 20.dp).semantics { heading() },
            )
            Text(
                if (upgrade) "Every reading, weigh-in and setting stays exactly as it is. A few short steps and your coach builds your plan."
                else "Orbit learns how you sleep, move and eat, then builds a training and food plan that changes with you, day by day.",
                style = dev.avijit.orbithealth.ui.design.CoachType.Body.copy(fontSize = 16.sp, lineHeight = 23.sp, color = dev.avijit.orbithealth.ui.design.CoachColors.Soft),
                modifier = Modifier.padding(top = 12.dp),
            )
            androidx.compose.foundation.layout.Column(Modifier.padding(top = 18.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                listOf(
                    if (upgrade) "Nothing is deleted or reset" else "Your data stays on your phone and your own server",
                    if (upgrade) "Finish later any time, from Today" else "Works with or without a ring and scale",
                ).forEach { line ->
                    androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        dev.avijit.orbithealth.ui.components.Symbol(dev.avijit.orbithealth.ui.components.OrbitSymbol.Check, size = 16.dp, tint = dev.avijit.orbithealth.ui.design.CoachColors.Mint)
                        Text(line, style = dev.avijit.orbithealth.ui.design.CoachType.Small.copy(fontSize = 14.sp, color = dev.avijit.orbithealth.ui.design.CoachColors.Soft))
                    }
                }
            }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f).heightIn(min = 24.dp))
            dev.avijit.orbithealth.ui.design.GradientButton(if (upgrade) "Let's go" else "Let's get started", onStart, Modifier.fillMaxWidth(), height = 58.dp)
            Text(
                if (upgrade) "Nothing is deleted or reset." else "No account. No cloud. No sign-in.",
                style = dev.avijit.orbithealth.ui.design.CoachType.Small,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
    }
}

/** The found-ring card: 16 + 41 (meta over name) + 16, plus its 1dp border. */
internal val RingCardHeight = 75.dp
