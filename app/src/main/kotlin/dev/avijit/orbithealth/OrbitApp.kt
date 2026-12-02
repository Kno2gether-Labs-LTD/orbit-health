package dev.avijit.orbithealth

import android.app.Application

class OrbitApp : Application(), dev.avijit.orbithealth.cycle.CycleWiringHost, dev.avijit.orbithealth.cycle.PartnerAlertsHost {
    lateinit var graph: AppGraph
        private set

    override val cycleWiring get() = graph.cycleWiring

    override val partnerAlerts get() = graph.partnerAlerts

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this).also { it.start() }
    }
}
