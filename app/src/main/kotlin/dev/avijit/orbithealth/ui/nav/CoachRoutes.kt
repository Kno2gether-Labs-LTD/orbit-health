package dev.avijit.orbithealth.ui.nav

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.AppGraph
import dev.avijit.orbithealth.BuildConfig
import dev.avijit.orbithealth.coach.ActionKind
import dev.avijit.orbithealth.coach.PlanAction
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.content.ExerciseDef
import dev.avijit.orbithealth.ring.totalSleepSec
import dev.avijit.orbithealth.ui.ask.AskViewModel
import dev.avijit.orbithealth.ui.coach.CoachChatContent
import dev.avijit.orbithealth.ui.coach.CoachChatViewModel
import dev.avijit.orbithealth.ui.coach.CoachSetupContent
import dev.avijit.orbithealth.ui.coach.CoachSetupViewModel
import dev.avijit.orbithealth.ui.coach.CoachUiDeps
import dev.avijit.orbithealth.ui.coach.CoachVoice
import dev.avijit.orbithealth.ui.coach.MemoryContent
import dev.avijit.orbithealth.ui.coach.MemoryViewModel
import dev.avijit.orbithealth.ui.coach.MicPermission
import dev.avijit.orbithealth.ui.coach.MicUi
import dev.avijit.orbithealth.ui.coach.VoiceIntents
import dev.avijit.orbithealth.ui.coach.VoicePickerContent
import dev.avijit.orbithealth.ui.coach.VoiceState
import dev.avijit.orbithealth.ui.coach.WorkoutIntent
import dev.avijit.orbithealth.ui.coach.rememberCoachVoice
import dev.avijit.orbithealth.ui.coach.rememberMicAccess
import dev.avijit.orbithealth.ui.coach.PlanViewModel
import dev.avijit.orbithealth.ui.cycle.GetHelpScreen
import dev.avijit.orbithealth.ui.cycle.PregnancyDeps
import dev.avijit.orbithealth.ui.cycle.PregnancyLinks
import dev.avijit.orbithealth.ui.cycle.PregnancyScreen
import dev.avijit.orbithealth.ui.cycle.PregnancyViewModel
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.SquareButton
import dev.avijit.orbithealth.ui.devices.DevicesFacts
import dev.avijit.orbithealth.ui.devices.DevicesHubContent
import dev.avijit.orbithealth.ui.devices.DevicesLinks
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.home.FinishSetupCard
import dev.avijit.orbithealth.ui.home.HomeViewModel
import dev.avijit.orbithealth.ui.library.ExerciseDetailContent
import dev.avijit.orbithealth.ui.library.LibraryContent
import dev.avijit.orbithealth.ui.onboarding.MeetCoachIntro
import dev.avijit.orbithealth.ui.onboarding.SetupStep
import dev.avijit.orbithealth.ui.orb.OrbState
import dev.avijit.orbithealth.ui.plan.PlanContent
import dev.avijit.orbithealth.ui.plan.ProgramViewModel
import dev.avijit.orbithealth.ui.plan.SessionPreviewContent
import dev.avijit.orbithealth.ui.today.CoachTodayContent
import dev.avijit.orbithealth.ui.today.CoachTodayViewModel
import dev.avijit.orbithealth.ui.today.TodayFacts
import dev.avijit.orbithealth.ui.today.TodayViewModel
import dev.avijit.orbithealth.ui.workout.CoachMedia
import dev.avijit.orbithealth.ui.workout.Feel
import dev.avijit.orbithealth.ui.workout.OpenedMedia
import dev.avijit.orbithealth.ui.workout.WorkoutPhase
import dev.avijit.orbithealth.ui.workout.WorkoutScreen
import dev.avijit.orbithealth.ui.workout.WorkoutViewModel
import dev.avijit.orbithealth.ui.you.WorkoutHistoryContent
import dev.avijit.orbithealth.ui.you.YouContent
import dev.avijit.orbithealth.ui.you.YouFacts
import dev.avijit.orbithealth.ui.you.YouLinks
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The content pack, first read off the main thread (constructing the repository reads the cached manifest). */
fun contentPack(graph: AppGraph): Flow<ContentPack> = flow { emitAll(withContext(Dispatchers.IO) { graph.content }.pack) }.flowOn(Dispatchers.IO)

fun appCoachUiDeps(graph: AppGraph, live: Boolean = false) = CoachUiDeps(
    platform = graph.coachPlatform,
    pack = contentPack(graph),
    clock = Clock.systemDefaultZone(),
    // Workout and rest screens: the strap first, then the ring's live reading (AppGraph.liveHeartRate).
    heartRate = if (live) graph.liveHeartRate else flowOf(null),
    today = dev.avijit.orbithealth.ui.coach.CoachDates.ticking(),
    diet = graph.foodPrefs.prefs.map { it.dietCodes().toSet() },
    places = graph.placeStore,
    insights = graph.insightLog,
    precheck = graph.precheckHolder,
    mode = { graph.modeRules().mode },
)

/** The Devices hub's strap and cuff actions over AppGraph.sensors (StandardSensors). */
fun appSensorDeps(graph: AppGraph) = object : dev.avijit.orbithealth.ui.devices.SensorDeps {
    override val paired = graph.sensors.paired
    override fun kindOf(familyId: String) = graph.sensors.registry.family(familyId)?.kind
    override fun scan() = graph.sensors.scan()
    override suspend fun pair(found: dev.avijit.orbithealth.sensors.FoundSensor) = graph.sensors.pair(found)
    override suspend fun unpair(address: String) = graph.sensors.unpair(address)
    override suspend fun readCuff(): Int = withContext(Dispatchers.IO) { graph.sensors.readCuff() }
}

/** Exercise media from the content cache, leased while shown. */
fun appCoachMedia(graph: AppGraph) = CoachMedia { id, gender, loop ->
    val content = withContext(Dispatchers.IO) { graph.content }
    val lease = content.lease(id, gender, loop)
    OpenedMedia(lease.files.still, lease.files.loop) { lease.close() }
}

fun openUrl(context: Context, url: String) {
    if (!url.startsWith("https://")) return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** An exercise to show on the athlete cards: a squat with media, else the first one. */
fun sampleExercise(catalog: List<ExerciseDef>): String? =
    (catalog.firstOrNull { it.pattern == "squat" && it.media.size == 2 } ?: catalog.firstOrNull { it.media.isNotEmpty() } ?: catalog.firstOrNull())?.id

/** [workoutActionRoute] for [date]'s plan, read off the main thread (for screens without the coach view model). */
suspend fun todaysWorkoutRoute(platform: dev.avijit.orbithealth.coach.platform.CoachPlatform, date: java.time.LocalDate): String? =
    workoutActionRoute(withContext(Dispatchers.IO) { runCatching { platform.training.today(date).first() }.getOrNull() })

/** Where Today's "Start your workout" goes: today's session preview (then the player), or null on a rest day. */
fun workoutActionRoute(plan: dev.avijit.orbithealth.coach.engine.TodayPlan?): String? =
    plan?.session?.id?.takeIf { it.isNotBlank() }?.let(Routes::session)

@Composable
internal fun coachSetupViewModel(graph: AppGraph): CoachSetupViewModel =
    viewModel(factory = viewModelFactory { initializer { CoachSetupViewModel(appCoachUiDeps(graph)) } })

/** The mic for a screen: just-in-time permission, then listen. [onText] gets the final words. */
private class MicController(val ui: MicUi, val tap: () -> Unit)

@Composable
private fun rememberMic(voice: CoachVoice?, vs: VoiceState, onText: (String) -> Unit): MicController {
    val access = rememberMicAccess()
    val ui = MicUi(
        available = voice != null && vs.canListen,
        denied = access.permission == MicPermission.DENIED,
        listening = vs.listening, partial = vs.partial, error = vs.error ?: vs.unavailableReason.takeIf { voice != null && !vs.canListen },
    )
    return MicController(ui) {
        val v = voice ?: return@MicController
        if (vs.listening) v.stopListening() else access.request { v.listen(onText) }
    }
}

/** The coach-first destinations: the four tabs and the screens they open. */
fun NavGraphBuilder.coachRoutes(nav: NavHostController, graph: AppGraph, selectTab: (String) -> Unit) {
    val push: (String) -> Unit = { r -> nav.navigate(r) { launchSingleTop = true } }

    composable(Routes.TODAY) {
        val deps = remember(graph) { appCoachUiDeps(graph) }
        val coach: CoachTodayViewModel = viewModel(factory = viewModelFactory { initializer { CoachTodayViewModel(deps, wellbeing = graph.wellbeing) } })
        val today: TodayViewModel = viewModel(factory = viewModelFactory { initializer { TodayViewModel(appTodayDeps(graph)) } })
        val plan: PlanViewModel = viewModel(factory = viewModelFactory { initializer { PlanViewModel(appPlanDeps(graph, today)) } })
        val home: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(appHomeDeps(graph)) } })
        val cs by coach.state.collectAsStateWithLifecycle()
        val ts by today.state.collectAsStateWithLifecycle()
        val ps by plan.state.collectAsStateWithLifecycle()
        val hs by home.state.collectAsStateWithLifecycle()
        val onAction: (PlanAction) -> Unit = { a ->
            when (a.kind) {
                ActionKind.WEIGH_IN -> push(Routes.WEIGH_IN)
                ActionKind.LOG_FOOD -> push(Routes.food(a.meal))
                ActionKind.WAIST -> push(Routes.WAIST)
                ActionKind.WIND_DOWN -> if (a.manual) graph.appScope.launch {
                    withContext(Dispatchers.IO) { graph.coach.complete(ActionKind.WIND_DOWN, java.time.LocalDate.now(), Instant.now()) }
                } else selectTab(Routes.SLEEP)
                ActionKind.STEPS -> selectTab(Routes.BODY)
                ActionKind.RING -> today.refresh()
                ActionKind.CHARGE_RING -> push(Routes.DEVICES_HUB)
                ActionKind.WATER -> plan.addWater()
                // Today's session preview first (its Start opens the player); the Plan tab when there is none today.
                ActionKind.WORKOUT -> workoutActionRoute(cs.plan)?.let(push) ?: selectTab(Routes.PLAN)
            }
        }
        val facts = TodayFacts(
            name = hs.name, sleepMin = ts.lastNight?.totalSleepSec?.div(60), readiness = ts.readiness?.value,
            hrvAbove = ts.hrvVsNormal?.let { it > 0 }, weightKg = hs.latestKg, streak = hs.streak,
            devices = listOfNotNull("Ring".takeIf { hs.ringPaired }, "Scale".takeIf { hs.scalePaired }).joinToString(" · ").ifEmpty { null },
            actions = ps.actions,
        )
        val modeVm = modeViewModel(graph)
        val ms by modeVm.state.collectAsStateWithLifecycle()
        val record by remember(graph) { graph.insightLog.events }.collectAsStateWithLifecycle(initialValue = emptyList())
        val modeCard = ms.rules?.takeIf { ms.loaded }?.let { dev.avijit.orbithealth.coach.platform.modeCard(it, ms.chosen, ms.today) }
        dev.avijit.orbithealth.ui.coach.ModeConfirmDialog(ms, onConfirm = { modeVm.confirmPending() }, onCancel = { modeVm.cancelPending() })
        // 0.9 proactive coach: without POST_NOTIFICATIONS moments land in Coach chat only; a small card offers to turn them on.
        val notifications = rememberCoachNotifications()
        // 0.10: the one-time cycle suggestion and the local coach's cycle line. Text only: never changes the plan.
        val cycleToday by remember(graph) {
            dev.avijit.orbithealth.ui.cycle.cycleToday(
                graph.settings.values.map { it.profile?.sex }, { graph.cycleStore().settings }, { graph.cycleStore().view() },
                graph.careGate.known, dev.avijit.orbithealth.ui.coach.CoachDates.ticking(),
            ).flowOn(Dispatchers.IO)
        }.collectAsStateWithLifecycle(initialValue = dev.avijit.orbithealth.ui.cycle.CycleToday())
        val dismissSuggestion: () -> Unit = {
            graph.appScope.launch(Dispatchers.IO) { runCatching { graph.cycleWiring.dismissSuggestion() } }
        }
        val cycleCards: (@Composable () -> Unit)? = if (cycleToday.suggest || cycleToday.line != null) { {
            dev.avijit.orbithealth.ui.cycle.CycleTodayCards(
                cycleToday, onOpen = { dismissSuggestion(); push(Routes.CYCLE) }, onLater = dismissSuggestion,
            )
        } } else null
        val topCard: (@Composable () -> Unit)? = if (hs.loaded && hs.showFinishSetup) { {
            FinishSetupCard(hs.setupStep, SetupStep.COUNT, onResume = { nav.navigate(Routes.ONBOARDING) { launchSingleTop = true } })
        } } else modeCard?.let { card -> {
            dev.avijit.orbithealth.ui.coach.ModeTodayCard(
                card, onOpen = { push(Routes.COACH_MODE) },
                onPartner = { modeVm.request(dev.avijit.orbithealth.coach.engine.CoachMode.PARTNER) },
                onRestart = { modeVm.request(dev.avijit.orbithealth.coach.engine.CoachMode.COMMANDER) },
            )
        } }
        CoachTodayContent(
            cs, facts, java.time.LocalDateTime.now(),
            onMood = { m -> coach.checkIn(m); home.checkIn(m.mood) },
            onSession = { push(Routes.session(it)) },
            onStart = { push(Routes.precheck(it)) },
            onAction = onAction,
            onWeek = { selectTab(Routes.PLAN) },
            onCoach = { selectTab(Routes.COACH) },
            onProfile = { selectTab(Routes.YOU) },
            onPain = { coach.pain(it) },
            onSore = { coach.sore(it) },
            note = listOfNotNull(
                dev.avijit.orbithealth.coach.platform.STEP_DOWN_NOTE.takeIf { dev.avijit.orbithealth.coach.platform.steppedDownToday(record, ms.eligibility, ms.today, java.time.ZoneId.systemDefault()) },
                dev.avijit.orbithealth.coach.platform.OFF_WINDOW_NOTE.takeIf {
                    ms.rules?.let { st -> dev.avijit.orbithealth.coach.platform.offWindowToday(record, st.mode, ms.today, java.time.ZoneId.systemDefault()) } == true
                },
            ).joinToString("\n").ifEmpty { null },
            top = if (topCard == null && cycleCards == null && notifications.allowed) null else { {
                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    topCard?.invoke()
                    cycleCards?.invoke()
                    if (!notifications.allowed) CoachNotificationsCard(onTurnOn = notifications.ask)
                }
            } },
        )
    }

    composable(Routes.PLAN) {
        val vm: ProgramViewModel = viewModel(factory = viewModelFactory { initializer { ProgramViewModel(appCoachUiDeps(graph)) } })
        val s by vm.state.collectAsStateWithLifecycle()
        // This week's loops first, so the workouts play offline (the cache never goes over its cap doing this).
        val weekIds = s.thisWeek.flatMap { (_, session) -> session.items.map { it.exerciseId } }.distinct()
        val athlete = s.setup?.athlete
        LaunchedEffect(weekIds, athlete) {
            if (weekIds.isNotEmpty() && athlete != null) graph.appScope.launch(Dispatchers.IO) { runCatching { graph.content.prefetch(weekIds, athlete) } }
        }
        PlanContent(
            s, onSession = { push(Routes.session(it)) }, onLibrary = { push(Routes.LIBRARY) }, onAccept = vm::accept, onDecline = vm::decline, onBuild = vm::build,
            onProvePortion = { meal, grams ->
                dev.avijit.orbithealth.coach.Meal.entries.firstOrNull { it.name.equals(meal, true) }?.let { push(Routes.foodProof(it, dev.avijit.orbithealth.sync.ProofRequest.PORTION, grams)) }
            },
            onAskCoach = { meal -> graph.chatDraft.value = "Can you suggest a $meal idea that fits my diet?"; selectTab(Routes.COACH) },
        )
    }

    composable(Routes.SESSION) { entry ->
        val id = entry.arguments?.getString("id").orEmpty()
        val vm: ProgramViewModel = viewModel(factory = viewModelFactory { initializer { ProgramViewModel(appCoachUiDeps(graph)) } })
        val s by vm.state.collectAsStateWithLifecycle()
        LaunchedEffect(id) { vm.loadsFor(id) }
        SessionPreviewContent(
            s, id, onBack = { nav.popBackStack() },
            onStart = { nav.navigate(Routes.precheck(id)) { popUpTo(Routes.SESSION) { inclusive = true }; launchSingleTop = true } },
            onChange = { selectTab(Routes.COACH) },
            onExercise = { push(Routes.exercise(it)) },
        )
    }

    composable(Routes.WORKOUT) { entry ->
        val id = entry.arguments?.getString("id").orEmpty()
        val ctx = LocalContext.current
        val vm: WorkoutViewModel = viewModel(factory = viewModelFactory {
            initializer { WorkoutViewModel(appCoachUiDeps(graph, live = true), id, saved = createSavedStateHandle(), outlive = graph.appScope) }
        })
        val voice = rememberCoachVoice()
        val vs by (voice?.state ?: remember { kotlinx.coroutines.flow.MutableStateFlow(VoiceState()) }).collectAsStateWithLifecycle()
        val ws by vm.state.collectAsStateWithLifecycle()
        val onIntent: (String) -> Unit = { text ->
            when (VoiceIntents.parse(text)) {
                WorkoutIntent.NEXT -> vm.next()
                WorkoutIntent.TOO_HARD -> { vm.choose(Feel.HARD); voice?.speak("Got it, that one was hard. I'll ease the next load.") }
                // Loads don't go up during protection.
                WorkoutIntent.TOO_EASY -> { vm.choose(Feel.EASY); voice?.speak(if (vm.state.value.care == CareStatus.OFF) "Nice. I'll add a little next time." else "Got it.") }
                WorkoutIntent.JUST_RIGHT -> vm.choose(Feel.RIGHT)
                WorkoutIntent.HOW_MANY_LEFT -> voice?.speak(VoiceIntents.setsLeft(vm.state.value.setsLeft))
                WorkoutIntent.PAUSE -> if (vm.state.value.phase == WorkoutPhase.REST && !vm.state.value.paused) vm.togglePause()
                WorkoutIntent.RESUME -> if (vm.state.value.paused) vm.togglePause()
                null -> voice?.speak("I can do next, too hard, too easy, how many left and pause here. Ask me anything else in Coach.")
            }
        }
        val mic = rememberMic(voice, vs, onIntent)
        LaunchedEffect(mic.ui.denied) { if (mic.ui.denied) Toast.makeText(ctx, "The microphone is off. Use the buttons instead.", Toast.LENGTH_LONG).show() }
        val close: () -> Unit = { if (!nav.popBackStack()) selectTab(Routes.TODAY) }
        WorkoutScreen(
            vm, onClose = close,
            onLogFood = { push(Routes.food(dev.avijit.orbithealth.coach.Meal.SNACK)) },
            mic = if (mic.ui.available) { m ->
                SquareButton(
                    if (vs.listening) OrbitSymbol.Close else OrbitSymbol.Mic,
                    if (vs.listening) "Stop listening" else "Ask your coach by voice", mic.tap, m,
                    size = androidx.compose.ui.unit.Dp(58f), tint = if (mic.ui.denied) CoachColors.Faint else CoachColors.Lilac,
                )
            } else null,
            orb = if (ws.phase == WorkoutPhase.COMPLETE) vs.orb(idle = OrbState.CELEBRATING) else null,
        )
    }

    composable(Routes.LIBRARY) {
        val vm = coachSetupViewModel(graph)
        val setup by vm.setup.collectAsStateWithLifecycle()
        val catalog by vm.catalog.collectAsStateWithLifecycle()
        val care by vm.care.collectAsStateWithLifecycle()
        LibraryContent(catalog, setup?.kit ?: dev.avijit.orbithealth.coach.engine.Kit.NONE, setup?.athlete ?: dev.avijit.orbithealth.content.Gender.FEMALE, onBack = { nav.popBackStack() }, onOpen = { push(Routes.exercise(it)) }, care = care)
    }

    composable(Routes.EXERCISE) { entry ->
        val id = entry.arguments?.getString("id").orEmpty()
        val vm = coachSetupViewModel(graph)
        val setup by vm.setup.collectAsStateWithLifecycle()
        val catalog by vm.catalog.collectAsStateWithLifecycle()
        if (catalog.isNotEmpty() && setup != null) {
            val added by vm.addResult.collectAsStateWithLifecycle()
            val care by vm.care.collectAsStateWithLifecycle()
            ExerciseDetailContent(
                catalog.firstOrNull { it.id == id }, setup!!.athlete, onBack = { nav.popBackStack() },
                onAdd = vm::addToWorkout, addResult = added, care = care,
            )
        }
    }

    composable(Routes.COACH) {
        val ask: AskViewModel = viewModel(factory = viewModelFactory { initializer { AskViewModel(appAskDeps(graph)) } })
        val side: CoachChatViewModel = viewModel(factory = viewModelFactory { initializer { CoachChatViewModel(appCoachUiDeps(graph)) } })
        val askState by ask.state.collectAsStateWithLifecycle()
        val sideState by side.state.collectAsStateWithLifecycle()
        val voice = rememberCoachVoice()
        val vs by (voice?.state ?: remember { kotlinx.coroutines.flow.MutableStateFlow(VoiceState()) }).collectAsStateWithLifecycle()
        var speakNext by remember { mutableStateOf(false) }
        LaunchedEffect(voice) { voice?.prepare() } // the voice's name for the header, bound off the main thread
        var picker by remember { mutableStateOf(false) }
        val mic = rememberMic(voice, vs) { text ->
            if (ask.state.value.connection == dev.avijit.orbithealth.ui.ask.AskConnection.PAIRED) { speakNext = true; ask.send(text) }
            else voice?.speak("I can chat once your Orbit Server is connected. Your plan and workouts work on this phone.")
        }
        // A question asked by voice is answered aloud.
        val lastAgent = askState.messages.lastOrNull() as? dev.avijit.orbithealth.ui.ask.AskMessage.Agent
        LaunchedEffect(lastAgent?.id) {
            if (speakNext && lastAgent != null) { speakNext = false; voice?.speak(lastAgent.text) }
        }
        val chatDraft by graph.chatDraft.collectAsStateWithLifecycle()
        // 0.9 proactive coach: the moments in the same thread, answered here or from their notifications.
        val thread by graph.coachThread.state.collectAsStateWithLifecycle()
        val protection by remember(graph) { graph.careGate.state }.collectAsStateWithLifecycle()
        val answers by remember(graph) { graph.modeStore.eligibility }.collectAsStateWithLifecycle(initialValue = null)
        val commanderBlocked = protection.careMode || answers?.let { dev.avijit.orbithealth.coach.engine.commanderBlockedReason(it) == null } != true
        val moments = dev.avijit.orbithealth.ui.coach.visibleMoments(thread.moments, dev.avijit.orbithealth.coach.moments.MomentLimits(commanderBlocked, protection.careMode))
        val focusMoment by graph.focusMoment.collectAsStateWithLifecycle()
        val sheet by graph.pendingSheet.collectAsStateWithLifecycle()
        val today = java.time.LocalDate.now()
        var cancelledReply by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
        // Typed text answers a moment only when it is the newest row of the thread (and not cancelled).
        val openMoment = remember(moments, askState.messages, cancelledReply) {
            dev.avijit.orbithealth.ui.coach.replyTarget(
                dev.avijit.orbithealth.ui.coach.chatTimeline(askState.messages, moments, System.currentTimeMillis()), today, cancelledReply,
            )
        }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val onReply: (String, String) -> Unit = { id, reply ->
            scope.launch {
                val moment = thread.moments.firstOrNull { it.id == id }
                val outcome = withContext(Dispatchers.IO) { graph.coachMoments.answer(id, reply) }
                val meal = dev.avijit.orbithealth.coach.Meal.of(moment?.facts?.get(dev.avijit.orbithealth.coach.moments.MomentFacts.MEAL)?.uppercase())
                    ?: dev.avijit.orbithealth.coach.Meal.SNACK
                when (outcome?.open) {
                    dev.avijit.orbithealth.coach.moments.MomentOpen.SNAP_PLATE -> push(Routes.foodPhoto(meal))
                    dev.avijit.orbithealth.coach.moments.MomentOpen.PROOF -> push(Routes.foodProof(meal))
                    dev.avijit.orbithealth.coach.moments.MomentOpen.MANUAL_ENTRY -> push(Routes.food(meal))
                    dev.avijit.orbithealth.coach.moments.MomentOpen.PLAN -> selectTab(Routes.PLAN)
                    dev.avijit.orbithealth.coach.moments.MomentOpen.NOT_FEELING_RIGHT -> graph.pendingSheet.value = true
                    null -> Unit
                }
            }
        }
        val onSendText: (String) -> Unit = { text ->
            val open = openMoment
            if (open != null && open.kind == dev.avijit.orbithealth.sync.MomentRequest.GET_TO_KNOW) {
                scope.launch(Dispatchers.IO) { graph.coachMoments.answerText(open.id, text) }
            }
            // Typing while a moment is open tells the agent what it answers (AskRequest.topic).
            if (askState.connection == dev.avijit.orbithealth.ui.ask.AskConnection.PAIRED) {
                ask.send(text, open?.let(dev.avijit.orbithealth.coach.moments.ChatScopes::topicOf))
            }
        }
        if (sheet) dev.avijit.orbithealth.ui.design.NotFeelingRightSheet(onDismiss = { graph.pendingSheet.value = false })
        CoachChatContent(
            askState, sideState, mic.ui, vs.orb(thinking = askState.sending), vs.voice?.label,
            onSend = onSendText, onMic = mic.tap,
            onAccept = { side.accept(it) }, onDecline = { side.decline(it) }, onUndo = { side.undo(it) },
            onMemory = { push(Routes.MEMORY) },
            onVoicePicker = if (voice != null) { { voice.prepare(); picker = true } } else null,
            onSetUpServer = { push(Routes.AGENT_SYNC) },
            onRetry = ask::retry, onNewConversation = ask::newConversation,
            bottomInset = dev.avijit.orbithealth.ui.components.orbitBottomClearance() - 48.dp,
            draft = chatDraft, onDraftUsed = { graph.chatDraft.value = null },
            moments = moments, today = today, nowMs = System.currentTimeMillis(),
            onReply = onReply,
            onSnooze = { id -> scope.launch(Dispatchers.IO) { graph.coachMoments.snooze(id) } },
            onLess = { id -> scope.launch(Dispatchers.IO) { graph.coachMoments.less(id) } },
            focus = focusMoment, onFocused = { graph.focusMoment.value = null },
            localReply = openMoment?.kind == dev.avijit.orbithealth.sync.MomentRequest.GET_TO_KNOW,
            replyingTo = openMoment?.text, onCancelReply = { cancelledReply = openMoment?.id },
        )
        if (picker && voice != null) {
            @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
            ModalBottomSheet(onDismissRequest = { picker = false }, containerColor = CoachColors.Ground) {
                VoicePickerContent(vs.voices, vs.voice?.id, onPick = voice::selectVoice, onClose = { picker = false })
            }
        }
    }

    composable(Routes.MEMORY) {
        val vm: MemoryViewModel = viewModel(factory = viewModelFactory { initializer { MemoryViewModel(appCoachUiDeps(graph)) } })
        val s by vm.state.collectAsStateWithLifecycle()
        val goals by remember(graph) { graph.settings.values.map { it.coachGoals } }.collectAsStateWithLifecycle(initialValue = null)
        MemoryContent(
            s, goals?.kinds?.sortedBy { it.ordinal }?.joinToString(", ") { it.label.lowercase() }?.replaceFirstChar(Char::uppercase),
            onBack = { nav.popBackStack() }, onForget = vm::forget, onForgetAll = vm::forgetAll, onLearning = vm::setLearning,
        )
    }

    composable(Routes.YOU) {
        val home: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(appHomeDeps(graph)) } })
        val hs by home.state.collectAsStateWithLifecycle()
        val p = remember(graph) { graph.coachPlatform }
        val facts by remember(p) { p.memory.facts }.collectAsStateWithLifecycle(initialValue = emptyList())
        val sessions by remember(p) { p.training.recentSessions }.collectAsStateWithLifecycle(initialValue = emptyList())
        val program by remember(p) { p.training.activeProgram }.collectAsStateWithLifecycle(initialValue = null)
        val week = program?.weekOf(java.time.LocalDate.now())
        YouContent(
            YouFacts(
                name = hs.name,
                headline = listOfNotNull(week?.let { "Week $it of ${program?.weeks}" }, hs.streak.takeIf { it > 0 }?.let { "$it-day streak" }).joinToString(" · ").ifEmpty { null },
                remembered = facts.size,
                weight = hs.latestKg?.let { "%.1f kg".format(java.util.Locale.UK, it) },
                food = "Meals, water and photo estimates",
                workouts = sessions.count { it.endedAt != null },
                devices = listOfNotNull("Ring".takeIf { hs.ringPaired }, "Scale".takeIf { hs.scalePaired }).joinToString(" · ").ifEmpty { "Add a ring or scale" },
                version = BuildConfig.VERSION_NAME,
            ),
            // Pushed, not tab switches: Back from any of these returns to You.
            YouLinks(
                memory = { push(Routes.MEMORY) },
                health = { push(Routes.HEALTH) },
                sleep = { push(Routes.SLEEP) },
                heart = { push(Routes.BODY) },
                weight = { push(Routes.WEIGHT) },
                food = { push(Routes.FOOD_TAB) },
                workouts = { push(Routes.WORKOUT_HISTORY) },
                breathing = { push(Routes.SLEEP) },
                devices = { push(Routes.DEVICES_HUB) },
                coach = { push(Routes.COACH_SETUP) },
                goals = { push(Routes.GOALS) },
                server = { push(Routes.AGENT_SYNC) },
                reminders = { push(Routes.REMINDERS) },
                healthConnect = { push(Routes.HEALTH_CONNECT) },
                privacy = { push(Routes.ME) },
                developer = { push(Routes.ME_DEVELOPER) },
                cycle = { push(Routes.CYCLE) },
            ),
        )
    }

    composable(Routes.WORKOUT_HISTORY) {
        val p = remember(graph) { graph.coachPlatform }
        val sessions by remember(p) { p.training.recentSessions }.collectAsStateWithLifecycle(initialValue = emptyList())
        WorkoutHistoryContent(sessions, onBack = { nav.popBackStack() })
    }

    composable(Routes.COACH_SETUP) {
        val ctx = LocalContext.current
        val vm = coachSetupViewModel(graph)
        val setup by vm.setup.collectAsStateWithLifecycle()
        val catalog by vm.catalog.collectAsStateWithLifecycle()
        setup?.let { s ->
            CoachSetupContent(
                s, catalog, onChange = { changed -> vm.save(changed); graph.appScope.launch(Dispatchers.IO) { graph.syncPlacesFromKit(changed) } },
                onRebuild = { vm.saveAndRebuild(s) { paused ->
                    Toast.makeText(ctx, if (paused) dev.avijit.orbithealth.ui.coach.CareCopy.NO_PLAN_CHANGES else "Your programme was rebuilt for this setup.", Toast.LENGTH_SHORT).show()
                } },
                onBack = { nav.popBackStack() }, onMemory = { push(Routes.MEMORY) },
                onFood = { push(Routes.COACH_FOOD) },
                onMode = { push(Routes.COACH_MODE) },
                onPlaces = { push(Routes.COACH_PLACES) },
                onRecord = { push(Routes.COACH_RECORD) },
                onCheckIns = { push(Routes.COACH_CHECKINS) },
            )
        }
    }

    composable(Routes.PRECHECK) { entry ->
        val id = entry.arguments?.getString("id").orEmpty()
        val vm: dev.avijit.orbithealth.ui.workout.PrecheckViewModel = viewModel(factory = viewModelFactory {
            initializer { dev.avijit.orbithealth.ui.workout.PrecheckViewModel(appCoachUiDeps(graph), graph.placeStore, graph.precheckHolder, id) }
        })
        val s by vm.state.collectAsStateWithLifecycle()
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        dev.avijit.orbithealth.ui.workout.PrecheckContent(
            s, vm,
            onGo = { same ->
                scope.launch {
                    // Null: protection doesn't allow it now, and the screen says so.
                    withContext(Dispatchers.IO) { vm.confirm(same) } ?: return@launch
                    nav.navigate(Routes.workout(id)) { popUpTo(Routes.PRECHECK) { inclusive = true }; launchSingleTop = true }
                }
            },
            onBack = { nav.popBackStack() },
        )
    }

    composable(Routes.COACH_PLACES) {
        val places by remember(graph) { graph.placeStore.places }.collectAsStateWithLifecycle(initialValue = emptyList())
        val pack by remember(graph) { contentPack(graph) }.collectAsStateWithLifecycle(initialValue = ContentPack.EMPTY)
        val setup by remember(graph) { graph.coachSetup.setup }.collectAsStateWithLifecycle(initialValue = null)
        val equipment = remember(pack) { dev.avijit.orbithealth.content.EquipmentCatalog.of(pack) }
        dev.avijit.orbithealth.ui.coach.PlacesContent(
            places, equipment, pack.exercises, setup?.limits ?: dev.avijit.orbithealth.coach.engine.Limits.NONE,
            newId = { dev.avijit.orbithealth.data.newUid().take(12) },
            onSave = { p -> graph.appScope.launch(Dispatchers.IO) { graph.savePlace(p) } },
            onDelete = { id -> graph.appScope.launch(Dispatchers.IO) { graph.deletePlace(id) } },
            onBack = { nav.popBackStack() },
        )
    }

    composable(Routes.COACH_CHECKINS) {
        val thread by graph.coachThread.state.collectAsStateWithLifecycle()
        val notifications = rememberCoachNotifications()
        dev.avijit.orbithealth.ui.coach.CheckInsContent(
            thread.prefs, notifications.allowed,
            onKind = { k, on -> graph.coachMoments.setKind(k, on) },
            onQuiet = { a, b -> graph.coachMoments.setQuietHours(a, b) },
            onResetLess = { graph.coachMoments.resetLess() },
            onNotifications = notifications.ask,
            onBack = { nav.popBackStack() },
        )
    }

    composable(Routes.COACH_RECORD) {
        val ctx = LocalContext.current
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val events by remember(graph) { graph.insightLog.events }.collectAsStateWithLifecycle(initialValue = emptyList())
        dev.avijit.orbithealth.ui.coach.RecordContent(
            events, java.time.ZoneId.systemDefault(),
            onExport = {
                scope.launch {
                    runCatching {
                        val file = withContext(Dispatchers.IO) { dev.avijit.orbithealth.ui.coach.RecordMath.writeExport(ctx.cacheDir, events) }
                        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.photos", file)
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/json")
                            .putExtra(android.content.Intent.EXTRA_SUBJECT, "Orbit Health coach record")
                            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        ctx.startActivity(android.content.Intent.createChooser(send, "Export your record"))
                    }
                }
            },
            onBack = { nav.popBackStack() },
        )
    }

    composable(Routes.COACH_MODE) {
        val ctx = LocalContext.current
        val vm = modeViewModel(graph)
        val ms by vm.state.collectAsStateWithLifecycle()
        var access by remember { mutableStateOf(graph.screenTime.hasAccess()) }
        androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { access = graph.screenTime.hasAccess(); onPauseOrDispose { } }
        dev.avijit.orbithealth.ui.coach.ModeConfirmDialog(ms, onConfirm = { vm.confirmPending() }, onCancel = { vm.cancelPending() })
        dev.avijit.orbithealth.ui.coach.AnswerDialogs(vm) { push(Routes.PREGNANCY) }
        dev.avijit.orbithealth.ui.coach.ModeContent(
            ms, access, onPick = { vm.request(it) }, answers = dev.avijit.orbithealth.ui.coach.AnswerActions(vm::askPregnant, vm::saveEatingDisorder) { push(Routes.PREGNANCY) },
            onScreenTarget = { vm.setScreenTarget(it) },
            onGrantAccess = { runCatching { ctx.startActivity(dev.avijit.orbithealth.coach.AndroidScreenTime.accessSettings()) } },
            onBack = { nav.popBackStack() },
        )
    }

    composable(Routes.CYCLE) {
        val vm: dev.avijit.orbithealth.ui.cycle.CycleViewModel = viewModel(factory = viewModelFactory {
            initializer {
                dev.avijit.orbithealth.ui.cycle.CycleViewModel(
                    dev.avijit.orbithealth.ui.cycle.CycleDeps.of(dev.avijit.orbithealth.ui.coach.CoachDates.ticking(), { graph.settings.setBirthDate(it) }) { graph.cycleStore() },
                )
            }
        })
        dev.avijit.orbithealth.ui.cycle.CycleScreen(
            vm,
            dev.avijit.orbithealth.ui.cycle.CycleLinks(
                back = { nav.popBackStack() }, help = { push(Routes.GET_HELP) }, pregnancy = { push(Routes.PREGNANCY) },
                share = { push(Routes.SHARE) }, partner = { push(Routes.PARTNER) },
            ),
        )
    }

    composable(Routes.PREGNANCY) {
        val vm: PregnancyViewModel = viewModel(factory = viewModelFactory {
            initializer {
                PregnancyViewModel(
                    PregnancyDeps.of(
                        dev.avijit.orbithealth.ui.coach.CoachDates.ticking(), { graph.settings.setBirthDate(it) },
                        weekShared = { graph.partnerStore().weekMayShow(java.time.LocalDate.now()) },
                    ) { graph.cycleStore() },
                )
            }
        })
        PregnancyScreen(
            vm,
            PregnancyLinks(
                back = { nav.popBackStack() }, help = { push(Routes.GET_HELP) }, modeSettings = { push(Routes.COACH_MODE) },
                // The end offer's button: the sharing screen opens with the update ready to send.
                share = { graph.partnerSendNow.value = true; push(Routes.SHARE) },
            ),
        )
    }

    // Partner sharing: hers and his. Nothing is read until the screen shows. While the app is locked, her sharing
    // screen reads nothing, and his shows nothing (text shared to it waits for the unlock).
    composable(Routes.SHARE) {
        val vm: dev.avijit.orbithealth.ui.cycle.PartnerViewModel = viewModel(factory = viewModelFactory {
            initializer { dev.avijit.orbithealth.ui.cycle.PartnerViewModel(partnerDeps(graph)) }
        })
        dev.avijit.orbithealth.ui.cycle.ShareScreen(
            vm, dev.avijit.orbithealth.ui.cycle.ShareLinks(back = { nav.popBackStack() }, help = { push(Routes.GET_HELP) }),
            sendNow = graph.partnerSendNow,
        )
    }

    composable(Routes.PARTNER) {
        val vm: dev.avijit.orbithealth.ui.cycle.PartnerViewModel = viewModel(factory = viewModelFactory {
            initializer { dev.avijit.orbithealth.ui.cycle.PartnerViewModel(partnerDeps(graph)) }
        })
        dev.avijit.orbithealth.ui.cycle.PartnerScreen(
            vm,
            dev.avijit.orbithealth.ui.cycle.PartnerLinks(back = { nav.popBackStack() }, help = { push(Routes.GET_HELP) }, share = { push(Routes.SHARE) }),
            shared = graph.sharedText,
        )
    }

    // Nothing here waits for anything: not the database, protection or the network.
    composable(Routes.GET_HELP) {
        GetHelpScreen(graph.helpList, onBack = { nav.popBackStack() })
    }

    composable(Routes.COACH_FOOD) {
        val ctx = LocalContext.current
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val stored by remember(graph) { graph.foodPrefs.prefs }.collectAsStateWithLifecycle(initialValue = null)
        var draft by remember { mutableStateOf<dev.avijit.orbithealth.coach.platform.FoodPrefs?>(null) }
        (draft ?: stored)?.let { shown ->
            dev.avijit.orbithealth.ui.coach.FoodPrefsContent(
                shown, { draft = it },
                onSave = {
                    scope.launch {
                        withContext(Dispatchers.IO) { graph.foodPrefs.save(shown) }
                        Toast.makeText(ctx, "Saved. Your coach will plan with it.", Toast.LENGTH_SHORT).show()
                        nav.popBackStack()
                    }
                },
                onBack = { nav.popBackStack() },
            )
        }
    }

    composable(Routes.DEVICES_HUB) {
        val ctx = LocalContext.current
        val settings by remember(graph) { graph.settings.values }.collectAsStateWithLifecycle(initialValue = null)
        val pack by remember(graph) { contentPack(graph) }.collectAsStateWithLifecycle(initialValue = ContentPack.EMPTY)
        val latest by remember(graph) { kotlinx.coroutines.flow.flow { emitAll(graph.bodyMeasurements.latest()) }.flowOn(Dispatchers.IO) }.collectAsStateWithLifecycle(initialValue = null)
        val s = settings
        // The ring's status: "Connected" only while SyncEngine holds a link, and a level only while it is current.
        val syncState by graph.syncEngine.state.collectAsStateWithLifecycle()
        val linked by graph.syncEngine.linked.collectAsStateWithLifecycle()
        val ringMode by remember(graph) { graph.modeChanges }.collectAsStateWithLifecycle(initialValue = graph.mode())
        val nowTick by remember(graph) { dev.avijit.orbithealth.ui.today.minuteTicks(java.time.Clock.systemUTC()) }.collectAsStateWithLifecycle(initialValue = Instant.now())
        val ringStatus = dev.avijit.orbithealth.coach.RingBatteryStatus.connection(syncState, linked, s?.lastSyncedAt, nowTick).let { c ->
            if (c == "Connected") c + (s?.lastSyncedAt?.let { " · synced ${dev.avijit.orbithealth.coach.RingBatteryStatus.ago(it, nowTick)}" } ?: "") else c
        }
        val sensorsVm: dev.avijit.orbithealth.ui.devices.SensorsViewModel =
            viewModel(factory = viewModelFactory { initializer { dev.avijit.orbithealth.ui.devices.SensorsViewModel(appSensorDeps(graph)) } })
        val ss by sensorsVm.state.collectAsStateWithLifecycle()
        var scanKind by remember { mutableStateOf<dev.avijit.orbithealth.bleprofiles.SensorKind?>(null) }
        // Bluetooth is asked for just in time: the first scan or cuff reading, then the action runs.
        var afterGrant by remember { mutableStateOf<(() -> Unit)?>(null) }
        val btLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
        ) { grants ->
            val run = afterGrant
            afterGrant = null
            if (grants.values.all { it }) run?.invoke()
            else Toast.makeText(ctx, "Orbit needs Nearby devices to find Bluetooth sensors.", Toast.LENGTH_LONG).show()
        }
        val withBluetooth: (() -> Unit) -> Unit = { action ->
            if (dev.avijit.orbithealth.ui.onboarding.OnboardingPermissions.bluetoothGranted(ctx)) action()
            else { afterGrant = action; btLauncher.launch(dev.avijit.orbithealth.ui.onboarding.OnboardingPermissions.bluetooth) }
        }
        // Treadmill (ui/treadmill): pairing here, the session on its own screen.
        val treadmillVm: dev.avijit.orbithealth.ui.treadmill.TreadmillPairViewModel =
            viewModel(factory = viewModelFactory { initializer { dev.avijit.orbithealth.ui.treadmill.TreadmillPairViewModel(dev.avijit.orbithealth.ui.treadmill.appTreadmillPairDeps(graph)) } })
        val treadmillPair by treadmillVm.state.collectAsStateWithLifecycle()
        val treadmillPrefs by remember(graph) { graph.treadmill.prefs }.collectAsStateWithLifecycle(initialValue = null)
        val treadmillSession by graph.treadmill.session.state.collectAsStateWithLifecycle()
        androidx.compose.runtime.DisposableEffect(Unit) { onDispose { sensorsVm.stopScan(); treadmillVm.stop() } }
        DevicesHubContent(
            DevicesFacts(
                ringPaired = s?.ringAddress != null, ringName = s?.ringName ?: s?.ringModelName,
                ringBattery = dev.avijit.orbithealth.coach.RingBatteryStatus.battery(s?.ringBatteryPct, s?.ringBatteryAt, linked, nowTick),
                ringStatus = ringStatus, hrIntervalMin = s?.hrIntervalMin, spo2Overnight = s?.spo2Overnight ?: false,
                scalePaired = s?.pairedScale != null, scaleName = s?.pairedScale?.modelName,
                lastWeighIn = latest?.let { m -> "%.1f kg".format(java.util.Locale.UK, m.kg) },
                storefront = pack.storefront, lowBatteryAt = s?.ringLowThreshold ?: 25, batteryAlerts = s?.batteryAlerts ?: true,
                ringLinked = linked, ringMode = ringMode,
            ),
            DevicesLinks(
                syncNow = { graph.appScope.launch { runCatching { graph.syncEngine.syncOnce() } } },
                ringSettings = { selectTab(Routes.ME) },
                pairRing = { push(Routes.RING_SETUP) },
                weighIn = { push(Routes.WEIGH_IN) },
                addScale = { graph.appScope.launch { graph.settings.setScaleWanted(true) }; push(Routes.WEIGH_IN) },
                healthConnect = { push(Routes.HEALTH_CONNECT) },
                openUrl = { openUrl(ctx, it) },
            ),
            onBack = { nav.popBackStack() },
            sensors = ss,
            sensorGo = dev.avijit.orbithealth.ui.devices.SensorLinks(
                scan = { k -> withBluetooth { scanKind = k; sensorsVm.scan(k) } },
                stopScan = { sensorsVm.stopScan(); scanKind = null },
                pair = { found -> sensorsVm.pair(found); scanKind = null },
                unpair = sensorsVm::unpair,
                readCuff = { withBluetooth { sensorsVm.readCuff() } },
                // Cuff readings join the canonical store; Body shows blood pressure with the heart data.
                bloodPressure = { selectTab(Routes.BODY) },
            ),
            scanKind = scanKind,
            treadmill = {
                dev.avijit.orbithealth.ui.treadmill.TreadmillDevicesSection(
                    treadmillPrefs?.paired, treadmillSession, treadmillPair,
                    dev.avijit.orbithealth.ui.treadmill.TreadmillPairActions(
                        pair = treadmillVm::pair, stop = treadmillVm::stop, retry = { withBluetooth { treadmillVm.scan() } },
                        close = treadmillVm::close, addToPlace = treadmillVm::addToPlace, skipPlace = treadmillVm::skipPlace,
                    ),
                    onOpen = { push(dev.avijit.orbithealth.ui.treadmill.TreadmillRoutes.HOME) },
                    onForget = { dev.avijit.orbithealth.ui.treadmill.forgetTreadmill(graph) },
                    onStop = { graph.treadmill.session.stop() },
                    onClearStuck = { graph.treadmill.clearStuck() },
                )
            },
            addTreadmill = if (treadmillPrefs != null && treadmillPrefs?.paired == null) ({ withBluetooth { treadmillVm.scan() } }) else null,
        )
    }

    composable(Routes.COACH_INTRO) {
        val vm = coachSetupViewModel(graph)
        val setup by vm.setup.collectAsStateWithLifecycle()
        val catalog by vm.catalog.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        setup?.let { s ->
            val places by remember(graph) { graph.placeStore.places }.collectAsStateWithLifecycle(initialValue = emptyList())
            val saved by remember(graph) { graph.coachSetup.saved }.collectAsStateWithLifecycle(initialValue = false)
            MeetCoachIntro(
                s, catalog, sampleExercise(catalog), onChange = { vm.save(it) },
                places = { PlacesSetupFor(graph, s, catalog, places) { w -> vm.save(s.copy(defaultWhere = w)) } },
                // Only a saved setup's athlete was chosen; an unsaved one is the default guess.
                athleteChosen = if (saved) s.athlete else null,
                onDone = {
                    vm.saveAndRebuild(s) {
                        scope.launch {
                            graph.settings.setCoachIntroSeen()
                            nav.navigate(Routes.TODAY) { popUpTo(nav.graph.id) { inclusive = true }; launchSingleTop = true }
                        }
                    }
                },
            )
        }
    }
}

/** Setup's "Your places" on the app's stores: saves and removals go through [AppGraph.savePlace] / [AppGraph.deletePlace]. */
@Composable
internal fun PlacesSetupFor(
    graph: AppGraph,
    setup: dev.avijit.orbithealth.coach.platform.CoachSetup,
    catalog: List<dev.avijit.orbithealth.content.ExerciseDef>,
    places: List<dev.avijit.orbithealth.coach.engine.Place>,
    onMostly: (dev.avijit.orbithealth.coach.engine.Where) -> Unit,
) {
    val pack by remember(graph) { graph.content.pack }.collectAsStateWithLifecycle()
    val equipment = remember(pack) { dev.avijit.orbithealth.content.EquipmentCatalog.of(pack) }
    dev.avijit.orbithealth.ui.coach.PlacesSetupEditor(
        places, setup.defaultWhere, onMostly, equipment, catalog, setup.limits,
        newId = { dev.avijit.orbithealth.data.newUid().take(12) },
        onSave = { p -> graph.appScope.launch(Dispatchers.IO) { graph.savePlace(p) } },
        onDelete = { id -> graph.appScope.launch(Dispatchers.IO) { graph.deletePlace(id) } },
    )
}

private fun partnerDeps(graph: AppGraph) = dev.avijit.orbithealth.ui.cycle.PartnerDeps.of(
    dev.avijit.orbithealth.ui.coach.CoachDates.ticking(), { graph.settings.setBirthDate(it) },
    partners = { graph.partnerStore() }, cycle = { graph.cycleStore() },
)
