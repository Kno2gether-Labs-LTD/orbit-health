package dev.avijit.orbithealth.healthconnect

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.avijit.orbithealth.ui.healthconnect.HealthConnectPrivacy
import dev.avijit.orbithealth.ui.theme.OrbitTheme

/**
 * Health Connect's "why does this app want access?" page, opened from the permission screen
 * (`androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE` on Android 13 and lower) and from Settings › Health Connect ›
 * app permissions (`VIEW_PERMISSION_USAGE` with the `HEALTH_PERMISSIONS` category on Android 14+, via the manifest
 * alias). Shows Orbit Health's privacy policy for Health Connect data; reads nothing.
 */
class HealthConnectRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OrbitTheme { HealthConnectPrivacy(onClose = ::finish) } }
    }
}
