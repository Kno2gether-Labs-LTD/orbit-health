package dev.avijit.orbithealth

import android.Manifest
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.os.Bundle
import dev.avijit.orbithealth.ui.sky.LocalSkyForceFallback
import android.os.Build
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.avijit.orbithealth.security.BiometricUnlocker
import dev.avijit.orbithealth.security.LocalLockAuthenticator
import dev.avijit.orbithealth.security.LocalLockPrivacy
import dev.avijit.orbithealth.security.LockGate
import dev.avijit.orbithealth.security.LockPrivacy
import dev.avijit.orbithealth.security.LockScreen
import dev.avijit.orbithealth.sync.SyncService
import dev.avijit.orbithealth.ui.components.GrainOverlay
import dev.avijit.orbithealth.ui.components.LivingBackdrop
import dev.avijit.orbithealth.ui.cycle.SecureFlag
import dev.avijit.orbithealth.ui.nav.OrbitNavHost
import dev.avijit.orbithealth.ui.nav.Routes
import dev.avijit.orbithealth.ui.theme.OrbitTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A FragmentActivity because BiometricPrompt (the app lock) needs one. */
class MainActivity : FragmentActivity() {
    /** A route a reminder asked to open (validated by [Routes.isOpenable] before use); consumed once. */
    private val openRoute = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        takeShared(intent, restored = false)
        dev.avijit.orbithealth.coach.ReminderScheduler.openRouteOf(
            intent.getStringExtra(dev.avijit.orbithealth.coach.ReminderScheduler.EXTRA_OPEN), intent.flags,
        )?.let { openRoute.value = it; momentFrom(intent) }
    }

    /**
     * Text shared to Orbit (a partner update): taken out of the Intent straight away, held only in memory, and read by
     * the partner screen once the app is unlocked. Never logged.
     */
    private fun takeShared(intent: android.content.Intent?, restored: Boolean) {
        val text = dev.avijit.orbithealth.ui.cycle.SharedText.take(intent, restored) ?: return
        (application as OrbitApp).graph.sharedText.value = text
        openRoute.value = Routes.PARTNER
    }

    /**
     * A coach notification: scroll the chat to its moment, and apply a quick reply that needed a screen (a photo,
     * typing a meal, the plan) before that screen opens.
     */
    private fun momentFrom(intent: android.content.Intent) {
        val graph = (application as OrbitApp).graph
        val moment = intent.getStringExtra(dev.avijit.orbithealth.coach.moments.AndroidMomentNotifier.EXTRA_MOMENT) ?: return
        val reply = intent.getStringExtra(dev.avijit.orbithealth.coach.moments.AndroidMomentNotifier.EXTRA_REPLY)
        if (reply == null) graph.focusMoment.value = moment
        else graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { graph.coachMoments.answer(moment, reply, fromNotification = true) }
    }

    /** App-open sync trigger: (re)start the sync service once a ring is paired and BT access granted. No prompts here. */
    override fun onStart() {
        super.onStart()
        val graph = (application as OrbitApp).graph
        // The proactive coach checks for due moments whenever the app opens (as well as every 15 minutes).
        graph.checkMomentsSoon()
        lifecycleScope.launch {
            val paired = graph.settings.current().ringAddress != null
            val granted = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            if (paired && granted && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                SyncService.start(this@MainActivity)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark (Living Skies): light status and navigation bar icons whatever the system theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val graph = (application as OrbitApp).graph
        if (savedInstanceState == null) {
            openRoute.value = dev.avijit.orbithealth.coach.ReminderScheduler.openRouteOf(
                intent.getStringExtra(dev.avijit.orbithealth.coach.ReminderScheduler.EXTRA_OPEN), intent.flags,
            )
            if (openRoute.value != null) momentFrom(intent)
        }
        takeShared(intent, restored = savedInstanceState != null)
        // A share opened Orbit inside the sending app's task: the text is already in memory, so leave first, then open
        // the partner screen in Orbit's own task, so no second Orbit stays behind in the other app. A share that started
        // Orbit as its own task's root stays as it is.
        if (dev.avijit.orbithealth.ui.cycle.SharedText.handOffAndFinish(this, intent, isTaskRoot)) return
        val lock = graph.appLock
        val unlocker = BiometricUnlocker(this, lock)
        lifecycleScope.launch {
            graph.settings.values.map { it.appLockEnabled }.distinctUntilChanged().collect(::applyRecentsPrivacy)
        }
        // Debuggable builds only: `am start ... --ez fallback true` forces the API 31–32 static sky fallback app-wide,
        // to check it on a newer device. Release builds are not debuggable, so the extra is ignored there.
        val forceFallback = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            intent.getBooleanExtra("fallback", false)
        setContent {
            OrbitTheme {
             CompositionLocalProvider(LocalSkyForceFallback provides forceFallback) {
              // Film grain (3%) over everything the app draws; it never takes touches or semantics.
              Box(Modifier.fillMaxSize()) {
                // One base gradient behind every route (the Haze source for the bottom bar), so screens cross-fade
                // over a still background.
                LivingBackdrop {
                    // Read once: setup until it is finished or put off (existing installs see it once, prefilled), then Today. Nothing is drawn but the sky until known
                    // (and until the lock has read its settings, so the lock screen never flashes when it is off).
                    val start by produceState<String?>(null) {
                        lock.awaitReady()
                        value = graph.settings.current().let { Routes.start(it) }
                    }
                    val locked by lock.locked.collectAsStateWithLifecycle()
                    val lockEnabled by remember { graph.settings.values.map { it.appLockEnabled } }
                        .collectAsStateWithLifecycle(initialValue = true)
                    val privacy = LockPrivacy(locked = locked, secureWindows = lockEnabled && Build.VERSION.SDK_INT < 33)
                    start?.let {
                        CompositionLocalProvider(LocalLockPrivacy provides privacy, LocalLockAuthenticator provides unlocker) {
                            LockGate(
                                locked = locked,
                                lockScreen = { LockScreen(unlocker, onBack = { moveTaskToBack(true) }) },
                            ) {
                                val open by openRoute.collectAsStateWithLifecycle()
                                OrbitNavHost(startDestination = it, openRoute = open, onOpened = { openRoute.value = null })
                            }
                        }
                    }
                }
                GrainOverlay(Modifier.fillMaxSize())
              }
             }
            }
        }
    }

    /**
     * Keeps Orbit Health out of the recents thumbnail while the lock is on. API 33+ blanks just the thumbnail;
     * API 31–32 has only FLAG_SECURE, which also blocks ordinary screenshots (the Me caption says so).
     */
    private fun applyRecentsPrivacy(lockEnabled: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(!lockEnabled)
        } else {
            // Private screens use the same flag, so it stays on while one is shown, even when the lock is off.
            SecureFlag.setAppLock(window, lockEnabled)
        }
    }
}
