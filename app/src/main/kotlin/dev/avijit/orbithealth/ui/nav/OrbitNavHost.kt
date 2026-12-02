package dev.avijit.orbithealth.ui.nav

import dev.avijit.orbithealth.ui.treadmill.treadmillRoutes
import dev.avijit.orbithealth.coach.platform.finishSetup
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.content.Context
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.CompositionLocalProvider
import dev.avijit.orbithealth.ui.components.BarTabs
import dev.avijit.orbithealth.ui.components.OrbitBottomBar
import dev.avijit.orbithealth.ui.today.HeroMetric
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import dev.avijit.orbithealth.AppGraph
import dev.avijit.orbithealth.OrbitApp
import dev.avijit.orbithealth.ble.RingScanner
import dev.avijit.orbithealth.prefs.PairedRing
import dev.avijit.orbithealth.prefs.Settings
import dev.avijit.orbithealth.ring.RingCapabilities
import dev.avijit.orbithealth.ring.DeviceInfo
import dev.avijit.orbithealth.ring.UserProfile
import dev.avijit.orbithealth.sync.BatteryOptimization
import dev.avijit.orbithealth.sync.SyncService
import dev.avijit.orbithealth.ui.onboarding.OnboardingDeps
import dev.avijit.orbithealth.ui.onboarding.OnboardingStore
import dev.avijit.orbithealth.ui.onboarding.OnboardingViewModel
import dev.avijit.orbithealth.ui.onboarding.PairScreen
import dev.avijit.orbithealth.ui.onboarding.WelcomeScreen
import dev.avijit.orbithealth.ui.body.BodyDeps
import dev.avijit.orbithealth.ring.MeasureKind
import dev.avijit.orbithealth.ui.measure.MeasureDeps
import dev.avijit.orbithealth.ui.measure.MeasureSheet
import dev.avijit.orbithealth.ui.measure.MeasureViewModel
import dev.avijit.orbithealth.ui.body.BodyScreen
import dev.avijit.orbithealth.ui.body.BodyViewModel
import dev.avijit.orbithealth.ui.sleep.EstimateAnswer
import dev.avijit.orbithealth.ui.sleep.SleepDeps
import dev.avijit.orbithealth.ui.sleep.SleepScreen
import dev.avijit.orbithealth.ui.sleep.SleepViewModel
import dev.avijit.orbithealth.ui.agent.AgentSyncDeps
import dev.avijit.orbithealth.ui.agent.AgentSyncScreen
import dev.avijit.orbithealth.ui.agent.AgentSyncViewModel
import dev.avijit.orbithealth.ui.agent.BuildAgentDebug
import dev.avijit.orbithealth.devtools.AppDeveloperTools
import dev.avijit.orbithealth.ui.ask.AskDeps
import dev.avijit.orbithealth.ui.ask.AskScreen
import dev.avijit.orbithealth.ui.ask.AskViewModel
import dev.avijit.orbithealth.ui.me.LicencesScreen
import dev.avijit.orbithealth.ui.me.AutomaticChecksDeps
import dev.avijit.orbithealth.ui.me.AutomaticChecksScreen
import dev.avijit.orbithealth.ui.me.AutomaticChecksViewModel
import dev.avijit.orbithealth.ui.me.MeDeps
import dev.avijit.orbithealth.ui.me.MeScreen
import dev.avijit.orbithealth.ui.me.MeStore
import dev.avijit.orbithealth.ui.me.MeViewModel
import dev.avijit.orbithealth.ui.today.TodayDeps
import dev.avijit.orbithealth.ui.today.TodayScreen
import dev.avijit.orbithealth.ui.today.TodayViewModel
import java.time.Clock
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.coach.PlanAction
import dev.avijit.orbithealth.data.FoodRepository
import dev.avijit.orbithealth.insights.DailySteps
import dev.avijit.orbithealth.ring.Metric
import dev.avijit.orbithealth.ui.coach.FoodDeps
import dev.avijit.orbithealth.ui.coach.FoodScreen
import dev.avijit.orbithealth.ui.coach.FoodViewModel
import dev.avijit.orbithealth.ui.coach.GoalsDeps
import dev.avijit.orbithealth.ui.coach.GoalsScreen
import dev.avijit.orbithealth.ui.coach.GoalsSetupCard
import dev.avijit.orbithealth.ui.coach.GoalsViewModel
import dev.avijit.orbithealth.ui.coach.PlanDeps
import dev.avijit.orbithealth.ui.coach.PlanViewModel
import dev.avijit.orbithealth.ui.coach.PrimaryActionButton
import dev.avijit.orbithealth.ui.coach.RemindersDeps
import dev.avijit.orbithealth.ui.coach.RemindersScreen
import dev.avijit.orbithealth.ui.coach.RemindersViewModel
import dev.avijit.orbithealth.ui.coach.TodayPlanSection
import dev.avijit.orbithealth.ui.coach.WaistDeps
import dev.avijit.orbithealth.ui.coach.WaistScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import dev.avijit.orbithealth.ui.home.AskOrbButton
import dev.avijit.orbithealth.ui.home.CheckInCard
import dev.avijit.orbithealth.ui.home.CheckInCopy
import dev.avijit.orbithealth.ui.home.CheckInLog
import dev.avijit.orbithealth.ui.home.FoodCard
import dev.avijit.orbithealth.ui.home.HomeDeps
import dev.avijit.orbithealth.ui.home.HomeViewModel
import dev.avijit.orbithealth.ui.home.OrbitProgressCard
import dev.avijit.orbithealth.ui.home.RingInviteCard
import dev.avijit.orbithealth.ui.home.ScaleCard
import dev.avijit.orbithealth.ui.home.WhatsNewCard
import dev.avijit.orbithealth.ui.onboarding.AboutYouScreen
import dev.avijit.orbithealth.ui.onboarding.DeviceChoice
import dev.avijit.orbithealth.ui.onboarding.DevicesScreen
import dev.avijit.orbithealth.ui.onboarding.FeelScreen
import dev.avijit.orbithealth.ui.onboarding.FirstPlan
import dev.avijit.orbithealth.ui.onboarding.FirstPlanScreen
import dev.avijit.orbithealth.ui.onboarding.NudgesScreen
import dev.avijit.orbithealth.ui.onboarding.OnboardingPermissions
import dev.avijit.orbithealth.ui.onboarding.RingHelloScreen
import dev.avijit.orbithealth.ui.onboarding.RingPermissionScreen
import dev.avijit.orbithealth.ui.onboarding.AgentPairScreen
import dev.avijit.orbithealth.ui.onboarding.AgentStepScreen
import dev.avijit.orbithealth.ui.onboarding.OnboardingGate
import dev.avijit.orbithealth.ui.onboarding.ServerGuideScreen
import dev.avijit.orbithealth.ui.onboarding.SetupDeps
import dev.avijit.orbithealth.ui.onboarding.SetupStep
import dev.avijit.orbithealth.ui.onboarding.SetupStore
import dev.avijit.orbithealth.ui.onboarding.SetupViewModel
import dev.avijit.orbithealth.ui.home.FinishSetupCard
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import dev.avijit.orbithealth.ui.scale.WeighInDeps
import dev.avijit.orbithealth.ui.scale.WeighInScreen
import dev.avijit.orbithealth.ui.scale.WeighInViewModel
import dev.avijit.orbithealth.ui.scale.WeightDeps
import dev.avijit.orbithealth.ui.scale.WeightScreen
import dev.avijit.orbithealth.ui.scale.WeightViewModel

object Routes {
    const val ONBOARDING = "onboarding"
    const val WELCOME = "welcome"
    const val PAIR = "pair"
    const val PROFILE = "profile"
    /**
     * Setup 2 ([SetupStep]): Welcome → Your profile → Feel (goals) → Devices [→ Pair → Hello | → Weigh in] → Agent
     * [→ Server guide → Pair server] → Nudges → First plan.
     */
    const val FEEL = "onboarding/feel"
    const val DEVICES = "onboarding/devices"
    const val RING_HELLO = "onboarding/ring-hello"
    const val NUDGES = "onboarding/nudges"
    const val FIRST_PLAN = "onboarding/first-plan"
    const val AGENT = "onboarding/agent"
    const val SERVER_GUIDE = "onboarding/server-guide"
    const val AGENT_PAIR = "onboarding/agent-pair"
    /** A scale paired from setup's Devices step: Weigh in, then back to Devices. */
    const val SETUP_WEIGH_IN = "onboarding/weigh-in"
    /** Adding a ring after onboarding (Me, Today's invite card): Pair → Hello, then back. */
    const val RING_SETUP = "ring-setup"
    const val RING_SETUP_PAIR = "ring-setup/pair"
    const val RING_SETUP_HELLO = "ring-setup/hello"
    /** The Food tab (the Food log on the meal of the hour); [FOOD] is the pushed log opened on a meal. */
    const val FOOD_TAB = "main/food"
    /** 0.9 tabs: Today (the coach briefing) · Plan · Coach · You. */
    const val TODAY = "main/today"
    const val PLAN = "main/plan"
    const val COACH = "main/coach"
    const val YOU = "main/you"
    /** The 0.8 Today (readiness, sleep and heart heroes, measure now), now under You › Health overview. */
    const val HEALTH = "main/health"
    const val TRAIN_SETUP = "onboarding/train-setup"
    const val COACH_PICK = "onboarding/athlete"
    /** 0.9 modes: "Food you love" in setup, and its You › Coach › Food editor. */
    const val FOOD_SETUP = "onboarding/food"
    const val COACH_FOOD = "you/coach/food"
    /** 0.9 modes: the mode step in setup, and You › Coach › Mode. */
    const val MODE_SETUP = "onboarding/mode"
    const val COACH_MODE = "you/coach/mode"
    /**
     * 0.10, all private: no arguments. No notification opens them, but any app can open Partner updates ([PARTNER])
     * through the share target (text shared to Orbit), after unlock; it shows nothing by itself.
     */
    const val CYCLE = "you/cycle"
    const val PREGNANCY = "you/cycle/pregnancy"
    const val GET_HELP = "you/get-help"
    /** Partner sharing (Task 8): his updates (its own route, so it works without cycle tracking), and her sharing. */
    const val PARTNER = "you/cycle/partner"
    const val SHARE = "you/cycle/share"
    /** 0.9 places: the pre-session check before every workout, You › Coach › Places and Your record. */
    const val PRECHECK = "plan/precheck/{id}"
    fun precheck(id: String) = "plan/precheck/${android.net.Uri.encode(id)}"
    const val COACH_PLACES = "you/coach/places"
    const val COACH_RECORD = "you/coach/record"
    /** 0.9 proactive coach: You › Coach › Check-ins (a switch per moment kind, quiet hours, "Less of this"). */
    const val COACH_CHECKINS = "you/coach/check-ins"
    /** The one-time "Meet your coach" for installs that finished setup before 0.9. */
    const val COACH_INTRO = "coach-intro"
    const val SESSION = "plan/session/{id}"
    fun session(id: String) = "plan/session/$id"
    const val WORKOUT = "workout/{id}"
    fun workout(id: String) = "workout/$id"
    const val LIBRARY = "plan/library"
    const val EXERCISE = "plan/library/{id}"
    fun exercise(id: String) = "plan/library/$id"
    const val MEMORY = "coach/memory"
    const val COACH_SETUP = "you/coach"
    const val DEVICES_HUB = "you/devices"
    const val WORKOUT_HISTORY = "you/workouts"
    /** Me with the developer group already shown (You › Developer tools). */
    const val ME_DEVELOPER = "me/developer"
    const val SLEEP = "main/sleep"
    const val BODY = "main/body"
    const val ASK = "main/ask"
    const val ME = "main/me"
    const val LICENCES = "me/licences"
    const val AGENT_SYNC = "me/agent-sync"
    const val AUTO_CHECKS = "me/automatic-checks"
    const val WEIGHT = "body/weight"
    const val WEIGH_IN = "body/weigh-in"
    /** "Your goals" as the last onboarding step, and from Me. */
    const val GOALS_ONBOARDING = "goals-start"
    const val GOALS = "me/goals"
    const val REMINDERS = "me/reminders"
    const val WAIST = "coach/waist"
    /** The Food log, opened on [meal] when given (a meal nudge or Today's plan). */
    const val FOOD = "coach/food?meal={meal}"
    const val FOOD_PHOTO = "coach/food/photo?meal={meal}"
    fun foodPhoto(meal: dev.avijit.orbithealth.coach.Meal) = "coach/food/photo?meal=${meal.name}"
    /** "Describe it": the photo flow from a description. */
    const val FOOD_DESCRIBE = "coach/food/describe?meal={meal}"
    /** 0.9 modes: "Prove this meal" / "Show the scale" ([kind] MEAL or PORTION; [grams] the plan's portion, or -1). */
    const val FOOD_PROOF = "coach/food/proof?meal={meal}&kind={kind}&grams={grams}"
    fun foodProof(meal: dev.avijit.orbithealth.coach.Meal, kind: String = "MEAL", grams: Int? = null) = "coach/food/proof?meal=${meal.name}&kind=$kind&grams=${grams ?: -1}"
    val foodProofArguments = listOf(
        navArgument("meal") { type = NavType.StringType; defaultValue = "" },
        navArgument("kind") { type = NavType.StringType; defaultValue = "MEAL" },
        navArgument("grams") { type = NavType.IntType; defaultValue = -1 },
    )
    const val HEALTH_CONNECT = "me/health-connect"
    fun foodDescribe(meal: dev.avijit.orbithealth.coach.Meal) = "coach/food/describe?meal=${meal.name}"
    val foodArguments = listOf(navArgument("meal") { type = NavType.StringType; defaultValue = "" })
    fun food(meal: dev.avijit.orbithealth.coach.Meal? = null) = "coach/food?meal=${meal?.name.orEmpty()}"

    /** The meals the Food log can be opened on (never WATER, which has its own quick-add). */
    val FOOD_MEALS = listOf(dev.avijit.orbithealth.coach.Meal.BREAKFAST, dev.avijit.orbithealth.coach.Meal.LUNCH,
        dev.avijit.orbithealth.coach.Meal.DINNER, dev.avijit.orbithealth.coach.Meal.SNACK)

    /** The route's meal: empty = chosen by the time of day (null); a listed meal; anything else falls back to a snack. */
    fun mealOf(arg: String?): dev.avijit.orbithealth.coach.Meal? =
        if (arg.isNullOrEmpty()) null else FOOD_MEALS.firstOrNull { it.name == arg } ?: dev.avijit.orbithealth.coach.Meal.SNACK

    /** Routes a reminder may open (anything else in the launch intent is ignored). */
    fun isOpenable(route: String?): Boolean =
        route != null && (
            route in setOf(TODAY, PLAN, COACH, YOU, SLEEP, BODY, ME, FOOD_TAB, WEIGH_IN, WEIGHT, WAIST, COACH_CHECKINS, PARTNER) ||
                route in (FOOD_MEALS.map { food(it) } + food()) ||
                // A coach moment's quick reply: Snap a plate or the proof for a meal.
                route in FOOD_MEALS.flatMap { listOf(foodPhoto(it), foodProof(it)) }
            )

    /** Sleep detail pushed from Today's Sleep hero (Back reverses the shared transition); `night` = session start ms. */
    const val SLEEP_DETAIL = "sleep/detail?night={night}&score={score}"
    val sleepDetailArguments = listOf(
        navArgument("night") { type = NavType.LongType; defaultValue = -1L },
        navArgument("score") { type = NavType.IntType; defaultValue = -1 },
    )

    /** The detail route for the night starting at [nightStartMs] (null: the latest), with the hero's [score] to show at once. */
    fun sleepDetail(nightStartMs: Long?, score: Int? = null): String =
        "sleep/detail?night=${nightStartMs ?: -1L}&score=${score ?: -1}"

    fun nightOf(entry: NavBackStackEntry): Long? = entry.arguments?.getLong("night")?.takeIf { it >= 0 }
    fun scoreOf(entry: NavBackStackEntry): Int? = entry.arguments?.getInt("score")?.takeIf { it >= 0 }

    /**
     * A reminder's route opens from a destination whose graph chain is [graphs]: anywhere but onboarding and ring setup.
     * [setupOnStack] is whether onboarding is anywhere on the back stack: the pregnancy page can open over setup, and a
     * reminder mustn't skip the rest of it.
     */
    fun opensFrom(graphs: List<String>, setupOnStack: Boolean): Boolean =
        !setupOnStack && graphs.none { it == ONBOARDING || it == RING_SETUP }

    /** Main tabs (a reminder opening one selects it). */
    val TABS = setOf(TODAY, PLAN, COACH, YOU)

    /** The 0.8 tabs, now opened from You: they keep the bar, with You lit, and open like tabs. */
    val YOU_SCREENS = setOf(HEALTH, SLEEP, BODY, FOOD_TAB, ME)

    /** The tab lit in the bar for [route] (null: no bar). */
    fun barTabOf(route: String?): String? = when (route) {
        in TABS -> route
        SLEEP_DETAIL -> YOU
        in YOU_SCREENS -> YOU
        else -> null
    }

    /**
     * The onboarding graph until setup 2 is finished or put off ([OnboardingGate]), then Today. Existing installs (any
     * stored onboarding below version 2) see setup once, prefilled; "Finish later" opens Today with a resume card.
     */
    fun start(s: dev.avijit.orbithealth.prefs.SettingsSnapshot): String = when {
        OnboardingGate.showsAtLaunch(s) -> ONBOARDING
        OnboardingGate.status(s) == dev.avijit.orbithealth.ui.onboarding.OnboardingStatus.DONE && !s.coachIntroSeen -> COACH_INTRO
        else -> TODAY
    }
}

/**
 * App navigation. Onboarding (welcome → pair → profile) is a nested graph whose [OnboardingViewModel] is scoped to it,
 * so the open ring link and typed profile survive moving between Pair and Profile and are dropped once it is popped.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun OrbitNavHost(
    startDestination: String,
    navController: NavHostController = rememberNavController(),
    /** A route to open once (from a reminder), then [onOpened]. Ignored during onboarding. */
    openRoute: String? = null,
    onOpened: () -> Unit = {},
) {
    val context = LocalContext.current
    val graph = remember(context) { (context.applicationContext as OrbitApp).graph }
    // Followed, not read once: turning the Mac bridge on or off (Me › Developer) changes Pair at once.
    val bridgeMode by remember(graph) { graph.bridgeActive }.collectAsStateWithLifecycle(initialValue = false)
    // Ring paired: Sleep, Measure and Today's ring section invite a ring instead of dead-ending without one.
    val ringPaired by remember(graph) { graph.settings.values.map { it.ringAddress != null }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = true)

    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    // The tabs and the 0.8 screens now under You keep the bar (You lit for those).
    val barRoute = Routes.barTabOf(route)
    val onMainTab = barRoute != null

    val selectTab: (String) -> Unit = { target ->
        navController.navigate(target) {
            popUpTo(Routes.TODAY) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // By where the user is now, not where the app started: a tap during onboarding (or ring setup) waits until it ends,
    // and one after onboarding finished in this session still opens.
    val destination = backStack?.destination
    LaunchedEffect(openRoute, destination?.id) {
        val r = openRoute ?: return@LaunchedEffect
        val here = destination ?: return@LaunchedEffect
        val setupOnStack = runCatching { navController.getBackStackEntry(Routes.ONBOARDING) }.isSuccess
        if (!Routes.opensFrom(here.hierarchy.mapNotNull { it.route }.toList(), setupOnStack)) return@LaunchedEffect
        if (Routes.isOpenable(r)) {
            if (r in Routes.TABS || r in Routes.YOU_SCREENS) selectTab(r)
            else navController.navigate(r) { launchSingleTop = true }
        }
        onOpened()
    }

    Box(Modifier.fillMaxSize()) {
      // Shared elements (tokens §6): Today's hero sky and arc carry their keys into the detail screens (R3 wires Sleep).
      SharedTransitionLayout(Modifier.fillMaxSize()) {
       val knownCare by graph.careGate.known.collectAsStateWithLifecycle()
       CompositionLocalProvider(
           LocalSharedTransitionScope provides this,
           dev.avijit.orbithealth.ui.coach.LocalCareLink provides
               dev.avijit.orbithealth.ui.coach.careLink(knownCare) { navController.navigate(Routes.PREGNANCY) { launchSingleTop = true } },
           dev.avijit.orbithealth.ui.workout.LocalCoachMedia provides remember(graph) { appCoachMedia(graph) },
           dev.avijit.orbithealth.ui.design.LocalSafetyActions provides remember(graph, context) {
               dev.avijit.orbithealth.ui.design.SafetyActions(
                   stopForToday = {
                       graph.appScope.launch(Dispatchers.IO) { graph.wellbeing.stopForToday() }
                       android.widget.Toast.makeText(context, dev.avijit.orbithealth.ui.design.SafetyCopy.STOPPED, android.widget.Toast.LENGTH_LONG).show()
                   },
                   tellCoach = { line ->
                       graph.chatDraft.value = line
                       selectTab(Routes.COACH)
                   },
                   dial = { number ->
                       runCatching {
                           context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$number")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                       }
                   },
               )
           },
       ) {
        NavHost(
            navController,
            startDestination = startDestination,
            enterTransition = { fadeIn(tween(280)) },
            exitTransition = { fadeOut(tween(200)) },
            popEnterTransition = { fadeIn(tween(280)) },
            popExitTransition = { fadeOut(tween(200)) },
        ) {
            navigation(startDestination = Routes.WELCOME, route = Routes.ONBOARDING) {
                val next: (String) -> Unit = { r -> navController.navigate(r) { launchSingleTop = true } }
                // Leaves setup for Today, keeping everything entered so far; Today offers to resume.
                val toToday = {
                    navController.navigate(Routes.TODAY) {
                        popUpTo(navController.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                }
                composable(Routes.WELCOME) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val st by setup.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    // Once per visit: a setup left part-way (Finish later, or a killed process) resumes at its step,
                    // with the earlier steps underneath so Back still walks through them.
                    LaunchedEffect(setup) {
                        val resume = setup.takeResume() ?: return@LaunchedEffect setup.enter(SetupStep.WELCOME)
                        OnboardingGate.resumeChain(resume).forEach { next(it.route) }
                    }
                    if (st.loaded) {
                        WelcomeScreen(
                            upgrade = st.upgrade,
                            onStart = { scope.launch { setup.begin(); next(Routes.PROFILE) } },
                            onLater = if (st.upgrade) { { scope.launch { setup.begin(); setup.postpone(); toToday() } } } else null,
                        )
                    }
                }
                composable(Routes.PROFILE) { entry ->
                    val parent = remember(entry) { navController.getBackStackEntry(Routes.ONBOARDING) }
                    val vm = onboardingViewModel(parent, context, graph)
                    val setup = setupViewModel(navController, entry, graph)
                    val st by setup.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.PROFILE) }
                    val p = st.prefill
                    if (p != null) {
                        val today = remember { java.time.LocalDate.now() }
                        // Once per setup: the typed fields start from what is stored (the latest weigh-in for weight).
                        LaunchedEffect(vm) {
                            if (!setup.profilePrefilled) {
                                vm.prefill(UserProfile(p.heightCm, p.weightKg, p.sex, dev.avijit.orbithealth.ui.onboarding.ageOn(p.birthDate, today)), p.name.ifBlank { null }, stored = p.profileDone)
                                setup.profilePrefilled = true
                            }
                        }
                        AboutYouScreen(
                            vm, onNext = { next(Routes.FEEL) }, onBack = { navController.popBackStack() },
                            today = today, initialBirth = p.birthDate, activity = p.activityStored,
                            onSaveActivity = setup::saveActivity, done = p.profileDone,
                            onLater = { scope.launch { setup.postpone(); toToday() } },
                        )
                    }
                }
                composable(Routes.FEEL) { entry ->
                    val vm: GoalsViewModel = viewModel(factory = viewModelFactory { initializer { GoalsViewModel(appGoalsDeps(graph)) } })
                    val setup = setupViewModel(navController, entry, graph)
                    val st by setup.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.GOALS) }
                    st.prefill?.let { p ->
                        FeelScreen(
                            vm, onNext = { next(Routes.TRAIN_SETUP) }, onBack = { navController.popBackStack() }, done = p.goalsDone,
                            onLater = { scope.launch { setup.postpone(); toToday() } },
                        )
                    }
                }
                // Setup 3: kit and limits, then the athlete (the coach platform's setup store).
                composable(Routes.TRAIN_SETUP) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.TRAIN) }
                    val coach = coachSetupViewModel(graph)
                    val cs by coach.setup.collectAsStateWithLifecycle()
                    val catalog by coach.catalog.collectAsStateWithLifecycle()
                    val places by remember(graph) { graph.placeStore.places }.collectAsStateWithLifecycle(initialValue = emptyList())
                    cs?.let { c ->
                        val sync: suspend () -> Unit = { withContext(Dispatchers.IO) { graph.syncPlacesFromKit(graph.coachSetup.setup.first()) } }
                        dev.avijit.orbithealth.ui.onboarding.TrainSetupScreen(
                            c, catalog, coach::save, onNext = { scope.launch { sync(); next(Routes.COACH_PICK) } }, onBack = { navController.popBackStack() },
                            onLater = { scope.launch { sync(); setup.postpone(); toToday() } },
                            places = { PlacesSetupFor(graph, c, catalog, places) { w -> coach.save(c.copy(defaultWhere = w)) } },
                        )
                    }
                }
                composable(Routes.COACH_PICK) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.ATHLETE) }
                    val coach = coachSetupViewModel(graph)
                    val cs by coach.setup.collectAsStateWithLifecycle()
                    val catalog by coach.catalog.collectAsStateWithLifecycle()
                    cs?.let { c ->
                        dev.avijit.orbithealth.ui.onboarding.CoachPickScreen(
                            c.athlete, sampleExercise(catalog), { g -> coach.save(c.copy(athlete = g)) },
                            onNext = { next(Routes.FOOD_SETUP) }, onBack = { navController.popBackStack() },
                            onLater = { scope.launch { setup.postpone(); toToday() } },
                        )
                    }
                }
                composable(Routes.FOOD_SETUP) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.FOOD) }
                    val stored by remember(graph) { graph.foodPrefs.prefs }.collectAsStateWithLifecycle(initialValue = null)
                    var draft by remember { mutableStateOf<dev.avijit.orbithealth.coach.platform.FoodPrefs?>(null) }
                    val shown = draft ?: stored
                    val save: suspend () -> Unit = { draft?.let { d -> withContext(Dispatchers.IO) { graph.foodPrefs.save(d) } } }
                    if (shown != null) {
                        dev.avijit.orbithealth.ui.onboarding.FoodYouLoveScreen(
                            shown, { draft = it },
                            onNext = { scope.launch { save(); next(Routes.MODE_SETUP) } }, onBack = { navController.popBackStack() },
                            onLater = { scope.launch { save(); setup.postpone(); toToday() } },
                        )
                    }
                }
                composable(Routes.MODE_SETUP) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.MODE) }
                    val vm = modeViewModel(graph)
                    val ms by vm.state.collectAsStateWithLifecycle()
                    var picked by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(dev.avijit.orbithealth.coach.engine.CoachMode.GUIDE) }
                    var target by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(dev.avijit.orbithealth.coach.engine.DEFAULT_SCREEN_TARGET_MIN) }
                    var access by remember { mutableStateOf(graph.screenTime.hasAccess()) }
                    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { access = graph.screenTime.hasAccess(); onPauseOrDispose { } }
                    val ctx = LocalContext.current
                    dev.avijit.orbithealth.ui.coach.AnswerDialogs(vm) { next(Routes.PREGNANCY) }
                    if (ms.loaded) {
                        LaunchedEffect(Unit) { if (ms.chosen) picked = ms.state!!.mode }
                        dev.avijit.orbithealth.ui.onboarding.ModeChoiceScreen(
                            ms, picked, target, access, onPick = { picked = it }, answers = dev.avijit.orbithealth.ui.coach.AnswerActions(vm::askPregnant, vm::saveEatingDisorder) { next(Routes.PREGNANCY) },
                            onScreenTarget = { target = it },
                            onGrantAccess = { runCatching { ctx.startActivity(dev.avijit.orbithealth.coach.AndroidScreenTime.accessSettings()) } },
                            onNext = {
                                scope.launch {
                                    val r = vm.change(picked, target.takeIf { picked == dev.avijit.orbithealth.coach.engine.CoachMode.COMMANDER })
                                    if (r == dev.avijit.orbithealth.coach.engine.ModeChange.Allowed || ms.chosen) next(Routes.DEVICES)
                                }
                            },
                            onBack = { navController.popBackStack() },
                            onLater = { scope.launch { setup.postpone(); toToday() } },
                        )
                    }
                }
                composable(Routes.DEVICES) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    // The storefront from the content pack (first read off the main thread).
                    val storefrontItems by remember(graph) { contentPack(graph).map { it.storefront } }
                        .collectAsStateWithLifecycle(initialValue = emptyList())
                    val st by setup.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.DEVICES) }
                    st.prefill?.let { p ->
                        DevicesScreen(
                            bridgeMode,
                            ringConnected = p.ringConnected, ringLabel = p.ringLabel,
                            scaleConnected = p.scaleConnected, scaleLabel = p.scaleLabel,
                            onConnectRing = { next(Routes.PAIR) },
                            onConnectScale = {
                                scope.launch {
                                    if (!graph.settings.current().scaleWanted) graph.settings.setScaleWanted(true)
                                    next(Routes.SETUP_WEIGH_IN)
                                }
                            },
                            onNext = { next(Routes.AGENT) },
                            onBack = { navController.popBackStack() },
                            onLater = { scope.launch { setup.postpone(); toToday() } },
                            healthConnect = { onDone -> dev.avijit.orbithealth.ui.healthconnect.HealthConnectSetup(onDone = onDone) },
                            storefront = storefrontItems,
                            onStorefront = { url -> openUrl(context, url) },
                        )
                    }
                }
                composable(Routes.PAIR) { entry ->
                    val parent = remember(entry) { navController.getBackStackEntry(Routes.ONBOARDING) }
                    val vm = onboardingViewModel(parent, context, graph)
                    // After process death the graph's view model starts from defaults: reload About you from settings.
                    LaunchedEffect(vm) { graph.settings.current().let { vm.prefill(it.profile, it.name) } }
                    PairScreen(
                        vm, bridgeMode,
                        onProfile = { next(Routes.RING_HELLO) },
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(Routes.RING_HELLO) { entry ->
                    val parent = remember(entry) { navController.getBackStackEntry(Routes.ONBOARDING) }
                    val vm = onboardingViewModel(parent, context, graph)
                    // Back to Devices, which now shows the ring as Connected.
                    val toDevices = { navController.popBackStack(Routes.DEVICES, inclusive = false); Unit }
                    RingHelloScreen(
                        vm, step = SetupStep.DEVICES.number, onDone = toDevices,
                        prefill = { graph.settings.current().let { vm.prefill(it.profile, it.name) } },
                        onSkip = { vm.releaseRing(); toDevices() },
                        onBack = { vm.releaseRing(); navController.popBackStack(Routes.DEVICES, inclusive = false) },
                    )
                }
                composable(Routes.SETUP_WEIGH_IN) {
                    val vm: WeighInViewModel = viewModel(factory = viewModelFactory { initializer { WeighInViewModel(appWeighInDeps(graph)) } })
                    val simulated by graph.simulateScale.collectAsStateWithLifecycle()
                    WeighInScreen(
                        vm, simulated = simulated, onBack = { navController.popBackStack() },
                        onOpenWeight = { navController.popBackStack(Routes.DEVICES, inclusive = false) },
                        doneLabel = "Continue setup",
                    )
                }
                composable(Routes.AGENT) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val agent = setupAgentViewModel(navController, entry, graph)
                    val agentState by agent.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.AGENT) }
                    AgentStepScreen(
                        agentState,
                        onSetUp = { next(Routes.SERVER_GUIDE) },
                        onPair = { next(Routes.AGENT_PAIR) },
                        onNext = { next(Routes.NUDGES) },
                        onBack = { navController.popBackStack() },
                        toggleScope = agent::toggleScope,
                        onLater = { scope.launch { setup.postpone(); toToday() } },
                    )
                }
                composable(Routes.SERVER_GUIDE) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    ServerGuideScreen(
                        onScan = { navController.navigate(Routes.AGENT_PAIR) { popUpTo(Routes.AGENT); launchSingleTop = true } },
                        onBack = { navController.popBackStack() },
                        onLater = { scope.launch { setup.postpone(); toToday() } },
                    )
                }
                composable(Routes.AGENT_PAIR) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val agent = setupAgentViewModel(navController, entry, graph)
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    AgentPairScreen(
                        agent, allowPastedLink = BuildAgentDebug.ALLOW_PASTED_LINK,
                        onDone = { navController.navigate(Routes.NUDGES) { popUpTo(Routes.AGENT); launchSingleTop = true } },
                        onBack = { navController.popBackStack() },
                        onLater = { scope.launch { setup.postpone(); toToday() } },
                    )
                }
                composable(Routes.NUDGES) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val st by setup.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.NUDGES) }
                    NudgesScreen(
                        onBack = { navController.popBackStack() },
                        onNext = { asked ->
                            scope.launch {
                                if (asked) graph.settings.setNotificationsAsked()
                                next(Routes.FIRST_PLAN)
                            }
                        },
                        reminders = st.prefill?.reminders.orEmpty(),
                        batteryAlerts = st.prefill?.batteryAlerts ?: true,
                        onLater = { scope.launch { setup.postpone(); toToday() } },
                    )
                }
                composable(Routes.FIRST_PLAN) { entry ->
                    val setup = setupViewModel(navController, entry, graph)
                    val st by setup.state.collectAsStateWithLifecycle()
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    LaunchedEffect(setup) { setup.enter(SetupStep.PLAN) }
                    val snap = st.settings
                    if (st.loaded) {
                        FirstPlanScreen(
                            items = { checked ->
                                FirstPlan.items(snap.coachGoals, checked, snap.scaleWanted && snap.pairedScale == null, snap.ringAddress != null, snap.stepGoalBase, snap.bedtimeTarget)
                            },
                            name = snap.name,
                            onBack = { navController.popBackStack() },
                            onFinish = { mood -> scope.launch { setup.complete(mood); toToday() } },
                        )
                    }
                }
                // Kept for old deep links and tests: the goals step, then Today.
                composable(Routes.GOALS_ONBOARDING) {
                    val vm: GoalsViewModel = viewModel(factory = viewModelFactory { initializer { GoalsViewModel(appGoalsDeps(graph)) } })
                    GoalsScreen(vm, onboarding = true, onBack = null, onDone = { next(Routes.FIRST_PLAN) })
                }
            }
            // A ring added after onboarding: its own short graph and view model (the stored profile goes to the ring).
            navigation(startDestination = Routes.RING_SETUP_PAIR, route = Routes.RING_SETUP) {
                composable(Routes.RING_SETUP_PAIR) { entry ->
                    val parent = remember(entry) { navController.getBackStackEntry(Routes.RING_SETUP) }
                    val vm = onboardingViewModel(parent, context, graph)
                    // Nothing stored yet (setup put off before Your profile): About you first, so the ring is never set
                    // up with the paved-path defaults.
                    var needsProfile by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Boolean?>(null) }
                    LaunchedEffect(vm) {
                        graph.settings.current().let {
                            vm.prefill(it.profile, it.name)
                            if (needsProfile == null) needsProfile = it.profile == null
                        }
                    }
                    var ready by remember { mutableStateOf(bridgeMode || OnboardingPermissions.bluetoothGranted(context)) }
                    val leave = { vm.releaseRing(); navController.popBackStack(Routes.RING_SETUP, inclusive = true); Unit }
                    if (needsProfile == null) {
                        Unit
                    } else if (needsProfile == true) {
                        AboutYouScreen(vm, onNext = { needsProfile = false }, onBack = leave, step = 0)
                    } else if (!ready) {
                        RingPermissionScreen(bridgeMode, onReady = { ready = true }, onBack = leave)
                    } else {
                        PairScreen(
                            vm, bridgeMode,
                            onProfile = { navController.navigate(Routes.RING_SETUP_HELLO) { launchSingleTop = true } },
                            onBack = leave,
                        )
                    }
                }
                composable(Routes.RING_SETUP_HELLO) { entry ->
                    val parent = remember(entry) { navController.getBackStackEntry(Routes.RING_SETUP) }
                    val vm = onboardingViewModel(parent, context, graph)
                    val done = { navController.popBackStack(Routes.RING_SETUP, inclusive = true); Unit }
                    RingHelloScreen(
                        vm, step = 0, onDone = done,
                        prefill = { graph.settings.current().let { vm.prefill(it.profile, it.name) } },
                        onSkip = { vm.releaseRing(); done() },
                        onBack = { vm.releaseRing(); navController.popBackStack() },
                    )
                }
            }
            coachRoutes(navController, graph, selectTab)
            treadmillRoutes(navController, graph)
            composable(Routes.HEALTH) {
                val vm: TodayViewModel = viewModel(factory = viewModelFactory { initializer { TodayViewModel(appTodayDeps(graph)) } })
                val measure: MeasureViewModel = viewModel(factory = viewModelFactory { initializer { MeasureViewModel(appMeasureDeps(graph)) } })
                val plan: PlanViewModel = viewModel(factory = viewModelFactory { initializer { PlanViewModel(appPlanDeps(graph, vm)) } })
                val home: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(appHomeDeps(graph)) } })
                val planState by plan.state.collectAsStateWithLifecycle()
                val homeState by home.state.collectAsStateWithLifecycle()
                MeasureSheet(measure, noRing = if (ringPaired) null else { m -> RingInviteCard(onAddRing = { measure.dismiss(); navController.navigate(Routes.RING_SETUP) { launchSingleTop = true } }, modifier = m) })
                val push: (String) -> Unit = { r -> navController.navigate(r) { launchSingleTop = true } }
                val routeScope = androidx.compose.runtime.rememberCoroutineScope()
                val onAction: (PlanAction) -> Unit = { a ->
                    when (a.kind) {
                        ActionKind.WEIGH_IN -> push(Routes.WEIGH_IN)
                        ActionKind.LOG_FOOD -> push(Routes.food(a.meal))
                        ActionKind.WAIST -> push(Routes.WAIST)
                        // No ring to see it: the user ticks the wind-down by hand.
                        ActionKind.WIND_DOWN -> if (a.manual) graph.appScope.launch {
                            withContext(Dispatchers.IO) { graph.coach.complete(ActionKind.WIND_DOWN, java.time.LocalDate.now(), java.time.Instant.now()) }
                        } else selectTab(Routes.SLEEP)
                        ActionKind.STEPS -> selectTab(Routes.BODY)
                        ActionKind.RING -> vm.refresh()
                        ActionKind.CHARGE_RING -> selectTab(Routes.ME)
                        ActionKind.WATER -> plan.addWater()
                        // As on Today: today's session preview (then the player), else the Plan tab.
                        ActionKind.WORKOUT -> routeScope.launch {
                            todaysWorkoutRoute(graph.coachPlatform, java.time.LocalDate.now())?.let(push) ?: selectTab(Routes.PLAN)
                        }
                    }
                }
                // The check-in sets the plan's tone: a low day softens its line.
                val tonedPlan = planState.copy(line = CheckInCopy.planLine(homeState.mood, planState.line))
                CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                    TodayScreen(
                        vm, onMeasure = { measure.open() },
                        onOpen = { metric ->
                            if (metric == HeroMetric.SLEEP) {
                                val st = vm.state.value
                                navController.navigate(Routes.sleepDetail(st.lastNight?.start?.toEpochMilli(), st.sleep?.value)) {
                                    launchSingleTop = true
                                }
                            } else selectTab(Routes.BODY)
                        },
                        setup = if (planState.showGoalsCard) { m ->
                            GoalsSetupCard(
                                onSet = { push(Routes.GOALS) },
                                onNotNow = plan::dismissGoalsCard, modifier = m,
                            )
                        } else null,
                        plan = { m -> TodayPlanSection(tonedPlan, onAction, m) },
                        primary = if (planState.loaded) { m -> PrimaryActionButton(planState.primary, onAction, m) } else null,
                        headerAction = { AskOrbButton(onClick = { selectTab(Routes.COACH) }) },
                        top = if (homeState.loaded) { m ->
                            androidx.compose.foundation.layout.Column(m) {
                                if (homeState.showFinishSetup) {
                                    FinishSetupCard(
                                        homeState.setupStep, SetupStep.COUNT,
                                        onResume = { navController.navigate(Routes.ONBOARDING) { launchSingleTop = true } },
                                        modifier = Modifier.padding(bottom = 16.dp),
                                    )
                                }
                                if (homeState.showWhatsNew) {
                                    WhatsNewCard(home::dismissWhatsNew, Modifier.padding(bottom = 16.dp))
                                }
                                CheckInCard(homeState.name, homeState.mood, homeState.streak, homeState.today, home::checkIn)
                            }
                        } else null,
                        progress = if (homeState.loaded) { m ->
                            OrbitProgressCard(
                                homeState, planState.doneCount, planState.actions.size,
                                bestStreak = maxOf(planState.actions.maxOfOrNull { it.streak } ?: 0, homeState.bestStreak), modifier = m,
                            )
                        } else null,
                        cards = if (homeState.loaded) { m ->
                            androidx.compose.foundation.layout.Row(m.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                                ScaleCard(
                                    homeState, onWeight = { push(Routes.WEIGHT) }, onWeighIn = { push(Routes.WEIGH_IN) },
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                                FoodCard(homeState, onFood = { selectTab(Routes.FOOD_TAB) }, onWater = plan::addWater, modifier = Modifier.weight(1f).fillMaxHeight())
                            }
                        } else null,
                        ringPaired = !homeState.loaded || homeState.ringPaired,
                        ringInvite = { m -> RingInviteCard(onAddRing = { push(Routes.RING_SETUP) }, modifier = m) },
                    )
                }
            }
            // The tab: no shared transition (no LocalNavAnimatedScope), just the NavHost fade.
            composable(Routes.SLEEP) {
                val vm: SleepViewModel = viewModel(factory = viewModelFactory { initializer { SleepViewModel(appSleepDeps(graph)) } })
                SleepScreen(
                    vm, onBack = { navController.popBackStack() },
                    noRing = if (ringPaired) null else { m -> RingInviteCard(onAddRing = { navController.navigate(Routes.RING_SETUP) { launchSingleTop = true } }, modifier = m) },
                )
            }
            // Pushed from Today's Sleep hero: the hero sky and arc grow into the header (tokens §6).
            composable(Routes.SLEEP_DETAIL, arguments = Routes.sleepDetailArguments) { entry ->
                val vm: SleepViewModel = viewModel(factory = viewModelFactory { initializer { SleepViewModel(appSleepDeps(graph)) } })
                CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                    SleepScreen(vm, onBack = { navController.popBackStack() }, focusNight = Routes.nightOf(entry), heroScore = Routes.scoreOf(entry))
                }
            }
            composable(Routes.BODY) {
                val vm: BodyViewModel = viewModel(factory = viewModelFactory { initializer { BodyViewModel(appBodyDeps(graph)) } })
                val measure: MeasureViewModel = viewModel(factory = viewModelFactory { initializer { MeasureViewModel(appMeasureDeps(graph)) } })
                MeasureSheet(measure, noRing = if (ringPaired) null else { m -> RingInviteCard(onAddRing = { measure.dismiss(); navController.navigate(Routes.RING_SETUP) { launchSingleTop = true } }, modifier = m) })
                // "Measure now" keeps its one tap: the sheet opens on Heart rate and starts it; the tiles stay to switch.
                // Without a ring nothing is started: the sheet invites one.
                BodyScreen(
                    vm, onMeasure = { if (ringPaired) measure.open(MeasureKind.HEART_RATE, autoStart = true) else measure.open() },
                    onWeight = { navController.navigate(Routes.WEIGHT) { launchSingleTop = true } },
                )
            }
            composable(Routes.WEIGHT) {
                val vm: WeightViewModel = viewModel(factory = viewModelFactory { initializer { WeightViewModel(appWeightDeps(graph)) } })
                WeightScreen(vm, onBack = { navController.popBackStack() }, onWeighIn = { navController.navigate(Routes.WEIGH_IN) { launchSingleTop = true } })
            }
            composable(Routes.WEIGH_IN) {
                val vm: WeighInViewModel = viewModel(factory = viewModelFactory { initializer { WeighInViewModel(appWeighInDeps(graph)) } })
                val simulated by graph.simulateScale.collectAsStateWithLifecycle()
                WeighInScreen(
                    vm, simulated = simulated, onBack = { navController.popBackStack() },
                    onOpenWeight = {
                        if (!navController.popBackStack(Routes.WEIGHT, inclusive = false)) {
                            navController.navigate(Routes.WEIGHT) { popUpTo(Routes.WEIGH_IN) { inclusive = true } }
                        }
                    },
                )
            }
            // The agent on the user's Orbit Server (Plan 3 will add an on-device one).
            composable(Routes.ASK) {
                val vm: AskViewModel = viewModel(factory = viewModelFactory { initializer { AskViewModel(appAskDeps(graph)) } })
                AskScreen(vm, onSetup = { navController.navigate(Routes.AGENT_SYNC) { launchSingleTop = true } }, onBack = { navController.popBackStack() })
            }
            composable(Routes.ME) {
                val vm: MeViewModel = viewModel(factory = viewModelFactory { initializer { MeViewModel(appMeDeps(graph)) } })
                // Every build: hidden until a shake on Me (the group says so), never reachable from outside the app.
                val developer = remember(graph) { AppDeveloperTools(graph) }
                MeScreen(
                    vm, developer,
                    onLicences = { navController.navigate(Routes.LICENCES) { launchSingleTop = true } },
                    onAgentSync = { navController.navigate(Routes.AGENT_SYNC) { launchSingleTop = true } },
                    onAutomaticChecks = { navController.navigate(Routes.AUTO_CHECKS) { launchSingleTop = true } },
                    updates = graph.updates,
                    onWeight = { navController.navigate(Routes.WEIGHT) { launchSingleTop = true } },
                    onForgetScale = { graph.appScope.launch { graph.settings.setPairedScale(null) } },
                    onGoals = { navController.navigate(Routes.GOALS) { launchSingleTop = true } },
                    onReminders = { navController.navigate(Routes.REMINDERS) { launchSingleTop = true } },
                    onFood = { selectTab(Routes.FOOD_TAB) },
                    onAddRing = { navController.navigate(Routes.RING_SETUP) { launchSingleTop = true } },
                    onAsk = { navController.navigate(Routes.ASK) { launchSingleTop = true } },
                    onHealthConnect = { navController.navigate(Routes.HEALTH_CONNECT) { launchSingleTop = true } },
                    onReset = {
                        // Everything is wiped: start again at Welcome.
                        navController.navigate(Routes.ONBOARDING) {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Routes.ME_DEVELOPER) {
                val vm: MeViewModel = viewModel(factory = viewModelFactory { initializer { MeViewModel(appMeDeps(graph)) } })
                val developer = remember(graph) { AppDeveloperTools(graph) }
                // The same callbacks as Me: no dead rows when it opens from You › Developer tools.
                MeScreen(
                    vm, developer, developerRevealed = true,
                    onLicences = { navController.navigate(Routes.LICENCES) { launchSingleTop = true } },
                    onAgentSync = { navController.navigate(Routes.AGENT_SYNC) { launchSingleTop = true } },
                    onAutomaticChecks = { navController.navigate(Routes.AUTO_CHECKS) { launchSingleTop = true } },
                    updates = graph.updates,
                    onWeight = { navController.navigate(Routes.WEIGHT) { launchSingleTop = true } },
                    onForgetScale = { graph.appScope.launch { graph.settings.setPairedScale(null) } },
                    onGoals = { navController.navigate(Routes.GOALS) { launchSingleTop = true } },
                    onReminders = { navController.navigate(Routes.REMINDERS) { launchSingleTop = true } },
                    onFood = { navController.navigate(Routes.FOOD_TAB) { launchSingleTop = true } },
                    onAddRing = { navController.navigate(Routes.RING_SETUP) { launchSingleTop = true } },
                    onAsk = { navController.navigate(Routes.ASK) { launchSingleTop = true } },
                    onHealthConnect = { navController.navigate(Routes.HEALTH_CONNECT) { launchSingleTop = true } },
                    onReset = {
                        navController.navigate(Routes.ONBOARDING) {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Routes.GOALS) {
                val vm: GoalsViewModel = viewModel(factory = viewModelFactory { initializer { GoalsViewModel(appGoalsDeps(graph)) } })
                GoalsScreen(vm, onboarding = false, onBack = { navController.popBackStack() }, onDone = { navController.popBackStack() })
            }
            composable(Routes.REMINDERS) {
                val vm: RemindersViewModel = viewModel(factory = viewModelFactory { initializer { RemindersViewModel(appRemindersDeps(graph)) } })
                RemindersScreen(vm, onBack = { navController.popBackStack() })
            }
            composable(Routes.FOOD_TAB) {
                val vm: FoodViewModel = viewModel(factory = viewModelFactory { initializer { FoodViewModel(appFoodDeps(graph), null) } })
                FoodScreen(vm, onBack = { navController.popBackStack() }, onPhoto = {
                    navController.navigate(Routes.foodPhoto(vm.state.value.meal)) { launchSingleTop = true }
                }, onDescribe = { navController.navigate(Routes.foodDescribe(vm.state.value.meal)) { launchSingleTop = true } },
                    onProve = { m -> navController.navigate(Routes.foodProof(m)) { launchSingleTop = true } })
            }
            composable(Routes.FOOD, arguments = Routes.foodArguments) { entry ->
                val meal = Routes.mealOf(entry.arguments?.getString("meal"))
                val vm: FoodViewModel = viewModel(factory = viewModelFactory { initializer { FoodViewModel(appFoodDeps(graph), meal) } })
                FoodScreen(vm, onBack = { navController.popBackStack() }, onPhoto = {
                    navController.navigate(Routes.foodPhoto(vm.state.value.meal)) { launchSingleTop = true }
                }, onDescribe = { navController.navigate(Routes.foodDescribe(vm.state.value.meal)) { launchSingleTop = true } },
                    onProve = { m -> navController.navigate(Routes.foodProof(m)) { launchSingleTop = true } })
            }
            composable(Routes.FOOD_PHOTO, arguments = Routes.foodArguments) { entry ->
                val meal = Routes.mealOf(entry.arguments?.getString("meal")) ?: dev.avijit.orbithealth.coach.Meal.SNACK
                val vm: dev.avijit.orbithealth.ui.food.PhotoEstimateViewModel = viewModel(factory = viewModelFactory {
                    initializer { dev.avijit.orbithealth.ui.food.PhotoEstimateViewModel(appPhotoEstimateDeps(graph), meal) }
                })
                val proofCtx = LocalContext.current
                val proofScope = androidx.compose.runtime.rememberCoroutineScope()
                dev.avijit.orbithealth.ui.food.PhotoEstimateScreen(
                    vm, onBack = { navController.popBackStack() }, onManual = { navController.popBackStack() },
                    onSetUpServer = { navController.navigate(Routes.AGENT_SYNC) { popUpTo(Routes.FOOD) ; launchSingleTop = true } },
                    onProve = { photo, m ->
                        proofScope.launch {
                            val r = withContext(Dispatchers.IO) { graph.proofCapture.prove(photo, m.name.lowercase(), dev.avijit.orbithealth.sync.ProofRequest.MEAL) }
                            android.widget.Toast.makeText(proofCtx, r.message, android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                )
            }
            composable(Routes.FOOD_PROOF, arguments = Routes.foodProofArguments) { entry ->
                val meal = Routes.mealOf(entry.arguments?.getString("meal")) ?: dev.avijit.orbithealth.coach.Meal.SNACK
                val kind = entry.arguments?.getString("kind") ?: dev.avijit.orbithealth.sync.ProofRequest.MEAL
                val grams = entry.arguments?.getInt("grams")?.takeIf { it > 0 }
                val vm: dev.avijit.orbithealth.ui.food.ProofViewModel = viewModel(factory = viewModelFactory {
                    initializer {
                        dev.avijit.orbithealth.ui.food.ProofViewModel(meal, kind, grams, prove = { photo, m, k, g ->
                            withContext(Dispatchers.IO) { graph.proofCapture.prove(photo, m, k, portionGrams = g) }
                        })
                    }
                })
                dev.avijit.orbithealth.ui.food.ProofScreen(vm, onDone = { navController.popBackStack() })
            }
            composable(Routes.FOOD_DESCRIBE, arguments = Routes.foodArguments) { entry ->
                val meal = Routes.mealOf(entry.arguments?.getString("meal")) ?: dev.avijit.orbithealth.coach.Meal.SNACK
                val vm: dev.avijit.orbithealth.ui.food.PhotoEstimateViewModel = viewModel(factory = viewModelFactory {
                    initializer {
                        dev.avijit.orbithealth.ui.food.PhotoEstimateViewModel(
                            appPhotoEstimateDeps(graph), meal, source = dev.avijit.orbithealth.ui.food.EstimateSource.TEXT,
                        )
                    }
                })
                dev.avijit.orbithealth.ui.food.PhotoEstimateScreen(
                    vm, onBack = { navController.popBackStack() }, onManual = { navController.popBackStack() },
                    onSetUpServer = { navController.navigate(Routes.AGENT_SYNC) { popUpTo(Routes.FOOD) ; launchSingleTop = true } },
                )
            }
            composable(Routes.HEALTH_CONNECT) {
                dev.avijit.orbithealth.ui.healthconnect.HealthConnectScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.WAIST) {
                WaistScreen(remember(graph) { appWaistDeps(graph) }, onBack = { navController.popBackStack() })
            }
            composable(Routes.LICENCES) { LicencesScreen(onBack = { navController.popBackStack() }) }
            composable(Routes.AUTO_CHECKS) {
                val vm: AutomaticChecksViewModel =
                    viewModel(factory = viewModelFactory { initializer { AutomaticChecksViewModel(appAutomaticChecksDeps(graph)) } })
                AutomaticChecksScreen(vm, onBack = { navController.popBackStack() })
            }
            composable(Routes.AGENT_SYNC) {
                val vm: AgentSyncViewModel = viewModel(factory = viewModelFactory { initializer { AgentSyncViewModel(appAgentSyncDeps(graph)) } })
                AgentSyncScreen(vm, onBack = { navController.popBackStack() }, allowPastedLink = BuildAgentDebug.ALLOW_PASTED_LINK)
            }
        }
       }
      }
        // One floating bar shared by every main tab; it stays put while the tabs cross-fade beneath it.
        AnimatedVisibility(
            onMainTab, modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(280)), exit = fadeOut(tween(200)),
        ) {
            // Tapping the tab you are on (or under, like Sleep from You) pops back to that tab's root.
            OrbitBottomBar(barRoute, onSelect = { tab -> if (tab == barRoute) { if (!navController.popBackStack(tab, inclusive = false)) selectTab(tab) } else selectTab(tab) })
        }
    }
}

/** A flow built on first collection, off the main thread (the database opens lazily on its first user). */
private fun <T> io(f: () -> Flow<T>): Flow<T> = flow { emitAll(f()) }.flowOn(Dispatchers.IO)

/** Today's home cards: the check-in log and What's new in settings; the latest weigh-in and today's food. */
fun appHomeDeps(graph: AppGraph) = HomeDeps(
    settings = graph.settings.values,
    saveCheckIn = { log, stats -> graph.settings.setCheckIn(log, stats) },
    setWhatsNewSeen = { graph.settings.setWhatsNewSeen(it) },
    latestWeight = io { graph.bodyMeasurements.latest() },
    foodToday = io { graph.food.day(java.time.LocalDate.now()) },
)

/** Today's plan: facts from the coach repository, refreshed when weigh-ins, food, completions, settings or sync change. */
fun appPlanDeps(graph: AppGraph, today: TodayViewModel) = PlanDeps(
    facts = { now, steps, target -> withContext(Dispatchers.IO) { graph.coach.facts(now, steps, target) } },
    record = { withContext(Dispatchers.IO) { graph.coach.record(it) } },
    changes = io {
        val day = java.time.LocalDate.now().toEpochDay()
        merge(
            graph.bodyMeasurements.latest(),
            graph.database.foodDao().days(day - 1, day + 1),
            graph.database.coachDao().completionsFrom(day - 1),
            graph.syncEngine.state,
        )
    },
    stepGoal = today.state.map { it.goals.firstOrNull() },
    settings = graph.settings.values,
    dismissGoalsCard = { graph.settings.setGoalsAsked() },
    addWater = {
        withContext(Dispatchers.IO) { graph.food.addWater(FoodRepository.GLASS_ML, java.time.LocalDate.now()) }
    },
    clock = Clock.systemDefaultZone(),
)

fun appGoalsDeps(graph: AppGraph) = GoalsDeps(
    settings = graph.settings.values,
    save = { graph.settings.setCoachGoals(it) },
    markNotificationsAsked = { graph.settings.setNotificationsAsked() },
)

fun appRemindersDeps(graph: AppGraph) = RemindersDeps(
    settings = graph.settings.values,
    set = { k, s -> graph.settings.setReminder(k, s) },
    setQuiet = { a, b -> graph.settings.setQuietHours(a, b) },
    setBatteryAlerts = { graph.settings.setBatteryAlerts(it) },
    setRingThreshold = { graph.settings.setRingLowThreshold(it) },
    markNotificationsAsked = { graph.settings.setNotificationsAsked() },
)

/** The Food log over the encrypted database; the barcode lookup is the only network call, on the user's tap. */
fun appFoodDeps(graph: AppGraph) = FoodDeps(
    day = { d -> io { graph.food.day(d) } },
    recents = io { graph.food.recents() },
    favourites = io { graph.food.favourites() },
    settings = graph.settings.values,
    latestKg = io { graph.bodyMeasurements.latest().map { it?.kg } },
    // Real steps win; until a ring has counted some, the activity level from setup stands in.
    avgSteps = { withContext(Dispatchers.IO) { averageSteps(graph) ?: graph.settings.current().activityLevel?.typicalSteps } },
    log = { item, meal, day, barcode -> withContext(Dispatchers.IO) { graph.food.log(item, meal, day, barcode = barcode) } },
    addWater = { ml, day -> withContext(Dispatchers.IO) { graph.food.addWater(ml, day) } },
    delete = { id -> withContext(Dispatchers.IO) { graph.food.delete(id) } },
    setFavourite = { item, on -> withContext(Dispatchers.IO) { graph.food.setFavourite(item, on) } },
    lookup = { code -> graph.foodLookup.lookup(code) },
    clock = Clock.systemDefaultZone(),
    outlive = graph.appScope,
    // No kcal typed: the paired server's text estimate when it has a model, else the phone's table and pack meals.
    guesser = dev.avijit.orbithealth.food.FoodGuesser(
        estimateText = { description, meal -> withContext(Dispatchers.IO) { graph.server.estimateFoodText(description, meal.name) } },
        templates = { withContext(Dispatchers.IO) { graph.content.pack.value.meals } },
        // The typed food is nutrition data: sent only when the pairing shares the nutrition scope.
        serverAllowed = { withContext(Dispatchers.IO) { graph.serverSharesNutrition() } },
    ),
    logEstimated = { item, meal, day -> withContext(Dispatchers.IO) { graph.food.log(item, meal, day, estimated = true) } },
)

/** Food log › Photo: the paired server's estimate and lookup, and the food log's photo write. */
fun appPhotoEstimateDeps(graph: AppGraph) = dev.avijit.orbithealth.ui.food.PhotoEstimateDeps(
    paired = { withContext(Dispatchers.IO) { graph.server.current() != null } },
    estimate = { jpeg, hint, meal -> withContext(Dispatchers.IO) { graph.server.estimateFood(jpeg, hint, meal.name) } },
    estimateText = { description, meal -> withContext(Dispatchers.IO) { graph.server.estimateFoodText(description, meal.name) } },
    lookup = { name -> withContext(Dispatchers.IO) { graph.server.lookupFood(name) } },
    log = { items, meal, day -> withContext(Dispatchers.IO) { graph.food.logPhoto(items, meal, day) } },
    clock = Clock.systemDefaultZone(),
)

/** Mean steps over the last seven full days that have any (the kcal guide's activity factor), or null. */
internal suspend fun averageSteps(graph: AppGraph): Int? {
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.LocalDate.now(zone)
    val days = (1L..7L).map { n ->
        val d = today.minusDays(n)
        val start = d.atStartOfDay(zone).toInstant()
        val end = d.plusDays(1).atStartOfDay(zone).toInstant()
        DailySteps.of(
            graph.repository.samples(Metric.STEPS, start, end).first(),
            DailySteps.totalsForDay(graph.repository.samples(Metric.STEPS_DAY_TOTAL, start, end.plus(DailySteps.CarryOver)).first(), start, end),
        )
    }.filter { it > 0 }
    return if (days.isEmpty()) null else days.average().toInt()
}

/** The waist check-in: the waist in settings, and this week's completion for the streak. */
fun appWaistDeps(graph: AppGraph) = WaistDeps(
    settings = graph.settings.values,
    save = { cm ->
        graph.settings.setWaistCm(cm)
        withContext(Dispatchers.IO) {
            graph.coach.complete(ActionKind.WAIST, java.time.LocalDate.now(), java.time.Instant.now())
        }
    },
)

/** Weight & body over the encrypted database (weigh-ins) and settings (profile). */
fun appWeightDeps(graph: AppGraph) = WeightDeps(
    settings = graph.settings.values,
    measurements = { from, to -> graph.bodyMeasurements.measurements(from, to) },
    delete = { id -> withContext(Dispatchers.IO) { graph.bodyMeasurements.delete(id) } },
    unassigned = graph.bodyMeasurements.unassigned(),
    claim = { id -> withContext(Dispatchers.IO) { graph.bodyMeasurements.claim(id) } },
    reject = { id -> withContext(Dispatchers.IO) { graph.bodyMeasurements.reject(id) } },
    clock = Clock.systemDefaultZone(),
    saveWaist = { graph.settings.setWaistCm(it) },
    saveFatOffset = { pts, method, date -> graph.settings.setFatCalibration(pts, method, date) },
    saveEastAsian = { graph.settings.setFatEquationEastAsian(it) },
    saveAthletic = { graph.settings.setBmrAthletic(it) },
    batteryTrusted = graph::scaleBatteryTrusted,
)

/** Weigh in: the scale source (Bluetooth or the developer simulator), the weigh-in store and settings. */
fun appWeighInDeps(graph: AppGraph) = WeighInDeps(
    settings = graph.settings.values,
    source = { graph.scaleSource() },
    saveFinal = { f, device -> withContext(Dispatchers.IO) { graph.bodyMeasurements.saveFinal(f, device) } },
    saveStored = { records, device ->
        val profileKg = graph.settings.current().profile?.weightKg?.toDouble()
        withContext(Dispatchers.IO) { graph.bodyMeasurements.saveStoredRecords(records, device, profileKg) }
    },
    pairScale = { graph.settings.setPairedScale(it) },
    saveBattery = {
        graph.settings.setScaleBattery(it)
        runCatching { graph.battery.onScaleReading(graph.scaleBatteryTrusted(graph.settings.current().pairedScale?.familyId)) }
    },
    onConnect = { ok -> graph.settings.recordScaleConnect(ok) },
    saveAboutYou = { a ->
        val s = graph.settings.current()
        val p = s.profile ?: Settings.DEFAULT_PROFILE
        graph.settings.setProfile(p.copy(heightCm = a.heightCm, sex = a.sex))
        graph.settings.setBirthDate(a.birthDate)
    },
    saveWeight = { graph.settings.setProfileWeight(it) },
    latestKg = { withContext(Dispatchers.IO) { graph.bodyMeasurements.latest().first()?.kg } },
    vendorApp = graph::scaleVendorApp,
    clock = Clock.systemDefaultZone(),
)

/** Today wired to the encrypted database, settings, the sync engine and the vendor-app detector. */
fun appTodayDeps(graph: AppGraph) = TodayDeps(
    // The repository (and so the database) is first touched inside the flow, on the compute dispatcher. Steps and
    // heart rate include other sources (Health Connect, the phone), the ring winning the same minutes.
    samples = { metric, from, to -> graph.canonical.samples(metric, from, to) },
    sleepSessions = { from, to -> graph.repository.sleepSessions(from, to) },
    settings = graph.settings.values,
    syncState = graph.syncEngine.state,
    lastSyncedAt = graph.settings.values.map { it.lastSyncedAt }.distinctUntilChanged(),
    vendorInstalled = graph.coexistence.changes,
    bannerDismissedAt = graph.settings.values.map { it.coexistenceBannerDismissedAt }.distinctUntilChanged(),
    dismissBanner = { graph.settings.setCoexistenceBannerDismissedAt(it) },
    refresh = { withContext(Dispatchers.Default) { graph.syncEngine.syncOnce() } },
    clock = Clock.systemDefaultZone(),
    vendorAppName = graph.vendorAppName,
    estimates = { from, to -> graph.sleepEstimates.estimates(from, to) },
    answerEstimate = { answerEstimate(graph, it) },
    detectEstimates = { withContext(Dispatchers.IO) { graph.sleepEstimates.refresh() } },
)

/** Stores a Yes / Adjust / No on an estimated night or nap. */
private suspend fun answerEstimate(graph: AppGraph, a: EstimateAnswer) {
    withContext(Dispatchers.IO) {
        when (a) {
            is EstimateAnswer.Confirm -> graph.sleepEstimates.confirm(a.id, a.start, a.end)
            is EstimateAnswer.Dismiss -> graph.sleepEstimates.dismiss(a.id)
        }
    }
}

/** Sleep wired to the encrypted database and settings. */
fun appSleepDeps(graph: AppGraph) = SleepDeps(
    samples = { metric, from, to -> graph.repository.samples(metric, from, to) },
    sleepSessions = { from, to -> graph.repository.sleepSessions(from, to) },
    settings = graph.settings.values,
    clock = Clock.systemDefaultZone(),
    estimates = { from, to -> graph.sleepEstimates.estimates(from, to) },
    answerEstimate = { answerEstimate(graph, it) },
    detectEstimates = { withContext(Dispatchers.IO) { graph.sleepEstimates.refresh() } },
)

/** Body wired to the database and settings. */
fun appBodyDeps(graph: AppGraph) = BodyDeps(
    samples = { metric, from, to -> graph.canonical.samples(metric, from, to) },
    sleepSessions = { from, to -> graph.repository.sleepSessions(from, to) },
    workouts = { from, to -> graph.repository.workouts(from, to) },
    settings = graph.settings.values,
    clock = Clock.systemDefaultZone(),
)

/** The Measure sheet: the cached ring capabilities, the sync engine's link (readings are stored) and the store. */
fun appMeasureDeps(graph: AppGraph) = MeasureDeps(
    capabilities = graph.settings.ringCapabilities,
    measure = { kind -> graph.syncEngine.measure(kind).flowOn(Dispatchers.Default) },
    samples = { metric, from, to -> graph.repository.samples(metric, from, to).flowOn(Dispatchers.Default) },
    clock = Clock.systemDefaultZone(),
)

/** The mode chooser over AppGraph's stores. */
@Composable
internal fun modeViewModel(graph: AppGraph): dev.avijit.orbithealth.ui.coach.ModeViewModel = viewModel(factory = viewModelFactory {
    initializer {
        dev.avijit.orbithealth.ui.coach.ModeViewModel(
            graph.modeStore, graph.coachPlatform.checkIns, graph.insightLog, Clock.systemDefaultZone(), graph.careGate,
            removeMistaken = { graph.cycleStore().removeMistakenPregnancy() },
            pregnancyRecorded = kotlinx.coroutines.flow.flow { emitAll(graph.cycleStore().settings) }.map { it.pregnancyRecorded },
        )
    }
})

/** Setup 2's shared state, scoped to the onboarding graph (one per visit). */
@Composable
private fun setupViewModel(nav: NavHostController, entry: NavBackStackEntry, graph: AppGraph): SetupViewModel {
    val parent = remember(entry) { nav.getBackStackEntry(Routes.ONBOARDING) }
    return viewModel(parent, factory = viewModelFactory { initializer { SetupViewModel(appSetupDeps(graph)) } })
}

/** Agent & sync inside setup, shared by the agent step and server pairing (scoped to the onboarding graph). */
@Composable
private fun setupAgentViewModel(nav: NavHostController, entry: NavBackStackEntry, graph: AppGraph): AgentSyncViewModel {
    val parent = remember(entry) { nav.getBackStackEntry(Routes.ONBOARDING) }
    return viewModel(parent, factory = viewModelFactory { initializer { AgentSyncViewModel(appAgentSyncDeps(graph)) } })
}

/** Setup 2 over settings, the latest weigh-in and the paired server. */
fun appSetupDeps(graph: AppGraph) = SetupDeps(
    settings = graph.settings.values,
    latestKg = io { graph.bodyMeasurements.latest().map { it?.kg } },
    server = flow {
        runCatching { withContext(Dispatchers.IO) { graph.server.current() } }
        emitAll(graph.server.pairedServer)
    },
    // Setup 3 saved the kit, limits and athlete as the user went: build the first programme from them.
    store = SettingsSetupStore(graph.settings, onCompleted = {
        withContext(Dispatchers.IO) { graph.coachPlatform.finishSetup(graph.coachSetup::builtKey, graph.coachSetup::markBuilt) }
    }),
)

/** What setup writes besides the profile and goals screens: only onboarding keys, plus the activity level and check-in. */
private class SettingsSetupStore(private val settings: Settings, private val onCompleted: suspend () -> Unit = {}) : SetupStore {
    override suspend fun recordStep(route: String) {
        settings.setOnboardingStep(route)
        // Setup 3's athlete step ran (after kit and limits): no separate Meet your coach later.
        if (route == SetupStep.ATHLETE.route) settings.setCoachIntroSeen()
    }
    override suspend fun begin(upgrade: Boolean) {
        settings.setOnboardingStarted()
        settings.setOnboardingUpgrade(upgrade)
    }
    override suspend fun saveActivity(level: dev.avijit.orbithealth.coach.ActivityLevel) { settings.setActivityLevel(level) }
    override suspend fun postpone() {
        settings.postponeOnboarding()
        onCompleted() // kit or limits answered before "Finish later" still shape the programme
    }
    override suspend fun complete(mood: dev.avijit.orbithealth.ui.home.Mood?, today: java.time.LocalDate) {
        mood?.let {
            val cur = settings.current()
            val (log, stats) = dev.avijit.orbithealth.ui.home.checkInWrite(cur.checkInLog, cur.checkInStats, today, it)
            settings.setCheckIn(log, stats)
        }
        settings.setGoalsAsked()
        settings.setWhatsNewSeen(dev.avijit.orbithealth.ui.home.WhatsNew.KEY)
        settings.completeOnboarding(OnboardingGate.VERSION)
        onCompleted()
    }
}

@Composable
private fun onboardingViewModel(owner: androidx.lifecycle.ViewModelStoreOwner, context: Context, graph: AppGraph): OnboardingViewModel =
    viewModel(owner, factory = viewModelFactory { initializer { OnboardingViewModel(appOnboardingDeps(context.applicationContext, graph)) } })

/** Onboarding wired to the real scanner, transport, settings and sync service. */
fun appOnboardingDeps(app: Context, graph: AppGraph) = OnboardingDeps(
    scan = { RingScanner(app, graph.ringRegistry).scan() },
    bridgeMode = graph::usesDebugBridge,
    connect = graph::connectTo,
    store = SettingsOnboardingStore(graph.settings),
    startSync = { SyncService.start(app) },
    batteryExempt = { BatteryOptimization.isExempt(app) },
    logError = { msg, e -> Log.w("OrbitOnboarding", msg, e) },
)

private class SettingsOnboardingStore(private val settings: Settings) : OnboardingStore {
    override suspend fun saveName(name: String?) { settings.setName(name) }
    override suspend fun saveProfile(profile: UserProfile) { settings.setProfile(profile) }
    override suspend fun saveBirthDate(date: java.time.LocalDate) { settings.setBirthDate(date) }
    override suspend fun saveRing(ring: PairedRing) { settings.setPairedRing(ring) }
    override suspend fun saveCapabilities(caps: RingCapabilities) { settings.setRingCapabilities(caps) }
    override suspend fun saveRingInfo(name: String?, info: DeviceInfo) {
        settings.setRingName(name)
        settings.setDeviceInfo(info)
    }
    override suspend fun batteryPromptAsked() = settings.current().batteryPromptAsked
    override suspend fun markBatteryPromptAsked() { settings.setBatteryPromptAsked() }
}

/** Agent & sync over the server repository (the app's only network door). */
fun appAgentSyncDeps(graph: AppGraph) = AgentSyncDeps(
    paired = graph.server.pairedServer,
    lastSync = graph.server.lastSyncResult,
    load = { withContext(Dispatchers.IO) { graph.server.current() } },
    pair = { link, scopes -> withContext(Dispatchers.IO) { graph.server.pair(link, scopes) } },
    unpair = { withContext(Dispatchers.IO) { graph.server.unpair() } },
    setScopes = { withContext(Dispatchers.IO) { graph.server.setScopes(it) } },
    accessLog = { withContext(Dispatchers.IO) { graph.server.accessLog() } },
    syncNow = { withContext(Dispatchers.IO) { graph.server.syncNow() } },
    clock = Clock.systemDefaultZone(),
)

/** Ask: questions go to the paired server's agent; mini charts re-read this phone's encrypted database. */
fun appAskDeps(graph: AppGraph) = AskDeps(
    paired = graph.server.pairedServer,
    load = { withContext(Dispatchers.IO) { graph.server.current() } },
    // The coach may write memory only while "Learn from our chats" is on (the server fails closed without it).
    ask = { q, history -> withContext(Dispatchers.IO) { graph.server.ask(q, history, learn = graph.coachPlatform.setupStore.setup.first().learnFromChats, mode = graph.modeDto()) } },
    samples = { metric, from, to -> withContext(Dispatchers.IO) { graph.repository.samples(metric, from, to).first() } },
    clock = Clock.systemDefaultZone(),
    zone = java.time.ZoneId.systemDefault(),
    session = graph.askSession,
    askTopic = { q, history, topic ->
        withContext(Dispatchers.IO) { graph.server.ask(q, history, learn = graph.coachPlatform.setupStore.setup.first().learnFromChats, mode = graph.modeDto(), topic = topic) }
    },
    afterAnswer = { q, topic -> withContext(Dispatchers.IO) { graph.afterChatAnswer(q, topic) } },
)

/** Automatic checks: cached capabilities and schedules from settings; reading and applying through the sync engine. */
fun appAutomaticChecksDeps(graph: AppGraph) = AutomaticChecksDeps(
    settings = graph.settings.values,
    saveWanted = { graph.settings.setRingMonitoringWanted(it) },
    readFromRing = { withContext(Dispatchers.Default) { graph.syncEngine.readMonitoring() } },
    apply = { withContext(Dispatchers.Default) { graph.syncEngine.applyMonitoringNow() } },
    clock = Clock.systemDefaultZone(),
)

/** Me wired to settings, the sync engine (link state, ring settings) and the sync mode. */
fun appMeDeps(graph: AppGraph) = MeDeps(
    settings = graph.settings.values,
    syncState = graph.syncEngine.state,
    linked = graph.syncEngine.linked,
    mode = graph.modeChanges,
    store = SettingsMeStore(graph.settings),
    clock = Clock.systemDefaultZone(),
    serverName = graph.server.pairedServer.map { it?.name },
    sentSince = { from -> graph.server.bytesSentSince(from).flowOn(Dispatchers.IO) },
    vendorAppName = graph.vendorAppName,
    bridgeActive = graph.bridgeActive,
)

private class SettingsMeStore(private val settings: Settings) : MeStore {
    override suspend fun setAppLockEnabled(v: Boolean) { settings.setAppLockEnabled(v) }
    override suspend fun setStepGoalBase(v: Int) { settings.setStepGoalBase(v) }
    override suspend fun setSleepGoalMin(v: Int) { settings.setSleepGoalMin(v) }
    override suspend fun setBedtimeTarget(v: LocalTime) { settings.setBedtimeTarget(v) }
    override suspend fun setProfile(p: UserProfile) { settings.setProfile(p) }
    override suspend fun setName(name: String?) { settings.setName(name) }
}
