package dev.avijit.orbithealth.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.avijit.orbithealth.ble.FoundRing
import dev.avijit.orbithealth.ring.DeviceInfo
import dev.avijit.orbithealth.ring.HistoryBatch
import dev.avijit.orbithealth.ring.MeasureEvent
import dev.avijit.orbithealth.ring.MeasureFailure
import dev.avijit.orbithealth.ring.MeasureKind
import dev.avijit.orbithealth.ring.MonitoringConfig
import dev.avijit.orbithealth.ring.RingCapabilities
import dev.avijit.orbithealth.prefs.PairedRing
import dev.avijit.orbithealth.ycbt.YcbtFamily
import dev.avijit.orbithealth.ring.RingDriver
import dev.avijit.orbithealth.ring.UserProfile
import dev.avijit.orbithealth.sync.RingConnection
import dev.avijit.orbithealth.ui.onboarding.OnboardingDeps
import dev.avijit.orbithealth.ui.onboarding.OnboardingStore
import dev.avijit.orbithealth.ui.onboarding.OnboardingViewModel
import dev.avijit.orbithealth.ui.onboarding.PairScreen
import dev.avijit.orbithealth.ui.onboarding.AboutYouScreen
import dev.avijit.orbithealth.ui.onboarding.DevicesScreen
import dev.avijit.orbithealth.ui.onboarding.FirstPlan
import dev.avijit.orbithealth.ui.onboarding.FirstPlanScreen
import dev.avijit.orbithealth.ui.onboarding.NudgesScreen
import dev.avijit.orbithealth.ui.onboarding.RingHelloScreen
import dev.avijit.orbithealth.ui.onboarding.WelcomeScreen
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/**
 * Debug-only onboarding screens over sample data (no ring, nothing saved), for fidelity screenshots:
 * `adb shell am start -n dev.avijit.orbithealth/.debug.GalleryActivity --es onboarding welcome|welcome-upgrade|scanning|pair|profile|profile-error|devices|devices-connected|hello|agent|server-guide|nudges|first-plan`.
 */
@Composable
fun OnboardingPreview(screen: String) {
    val scope = rememberCoroutineScope()
    val vm = remember(screen) { OnboardingViewModel(sampleDeps(scanForever = screen == "scanning"), scope) }
    LaunchedEffect(screen) {
        when (screen) {
            "pair" -> { vm.startScan(); vm.select("C3:1A:00:00:A1:B2") }
            "profile-error" -> { vm.setHeight("250"); vm.saveAboutYou(null) }
        }
        if (screen == "scanning") vm.startScan()
    }
    when (screen) {
        "welcome" -> WelcomeScreen(onStart = {})
        "scanning", "pair" -> PairScreen(vm, bridgeMode = true, onProfile = {}, onBack = {})
        "welcome-upgrade" -> WelcomeScreen(onStart = {}, upgrade = true, onLater = {})
        "devices" -> DevicesScreen(
            bridgeMode = true, ringConnected = false, ringLabel = null, scaleConnected = false, scaleLabel = null,
            onConnectRing = {}, onConnectScale = {}, onNext = {}, onBack = {}, onLater = {},
        )
        "devices-connected" -> DevicesScreen(
            bridgeMode = true, ringConnected = true, ringLabel = "TK5 A1B2", scaleConnected = false, scaleLabel = null,
            onConnectRing = {}, onConnectScale = {}, onNext = {}, onBack = {}, onLater = {},
        )
        "agent" -> dev.avijit.orbithealth.ui.onboarding.AgentStepScreen(
            dev.avijit.orbithealth.ui.agent.AgentSyncUiState(loaded = true), onSetUp = {}, onPair = {}, onNext = {}, onBack = {},
            toggleScope = { _, _ -> }, onLater = {},
        )
        "server-guide" -> dev.avijit.orbithealth.ui.onboarding.ServerGuideScreen(onScan = {}, onBack = {}, onLater = {})
        "hello" -> RingHelloScreen(vm, step = 4, onDone = {}, onSkip = {}, onBack = {})
        "nudges" -> NudgesScreen(onNext = {}, onBack = {})
        "first-plan" -> FirstPlanScreen(
            items = { c ->
                FirstPlan.items(
                    dev.avijit.orbithealth.coach.CoachGoals(setOf(dev.avijit.orbithealth.coach.GoalKind.SLEEP_BETTER, dev.avijit.orbithealth.coach.GoalKind.MOVE_MORE, dev.avijit.orbithealth.coach.GoalKind.LOSE_FAT)),
                    c, scaleWanted = true, ringPaired = false, stepGoal = 8000, bedtime = java.time.LocalTime.of(23, 0),
                )
            },
            name = "Sam", onFinish = {}, onBack = {},
        )
        else -> AboutYouScreen(vm, onNext = {}, onBack = {})
    }
}

private fun sampleDeps(scanForever: Boolean) = OnboardingDeps(
    scan = {
        flow {
            if (!scanForever) emit(FoundRing("TK5 A1B2", "C3:1A:00:00:A1:B2", -62, YcbtFamily.ID, "TK5", YcbtFamily.NAME_CONFIDENCE))
            awaitCancellation()
        }
    },
    bridgeMode = { false },
    connect = { RingConnection(SampleDriver, MutableStateFlow(true), allowsClear = false) {} },
    store = object : OnboardingStore {
        override suspend fun saveProfile(profile: UserProfile) = Unit
        override suspend fun saveRing(ring: PairedRing) = Unit
        override suspend fun batteryPromptAsked() = true
        override suspend fun markBatteryPromptAsked() = Unit
    },
    startSync = {},
    batteryExempt = { true },
)

private object SampleDriver : RingDriver {
    override suspend fun handshake(profile: UserProfile) =
        DeviceInfo(1, "1.2.6", 54) to RingCapabilities(emptySet(), sleep = true, workouts = true, realtime = true)
    override suspend fun syncHistory(): HistoryBatch = HistoryBatch(emptyList(), emptyList(), emptyList())
    override suspend fun clearSyncedHistory(batch: HistoryBatch) = Unit
    override fun liveHeartRate(): Flow<Int> = emptyFlow()
    override fun measure(kind: MeasureKind): Flow<MeasureEvent> = flowOf(MeasureEvent.Failed(MeasureFailure.UNSUPPORTED))
    override suspend fun readMonitoring(): MonitoringConfig? = null
    override suspend fun applyMonitoring(config: MonitoringConfig) = MonitoringConfig.EMPTY
}
