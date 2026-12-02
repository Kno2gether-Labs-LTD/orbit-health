package dev.avijit.orbithealth.ui.treadmill

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import dev.avijit.orbithealth.AppGraph
import dev.avijit.orbithealth.coach.platform.status
import dev.avijit.orbithealth.content.CardioProgramme
import dev.avijit.orbithealth.content.ContentPack
import dev.avijit.orbithealth.treadmill.TreadmillPrefs
import dev.avijit.orbithealth.ui.coach.CareScreen
import dev.avijit.orbithealth.ui.nav.contentPack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

object TreadmillRoutes {
    const val HOME = "devices/treadmill"
}

/** The treadmill screen, over AppGraph.treadmill (the one session the service and the Devices hub share). */
fun NavGraphBuilder.treadmillRoutes(nav: NavHostController, graph: AppGraph) {
    composable(TreadmillRoutes.HOME) {
        val t = graph.treadmill
        val state by t.session.state.collectAsStateWithLifecycle()
        val prefs by remember(graph) { t.prefs }.collectAsStateWithLifecycle(initialValue = TreadmillPrefs())
        val pack by remember(graph) { contentPack(graph) }.collectAsStateWithLifecycle(initialValue = ContentPack.EMPTY)
        // Live heart rate (strap, else the ring) only while a session runs: it holds the ring link like Measure does.
        val hr by remember(state.active) { if (state.active) graph.liveHeartRate else flowOf(null) }.collectAsState(initial = null)
        LaunchedEffect(Unit) { t.connectPaired() }
        // The screen stays on during a walk; leaving releases the link unless the belt may still be moving.
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose {
                view.keepScreenOn = false
                t.releaseIfIdle()
            }
        }
        val care by remember(graph) { graph.coachPlatform.training.care.states.map { CareScreen(it.status) } }
            .collectAsStateWithLifecycle(initialValue = CareScreen.LOADING)
        val today by androidx.compose.runtime.produceState<dev.avijit.orbithealth.treadmill.TodayWalk?>(null, state.phase == dev.avijit.orbithealth.treadmill.Phase.ENDED, care) {
            value = runCatching { t.todayWalk() }.getOrNull()
        }
        TreadmillContent(
            state, prefs, pack.cardio(CardioProgramme.TREADMILL), hr,
            TreadmillActions(
                connect = t::connectPaired,
                startDesk = t::startDesk,
                startGuided = t::startGuided,
                deskSpeed = t::setDeskSpeed,
                topSpeed = t::setTopSpeed,
                stretchEvery = t::setStretchEvery,
                faster = t.session::faster,
                slower = t.session::slower,
                accept = t.session::accept,
                stay = t.session::stay,
                pause = t.session::pause,
                resume = t.session::resume,
                stop = t.session::stop,
                keepWalking = t.session::keepWalking,
                dismissAlert = t.session::dismissAlert,
                dismissStretch = t.session::dismissStretch,
                clearStuck = t::clearStuck,
            ),
            onBack = { nav.popBackStack() },
            today = today,
            care = care,
        )
    }
}

/** The Devices hub's treadmill pairing over AppGraph (the treadmill feature and the place store). */
fun appTreadmillPairDeps(graph: AppGraph) = object : TreadmillPairDeps {
    override fun scan() = graph.treadmill.scan()
    override suspend fun pair(found: dev.avijit.orbithealth.treadmill.FoundTreadmill) = graph.treadmill.pair(found)
    override val places = graph.placeStore.places
    override suspend fun addToPlace(placeId: String) {
        val place = graph.placeStore.places.first().firstOrNull { it.id == placeId } ?: return
        if (TREADMILL_KIT !in place.kit) graph.savePlace(place.copy(kit = place.kit + TREADMILL_KIT))
    }
}

/** Forget from the hub (never during a session). */
fun forgetTreadmill(graph: AppGraph) {
    graph.appScope.launch(kotlinx.coroutines.Dispatchers.Main) { graph.treadmill.forget() }
}
