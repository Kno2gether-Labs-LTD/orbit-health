package dev.avijit.orbithealth.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avijit.orbithealth.coach.ActivityLevel
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.ReminderKind
import dev.avijit.orbithealth.coach.ReminderSchedule
import dev.avijit.orbithealth.prefs.SettingsSnapshot
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.server.ServerInfo
import dev.avijit.orbithealth.sync.Scope
import dev.avijit.orbithealth.ui.agent.hostOf
import dev.avijit.orbithealth.ui.home.Mood
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The main steps of setup (3 in 0.9: kit and limits, and the athlete, after the goals), in order. Each is a route in the onboarding graph; sub-steps (Pair, Saying hello,
 * Weigh in, the server guide and server pairing) are not listed: a killed process resumes at their main step.
 */
enum class SetupStep(val route: String) {
    WELCOME("welcome"),
    PROFILE("profile"),
    GOALS("onboarding/feel"),
    TRAIN("onboarding/train-setup"),
    ATHLETE("onboarding/athlete"),
    /** 0.9 modes: "Food you love" (cuisines, diet rules, likes and dislikes, meal times). */
    FOOD("onboarding/food"),
    /** 0.9 modes: "How should your coach work with you?" (Guide, Partner, Commander). */
    MODE("onboarding/mode"),
    DEVICES("onboarding/devices"),
    AGENT("onboarding/agent"),
    NUDGES("onboarding/nudges"),
    PLAN("onboarding/first-plan"),
    ;

    /** 1-based, for the progress constellation ("Step 3 of 7"). */
    val number: Int get() = ordinal + 1

    companion object {
        val COUNT: Int = entries.size

        fun ofRoute(route: String?): SetupStep? = entries.firstOrNull { it.route == route }
    }
}

/** Where an install stands with setup 2. */
enum class OnboardingStatus {
    /** A new install (or after Reset): the full setup, with the first-run welcome. */
    FRESH,
    /** An install with data from before setup 2: the same steps, prefilled, with the "has grown" intro. */
    UPGRADE,
    /** "Finish later" was tapped: Today opens, with a card to resume. */
    POSTPONED,
    /** Setup 2 finished. */
    DONE,
}

/** Whether setup shows at launch, and as what. Pure, so the launch decision is unit-tested. */
object OnboardingGate {
    /** Bumped when a new setup should run once for everyone (existing installs get it prefilled). */
    const val VERSION = 2

    fun status(s: SettingsSnapshot): OnboardingStatus = when {
        s.onboardingVersion >= VERSION -> OnboardingStatus.DONE
        s.onboardingPostponed -> OnboardingStatus.POSTPONED
        upgrade(s) -> OnboardingStatus.UPGRADE
        else -> OnboardingStatus.FRESH
    }

    /** Setup opens at launch (fresh or upgrade); otherwise Today does. Postponed never blocks the app. */
    fun showsAtLaunch(s: SettingsSnapshot): Boolean = status(s).let { it == OnboardingStatus.FRESH || it == OnboardingStatus.UPGRADE }

    /**
     * The gentle intro, decided once when setup 2 begins (so a fresh install that saves its profile mid-way and is
     * killed does not come back to "Orbit Health has grown"). Before that, anyone with data counts as upgrading.
     */
    fun upgrade(s: SettingsSnapshot): Boolean = s.onboardingUpgrade ?: hasExistingData(s)

    /** Anything the user set up before setup 2: a finished 0.8 onboarding, a profile, a ring, a scale or goals. */
    fun hasExistingData(s: SettingsSnapshot): Boolean =
        s.onboarded || s.ringAddress != null || s.profile != null || s.pairedScale != null || s.coachGoalsStored != null

    /** The step to resume at: the remembered main step, else Welcome. */
    fun resumeStep(s: SettingsSnapshot): SetupStep = SetupStep.ofRoute(s.onboardingStep) ?: SetupStep.WELCOME

    /** The steps to push from Welcome to rebuild the back stack up to [target] (empty for Welcome itself). */
    fun resumeChain(target: SetupStep): List<SetupStep> = SetupStep.entries.filter { it.ordinal in 1..target.ordinal }
}

/** What each step starts from: the user's current settings, or the paved-path defaults. Never written by itself. */
data class SetupPrefill(
    val name: String,
    val heightCm: Int,
    val weightKg: Int,
    val sex: Sex,
    val birthDate: LocalDate,
    val activity: ActivityLevel,
    /** The level the user chose, or null when never asked ([activity] is then only the editor's starting point). */
    val activityStored: ActivityLevel?,
    /** A profile is stored: the step shows it as done, with Keep or Change. */
    val profileDone: Boolean,
    val goals: CoachGoals,
    val goalsDone: Boolean,
    val ringConnected: Boolean,
    val ringLabel: String?,
    val scaleConnected: Boolean,
    val scaleLabel: String?,
    /** The paired server's host ("orbit.example.com"), or null. */
    val serverHost: String?,
    val serverName: String?,
    /** What the paired server receives now; before pairing, what pairing would share. */
    val scopes: Set<Scope>,
    val reminders: List<ReminderLine>,
    /** Me › Reminders › Device battery, as stored. */
    val batteryAlerts: Boolean,
) {
    val agentDone: Boolean get() = serverHost != null
    val anyDevice: Boolean get() = ringConnected || scaleConnected
}

/** One reminder as the Notifications step shows it: on or off, at its time. */
data class ReminderLine(val kind: ReminderKind, val on: Boolean, val time: LocalTime)

object SetupPrefills {
    /** The reminders the Notifications step lists, in the order a day runs. */
    val ShownReminders = listOf(ReminderKind.WEIGH_IN, ReminderKind.LUNCH, ReminderKind.DINNER, ReminderKind.WIND_DOWN, ReminderKind.RING)

    /**
     * From [s], the latest weigh-in [latestKg] (the weight default when there is one: it is the freshest number) and the
     * paired [server]. A birthday falls back to 1 January of the year the stored age implies, then to 35 years ago.
     */
    fun of(s: SettingsSnapshot, latestKg: Double?, server: ServerInfo?, today: LocalDate): SetupPrefill {
        val p = s.profile
        val weight = latestKg?.roundToInt()?.takeIf { it in ProfileRules.WeightKg } ?: p?.weightKg ?: DEFAULT.weightKg
        val birth = s.birthDate ?: p?.age?.let { LocalDate.of(today.year - it, 1, 1) } ?: defaultBirthday(today)
        val goals = s.coachGoals
        return SetupPrefill(
            name = s.name.orEmpty(),
            heightCm = p?.heightCm ?: DEFAULT.heightCm,
            weightKg = weight,
            sex = p?.sex ?: Sex.UNSPECIFIED,
            birthDate = birth,
            activity = s.activityLevel ?: ActivityLevel.DEFAULT,
            activityStored = s.activityLevel,
            batteryAlerts = s.batteryAlerts,
            profileDone = p != null,
            goals = goals,
            goalsDone = s.coachGoalsStored != null,
            ringConnected = s.ringAddress != null,
            ringLabel = s.ringName ?: s.ringModelName,
            scaleConnected = s.pairedScale != null,
            scaleLabel = s.pairedScale?.modelName,
            serverHost = server?.let { hostOf(it.url) },
            serverName = server?.name,
            scopes = SetupScopes.current(server),
            reminders = ShownReminders.map { k ->
                ReminderLine(k, s.reminders.of(k).enabled, ReminderSchedule.timeFor(k, s.reminders, goals, s.bedtimeTarget))
            },
        )
    }

    private val DEFAULT = dev.avijit.orbithealth.prefs.Settings.DEFAULT_PROFILE
}

/** Which data groups setup offers, and how they start. */
object SetupScopes {
    /** Pairing shares the original groups (switchable before scanning); the newer ones are never part of pairing. */
    val beforePairing: Set<Scope> = Scope.PAIRING_DEFAULT

    /** What the server receives now, or what pairing would share. */
    fun current(server: ServerInfo?): Set<Scope> = server?.scopes ?: beforePairing

    /**
     * The scope step lists every opt-in group, in protocol order, whatever the server receives now. The 0.9 coach
     * groups ([Scope.COACH_PLATFORM]) only when the server lists them in `/v1/state` `supportedScopes` (an older
     * server refuses them), or when this phone already shares them (so they can be switched off).
     */
    fun optInRows(server: ServerInfo?): List<Scope> = Scope.entries.filter {
        it.optIn && (it !in Scope.COACH_PLATFORM || (server != null && (it in server.supportedScopes || it in server.scopes)))
    }

    /** The groups added since pairing that this server does not receive yet: offered here, off until switched on. */
    fun newScopes(server: ServerInfo?): List<Scope> =
        if (server == null) emptyList() else optInRows(server).filter { it !in server.scopes }

    /** One line on why sharing each group helps (the scope step). */
    fun reason(scope: Scope): String = when (scope) {
        Scope.HEART -> "So your agent can spot a rising resting heart rate or a dip in HRV."
        Scope.SLEEP -> "For questions like \"How did I sleep this week?\" and bedtime advice."
        Scope.ACTIVITY -> "Steps and calories, for your weekly summary and movement goals."
        Scope.STRESS -> "To connect stressful days with sleep and recovery."
        Scope.SPO2 -> "Blood oxygen trends, never a diagnosis."
        Scope.PROFILE -> "Ring battery and firmware, so the server knows your device."
        Scope.BODY -> "Weight and body-composition trends, and backups of your weigh-ins."
        Scope.NUTRITION -> "Your food log and water, for calorie questions and food-photo history."
        Scope.COACH -> "Goals and streaks, so weekly insights know what you're aiming for."
        Scope.BREATHING -> "The overnight breathing summary, alongside your sleep."
        Scope.TRAINING -> "Your workouts and plan, so your coach can review the week and suggest changes."
        Scope.COACH_MEMORY -> "What you tell your coach about yourself, so it remembers between chats."
        Scope.INSIGHTS -> "How coaching is going (modes, check-ins, sessions, counts only; no photos or words), so you can see what works."
    }
}

/** What setup 2 writes beyond the profile and goals screens' own saves. Backed by Settings; faked in tests. */
interface SetupStore {
    /** The main step on screen (resume after a killed process). */
    suspend fun recordStep(route: String)
    /** Setup 2 began; [upgrade] fixes the intro flavour. */
    suspend fun begin(upgrade: Boolean)
    suspend fun saveActivity(level: ActivityLevel)
    /** "Finish later". */
    suspend fun postpone()
    /** "Open Today": the first check-in if one was tapped, then the version and the one-time cards marked done. */
    suspend fun complete(mood: Mood?, today: LocalDate)
}

class SetupDeps(
    val settings: Flow<SettingsSnapshot>,
    val latestKg: Flow<Double?>,
    val server: Flow<ServerInfo?>,
    val store: SetupStore,
    val clock: Clock = Clock.systemDefaultZone(),
)

data class SetupUiState(
    val loaded: Boolean = false,
    val status: OnboardingStatus = OnboardingStatus.FRESH,
    val upgrade: Boolean = false,
    val prefill: SetupPrefill? = null,
    val settings: SettingsSnapshot = SettingsSnapshot(),
)

/**
 * Setup 2's shared state, scoped to the onboarding graph: the prefill every step starts from (live, so a ring paired
 * inline shows Connected at once), the resume bookkeeping, and Finish later / Open Today. "Keep" on a step writes
 * nothing; only an edited step saves, through its own screen.
 */
class SetupViewModel(private val deps: SetupDeps, scope: CoroutineScope? = null) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope

    val state: StateFlow<SetupUiState> = combine(
        deps.settings,
        deps.latestKg.onStart { emit(null) },
        deps.server.onStart { emit(null) },
    ) { s, kg, server ->
        SetupUiState(
            loaded = true,
            status = OnboardingGate.status(s),
            upgrade = OnboardingGate.upgrade(s),
            prefill = SetupPrefills.of(s, kg, server, LocalDate.now(deps.clock)),
            settings = s,
        )
    }.stateIn(this.scope, SharingStarted.Eagerly, SetupUiState())

    /** The profile fields were filled from settings once in this setup (the profile view model lives as long). */
    var profilePrefilled: Boolean = false

    /** True once this graph has either resumed or shown a step past Welcome, so Back to Welcome never jumps forward. */
    var resumeHandled: Boolean = false
        private set

    /** The step to jump to from Welcome (once per visit), or null to stay. */
    suspend fun takeResume(): SetupStep? {
        if (resumeHandled) return null
        resumeHandled = true
        val s = deps.settings.first()
        if (OnboardingGate.status(s) == OnboardingStatus.DONE) return null
        return OnboardingGate.resumeStep(s).takeIf { it != SetupStep.WELCOME }
    }

    /** A main step is on screen. */
    fun enter(step: SetupStep) {
        if (step != SetupStep.WELCOME) resumeHandled = true
        scope.launch {
            if (deps.settings.first().onboardingStep != step.route) deps.store.recordStep(step.route)
        }
    }

    /** "Get started" / "Let's go" on Welcome. */
    suspend fun begin() {
        deps.store.begin(OnboardingGate.upgrade(deps.settings.first()))
    }

    suspend fun saveActivity(level: ActivityLevel) {
        if (deps.settings.first().activityLevel != level) deps.store.saveActivity(level)
    }

    suspend fun postpone() = deps.store.postpone()

    suspend fun complete(mood: Mood?) = deps.store.complete(mood, LocalDate.now(deps.clock))
}
