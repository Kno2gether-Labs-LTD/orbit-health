package dev.avijit.orbithealth

import dev.avijit.orbithealth.coach.platform.withKitFrom
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.room.withTransaction
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.avijit.orbithealth.ble.AppTransportProvider
import dev.avijit.orbithealth.ble.BridgeCode
import dev.avijit.orbithealth.ble.TransportProvider
import dev.avijit.orbithealth.ble.BleScaleSource
import dev.avijit.orbithealth.ble.ScaleSource
import dev.avijit.orbithealth.ble.SimulatedScaleSource
import dev.avijit.orbithealth.data.BodyMeasurementRepository
import dev.avijit.orbithealth.data.OrbitDatabase
import dev.avijit.orbithealth.renpho55.Renpho55Family
import dev.avijit.orbithealth.scale.ScaleRegistry
import dev.avijit.orbithealth.data.SampleRepository
import dev.avijit.orbithealth.data.SleepEstimateRepository
import dev.avijit.orbithealth.prefs.Settings
import dev.avijit.orbithealth.prefs.PairedRing
import dev.avijit.orbithealth.ring.DeviceInfo
import dev.avijit.orbithealth.ring.RingRegistry
import dev.avijit.orbithealth.ycbt.YcbtFamily
import dev.avijit.orbithealth.server.KeystoreSecretBox
import dev.avijit.orbithealth.server.PairedServer
import dev.avijit.orbithealth.server.PinnedTls
import dev.avijit.orbithealth.server.PublicCaTls
import dev.avijit.orbithealth.server.serverHttpFor
import dev.avijit.orbithealth.server.RepositorySyncSource
import dev.avijit.orbithealth.server.RoomNetworkRecorder
import dev.avijit.orbithealth.server.ServerClient
import dev.avijit.orbithealth.server.ServerRepository
import dev.avijit.orbithealth.server.ServerStore
import dev.avijit.orbithealth.server.ServerSync
import dev.avijit.orbithealth.server.SettingsSyncResultStore
import dev.avijit.orbithealth.sync.DeviceInfoDto
import dev.avijit.orbithealth.security.AppLock
import dev.avijit.orbithealth.sync.BatchStore
import dev.avijit.orbithealth.sync.CoexistenceDetector
import dev.avijit.orbithealth.sync.monitoringPrefs
import dev.avijit.orbithealth.sync.RingConnection
import dev.avijit.orbithealth.sync.SyncEngine
import dev.avijit.orbithealth.sync.SyncMode
import dev.avijit.orbithealth.sync.SyncState
import dev.avijit.orbithealth.sync.TransportKind
import dev.avijit.orbithealth.sync.syncModeFor
import java.io.File
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Manual DI: one instance per process, created in [OrbitApp]. */
class AppGraph(context: Context, transportOverride: TransportProvider? = null) {
    private val app = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The Mac bridge code for this process: made when "Use Mac bridge" is turned on, shown in Developer options, never
     * stored. Without it the bridge is never used (see [AppTransportProvider]).
     */
    val bridgeCode = MutableStateFlow<String?>(null)
    private val transports: TransportProvider = transportOverride ?: AppTransportProvider(
        bridgeCode = { bridgeCode.value },
        // A failed handshake spent this code (its proof could be guessed from offline): show a new one.
        retireCode = { spent -> if (bridgeCode.compareAndSet(spent, BridgeCode.generate())) Log.i("OrbitBridge", "Mac bridge handshake failed: new code shown in Developer options") },
    )

    /**
     * Every ring family this build supports. To add a ring: add its module (implementing RingFamily), append its
     * family here, and add a manifest `<queries><package …/></queries>` line for each of its
     * [dev.avijit.orbithealth.ring.RingFamily.vendorAppPackages]. Scanning, pairing, transport, coexistence, the
     * clear gate (RingCapabilities.canClearHistory) and sync then go through the registry and the family.
     */
    val ringRegistry = RingRegistry(listOf(YcbtFamily))

    /** The single encrypted database for the process. Opened lazily (off the main thread by its first user). */
    val database: OrbitDatabase by lazy { OrbitDatabase.open(app) }
    val repository: SampleRepository by lazy { SampleRepository(database) }
    /** Sleep the ring missed, estimated on the phone (never sent to the server). */
    val sleepEstimates: SleepEstimateRepository by lazy { SleepEstimateRepository(database, repository, Clock.systemUTC()) }
    val settings = Settings(app)
    /** Vendor apps that force COEXISTENCE: the paired family's (every family's until settings are read / nothing is paired). */
    private val vendorPackages = MutableStateFlow(ringRegistry.vendorAppPackagesFor(null))
    val coexistence = CoexistenceDetector(app, vendorPackages)
    /**
     * The vendor app's name for coexistence copy: that of the installed vendor app's family, else the paired ring's
     * family (e.g. "SmartHealth" for a YCBT ring); null when neither names one ("your ring's own app").
     */
    val vendorAppName: Flow<String?> by lazy {
        combine(coexistence.changes, settings.values.map { it.pairedRing?.familyId }.distinctUntilChanged()) { _, family ->
            ringRegistry.vendorAppName(coexistence.installedVendorPackage()) ?: family?.let(ringRegistry::family)?.vendorAppName
        }.distinctUntilChanged()
    }
    // ---- Body-composition scales (separate from the ring; connected only while Weigh in is open) ----

    /**
     * Every scale family this build supports (scale-core ScaleFamily; same plug-in pattern as rings). Renpho 55AA first:
     * the experimental QN family claims its scales with lower confidence, so 55AA wins any tie.
     */
    val scaleRegistry = ScaleRegistry(
        listOf(Renpho55Family, dev.avijit.orbithealth.qn.QnFamily, dev.avijit.orbithealth.bleprofiles.StandardWeightScaleFamily),
    )

    /** Standard Bluetooth heart-rate straps and blood-pressure cuffs (paired from Devices). */
    val sensors: dev.avijit.orbithealth.sensors.StandardSensors by lazy {
        dev.avijit.orbithealth.sensors.StandardSensors(app, database.externalSampleDao(), Clock.systemUTC())
    }

    /**
     * Live heart rate for workouts: the paired strap while it sends, else the ring's live reading (which takes the
     * ring link like Measure does); null when neither has a reading. Collect only while a workout is on screen.
     */
    val liveHeartRate: Flow<Int?> = dev.avijit.orbithealth.sensors.LiveHeartRate.of(
        listOf(
            { sensors.heartRate() },
            { if (settings.current().ringAddress != null) syncEngine.liveHeartRate() else null },
        ),
    )
    /**
     * The paired FTMS treadmill (Devices › Treadmill): its settings, the one session the screen, the hub and the
     * foreground service share, and the scan. Sessions are saved through the coach platform's TrainingStore.
     */
    val treadmill: dev.avijit.orbithealth.treadmill.TreadmillFeature by lazy {
        dev.avijit.orbithealth.treadmill.TreadmillFeature(
            app,
            training = { coachPlatform.training },
            insights = { insightLog },
            body = {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val p = settings.current().profile
                    val kg = runCatching { bodyMeasurements.latest().first()?.kg }.getOrNull() ?: p?.weightKg?.toDouble()
                    val sex = when (p?.sex) {
                        dev.avijit.orbithealth.ring.Sex.MALE -> dev.avijit.orbithealth.ftms.BodySex.MALE
                        dev.avijit.orbithealth.ring.Sex.FEMALE -> dev.avijit.orbithealth.ftms.BodySex.FEMALE
                        else -> null
                    }
                    dev.avijit.orbithealth.ftms.BodyStats(kg?.takeIf { it > 0 }, p?.heightCm?.toDouble()?.takeIf { it > 0 }, sex)
                }
            },
            care = careGate,
            todayWalk = { kotlinx.coroutines.withContext(Dispatchers.IO) { treadmillToday() } },
            // A finished session's steps join the day's activity (the ring wins the minutes it also counted).
            onSaved = { s ->
                if (s.steps > 0 && s.elapsedSec > 0) runCatching {
                    val start = s.startedAtMs ?: (s.endedAtMs - s.elapsedSec * 1000L)
                    database.externalSampleDao().insertAll(listOf(dev.avijit.orbithealth.data.ExternalSampleEntity(
                        metric = dev.avijit.orbithealth.data.ExternalMetric.STEPS.name, epochMs = start, endMs = s.endedAtMs,
                        minute = start / 60_000, value = s.steps.toDouble(), source = dev.avijit.orbithealth.treadmill.TreadmillFeature.STEPS_SOURCE,
                    )))
                }
                healthConnect.exportSoon()
            },
        )
    }

    /** Today's treadmill walk: an applied ADD_TREADMILL_SESSION for today, else the engine's cardio-day / busy-gym plan. */
    private suspend fun treadmillToday(): dev.avijit.orbithealth.treadmill.TodayWalk? {
        val today = java.time.LocalDate.now()
        val pack = content.pack.value
        val programmes = pack.cardio(dev.avijit.orbithealth.content.CardioProgramme.TREADMILL)
        if (programmes.isEmpty()) return null
        val pre = precheckHolder.latest()
        val busy = pre != null && pre.place.kind == dev.avijit.orbithealth.coach.engine.PlaceKind.GYM && (pre.busy || pre.busyStations.values.any { it >= 2 })
        val care = careGate.current()
        val allowed = dev.avijit.orbithealth.coach.engine.careWalks(programmes, care.careMode, care.exerciseCleared)
        val engine = dev.avijit.orbithealth.coach.engine.planTreadmill(
            coachPlatform.training.today(today).first(), placeStore.places.first(), allowed, pack.exercises, busy,
            pre?.minutes ?: dev.avijit.orbithealth.coach.engine.DEFAULT_WALK_MINUTES,
        )
        return dev.avijit.orbithealth.treadmill.TodayWalks.pick(today, coachPlatform.proposals.recent.first(), allowed, engine)
    }

    /** The scale vendor's app (Renpho Health): it may grab the scale first. Never affects the ring's sync mode. */
    val scaleCoexistence = CoexistenceDetector(app, MutableStateFlow(scaleRegistry.vendorAppPackages))
    val bodyMeasurements: BodyMeasurementRepository by lazy { BodyMeasurementRepository(
            database.bodyMeasurementDao(), Clock.systemUTC(), database.tombstoneDao(), database.unassignedWeighInDao(),
            onDeleted = { uid -> healthConnect.weighInDeleted(uid) },
            transaction = { block -> database.withTransaction { block() } },
        )
    }
    // ---- Health Connect (opt-in per type in Me › Health Connect: writes here, reads in healthConnectReader) ----

    /** Exports weigh-ins, food and ring data the user switched on; removes copies of rows deleted here. */
    val healthConnect: dev.avijit.orbithealth.healthconnect.HealthConnect by lazy {
        val prefs = dev.avijit.orbithealth.healthconnect.DataStoreHcPrefs(app)
        val gateway = dev.avijit.orbithealth.healthconnect.AndroidHealthConnect(app)
        val source = object : dev.avijit.orbithealth.healthconnect.HcSource {
            override suspend fun weighInsAfter(afterId: Long, limit: Int) = database.bodyMeasurementDao().afterId(afterId, limit)
            override suspend fun profile() = dev.avijit.orbithealth.prefs.BodyProfile.from(settings.current())
            override suspend fun foodAfter(afterId: Long, limit: Int) = database.foodDao().afterId(afterId, limit)
            override suspend fun sleep(from: java.time.Instant, to: java.time.Instant) = repository.sleepSessions(from, to).first()
            override suspend fun samplesAfter(metric: dev.avijit.orbithealth.ring.Metric, afterId: Long, limit: Int) =
                database.sampleDao().afterId(metric.name, afterId, limit).map {
                    dev.avijit.orbithealth.healthconnect.IdSample(
                        it.id,
                        dev.avijit.orbithealth.ring.Sample(metric, java.time.Instant.ofEpochMilli(it.epochMs), it.value, dev.avijit.orbithealth.ring.SampleSource.valueOf(it.source)),
                    )
                }
            override suspend fun samples(metric: dev.avijit.orbithealth.ring.Metric, from: java.time.Instant, to: java.time.Instant) =
                repository.samples(metric, from, to).first()
            override suspend fun treadmillAfter(afterMs: Long, limit: Int) = treadmill.store.endedAfter(afterMs, limit)
        }
        val exporter = dev.avijit.orbithealth.healthconnect.HealthConnectExporter(
            gateway, prefs, source, Clock.systemUTC(), log = { Log.i("OrbitHealthConnect", it) }, // counts only
        )
        dev.avijit.orbithealth.healthconnect.HealthConnect(gateway, prefs, exporter, appScope)
    }

    /** Every source in one view for steps, heart rate and blood pressure; the ring wins the same minutes. */
    val canonical: dev.avijit.orbithealth.data.CanonicalSamples by lazy { dev.avijit.orbithealth.data.CanonicalSamples(repository, database.externalSampleDao()) }

    /** Health Connect read (opt-in per type in Me › Health Connect › Read into Orbit). */
    val healthConnectReader: dev.avijit.orbithealth.healthconnect.HealthConnectReader by lazy {
        dev.avijit.orbithealth.healthconnect.HealthConnectReader(
            gateway = dev.avijit.orbithealth.healthconnect.AndroidHcReadGateway(app),
            prefs = dev.avijit.orbithealth.healthconnect.DataStoreHcReadPrefs(app),
            external = database.externalSampleDao(),
            ringCoverage = canonical::ringCoverage,
            ownPackage = app.packageName,
            clock = Clock.systemUTC(),
            log = { Log.i("OrbitHealthConnect", it) }, // counts and type keys only
        )
    }

    /** The phone's step counter, when no ring is paired (opt-in). */
    val phoneSteps: dev.avijit.orbithealth.sensors.PhoneSteps by lazy {
        dev.avijit.orbithealth.sensors.PhoneSteps(app, database.externalSampleDao(), Clock.systemUTC(), ringPaired = { settings.current().ringAddress != null })
    }

    /** Reads Health Connect and the phone's step counter now (each a no-op unless switched on). Never throws. */
    fun readOtherSources() {
        appScope.launch(Dispatchers.IO) {
            runCatching { healthConnectReader.readNow() }
            runCatching { phoneSteps.sample() }
        }
    }

    // ---- Coach: goals, Today's plan, food log and local reminders (all on the phone) ----

    val food: dev.avijit.orbithealth.data.FoodRepository by lazy { dev.avijit.orbithealth.data.FoodRepository(database.foodDao(), Clock.systemUTC(), database.tombstoneDao(), onDeleted = { uid -> healthConnect.foodDeleted(uid) }) }
    val coach: dev.avijit.orbithealth.coach.CoachRepository by lazy {
        dev.avijit.orbithealth.coach.CoachRepository(
            settings = { settings.current() },
            coach = database.coachDao(),
            body = database.bodyMeasurementDao(),
            food = food,
            samples = { m, from, to -> canonical.samples(m, from, to) },
            sleepSessions = { from, to -> repository.sleepSessions(from, to) },
            estimates = { from, to -> sleepEstimates.estimates(from, to) },
            workout = { day -> todayWorkout(day) },
            otherStepsSource = { canonical.hasOtherSteps(System.currentTimeMillis() - 2 * 86_400_000L) },
            ringLinked = { syncEngine.linked.value },
            ringMayBeFlat = { battery.mayBeFlatNow() },
        )
    }

    // ---- Coach platform (0.9): kit and limits, programme, workouts, proposals, memory, check-ins ----

    /** The coaching setup (its own DataStore file); defaults until onboarding saves one. */
    val coachSetup: dev.avijit.orbithealth.coach.platform.DataStoreCoachSetupStore by lazy {
        dev.avijit.orbithealth.coach.platform.DataStoreCoachSetupStore(app) {
            dev.avijit.orbithealth.coach.platform.CoachSetupDefaults.of(settings.current().profile?.sex?.let { it == dev.avijit.orbithealth.ring.Sex.MALE })
        }
    }

    private val roomCoachPlatform: dev.avijit.orbithealth.coach.platform.RoomCoachPlatform by lazy {
        dev.avijit.orbithealth.coach.platform.RoomCoachPlatform(
            db = database,
            setupStore = coachSetup,
            pack = { content.pack.value },
            goals = { settings.current().coachGoals },
            // An upgrade from 0.8 (goals answered) or a finished onboarding: build a first programme on first read.
            mayAutoBuild = { settings.current().let { it.coachGoalsStored != null || it.onboarded } },
            brain = dev.avijit.orbithealth.coach.platform.BrainLink { req ->
                val paired = serverStore.current()?.takeIf { dev.avijit.orbithealth.sync.Scope.TRAINING.wire in it.effectiveScopes }
                if (paired == null) null else try {
                    with(dev.avijit.orbithealth.coach.platform.CoachWire) {
                        ServerClient(paired, serverHttp(paired), networkRecorder).coachProgram(req.withinScopes(paired.effectiveScopes))
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.i("OrbitCoach", "no programme draft: ${e.javaClass.simpleName}")
                    null
                }
            },
            scope = appScope,
            clock = Clock.systemUTC(),
            readiness = { day -> readinessOn(day) },
            prefetch = { ids, gender -> content.prefetch(ids, gender) },
            onChanged = { serverSync.afterRingSync() },
            log = { Log.i("OrbitCoach", it) }, // counts and kinds only
            modeContext = { modeDto() },
            diet = { foodPrefs.prefs.first().dietCodes() },
            session = { precheckHolder.latest()?.toDto() },
            places = { placeStore },
            careGate = careGate,
        )
    }

    // ---- 0.9 coach modes, places and the behaviour record (Task A1) ----

    val modeStore: dev.avijit.orbithealth.coach.platform.ModeStore by lazy {
        dev.avijit.orbithealth.coach.platform.RoomModeStore(database, Clock.systemUTC(), { java.time.ZoneId.systemDefault() }, body = {
            val s = settings.current()
            val today = java.time.LocalDate.now()
            val age = s.birthDate?.let { java.time.Period.between(it, today).years } ?: s.profile?.age
            val heightM = s.profile?.heightCm?.toDouble()?.div(100.0)?.takeIf { it > 0.5 }
            val kg = bodyMeasurements.latest().first()?.kg ?: s.profile?.weightKg?.toDouble()
            val bmi = if (heightM != null && kg != null) kg / (heightM * heightM) else null
            age to bmi
        }, protecting = { change -> roomCareGate.protecting(change) }, onProtected = ::stepDownNow, bodyChanges = combine(
            settings.values.map { it.birthDate to it.profile }.distinctUntilChanged(), bodyMeasurements.latest(),
        ) { _, _ -> })
    }

    /** As soon as protection starts. App start and the daily check do it too. */
    private suspend fun stepDownNow() {
        val today = java.time.LocalDate.now()
        dev.avijit.orbithealth.coach.platform.stepDownIfIneligible(modeStore, insightLog, today, coachPlatform.checkIns.forDate(today).first())
    }

    /** The mode with the rules that apply now, for everything that acts on them. Only for reading: never save it. */
    suspend fun modeRules(): dev.avijit.orbithealth.coach.engine.ModeState =
        dev.avijit.orbithealth.coach.platform.rulesFor(modeStore.current(), dev.avijit.orbithealth.coach.platform.commanderBlocked(modeStore, careGate))

    // ---- 0.10 cycle, pregnancy and protection (phone only: never synced or exported) ----

    /** Concrete here so that only the stores can use protecting(). Everything else uses [careGate]. */
    private val roomCareGate by lazy { dev.avijit.orbithealth.cycle.RoomCareGate({ database.cycleDao() }, appScope) }

    /** Whether protection is on. Unknown means it is. */
    val careGate: dev.avijit.orbithealth.cycle.CareGate get() = roomCareGate

    val cycle: dev.avijit.orbithealth.cycle.CycleRepository by lazy {
        dev.avijit.orbithealth.cycle.CycleRepository(
            database, roomCareGate, settings.values.map { it.birthDate }, Clock.systemUTC(), onProtected = ::stepDownNow,
            dateChanges = dev.avijit.orbithealth.ui.coach.CoachDates.ticking(), zone = { java.time.ZoneId.systemDefault() },
        )
    }

    /** The first use opens the database, so screens use this instead of [cycle]. */
    suspend fun cycleStore(): dev.avijit.orbithealth.cycle.CycleRepository = kotlinx.coroutines.withContext(Dispatchers.IO) { cycle }

    /**
     * Which groups Get help now shows. Read from app start, and never waited for: until it's known, it shows them all.
     * Worked out again when the date changes.
     */
    val helpList: kotlinx.coroutines.flow.StateFlow<dev.avijit.orbithealth.ui.cycle.HelpList> by lazy {
        dev.avijit.orbithealth.ui.cycle.helpLists(today = { dev.avijit.orbithealth.ui.coach.CoachDates.ticking() }) { cycleStore().settings }
            .stateIn(appScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, dev.avijit.orbithealth.ui.cycle.HelpList.BOTH)
    }

    /**
     * The private period reminder and the Today suggestion's dismissal ([dev.avijit.orbithealth.cycle.CycleWiring]). It
     * never shows or logs a date. Quiet hours are the coach reminders' own.
     */
    val cycleWiring: dev.avijit.orbithealth.cycle.CycleWiring by lazy {
        dev.avijit.orbithealth.cycle.CycleWiring(
            repo = { cycleStore() }, gate = careGate, reminder = dev.avijit.orbithealth.cycle.CycleReminder(app),
            quiet = settings.values.map { s ->
                s.reminders.quiet(s.coachGoals, s.bedtimeTarget).let { (start, end) -> dev.avijit.orbithealth.cycle.QuietHours(start, end) }
            }.distinctUntilChanged(),
        )
    }

    /** Partner sharing (Task 8): her link, his link and the updates. Phone only, never synced or logged. */
    val partners: dev.avijit.orbithealth.cycle.PartnerRepository by lazy {
        dev.avijit.orbithealth.cycle.PartnerRepository(database, cycle, Clock.systemUTC(), zone = { java.time.ZoneId.systemDefault() })
    }

    /** The first use opens the database, so screens use this instead of [partners]. */
    suspend fun partnerStore(): dev.avijit.orbithealth.cycle.PartnerRepository = kotlinx.coroutines.withContext(Dispatchers.IO) { partners }

    /**
     * The partner's private reminder, and deleting expired updates on time ([dev.avijit.orbithealth.cycle.PartnerAlerts]).
     * The same quiet hours as the period reminder.
     */
    val partnerAlerts: dev.avijit.orbithealth.cycle.PartnerAlerts by lazy {
        dev.avijit.orbithealth.cycle.PartnerAlerts(
            repo = { partnerStore() }, reminder = dev.avijit.orbithealth.cycle.PartnerReminder(app),
            dateChanges = dev.avijit.orbithealth.ui.coach.CoachDates.ticking(),
            quiet = settings.values.map { s ->
                s.reminders.quiet(s.coachGoals, s.bedtimeTarget).let { (start, end) -> dev.avijit.orbithealth.cycle.QuietHours(start, end) }
            }.distinctUntilChanged(),
        )
    }

    /** "Send your partner an update" on the pregnancy page: the sharing screen opens with the update. Memory only. */
    val partnerSendNow = kotlinx.coroutines.flow.MutableStateFlow(false)

    /**
     * Text shared to Orbit (an update she sent), held only in memory until the app is unlocked and the partner screen
     * reads it. Never saved, logged or put back in an Intent.
     */
    val sharedText = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    val placeStore: dev.avijit.orbithealth.coach.platform.PlaceStore by lazy {
        dev.avijit.orbithealth.coach.platform.RoomPlaceStore(database, { coachSetup.setup.first() }, Clock.systemUTC())
    }

    val proofStore: dev.avijit.orbithealth.coach.platform.ProofStore by lazy { dev.avijit.orbithealth.coach.platform.RoomProofStore(database) }

    private val roomInsightLog: dev.avijit.orbithealth.coach.platform.RoomInsightLog by lazy {
        dev.avijit.orbithealth.coach.platform.RoomInsightLog(database, mode = { modeStore.current().mode.name }, clock = Clock.systemUTC(), log = { Log.i("OrbitCoach", it) })
    }

    /** The behaviour record (always kept on the phone; synced only with the INSIGHTS scope). */
    val insightLog: dev.avijit.orbithealth.coach.platform.InsightLog get() = roomInsightLog

    val foodPrefs: dev.avijit.orbithealth.coach.platform.FoodPrefsStore by lazy {
        dev.avijit.orbithealth.coach.platform.RoomFoodPrefsStore(database, coachPlatform.memory, Clock.systemUTC())
    }

    /** True when a server is paired and its effective scopes include nutrition (food data may be sent to it). */
    suspend fun serverSharesNutrition(): Boolean =
        serverStore.current()?.let { dev.avijit.orbithealth.sync.Scope.NUTRITION.wire in it.effectiveScopes } == true

    /** "Prove this meal": judged on the paired server when it shares nutrition; otherwise stored unjudged. */
    val proofCapture: dev.avijit.orbithealth.coach.platform.ProofCapture by lazy {
        dev.avijit.orbithealth.coach.platform.ProofCapture(
            proofs = proofStore,
            judge = { photo, req ->
                val paired = serverStore.current()?.takeIf { dev.avijit.orbithealth.sync.Scope.NUTRITION.wire in it.effectiveScopes }
                    ?: throw dev.avijit.orbithealth.server.NotPaired()
                ServerClient(paired, serverHttp(paired), networkRecorder).proof(photo, req)
            },
            insights = insightLog, clock = Clock.systemUTC(), zone = { java.time.ZoneId.systemDefault() },
        )
    }

    /** "How do you feel?" and "Not feeling right?": the check-in plus the record. */
    val wellbeing: dev.avijit.orbithealth.coach.platform.Wellbeing by lazy {
        dev.avijit.orbithealth.coach.platform.Wellbeing(coachPlatform.checkIns, insightLog, Clock.systemUTC(), zone = { java.time.ZoneId.systemDefault() })
    }

    /** A line to put in Coach chat's composer the next time it opens ("Tell your coach"). */
    val chatDraft = MutableStateFlow<String?>(null)

    // ---- 0.9 proactive coach: moments, the persisted chat thread, the moment check ----

    /** The coach thread (moments, chat, Check-ins settings), sealed in no-backup storage: no Room schema change. */
    val coachThread: dev.avijit.orbithealth.coach.moments.CoachThreadStore by lazy {
        dev.avijit.orbithealth.coach.moments.CoachThreadStore(File(app.noBackupFilesDir, "coach_thread.bin"), KeystoreSecretBox("orbit_coach_thread_key"), appScope)
    }

    /** Coach chat scrolls to this moment when it opens (a tapped notification); consumed once. */
    val focusMoment = MutableStateFlow<String?>(null)

    /** Open the Not feeling right? sheet the next time Coach chat shows (an unwell reply from a notification). */
    val pendingSheet = MutableStateFlow(false)

    val momentNotifier: dev.avijit.orbithealth.coach.moments.AndroidMomentNotifier by lazy { dev.avijit.orbithealth.coach.moments.AndroidMomentNotifier(app) }

    private fun localDay(at: java.time.Instant): java.time.LocalDate = at.atZone(java.time.ZoneId.systemDefault()).toLocalDate()

    /** The scope the paired server lists but can't see, among those the coach can ask for. */
    private suspend fun missingScopes(): List<String> {
        val paired = serverStore.current() ?: return emptyList()
        val supported = paired.supportedScopes ?: return emptyList()
        return dev.avijit.orbithealth.coach.moments.ChatScopes.ASKABLE.filter { it in supported && it !in paired.effectiveScopes }
    }

    private val momentSources = object : dev.avijit.orbithealth.coach.moments.MomentSources {
        override suspend fun mode() = modeRules()
        override suspend fun limits() = dev.avijit.orbithealth.coach.moments.MomentLimits(
            dev.avijit.orbithealth.coach.platform.commanderBlocked(modeStore, careGate), careGate.current().careMode,
        )
        override suspend fun todaySession(today: java.time.LocalDate) = coachPlatform.training.today(today).first()?.takeIf { !it.restDay }?.session
        override suspend fun places() = placeStore.places.first()
        // A desk walk is activity, never the day's session (no "how did it go?", no "missed" excuse).
        override suspend fun sessionsOn(today: java.time.LocalDate) = coachPlatform.training.recentSessions.first().filter { localDay(it.startedAt) == today && dev.avijit.orbithealth.coach.platform.countsAsTraining(it) }
        override suspend fun checkIn(today: java.time.LocalDate) = coachPlatform.checkIns.forDate(today).first()
        override suspend fun mealsLogged(today: java.time.LocalDate) =
            mealEvidenceOn(today).filterValues { it != dev.avijit.orbithealth.coach.engine.MealEvidence.NONE }.keys
        override suspend fun mealTimes() = foodPrefs.prefs.first().mealTimes
        override suspend fun answeredTopics(): Set<String> = buildSet {
            if (foodPrefs.saved.first()) add("food")
            if (coachSetup.setup.first().preferredTime != null) add("schedule")
            if (coachSetup.saved.first()) add("body") // the setup's limits were asked in onboarding
            if (settings.current().coachGoalsStored != null) add("goals")
        }
        override suspend fun permissionScope(): String? {
            val today = java.time.LocalDate.now()
            return missingScopes().firstOrNull { scope ->
                when (scope) {
                    dev.avijit.orbithealth.sync.Scope.NUTRITION.wire -> food.loggedDays(today.minusDays(7)).isNotEmpty()
                    dev.avijit.orbithealth.sync.Scope.TRAINING.wire -> coachPlatform.training.recentSessions.first().isNotEmpty()
                    else -> coachPlatform.memory.facts.first().isNotEmpty()
                }
            }
        }
        override suspend fun canAsk(scope: String) = scope in missingScopes()
        override suspend fun weekFacts(today: java.time.LocalDate): Map<String, String> {
            val monday = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
            val sessions = coachPlatform.training.recentSessions.first().count { it.endedAt != null && localDay(it.startedAt) >= monday && dev.avijit.orbithealth.coach.platform.countsAsTraining(it) }
            return mapOf(
                dev.avijit.orbithealth.coach.moments.MomentFacts.SESSIONS to sessions.toString(),
                dev.avijit.orbithealth.coach.moments.MomentFacts.MEALS_LOGGED to (database.foodDao().daysNow(monday.toEpochDay(), today.toEpochDay()).count { it.meal != "WATER" }).toString(),
                dev.avijit.orbithealth.coach.moments.MomentFacts.PENDING to coachPlatform.proposals.pending.first().size.toString(),
                dev.avijit.orbithealth.coach.moments.MomentFacts.STREAK to dev.avijit.orbithealth.ui.home.HomeUi.streak(settings.current(), today).toString(),
            )
        }
    }

    private val momentActions = object : dev.avijit.orbithealth.coach.moments.MomentActions {
        override suspend fun places() = placeStore.places.first()
        override suspend fun lastAnswer(placeId: String) = placeStore.lastAnswer(placeId)
        override suspend fun savePrecheck(answer: dev.avijit.orbithealth.coach.platform.PrecheckAnswer) = placeStore.saveAnswer(answer)
        override suspend fun suggest(proposal: dev.avijit.orbithealth.coach.engine.Proposal) = coachPlatform.proposals.suggest(proposal).getOrNull()?.id
        override suspend fun nextFreeDay(from: java.time.LocalDate) =
            coachPlatform.training.activeProgram.first()?.let { dev.avijit.orbithealth.coach.engine.nextFreeDay(it, from) }
        override suspend fun moveSession(sessionId: String, from: java.time.LocalDate): java.time.LocalDate? {
            val program = coachPlatform.training.activeProgram.first() ?: return null
            val (next, to) = dev.avijit.orbithealth.coach.engine.moveSession(program, sessionId, from) ?: return null
            return try {
                coachPlatform.training.saveProgram(next)
                to
            } catch (e: dev.avijit.orbithealth.coach.platform.TrainingPausedException) {
                null // it can't be moved now
            }
        }
        override suspend fun editFoodPrefs(change: (dev.avijit.orbithealth.coach.platform.FoodPrefs) -> dev.avijit.orbithealth.coach.platform.FoodPrefs) =
            foodPrefs.save(change(foodPrefs.prefs.first()))
        override suspend fun editSetup(change: (dev.avijit.orbithealth.coach.platform.CoachSetup) -> dev.avijit.orbithealth.coach.platform.CoachSetup) =
            coachSetup.save(change(coachSetup.setup.first()))
        override suspend fun setUsualHour(hour: Int) { for (p in placeStore.places.first()) savePlace(p.copy(usualHour = hour)) }
        override suspend fun remember(text: String, kind: String) = coachPlatform.memory.remember(text, kind)
        override suspend fun addGoal(goal: dev.avijit.orbithealth.coach.GoalKind) {
            val g = settings.current().coachGoals
            if (goal !in g.kinds) settings.setCoachGoals(g.toggle(goal))
        }
        override suspend fun feel(feeling: String?, pain: Boolean) = wellbeing.checkIn(feeling, pain)
        override suspend fun soreness(value: Int) = wellbeing.soreness(value)
        override suspend fun sessionFeeling(sessionUid: String, feeling: String) = coachPlatform.training.finishSession(sessionUid, feeling)
        override suspend fun heaviestLoad(sessionUid: String) =
            coachPlatform.training.setsFor(sessionUid).first().filter { (it.loadKg ?: 0.0) > 0 }.maxByOrNull { it.loadKg!! }?.let { it.exerciseId to it.loadKg!! }
        override suspend fun trainedElsewhere(sessionId: String) {
            val t = coachPlatform.training
            val plan = t.today(java.time.LocalDate.now()).first()?.session?.takeIf { it.id == sessionId } ?: t.activeProgram.first()?.session(sessionId) ?: return
            val uid = t.startSession(plan.copy(items = emptyList()), plan.where) // only a record, so nothing starts here
            t.finishSession(uid, null)
        }
        override suspend fun log(kind: String, attrs: Map<String, Any?>) = insightLog.log(kind, attrs)
        override suspend fun enableScope(scope: String): Boolean {
            val s = dev.avijit.orbithealth.sync.Scope.fromWire(scope) ?: return false
            if (scope !in missingScopes()) return false
            val now = server.current()?.scopes ?: return false
            return try { s in server.setScopes(now + s) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { false }
        }
    }

    /** The server words a moment (with only what its scopes allow); null means the template. */
    private val momentWording = dev.avijit.orbithealth.coach.moments.MomentWording { d, _ ->
        val paired = serverStore.current() ?: return@MomentWording null
        try {
            val scopes = paired.effectiveScopes
            val setup = coachSetup.setup.first()
            val ctx = dev.avijit.orbithealth.coach.platform.CoachWire.momentContext(
                scopes, modeDto(),
                goals = settings.current().coachGoals.kinds.map { it.name }, trainingDays = setup.trainingDays.toList(), limits = setup.limits,
                diet = foodPrefs.prefs.first().dietCodes(), recent = roomCoachPlatform.recentSummary(), session = precheckHolder.latest()?.toDto(),
            )
            val req = dev.avijit.orbithealth.sync.MomentRequest(
                d.kind, d.topic, ctx, dev.avijit.orbithealth.coach.moments.MomentFacts.forServer(d.facts, scopes), java.time.ZoneId.systemDefault().id,
            )
            ServerClient(paired, serverHttp(paired), networkRecorder).moment(req)?.text
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("OrbitCoach", "moment from template: ${e.javaClass.simpleName}")
            null
        }
    }

    val coachMoments: dev.avijit.orbithealth.coach.moments.CoachMoments by lazy {
        dev.avijit.orbithealth.coach.moments.CoachMoments(
            coachThread, momentSources, momentActions, momentWording, momentNotifier, insightLog, Clock.systemUTC(), { java.time.ZoneId.systemDefault() },
            waker = dev.avijit.orbithealth.coach.moments.AlarmMomentWaker(app),
        )
    }

    /** The moment check now (app open, the worker), off the main thread. */
    fun checkMomentsSoon() {
        appScope.launch(Dispatchers.IO) {
            try {
                coachMoments.check()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // The encrypted database can't open (tests without SQLCipher): the next check tries again.
                Log.w("OrbitCoach", "moment check skipped: ${t.javaClass.simpleName}")
            }
        }
    }

    /** After a chat answer: when it needed data the server can't see, the permission ask shows inline. */
    suspend fun afterChatAnswer(question: String, topic: String?) {
        val scope = dev.avijit.orbithealth.coach.moments.ChatScopes.needed(question, topic) ?: return
        coachMoments.askForScope(scope)
    }

    /** Chat turns kept in the coach thread, for the pairing they were had with. */
    val chatPersistence = object : dev.avijit.orbithealth.ui.ask.ChatPersistence {
        override fun load(deviceId: String) = coachThread.current().takeIf { it.chatPairing == deviceId }?.chat.orEmpty().map {
            if (it.user) dev.avijit.orbithealth.ui.ask.AskMessage.User(it.id, it.text, it.at)
            else dev.avijit.orbithealth.ui.ask.AskMessage.Agent(it.id, it.text, it.provenance, null, it.at)
        }
        override fun save(deviceId: String, messages: List<dev.avijit.orbithealth.ui.ask.AskMessage>) {
            val turns = messages.mapNotNull {
                when (it) {
                    is dev.avijit.orbithealth.ui.ask.AskMessage.User -> dev.avijit.orbithealth.coach.moments.StoredTurn(it.id, true, it.text, null, it.at)
                    is dev.avijit.orbithealth.ui.ask.AskMessage.Agent -> dev.avijit.orbithealth.coach.moments.StoredTurn(it.id, false, it.text, it.provenance, it.at)
                    is dev.avijit.orbithealth.ui.ask.AskMessage.Problem -> null
                }
            }
            coachThread.update { it.copy(chatPairing = deviceId, chat = turns) }
        }
        override fun clear() { coachThread.update { it.copy(chatPairing = null, chat = emptyList()) } }
    }

    val screenTime: dev.avijit.orbithealth.coach.ScreenTime by lazy { dev.avijit.orbithealth.coach.AndroidScreenTime(app) }

    /** The evidence for each main meal on [day]: the food log and the proofs (the mode rules' input). */
    suspend fun mealEvidenceOn(day: java.time.LocalDate): Map<String, dev.avijit.orbithealth.coach.engine.MealEvidence> {
        val logs = database.foodDao().daysNow(day.toEpochDay(), day.toEpochDay()).map {
            dev.avijit.orbithealth.coach.platform.MealLog(it.meal.lowercase(), photo = it.source == dev.avijit.orbithealth.data.FoodEntryEntity.PHOTO_ESTIMATE)
        }
        return dev.avijit.orbithealth.coach.platform.mealEvidence(logs, proofStore.forDate(day).first())
    }

    val modeEnforcer: dev.avijit.orbithealth.coach.platform.ModeEnforcer by lazy {
        dev.avijit.orbithealth.coach.platform.ModeEnforcer(
            modeStore, coachPlatform.training, coachPlatform.checkIns, insightLog,
            meals = { mealEvidenceOn(it) },
            screenMinutes = { day -> screenTime.previousDayMinutes(day.plusDays(1), java.time.ZoneId.systemDefault()) },
            clock = Clock.systemUTC(), zone = { java.time.ZoneId.systemDefault() },
        )
    }

    private val modeCheckLock = kotlinx.coroutines.sync.Mutex()

    /** The daily mode check (alarm at 00:15, and at app start in case the phone was off). Never throws. */
    suspend fun runModeCheck() = modeCheckLock.withLock {
        try {
            val r = modeEnforcer.run()
            if (r.days.isNotEmpty()) Log.i("OrbitCoach", "mode check: ${r.days.size} days, ${r.actions.size} misses, ${r.makeups} make-ups")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("OrbitCoach", "mode check failed: ${e.javaClass.simpleName}")
        }
    }

    val modeAlarms by lazy { dev.avijit.orbithealth.coach.ModeAlarms(app) }

    /** Arms the mode's alarms from the mode, the usual meal times and the default place's usual hour. */
    suspend fun armModeAlarms(now: java.time.ZonedDateTime = java.time.ZonedDateTime.now()) {
        val state = modeStore.current()
        val meals = foodPrefs.prefs.first().mealTimes
        val hour = placeStore.places.first().firstOrNull()?.usualHour
        runCatching { modeAlarms.scheduleAll(state.mode, state.paused, meals, hour, now) }
    }

    /** The pre-session check's result for the player (in memory). */
    val precheckHolder = dev.avijit.orbithealth.ui.workout.PrecheckHolder()

    /**
     * Saves [place] (You › Coach › Places, onboarding) and makes the setup's kit follow the places, so programmes and
     * the brain see what was ticked.
     */
    suspend fun savePlace(place: dev.avijit.orbithealth.coach.engine.Place) {
        placeStore.save(place)
        mirrorKitFromPlaces()
    }

    /** Removes a place (never the last one) and lets the setup's kit follow. False when nothing was removed. */
    suspend fun deletePlace(id: String): Boolean = placeStore.delete(id).also { if (it) mirrorKitFromPlaces() }

    private suspend fun mirrorKitFromPlaces() {
        val setup = coachSetup.setup.first()
        val next = setup.withKitFrom(placeStore.places.first())
        if (next != setup) coachSetup.save(next)
    }

    /** The setup's kit filled into the "gym" and "home" places that have none yet (never over the user's edits). */
    suspend fun syncPlacesFromKit(setup: dev.avijit.orbithealth.coach.platform.CoachSetup) {
        for (p in dev.avijit.orbithealth.coach.platform.RoomPlaceStore.fillFromSetup(placeStore.places.first(), setup)) placeStore.save(p)
    }

    /** The mode as the brain sees it (explain-only). */
    suspend fun modeDto(): dev.avijit.orbithealth.sync.CoachModeDto =
        with(dev.avijit.orbithealth.coach.platform.CoachWire) { modeRules().toDto(java.time.LocalDate.now()) }

    /** The coach platform the UI uses (Room + DataStore). */
    val coachPlatform: dev.avijit.orbithealth.coach.platform.CoachPlatform get() = roomCoachPlatform

    /** Today's training session for Today's plan, or null on a rest day / before a programme exists. */
    private suspend fun todayWorkout(day: java.time.LocalDate): dev.avijit.orbithealth.coach.WorkoutFact? {
        val plan = coachPlatform.training.today(day).first() ?: return null
        val session = plan.session ?: return null
        val zone = java.time.ZoneId.systemDefault()
        val done = coachPlatform.training.recentSessions.first().any {
            it.endedAt != null && dev.avijit.orbithealth.coach.platform.doesSession(it, session.id) && it.startedAt.atZone(zone).toLocalDate() == day
        }
        return dev.avijit.orbithealth.coach.WorkoutFact(session.id, session.name, session.items.size, done, plan.reason)
    }

    /** Today's readiness estimate (0..100) as Today computes it, for the coach engine's swap rule; null without data. */
    private suspend fun readinessOn(day: java.time.LocalDate): Int? {
        val zone = java.time.ZoneId.systemDefault()
        val s = settings.current()
        val from = day.minusDays(dev.avijit.orbithealth.ui.today.TodayMath.BASELINE_DAYS + 1).atStartOfDay(zone).toInstant()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1)
        val hr = repository.samples(dev.avijit.orbithealth.ring.Metric.HEART_RATE, from, to).first()
        if (hr.isEmpty()) return null
        val input = dev.avijit.orbithealth.ui.today.DayInput(
            day, zone, hr, repository.samples(dev.avijit.orbithealth.ring.Metric.HRV, from, to).first(), emptyList(), emptyList(), emptyList(), emptyList(),
            repository.sleepSessions(from, to).first(),
            dev.avijit.orbithealth.ui.today.GoalSettings(s.stepGoalBase, s.sleepGoalMin, s.bedtimeTarget),
            estimates = sleepEstimates.estimates(from, to).first(),
        )
        return dev.avijit.orbithealth.ui.today.TodayMath.compute(input).readiness?.value
    }
    val reminders = dev.avijit.orbithealth.coach.ReminderScheduler(app)
    /** Ring and scale low-battery notifications ("Device battery"). */
    val battery: dev.avijit.orbithealth.coach.BatteryNotifier by lazy {
        dev.avijit.orbithealth.coach.BatteryNotifier(app, settings, live = { s -> ringLive(s) })
    }

    /**
     * What the battery alerts need to know about the ring link now. The mode comes from the settings the alert just
     * read, never from [mode]'s cold-start default (an alarm can start the process before [transportKind] is known).
     */
    private fun ringLive(s: dev.avijit.orbithealth.prefs.SettingsSnapshot): dev.avijit.orbithealth.coach.BatteryNotifier.RingLive =
        dev.avijit.orbithealth.coach.BatteryNotifier.ringLive(
            syncEngine.state.value, syncEngine.linked.value, transports.kindFor(s), coexistence.vendorAppInstalled(),
        )

    /** Ring battery readings: stored, kept in the on-phone history, checked for the low alert. */
    private val batteryLog by lazy { dev.avijit.orbithealth.coach.RingBatteryLog(settings, { database.ringBatteryDao() }, battery) }

    /** Whether the paired scale's family reports a real battery percentage (else it is stored but never warned on). */
    fun scaleBatteryTrusted(familyId: String?): Boolean = familyId?.let { scaleRegistry.family(it)?.batteryIsPercent } ?: false

    /** Developer tools: Weigh in uses a made-up scale (this process only, never stored). */
    val simulateScale = MutableStateFlow(false)

    /** Where Weigh in finds its scale right now. */
    fun scaleSource(): ScaleSource = if (simulateScale.value) SimulatedScaleSource(appScope) else BleScaleSource(app, scaleRegistry)

    /** The installed scale vendor app's name, or null. */
    fun scaleVendorApp(): String? = scaleCoexistence.installedVendorPackage()?.let { scaleRegistry.vendorAppName(it) ?: it }

    /** UI-only lock (the DB key stays usable while locked so background sync keeps working; see [AppLock]). */
    val appLock = AppLock(settings, appScope)

    /** Transport currently selected; null until settings have been read, which counts as COEXISTENCE. */
    @Volatile var transportKind: TransportKind? = null
        private set

    /** Debug bridge → always COEXISTENCE; unknown transport → COEXISTENCE; else depends on the vendor app. */
    fun mode(): SyncMode =
        transportKind?.let { syncModeFor(it, coexistence.vendorAppInstalled()) } ?: SyncMode.COEXISTENCE

    /** [mode] as a flow: re-evaluated when the transport selection or the vendor app's presence changes. */
    val modeChanges: Flow<SyncMode> =
        combine(settings.values.map { transports.kindFor(it) }.distinctUntilChanged(), coexistence.changes) { kind, vendor ->
            syncModeFor(kind, vendor)
        }.distinctUntilChanged()

    val syncEngine: SyncEngine by lazy {
        SyncEngine(
            connector = ::connect,
            store = BatchStore { repository.store(it) },
            mode = ::mode,
            clock = Clock.systemUTC(),
            profile = { settings.current().profile ?: Settings.DEFAULT_PROFILE },
            vendorAppInstalled = coexistence::vendorAppInstalled,
            scope = appScope,
            monitoring = { settings.current().monitoringPrefs() },
            onMonitoringPrefsMigrated = { settings.setRingMonitoringWanted(it.schedule) },
            onMonitoringAccepted = { settings.recordRingMonitoringAccepted(it) },
            onDeviceInfo = {
                lastDeviceInfo = it
                settings.setRingFirmware(it.firmware) // its battery comes through onBattery, like every other reading
            },
            // Each reading, once: stored, kept in the history and checked for the low alert (quiet hours respected).
            onBattery = { batteryLog.record(it) },
            // Rule 4 and the bedtime catch-up at each sync attempt, from what is stored (not an in-memory timer).
            onSyncAttempt = { appScope.launch { runCatching { battery.onSyncAttempt() } } },
            onCapabilities = { settings.setRingCapabilities(it) },
            onStored = { detectSleepEstimates(); serverSync.afterRingSync(); healthConnect.exportSoon() },
        )
    }

    /**
     * Looks for sleep the ring missed, in the background: after every stored ring sync (the moment new heart rate and
     * steps arrive). Idempotent; never touches an answered estimate.
     */
    fun detectSleepEstimates() {
        appScope.launch {
            try {
                sleepEstimates.refresh()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SleepEstimates", "detection failed: ${e.javaClass.simpleName}") // never values
            }
        }
    }

    /** The ring's identity, firmware and battery from the latest handshake in this process (sent to the server). */
    @Volatile private var lastDeviceInfo: DeviceInfo? = null

    // ---- Orbit Server (the app's only internet use; nothing happens until the user pairs a server) ----

    private val serverStore by lazy { ServerStore(File(app.noBackupFilesDir, "server.bin"), KeystoreSecretBox()) }
    private val serverHttpBase by lazy { PinnedTls.baseClient() }
    private val pinnedClients = ConcurrentHashMap<String, OkHttpClient>()
    private fun pinnedHttp(fingerprint: String): OkHttpClient =
        pinnedClients.getOrPut(fingerprint) { PinnedTls.client(fingerprint, serverHttpBase) }
    private val caClients = ConcurrentHashMap<String, OkHttpClient>()
    /** Public-CA client for a server URL (system trust store, exact paired host). */
    private fun caHttp(url: String): OkHttpClient =
        caClients.getOrPut(url) { PublicCaTls.client(url, serverHttpBase) }
    /** The client for [server]'s stored trust mode. */
    private fun serverHttp(server: PairedServer): OkHttpClient = serverHttpFor(server, ::pinnedHttp, ::caHttp)
    private val networkRecorder by lazy { RoomNetworkRecorder(database.networkLogDao(), Clock.systemUTC()) }

    /** Weigh-ins, food, coach and breathing for the server push (sent only with their opt-in scopes). */
    private val lifestyleSync by lazy {
        dev.avijit.orbithealth.server.LifestyleSync(
            body = database.bodyMeasurementDao(), food = database.foodDao(), coach = database.coachDao(),
            tombstones = database.tombstoneDao(),
            settings = { settings.current() },
            kcalTarget = {
                val today = java.time.LocalDate.now()
                dev.avijit.orbithealth.ui.coach.FoodMath.guide(
                    settings.current(), bodyMeasurements.latest().first()?.kg, dev.avijit.orbithealth.ui.nav.averageSteps(this), today,
                )?.kcal
            },
            breathingResult = {
                val now = java.time.Instant.now()
                val from = now.minus(java.time.Duration.ofDays(45))
                dev.avijit.orbithealth.insights.NightBreathing.summarise(
                    repository.sleepSessions(from, now).first(), repository.samples(dev.avijit.orbithealth.ring.Metric.SPO2, from, now).first(),
                    java.time.ZoneId.systemDefault(),
                )
            },
            clock = Clock.systemUTC(),
        )
    }

    val serverSync: ServerSync by lazy {
        ServerSync(
            store = serverStore,
            client = { ServerClient(it, serverHttp(it), networkRecorder) },
            source = RepositorySyncSource(repository, lifestyleSync),
            deviceInfo = { lastDeviceInfo?.let { DeviceInfoDto(it.deviceId, it.firmware, it.batteryPct) } },
            scope = appScope,
            clock = Clock.systemUTC(),
            log = { Log.i("OrbitServer", it) }, // counts and error kinds only; never values or tokens
            results = SettingsSyncResultStore(settings),
            coach = { roomCoachPlatform },
            insights = { roomInsightLog },
            onPushed = { contentRefresher.request() },
            reviewTimes = object : dev.avijit.orbithealth.server.ReviewTimes {
                private val prefs = app.getSharedPreferences("coach_review", android.content.Context.MODE_PRIVATE)
                override suspend fun lastReviewMs() = prefs.getLong("last_ms", 0L).takeIf { it > 0 }
                override suspend fun reviewed(atMs: Long) { prefs.edit().putLong("last_ms", atMs).apply() }
            },
        )
    }

    /** Fetches the paired server's content pack at start, after each successful push and after pairing (quietly). */
    val contentRefresher: dev.avijit.orbithealth.content.ContentRefresher by lazy {
        dev.avijit.orbithealth.content.ContentRefresher(appScope, { content.refresh() }, log = { Log.i("OrbitContent", it) })
    }

    /**
     * The content pack (exercises, programmes, meals, storefront): the bundled starter pack until the paired server
     * offers a newer one; media are fetched on demand and cached (600 MB cap). Constructing it reads the cached
     * manifest, so first use belongs off the main thread.
     */
    val content: dev.avijit.orbithealth.content.ContentRepository by lazy {
        dev.avijit.orbithealth.content.ContentRepository(
            source = { serverStore.current()?.let { dev.avijit.orbithealth.server.ServerContentSource(ServerClient(it, serverHttp(it), networkRecorder)) } },
            cacheDir = File(app.noBackupFilesDir, "content"),
            starter = { dev.avijit.orbithealth.content.ContentPack.parse(app.assets.open("content/starter.json").bufferedReader().use { it.readText() }) },
        )
    }


    /** Food log barcode lookups (Open Food Facts), only ever on the user's tap. */
    val foodLookup: dev.avijit.orbithealth.coach.OpenFoodFacts by lazy {
        dev.avijit.orbithealth.coach.OpenFoodFacts(
            http = dev.avijit.orbithealth.update.GitHubUpdateSource.client().newBuilder().followRedirects(false).followSslRedirects(false).build(),
            netLog = networkRecorder,
            clock = Clock.systemUTC(),
            userAgent = "OrbitHealth/${BuildConfig.VERSION_NAME} (open-source health app)",
        )
    }

    // ---- App updates from GitHub Releases (the only other network use; the user can turn the automatic check off) ----

    /** Check, download, verify and install. Debug builds check but never install (they are signed with another key). */
    val updates: dev.avijit.orbithealth.update.UpdateManager by lazy {
        val github = dev.avijit.orbithealth.update.GitHubUpdateSource(
            http = dev.avijit.orbithealth.update.GitHubUpdateSource.client(),
            netLog = networkRecorder,
            userAgent = "OrbitHealth/${BuildConfig.VERSION_NAME}",
            downloadDir = File(app.cacheDir, "updates"),
        )
        dev.avijit.orbithealth.update.UpdateManager(
            currentVersion = BuildConfig.VERSION_NAME,
            installsHere = !BuildConfig.DEBUG,
            prefs = dev.avijit.orbithealth.update.SettingsUpdatePrefs(settings),
            source = github,
            downloader = github,
            platform = dev.avijit.orbithealth.update.AndroidUpdatePlatform(app),
            clock = Clock.systemUTC(),
            scope = appScope,
        )
    }

    /** The Ask conversation for this process (memory only). */
    val askSession = dev.avijit.orbithealth.ui.ask.AskSession(chatPersistence)

    /** Agent & sync and Ask talk to the paired server through this. */
    val server: ServerRepository by lazy {
        ServerRepository(
            store = serverStore,
            sync = serverSync,
            pinnedHttp = ::pinnedHttp,
            caHttp = ::caHttp,
            netLog = networkRecorder,
            networkLogDao = database.networkLogDao(),
            deviceName = { Build.MODEL.orEmpty() },
            background = appScope,
            onPaired = { contentRefresher.request() },
        )
    }

    private suspend fun connect(): RingConnection {
        val s = settings.current()
        val kind = transports.kindFor(s)
        transportKind = kind
        return transports.connect(app, kind, s, ringRegistry)
    }

    /** True while the developer switch routes the ring through the Mac bridge (loopback only). */
    suspend fun usesDebugBridge(): Boolean = transports.kindFor(settings.current()) == TransportKind.DEBUG_BRIDGE

    /** [usesDebugBridge] as a flow, for the "Using Mac bridge" indicators on Me and in the sync notification. */
    val bridgeActive: Flow<Boolean> =
        combine(settings.values.map { it.useMacBridge }, bridgeCode) { on, code -> on && code != null }.distinctUntilChanged()

    /** Turns the Mac bridge on (with a fresh code) or off, and drops the current link so the next sync uses the change. */
    suspend fun setUseMacBridge(on: Boolean) {
        bridgeCode.value = if (on) BridgeCode.generate() else null
        settings.setUseMacBridge(on)
        syncEngine.disconnect()
    }

    /** Opens a link to [ring] before it is saved (onboarding), over the transport this build uses. */
    suspend fun connectTo(ring: PairedRing): RingConnection {
        val s = settings.current().withPairedRing(ring)
        return transports.connect(app, transports.kindFor(s), s, ringRegistry)
    }

    /** Starts background bookkeeping; called once from [OrbitApp.onCreate]. */
    fun start() {
        careGate // starts reading protection now, so it's known by the time a plan or walk needs it
        helpList
        appScope.launch {
            if (BuildConfig.DEBUG) {
                // Debug: a bridge left on keeps working after a restart, with a new code (adb logcat -s OrbitBridge).
                if (settings.current().useMacBridge) {
                    bridgeCode.value = BridgeCode.generate()
                    Log.i("OrbitBridge", "Mac bridge on: run ble_bridge.py --code ${bridgeCode.value}")
                }
            } else {
                // Release: the bridge never survives a cold start; it must be switched on (and a code read off) again.
                settings.setUseMacBridge(false)
            }
        }
        // Time spent in the background decides whether the app locks again (main thread: ProcessLifecycleOwner).
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = appLock.onForegrounded()
            override fun onStop(owner: LifecycleOwner) = appLock.onBackgrounded()
        })
        appScope.launch {
            settings.values.collect {
                transportKind = transports.kindFor(it)
                vendorPackages.value = ringRegistry.vendorAppPackagesFor(it.pairedRing?.familyId)
            }
        }
        // Vendor app installed while we hold an EXCLUSIVE link: let go so it can connect.
        appScope.launch { coexistence.changes.collect { installed -> if (installed) syncEngine.disconnect() } }
        // Remember the last successful sync across restarts ("synced 2m" on Today).
        appScope.launch { syncEngine.state.filterIsInstance<SyncState.Synced>().collect { settings.setLastSyncedAt(it.at) } }
        // The Ask conversation belongs to one pairing: drop it when the server changes or is removed, even while no Ask
        // screen is alive.
        // (From the sealed store, which needs no database.)
        // Loaded first, so "no server" is the real answer (it forgets the stored chat), never "not read yet".
        askSession.follow(kotlinx.coroutines.flow.flow { runCatching { serverStore.current() }; emitAll(serverStore.paired.map { it?.deviceId }) }, appScope, authoritative = true)
        // Ring battery: the link's ups and downs are stored (the flat-ring check survives process death); a held alert,
        // the bedtime check and the flat-ring check are re-armed at start; the bedtime check follows its settings; and a
        // forgotten or replaced ring takes its battery history and alarms with it.
        appScope.launch { syncEngine.linked.collect { up -> runCatching { battery.onLinked(up) } } }
        appScope.launch { runCatching { battery.rearm() } }
        appScope.launch {
            settings.values.map { listOf(it.bedtimeTarget, it.batteryAlerts, it.reminders.quietStart, it.reminders.quietEnd, it.coachGoals.wakeTime, it.ringAddress != null) }
                .distinctUntilChanged().collect { runCatching { battery.armBedtime() } }
        }
        appScope.launch { batteryLog.followPairedRing(settings.values.map { it.ringAddress }) }
        // The period reminder follows her log, cycle settings, protection, the date and the quiet hours. Its channel is
        // made now for everyone, so its presence in system settings says nothing. Nothing here is ever logged.
        runCatching { dev.avijit.orbithealth.cycle.CycleReminder.ensureChannel(app) }
        appScope.launch(Dispatchers.IO) { cycleWiring.follow() }
        // Partner updates: expired content is deleted as the app opens, then on time; his reminder follows his link.
        appScope.launch(Dispatchers.IO) { partnerAlerts.follow() }
        // Reminders follow the goals, the bedtime and Me › Reminders; re-armed whenever any of them changes.
        appScope.launch {
            settings.values.map { Triple(it.reminders, it.coachGoalsStored, it.bedtimeTarget) }.distinctUntilChanged().collect { (r, g, bed) ->
                runCatching { reminders.scheduleAll(r, g, bed) }
            }
        }
        // 0.9 modes: catch up the daily mode check, then keep the mode's alarms armed as the mode, meal times or
        // places change.
        appScope.launch(Dispatchers.IO) {
            try {
                runModeCheck()
                combine(modeStore.state, foodPrefs.prefs, placeStore.places) { m, f, p -> Triple(m.mode to m.paused, f.mealTimes, p.firstOrNull()?.usualHour) }
                    .distinctUntilChanged().collect { armModeAlarms() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                // The encrypted database can't open (tests without SQLCipher): the mode alarms wait for the next start.
                Log.w("OrbitCoach", "mode alarms not armed: ${t.javaClass.simpleName}")
            }
        }
        // 0.9 proactive coach: the moment check every 15 minutes (WorkManager), and now.
        runCatching { dev.avijit.orbithealth.coach.moments.MomentWorker.schedule(app) }.onFailure { Log.w("OrbitCoach", "moment check not scheduled: ${it.javaClass.simpleName}") }
        checkMomentsSoon()
        // Health Connect: once any type is switched on, export after weigh-ins, food entries and ring syncs (debounced).
        appScope.launch {
            var watching = false
            healthConnect.prefs.collect { p ->
                if (p.enabled.isEmpty() || watching) return@collect
                watching = true
                database.invalidationTracker.addObserver(object : androidx.room.InvalidationTracker.Observer(
                    arrayOf("body_measurements", "food_entries", "samples", "sleep_sessions"),
                ) {
                    override fun onInvalidated(tables: Set<String>) = healthConnect.exportSoon()
                })
                healthConnect.exportSoon()
            }
        }
        // Other sources (Health Connect read, the phone's step counter): at start, then every 15 minutes while alive.
        appScope.launch {
            while (true) {
                readOtherSources()
                kotlinx.coroutines.delay(15 * 60_000L)
            }
        }
        // A treadmill walk the app was killed during: closed from its last checkpoint (DataStore only; no Bluetooth).
        appScope.launch(Dispatchers.IO) { runCatching { treadmill.recoverOrphans() } }
        // The server's content pack (off the main thread; the starter or cached pack shows meanwhile).
        contentRefresher.request()
        // At most once a day, release builds only, unless the user turned it off (UpdateManager/UpdatePolicy).
        appScope.launch(Dispatchers.IO) { runCatching { updates.autoCheckIfDue() } }
    }
}
