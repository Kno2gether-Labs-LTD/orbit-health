package dev.avijit.orbithealth.ui.onboarding

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.avijit.orbithealth.coach.ActivityLevel
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.GoalKind
import dev.avijit.orbithealth.coach.ReminderKind
import dev.avijit.orbithealth.coach.ReminderPrefs
import dev.avijit.orbithealth.coach.ReminderSetting
import dev.avijit.orbithealth.prefs.PairedScale
import dev.avijit.orbithealth.prefs.Settings
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.ring.UserProfile
import dev.avijit.orbithealth.server.ServerInfo
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.ui.home.Mood
import dev.avijit.orbithealth.ui.nav.Routes
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupFlowTest {
    private val today = LocalDate.of(2026, 11, 20)
    private val samProfile = UserProfile(180, 82, Sex.MALE, 40)
    private val sam = SettingsSnapshot(
        profile = samProfile, name = "Sam", birthDate = LocalDate.of(1986, 3, 14), ringAddress = "AA:BB", ringName = "TK5 A1B2",
        pairedScale = PairedScale("renpho55", "CC:DD", "ES-CS20M"), onboarded = true,
        coachGoalsStored = CoachGoals(setOf(GoalKind.LOSE_FAT, GoalKind.SLEEP_BETTER), 78.0, LocalTime.of(6, 30)),
        activityLevel = ActivityLevel.ACTIVE,
        reminders = ReminderPrefs(mapOf(ReminderKind.LUNCH to ReminderSetting(true, LocalTime.of(13, 15)), ReminderKind.DINNER to ReminderSetting(false))),
    )
    private val server = ServerInfo("https://orbit.example.com", "Sam's server", null, "dev-1", Scope.PAIRING_DEFAULT)

    // --- Start route ---

    @Test fun aFreshInstallOpensSetupWithTheFirstRunWelcome() {
        val s = SettingsSnapshot()
        assertEquals(OnboardingStatus.FRESH, OnboardingGate.status(s))
        assertTrue(OnboardingGate.showsAtLaunch(s))
        assertEquals(Routes.ONBOARDING, Routes.start(s))
    }

    @Test fun anInstallBelowVersionTwoGetsSetupOnceWithTheGentleIntro() {
        listOf(
            sam,
            SettingsSnapshot(ringAddress = "AA:BB"),
            SettingsSnapshot(onboarded = true),
            SettingsSnapshot(profile = samProfile),
            SettingsSnapshot(pairedScale = PairedScale("renpho55", "CC:DD")),
            SettingsSnapshot(coachGoalsStored = CoachGoals(setOf(GoalKind.MAINTAIN))),
            sam.copy(onboardingVersion = 1),
        ).forEach { s ->
            assertEquals(s.toString(), OnboardingStatus.UPGRADE, OnboardingGate.status(s))
            assertEquals(Routes.ONBOARDING, Routes.start(s))
        }
    }

    @Test fun postponedOpensTodayAndNeverBlocksTheApp() {
        val s = sam.copy(onboardingPostponed = true, onboardingStep = SetupStep.AGENT.route)
        assertEquals(OnboardingStatus.POSTPONED, OnboardingGate.status(s))
        assertFalse(OnboardingGate.showsAtLaunch(s))
        assertEquals(Routes.TODAY, Routes.start(s))
        assertEquals(OnboardingStatus.POSTPONED, OnboardingGate.status(SettingsSnapshot(onboardingPostponed = true)))
    }

    @Test fun doneIsDoneWhateverElseIsStored() {
        assertEquals(OnboardingStatus.DONE, OnboardingGate.status(sam.copy(onboardingVersion = 2)))
        assertEquals(OnboardingStatus.DONE, OnboardingGate.status(SettingsSnapshot(onboardingVersion = 2, onboardingPostponed = true)))
        assertEquals(OnboardingStatus.DONE, OnboardingGate.status(SettingsSnapshot(onboardingVersion = 3)))
        assertEquals(Routes.TODAY, Routes.start(sam.copy(onboardingVersion = OnboardingGate.VERSION, coachIntroSeen = true)))
        // Finished before 0.9: the one-time Meet your coach first.
        assertEquals(Routes.COACH_INTRO, Routes.start(sam.copy(onboardingVersion = OnboardingGate.VERSION)))
    }

    @Test fun theIntroFlavourIsFixedOnceSetupBegins() {
        // A fresh install that saved its profile before being killed is still a fresh install.
        assertEquals(OnboardingStatus.FRESH, OnboardingGate.status(SettingsSnapshot(profile = samProfile, onboardingUpgrade = false)))
        assertEquals(OnboardingStatus.UPGRADE, OnboardingGate.status(SettingsSnapshot(onboardingUpgrade = true)))
    }

    @Test fun aKilledSetupResumesAtItsStepWithTheEarlierStepsUnderneath() {
        val s = SettingsSnapshot(onboardingStep = SetupStep.AGENT.route)
        assertEquals(SetupStep.AGENT, OnboardingGate.resumeStep(s))
        assertEquals(
            listOf(SetupStep.PROFILE, SetupStep.GOALS, SetupStep.TRAIN, SetupStep.ATHLETE, SetupStep.FOOD, SetupStep.MODE, SetupStep.DEVICES, SetupStep.AGENT),
            OnboardingGate.resumeChain(SetupStep.AGENT),
        )
        assertEquals(SetupStep.WELCOME, OnboardingGate.resumeStep(SettingsSnapshot(onboardingStep = "onboarding/gone")))
        assertTrue(OnboardingGate.resumeChain(SetupStep.WELCOME).isEmpty())
    }

    @Test fun stepRoutesAreTheNavRoutesInOrder() {
        assertEquals(
            listOf(
                Routes.WELCOME, Routes.PROFILE, Routes.FEEL, Routes.TRAIN_SETUP, Routes.COACH_PICK, Routes.FOOD_SETUP, Routes.MODE_SETUP, Routes.DEVICES, Routes.AGENT,
                Routes.NUDGES, Routes.FIRST_PLAN,
            ),
            SetupStep.entries.map { it.route },
        )
        assertEquals(11, SetupStep.COUNT) // 0.9 modes added "Food you love" and the coach mode
        assertEquals(1, SetupStep.WELCOME.number)
        assertEquals(11, SetupStep.PLAN.number)
    }

    // --- Prefill ---

    @Test fun everyStepStartsFromWhatIsStored() {
        val p = SetupPrefills.of(sam, latestKg = 81.4, server = server, today = today)
        assertEquals("Sam", p.name)
        assertEquals(180, p.heightCm)
        assertEquals(81, p.weightKg) // the latest weigh-in, rounded
        assertEquals(Sex.MALE, p.sex)
        assertEquals(LocalDate.of(1986, 3, 14), p.birthDate)
        assertEquals(ActivityLevel.ACTIVE, p.activity)
        assertTrue(p.profileDone)
        assertEquals(sam.coachGoalsStored, p.goals)
        assertTrue(p.goalsDone)
        assertTrue(p.ringConnected)
        assertEquals("TK5 A1B2", p.ringLabel)
        assertTrue(p.scaleConnected)
        assertEquals("orbit.example.com", p.serverHost)
        assertEquals(Scope.PAIRING_DEFAULT, p.scopes)
        assertTrue(p.agentDone)
        val lunch = p.reminders.first { it.kind == ReminderKind.LUNCH }
        assertEquals(LocalTime.of(13, 15), lunch.time)
        assertFalse(p.reminders.first { it.kind == ReminderKind.DINNER }.on)
    }

    @Test fun withoutAWeighInTheProfileWeightStays() {
        assertEquals(82, SetupPrefills.of(sam, latestKg = null, server = null, today = today).weightKg)
        // An implausible reading never replaces it.
        assertEquals(82, SetupPrefills.of(sam, latestKg = 4.0, server = null, today = today).weightKg)
    }

    @Test fun aFreshInstallGetsThePavedPath() {
        val p = SetupPrefills.of(SettingsSnapshot(), latestKg = null, server = null, today = today)
        assertEquals(170, p.heightCm)
        assertEquals(70, p.weightKg)
        assertEquals(Sex.UNSPECIFIED, p.sex)
        assertEquals(defaultBirthday(today), p.birthDate)
        assertEquals(ActivityLevel.DEFAULT, p.activity)
        assertFalse(p.profileDone)
        assertFalse(p.goalsDone)
        assertFalse(p.anyDevice)
        assertNull(p.serverHost)
        assertEquals(SetupScopes.beforePairing, p.scopes)
        // A weigh-in but no profile yet: the weigh-in is the weight default.
        assertEquals(64, SetupPrefills.of(SettingsSnapshot(), latestKg = 63.6, server = null, today = today).weightKg)
    }

    @Test fun aStoredAgeWithoutABirthdayGivesTheFirstOfJanuary() {
        val p = SetupPrefills.of(SettingsSnapshot(profile = samProfile), null, null, today)
        assertEquals(LocalDate.of(1986, 1, 1), p.birthDate)
    }

    // --- Nothing is overwritten ---

    @Test fun setupBookkeepingTouchesOnlyOnboardingKeys() {
        val p = mutablePreferencesOf(
            intPreferencesKey("profile_height_cm") to 180, intPreferencesKey("profile_weight_kg") to 82,
            stringPreferencesKey("profile_sex") to "MALE", intPreferencesKey("profile_age") to 40,
            stringPreferencesKey("profile_name") to "Sam", stringPreferencesKey("profile_birth_date") to "1986-03-14",
            stringPreferencesKey("ring_address") to "AA:BB", stringPreferencesKey("scale_address") to "CC:DD",
            stringPreferencesKey("scale_family_id") to "renpho55", stringPreferencesKey("coach_goal_kinds") to "LOSE_FAT,SLEEP_BETTER",
            stringPreferencesKey("coach_wake_time") to "06:30", booleanPreferencesKey("coach_goals_asked") to true,
            stringPreferencesKey("coach_reminders") to "LUNCH=1@13:15", booleanPreferencesKey("experience_onboarded") to true,
            stringPreferencesKey("profile_activity_level") to "ACTIVE", booleanPreferencesKey("app_lock_enabled") to false,
            stringPreferencesKey("experience_check_in_log") to "${today.toEpochDay()}:GOOD",
        )
        val before = Settings.snapshotOf(p)
        Settings.recordOnboardingStep(p, SetupStep.DEVICES.route)
        Settings.postponeOnboarding(p)
        assertEquals(before.copy(onboardingStep = SetupStep.DEVICES.route, onboardingPostponed = true), Settings.snapshotOf(p))
        Settings.completeOnboarding(p, OnboardingGate.VERSION)
        assertEquals(before.copy(onboardingVersion = 2), Settings.snapshotOf(p))
    }

    @Test fun keepingEveryStepWritesNoSettings() = runTest(UnconfinedTestDispatcher()) {
        val store = RecordingStore()
        val vm = SetupViewModel(SetupDeps(MutableStateFlow(sam), flowOf(81.4), flowOf(server), store, fixedClock), backgroundScope)
        assertEquals(OnboardingStatus.UPGRADE, vm.state.value.status)
        assertTrue(vm.state.value.prefill!!.profileDone)
        assertNull(vm.takeResume())
        vm.begin()
        SetupStep.entries.forEach { vm.enter(it) }
        vm.saveActivity(ActivityLevel.ACTIVE) // unchanged: Keep
        vm.complete(null)
        assertEquals(listOf("begin:true") + SetupStep.entries.map { "step:${it.route}" } + "complete:null", store.calls)
    }

    @Test fun onlyAChangedActivityIsSaved() = runTest(UnconfinedTestDispatcher()) {
        val store = RecordingStore()
        val vm = SetupViewModel(SetupDeps(MutableStateFlow(sam), flowOf(null), flowOf(null), store, fixedClock), backgroundScope)
        vm.saveActivity(ActivityLevel.LIGHT)
        vm.complete(Mood.GOOD)
        assertEquals(listOf("activity:LIGHT", "complete:GOOD"), store.calls)
    }

    @Test fun resumeJumpsOncePerVisit() = runTest(UnconfinedTestDispatcher()) {
        val settings = MutableStateFlow(sam.copy(onboardingPostponed = true, onboardingStep = SetupStep.NUDGES.route))
        val vm = SetupViewModel(SetupDeps(settings, flowOf(null), flowOf(null), RecordingStore(), fixedClock), backgroundScope)
        assertEquals(SetupStep.NUDGES, vm.takeResume())
        assertNull(vm.takeResume()) // Back to Welcome stays on Welcome
        val after = SetupViewModel(SetupDeps(settings, flowOf(null), flowOf(null), RecordingStore(), fixedClock), backgroundScope)
        after.enter(SetupStep.GOALS) // restored mid-setup: a step was shown first
        assertNull(after.takeResume())
    }

    // --- Scopes ---

    @Test fun newScopesStartOffAndPairingSharesOnlyTheOriginalGroups() {
        assertEquals(Scope.PAIRING_DEFAULT, SetupScopes.beforePairing)
        assertTrue(Scope.OPT_IN.none { it in SetupScopes.beforePairing })
        assertTrue(SetupScopes.newScopes(null).isEmpty())
        assertEquals(listOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING), SetupScopes.newScopes(server))
        val withBody = server.copy(scopes = server.scopes + Scope.BODY)
        assertEquals(listOf(Scope.NUTRITION, Scope.COACH, Scope.BREATHING), SetupScopes.newScopes(withBody))
        // What a paired server receives is shown as it is, never reset to defaults.
        val narrowed = server.copy(scopes = setOf(Scope.SLEEP))
        assertEquals(setOf(Scope.SLEEP), SetupScopes.current(narrowed))
        assertTrue(Scope.entries.all { SetupScopes.reason(it).isNotBlank() })
    }

    @Test fun theScopeStepAlwaysListsEveryNewerGroupInItsCurrentState() {
        assertEquals(listOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING), SetupScopes.optInRows(server))
        assertEquals(listOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING), SetupScopes.optInRows(null))
        // Switched on, it stays listed (so it can be switched off again).
        val on = server.copy(scopes = server.scopes + Scope.OPT_IN, supportedScopes = Scope.entries.toSet())
        assertEquals(Scope.OPT_IN, SetupScopes.current(on).filter { it in SetupScopes.optInRows(on) }.toSet())
    }

    @Test fun theCoachGroupsAreOfferedOnlyWhenTheServerSupportsThem() {
        // A server before 0.9 doesn't list them in /v1/state supportedScopes (it would refuse them): not offered.
        val old = server.copy(supportedScopes = Scope.PAIRING_DEFAULT + setOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING))
        assertTrue(SetupScopes.optInRows(old).none { it in Scope.COACH_PLATFORM })
        assertTrue(SetupScopes.newScopes(old).none { it in Scope.COACH_PLATFORM })
        // A 0.9 server: offered, off until switched on.
        val new = server.copy(supportedScopes = Scope.entries.toSet())
        assertEquals(Scope.OPT_IN.toList(), SetupScopes.optInRows(new))
        assertEquals(listOf(Scope.BODY, Scope.NUTRITION, Scope.COACH, Scope.BREATHING, Scope.TRAINING, Scope.COACH_MEMORY, Scope.INSIGHTS), SetupScopes.newScopes(new)) // 0.9 modes: the record row too
        // Already shared (e.g. switched on before the server forgot to list them): still listed, so it can be switched off.
        val shared = old.copy(scopes = old.scopes + Scope.TRAINING)
        assertTrue(Scope.TRAINING in SetupScopes.optInRows(shared))
    }

    @Test fun anUnansweredActivityLevelIsNotPresentedAsTheUsers() {
        val fresh = SetupPrefills.of(SettingsSnapshot(profile = samProfile), null, null, today)
        assertNull(fresh.activityStored)
        assertEquals(ActivityLevel.DEFAULT, fresh.activity) // only the editor's starting point
        assertEquals(ActivityLevel.ACTIVE, SetupPrefills.of(sam, null, null, today).activityStored)
    }

    @Test fun theBatterySwitchIsReadNotAssumed() {
        assertFalse(SetupPrefills.of(sam.copy(batteryAlerts = false), null, null, today).batteryAlerts)
        assertTrue(SetupPrefills.of(sam, null, null, today).batteryAlerts)
    }

    @Test fun notificationStatusFollowsThePermissionAndTheAppSwitch() {
        assertEquals(NotificationStatus.ASK, NotificationStatus.of(34, permissionGranted = false, enabled = false))
        assertEquals(NotificationStatus.ON, NotificationStatus.of(34, permissionGranted = true, enabled = true))
        assertEquals(NotificationStatus.OFF, NotificationStatus.of(34, permissionGranted = true, enabled = false))
        // Android 12: no runtime permission, but the user can still switch the app's notifications off.
        assertEquals(NotificationStatus.ON, NotificationStatus.of(31, permissionGranted = true, enabled = true))
        assertEquals(NotificationStatus.OFF, NotificationStatus.of(31, permissionGranted = true, enabled = false))
    }

    private val fixedClock = Clock.fixed(today.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)

    private class RecordingStore : SetupStore {
        val calls = mutableListOf<String>()
        override suspend fun recordStep(route: String) { calls += "step:$route" }
        override suspend fun begin(upgrade: Boolean) { calls += "begin:$upgrade" }
        override suspend fun saveActivity(level: ActivityLevel) { calls += "activity:${level.name}" }
        override suspend fun postpone() { calls += "postpone" }
        override suspend fun complete(mood: Mood?, today: LocalDate) { calls += "complete:${mood?.name}" }
    }
}
