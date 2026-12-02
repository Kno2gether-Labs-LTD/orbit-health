package dev.avijit.orbithealth.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.avijit.orbithealth.coach.CoachGoals
import dev.avijit.orbithealth.coach.ReminderKind
import dev.avijit.orbithealth.coach.ReminderPrefs
import dev.avijit.orbithealth.coach.ReminderSetting
import dev.avijit.orbithealth.ring.DeviceInfo
import dev.avijit.orbithealth.ring.MonitoringConfig
import dev.avijit.orbithealth.ring.RingCapabilities
import dev.avijit.orbithealth.ring.Sex
import dev.avijit.orbithealth.ring.UserProfile
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.orbitPrefs: DataStore<Preferences> by preferencesDataStore(name = "orbit_settings")

data class SettingsSnapshot(
    /** Null until onboarding collects it. */
    val profile: UserProfile? = null,
    /** What the user asked to be called; used only for Today's greeting. Null when they left it blank. */
    val name: String? = null,
    val ringAddress: String? = null,
    /** Family of the paired ring; read as [PairedRing.LEGACY_FAMILY_ID] for installs that stored only an address. */
    val ringFamilyId: String? = null,
    /** Model name the family matched at pairing ("TK5"); null for installs paired before it was stored. */
    val ringModelName: String? = null,
    /** What the paired ring declared at its latest handshake (cached for offline screens); null until the first one. */
    val ringCapabilities: RingCapabilities? = null,
    /** The ring's advertised name from the pairing scan ("TK5 A1B2"); null if it had none. */
    val ringName: String? = null,
    /** From the most recent handshake; null until the first one. */
    val ringFirmware: String? = null,
    val ringBatteryPct: Int? = null,
    /** Automatic heart-rate check interval (min). Default 10 (also before M2); a stored 5 is migrated to 10. */
    val hrIntervalMin: Int = 10,
    /** Automatic SpO₂ checks on/off (every 30 min since M2; was every 60 min). Default on. */
    val spo2Overnight: Boolean = true,
    /** The automatic-check schedule the paired ring last accepted from Orbit; null until it accepted one. */
    val ringMonitoringAccepted: MonitoringConfig? = null,
    /** When the ring last accepted any of [ringMonitoringAccepted] ("Last set from Orbit Health · 2 hr ago"). */
    val ringMonitoringAcceptedAt: Instant? = null,
    /**
     * The automatic-check schedule the user wants (Automatic checks screen), per kind; null on installs that only have
     * [hrIntervalMin] and [spo2Overnight] (see `sync.monitoringPrefs()`).
     */
    val ringMonitoringWanted: MonitoringConfig? = null,
    val stepGoalBase: Int = 8000,
    val sleepGoalMin: Int = 450,
    val bedtimeTarget: LocalTime = LocalTime.of(23, 15),
    /** Developer switch (shake on Me): talk to the ring through the loopback-only Mac BLE bridge. */
    val useMacBridge: Boolean = false,
    /** Onboarding asked for the battery-optimisation exemption once; never ask again. */
    val batteryPromptAsked: Boolean = false,
    /** When the last sync finished successfully; null until the first one. Survives process restarts. */
    val lastSyncedAt: Instant? = null,
    /** When the SmartHealth coexistence banner was last dismissed; it returns 7 days later. */
    val coexistenceBannerDismissedAt: Instant? = null,
    /** Local app lock (biometric or phone PIN); on by default. Gates the UI only, see security/AppLock. */
    val appLockEnabled: Boolean = true,
    /** Seconds in the background before the app locks again. */
    val lockAfterSec: Int = 60,
    /** "Check for updates automatically" (GitHub Releases, at most once a day). On by default. */
    val updateAutoCheck: Boolean = true,
    /** When the update check last ran (automatic or manual); null before the first. */
    val updateLastCheckAt: Instant? = null,
    /** The newest release version that check saw ("0.7.1"); null when it saw none. */
    val updateLastSeenVersion: String? = null,
    /** The paired body-composition scale (separate from the ring; both can be paired). */
    val pairedScale: PairedScale? = null,
    val scaleBatteryPct: Int? = null,
    /** Birthday for the scale's handshake and age-based estimates; null until asked (age alone is then used). */
    val birthDate: LocalDate? = null,
    /** Waist circumference (cm) if the user entered one: waist-to-height ratio and the no-impedance fallback. */
    val waistCm: Double? = null,
    /** Additive body-fat calibration (percentage points), how it was set (e.g. "DXA") and when. */
    val fatOffsetPct: Double = 0.0,
    val fatOffsetMethod: String? = null,
    val fatOffsetDate: LocalDate? = null,
    /** The East Asian body-fat equation (Wu 2015) instead of the default (Jebb 2000). */
    val fatEquationEastAsian: Boolean = false,
    /** The athletic BMR (Cunningham, from fat-free mass) instead of Mifflin-St Jeor. */
    val bmrAthletic: Boolean = false,
    /** The coach's goals as the user chose them; null until "Your goals" was answered (see [coachGoals]). */
    val coachGoalsStored: CoachGoals? = null,
    /** "Your goals" was answered or put off: Today's one-time goals card stays away. */
    val goalsAsked: Boolean = false,
    /** The day the waist was last entered (the weekly check-in); null before the first. */
    val waistUpdatedOn: LocalDate? = null,
    /** Per-reminder switches and times, and quiet hours (Me › Reminders). */
    val reminders: ReminderPrefs = ReminderPrefs(),
    /** The notification permission was asked for once (from "Your goals"); never nag again. */
    val notificationsAsked: Boolean = false,
    /** When [ringBatteryPct] was read (its handshake); null on installs from before it was stored. */
    val ringBatteryAt: Instant? = null,
    /** When [scaleBatteryPct] was reported by the paired scale. */
    val scaleBatteryAt: Instant? = null,
    /** "Device battery" alerts (ring and scale), on by default; Me › Reminders. */
    val batteryAlerts: Boolean = true,
    /** Ring battery % at or below which Orbit says so, once per discharge. */
    val ringLowThreshold: Int = dev.avijit.orbithealth.coach.BatteryAlerts.RING_DEFAULT_THRESHOLD,
    /** The ring's low alert has fired this discharge (re-armed above threshold + 10), or is held for quiet hours. */
    val ringLowNotified: Boolean = false,
    val ringLowHeld: Boolean = false,
    /** When a held ring alert is due (end of quiet hours); null: none, or held before 0.10 (then it is overdue). */
    val ringLowHeldUntil: Instant? = null,
    /** The "may be flat or out of range" alert went out this discharge. */
    val ringFlatNotified: Boolean = false,
    /** When the latest ring low or flat alert went out. */
    val ringLastAlertAt: Instant? = null,
    /** When the latest "charge before bed" check went out. */
    val ringBedtimeSentAt: Instant? = null,
    /** The ring notice showing is the flat one; when the latest flat and low alerts went out; put the low words back. */
    val ringFlatShowing: Boolean = false,
    val ringFlatAt: Instant? = null,
    val ringLowAt: Instant? = null,
    val ringRestoreLow: Boolean = false,
    /** When the link to the ring was lost (null while linked, or never linked); survives process death. */
    val ringUnlinkedSince: Instant? = null,
    /** The scale's low alert has fired for these batteries. */
    val scaleLowNotified: Boolean = false,
    /** Weigh-ins in a row whose connection to the scale failed (the battery hint when the scale reports none). */
    val scaleFailedConnects: Int = 0,
    /** Finished the (ring-free) onboarding. Upgraders from before 0.8.0-beta1 read false but have a ring. */
    val onboarded: Boolean = false,
    /** The 0.8 onboarding was begun on this install (so a ring paired mid-way is not mistaken for an upgrader's). */
    val onboardingStarted: Boolean = false,
    /** Daily check-ins, "epochDay:MOOD" joined by ';', newest last (the UI parses it; at most 120 kept). */
    val checkInLog: String? = null,
    /** Check-in totals kept beyond the log's window: "total,streak,best,lastEpochDay" (the UI parses it). */
    val checkInStats: String? = null,
    /** The release whose "What's new" card was dismissed (or seen at the end of onboarding). */
    val whatsNewSeen: String? = null,
    /** The user said they have (or want) a body scale during onboarding; Today offers Weigh in until one pairs. */
    val scaleWanted: Boolean = false,
    /**
     * The onboarding generation this install finished: 0 before onboarding 2 (every 0.8.0-beta1/2 install, finished or
     * not), [dev.avijit.orbithealth.ui.onboarding.OnboardingGate.VERSION] once the step-by-step setup is done.
     */
    val onboardingVersion: Int = 0,
    /** "Finish later" was tapped: Today opens, with a card to pick setup up again. */
    val onboardingPostponed: Boolean = false,
    /** The main setup step last shown (its route), so a killed process resumes there; null when not in setup. */
    val onboardingStep: String? = null,
    /** Setup 2 began for someone who already had data (the gentle "Orbit Health has grown" intro); null until begun. */
    val onboardingUpgrade: Boolean? = null,
    /** "How active are you?" from Your profile; null until answered. */
    val activityLevel: dev.avijit.orbithealth.coach.ActivityLevel? = null,
    /** 0.9: the one-time "Meet your coach" intro (kit, limits, athlete) was finished, or setup 3 collected them. */
    val coachIntroSeen: Boolean = false,
) {
    /** The goals the coach works with: the user's, or the pre-filled defaults until they choose. */
    val coachGoals: CoachGoals get() = coachGoalsStored ?: CoachGoals.defaults(pairedScale != null, bedtimeTarget, sleepGoalMin)

    /** The paired ring, or null before onboarding. */
    val pairedRing: PairedRing? get() = PairedRing.fromStored(ringAddress, ringFamilyId, ringModelName)

    /** What the ring battery alerts remember. */
    val ringAlertState: dev.avijit.orbithealth.coach.BatteryAlerts.RingState
        get() = dev.avijit.orbithealth.coach.BatteryAlerts.RingState(
            ringLowNotified, ringLowHeld, ringLowHeldUntil, ringFlatNotified, ringLastAlertAt, ringBedtimeSentAt,
            ringFlatShowing, ringFlatAt, ringLowAt, ringRestoreLow,
        )

    /** A copy with [ring] as the paired ring (null = unpaired). */
    fun withPairedRing(ring: PairedRing?) =
        copy(ringAddress = ring?.address, ringFamilyId = ring?.familyId, ringModelName = ring?.modelName)
}

/** App settings in DataStore (not sensitive health data; that lives in the encrypted DB). */
class Settings(context: Context) {
    private val store = context.applicationContext.orbitPrefs

    val values: Flow<SettingsSnapshot> = store.data.map(::snapshotOf)

    suspend fun current(): SettingsSnapshot = values.first()

    /** The paired ring's cached capabilities (latest handshake), for capability-driven screens; null until known. */
    val ringCapabilities: Flow<RingCapabilities?> = values.map { it.ringCapabilities }.distinctUntilChanged()

    /** What the paired ring last accepted from Orbit's automatic-check settings ("last set from Orbit"). */
    val ringMonitoringAccepted: Flow<MonitoringConfig?> = values.map { it.ringMonitoringAccepted }.distinctUntilChanged()

    /** Stores the schedule the ring accepted (from [dev.avijit.orbithealth.sync.SyncEngine]), replacing the old one. */
    suspend fun setRingMonitoringAccepted(c: MonitoringConfig, at: Instant = Instant.now()) = store.edit {
        it[RING_MONITORING] = MonitoringCodec.encode(c)
        it[RING_MONITORING_AT] = at.toEpochMilli()
    }

    /**
     * Records what the ring just accepted on top of what it accepted before: a kind it didn't take this time (refused,
     * or not sent) keeps its last accepted value, because the ring still has that. Nothing accepted changes nothing.
     */
    suspend fun recordRingMonitoringAccepted(c: MonitoringConfig, at: Instant = Instant.now()) = store.edit { recordAccepted(it, c, at) }

    /**
     * Saves the schedule the user wants. The heart-rate interval and SpO₂ switch are mirrored to their pre-M4 keys, so
     * those stay meaningful.
     */
    suspend fun setRingMonitoringWanted(c: MonitoringConfig) = store.edit {
        it[RING_MONITORING_WANTED] = MonitoringCodec.encode(c)
        c[dev.avijit.orbithealth.ring.MonitorKind.HEART_RATE]?.let { hr -> it[HR_INTERVAL] = hr.intervalMin }
        c[dev.avijit.orbithealth.ring.MonitorKind.SPO2]?.let { spo2 -> it[SPO2_OVERNIGHT] = spo2.enabled }
    }

    /** Caches [caps] from a handshake with the paired ring. */
    suspend fun setRingCapabilities(caps: RingCapabilities) = store.edit { it[RING_CAPS] = CapabilitiesCodec.encode(caps) }

    suspend fun setProfile(p: UserProfile) = store.edit {
        it[HEIGHT] = p.heightCm; it[WEIGHT] = p.weightKg; it[SEX] = p.sex.name; it[AGE] = p.age
    }
    /** Trimmed; blank clears it (the greeting then has no name). */
    suspend fun setName(name: String?) = store.edit {
        val n = name?.trim()
        if (n.isNullOrEmpty()) it.remove(NAME) else it[NAME] = n
    }
    /**
     * Pairs [ring] (family, address and model together) and drops the old ring's cached capabilities and accepted
     * schedule; null forgets the ring.
     */
    suspend fun setPairedRing(ring: PairedRing?) = store.edit { pairRing(it, ring) }
    suspend fun setRingName(name: String?) = store.edit { if (name.isNullOrBlank()) it.remove(RING_NAME) else it[RING_NAME] = name }
    /** Firmware and battery from a handshake, shown on Me. */
    suspend fun setDeviceInfo(info: DeviceInfo, at: Instant = Instant.now()) = store.edit {
        it[RING_FIRMWARE] = info.firmware
        it[RING_BATTERY] = info.batteryPct
        it[RING_BATTERY_AT] = at.toEpochMilli()
    }
    /** The firmware from a handshake (its battery goes through [setRingBattery], like every other reading). */
    suspend fun setRingFirmware(firmware: String) = store.edit { it[RING_FIRMWARE] = firmware }
    /** The ring's battery % read at [at]. */
    suspend fun setRingBattery(pct: Int, at: Instant) = store.edit { it[RING_BATTERY] = pct; it[RING_BATTERY_AT] = at.toEpochMilli() }
    /** When the link to the ring was lost; null once it is linked again. */
    suspend fun setRingUnlinkedSince(at: Instant?) = store.edit { if (at == null) it.remove(RING_UNLINKED_SINCE) else it[RING_UNLINKED_SINCE] = at.toEpochMilli() }
    /** Sets [at] only if no time is stored yet (the first moment it was seen unlinked). Returns the stored time. */
    suspend fun markRingUnlinked(at: Instant): Instant {
        var since = at
        store.edit { p -> p[RING_UNLINKED_SINCE]?.let { since = Instant.ofEpochMilli(it) } ?: run { p[RING_UNLINKED_SINCE] = at.toEpochMilli() } }
        return since
    }
    suspend fun setStepGoalBase(v: Int) = store.edit { it[STEP_GOAL] = v }
    suspend fun setSleepGoalMin(v: Int) = store.edit { it[SLEEP_GOAL] = v }
    suspend fun setBedtimeTarget(v: LocalTime) = store.edit { it[BEDTIME] = v.toString() }
    suspend fun setUseMacBridge(v: Boolean) = store.edit { it[USE_MAC_BRIDGE] = v }
    suspend fun setBatteryPromptAsked() = store.edit { it[BATTERY_PROMPT_ASKED] = true }
    suspend fun setLastSyncedAt(at: Instant) = store.edit { it[LAST_SYNCED_AT] = at.toEpochMilli() }
    suspend fun setCoexistenceBannerDismissedAt(at: Instant) = store.edit { it[BANNER_DISMISSED_AT] = at.toEpochMilli() }
    suspend fun setAppLockEnabled(v: Boolean) = store.edit { it[APP_LOCK_ENABLED] = v }
    suspend fun setLockAfterSec(v: Int) = store.edit { it[LOCK_AFTER_SEC] = v }
    suspend fun setUpdateAutoCheck(v: Boolean) = store.edit { it[UPDATE_AUTO_CHECK] = v }
    /** Records an update check at [at] that saw [seenVersion] as the latest release (null: none). */
    suspend fun recordUpdateCheck(at: Instant, seenVersion: String?) = store.edit {
        it[UPDATE_LAST_CHECK] = at.toEpochMilli()
        if (seenVersion == null) it.remove(UPDATE_SEEN_VERSION) else it[UPDATE_SEEN_VERSION] = seenVersion
    }

    /** Pairs [scale] (null forgets it); the ring is untouched. */
    suspend fun setPairedScale(scale: PairedScale?) = store.edit {
        if (scale == null) {
            it.remove(SCALE_ADDRESS); it.remove(SCALE_FAMILY); it.remove(SCALE_MODEL); it.remove(SCALE_BATTERY)
            it.remove(SCALE_BATTERY_AT); it.remove(SCALE_LOW_NOTIFIED); it.remove(SCALE_FAILS)
        }
        else {
            it[SCALE_ADDRESS] = scale.address; it[SCALE_FAMILY] = scale.familyId
            if (scale.modelName == null) it.remove(SCALE_MODEL) else it[SCALE_MODEL] = scale.modelName
        }
    }
    suspend fun setScaleBattery(pct: Int, at: Instant = Instant.now()) = store.edit { it[SCALE_BATTERY] = pct; it[SCALE_BATTERY_AT] = at.toEpochMilli() }
    suspend fun setBatteryAlerts(on: Boolean) = store.edit { it[BATTERY_ALERTS] = on }
    suspend fun setRingLowThreshold(pct: Int) = store.edit { it[RING_LOW_THRESHOLD] = pct.coerceIn(5, 60) }
    /** Everything the ring alerts remember. */
    suspend fun setRingAlertState(st: dev.avijit.orbithealth.coach.BatteryAlerts.RingState) = store.edit {
        it[RING_LOW_NOTIFIED] = st.notified
        it[RING_LOW_HELD] = st.held
        it[RING_FLAT_NOTIFIED] = st.flatNotified
        putInstant(it, RING_LOW_HELD_UNTIL, st.heldUntil)
        putInstant(it, RING_LAST_ALERT_AT, st.lastAlertAt)
        putInstant(it, RING_BEDTIME_SENT_AT, st.bedtimeSentAt)
        it[RING_FLAT_SHOWING] = st.flatShowing
        it[RING_RESTORE_LOW] = st.replaceFlat
        putInstant(it, RING_FLAT_AT, st.flatAt)
        putInstant(it, RING_LOW_AT, st.lowAt)
    }
    suspend fun setScaleLowNotified(v: Boolean) = store.edit { it[SCALE_LOW_NOTIFIED] = v }
    /** A weigh-in connection failed ([ok] false) or worked (resets the count). */
    suspend fun recordScaleConnect(ok: Boolean) = store.edit { it[SCALE_FAILS] = if (ok) 0 else (it[SCALE_FAILS] ?: 0) + 1 }
    /** Stores the birthday and keeps the profile's age in step with it. */
    suspend fun setBirthDate(date: LocalDate, today: LocalDate = LocalDate.now()) = store.edit {
        it[BIRTH_DATE] = date.toString()
        it[AGE] = java.time.Period.between(date, today).years
    }
    /** Stores the waist; a new value also marks [on] as the latest waist check-in. */
    suspend fun setWaistCm(cm: Double?, on: LocalDate = LocalDate.now()) = store.edit {
        if (cm == null) it.remove(WAIST) else { it[WAIST] = cm.toFloat(); it[WAIST_ON] = on.toString() }
    }
    /** Saves the goals (and so answers "Your goals"). */
    suspend fun setCoachGoals(g: CoachGoals) = store.edit {
        it[GOAL_KINDS] = CoachGoals.encodeKinds(g.kinds)
        val target = g.targetWeightKg
        if (target == null) it.remove(GOAL_TARGET_KG) else it[GOAL_TARGET_KG] = target.toFloat()
        it[WAKE_TIME] = g.wakeTime.toString()
        it[GOALS_ASKED] = true
    }
    /** "Not now" on Today's goals card. */
    suspend fun setGoalsAsked() = store.edit { it[GOALS_ASKED] = true }
    suspend fun setReminder(kind: ReminderKind, setting: ReminderSetting) = store.edit {
        val now = ReminderPrefs.decode(it[REMINDERS])
        it[REMINDERS] = ReminderPrefs.encode(now + (kind to setting))
    }
    /** Fixed quiet hours; nulls go back to following the bedtime and wake time. */
    suspend fun setQuietHours(start: LocalTime?, end: LocalTime?) = store.edit {
        if (start == null || end == null) { it.remove(QUIET_START); it.remove(QUIET_END) }
        else { it[QUIET_START] = start.toString(); it[QUIET_END] = end.toString() }
    }
    suspend fun setNotificationsAsked() = store.edit { it[NOTIFICATIONS_ASKED] = true }
    /** The additive body-fat calibration; 0 clears it. */
    suspend fun setFatCalibration(offsetPct: Double, method: String?, date: LocalDate?) = store.edit {
        if (offsetPct == 0.0) { it.remove(FAT_OFFSET); it.remove(FAT_OFFSET_METHOD); it.remove(FAT_OFFSET_DATE) }
        else {
            it[FAT_OFFSET] = offsetPct.toFloat()
            if (method == null) it.remove(FAT_OFFSET_METHOD) else it[FAT_OFFSET_METHOD] = method
            if (date == null) it.remove(FAT_OFFSET_DATE) else it[FAT_OFFSET_DATE] = date.toString()
        }
    }
    suspend fun setFatEquationEastAsian(v: Boolean) = store.edit { it[FAT_EAST_ASIAN] = v }
    suspend fun setBmrAthletic(v: Boolean) = store.edit { it[BMR_ATHLETIC] = v }
    /** The latest weighed weight, rounded, into the profile the ring's handshake uses (only once a profile exists). */
    suspend fun setProfileWeight(kg: Double) = store.edit { if (it[HEIGHT] != null) it[WEIGHT] = Math.round(kg).toInt() }

    suspend fun setOnboarded() = store.edit { it[ONBOARDED] = true }
    suspend fun setOnboardingStarted() = store.edit { it[ONBOARDING_STARTED] = true }
    suspend fun setCheckInLog(log: String) = store.edit { it[CHECK_IN_LOG] = log }
    /** The day's answer and the running totals, written together. */
    suspend fun setCheckIn(log: String, stats: String) = store.edit { it[CHECK_IN_LOG] = log; it[CHECK_IN_STATS] = stats }
    suspend fun setWhatsNewSeen(version: String) = store.edit { it[WHATS_NEW_SEEN] = version }
    suspend fun setScaleWanted(v: Boolean) = store.edit { it[SCALE_WANTED] = v }
    suspend fun setCoachIntroSeen() = store.edit { it[COACH_INTRO_SEEN] = true }
    suspend fun setActivityLevel(v: dev.avijit.orbithealth.coach.ActivityLevel) = store.edit { it[ACTIVITY_LEVEL] = v.name }
    /** Remembers the setup step on screen (its route). Touches nothing but the onboarding keys. */
    suspend fun setOnboardingStep(route: String) = store.edit { recordOnboardingStep(it, route) }
    /** The intro flavour, decided once when setup 2 begins. */
    suspend fun setOnboardingUpgrade(v: Boolean) = store.edit { if (it[ONBOARDING_UPGRADE] == null) it[ONBOARDING_UPGRADE] = v }
    /** "Finish later": Today opens next time, with a card to resume at the remembered step. */
    suspend fun postponeOnboarding() = store.edit { postponeOnboarding(it) }
    /** Setup [version] is done: never shown again (until a Reset). Only onboarding keys change. */
    suspend fun completeOnboarding(version: Int) = store.edit { completeOnboarding(it, version) }

    /** Forgets every setting (ring, profile, goals). */
    suspend fun clearAll() = store.edit { it.clear() }

    /** The latest Orbit Server push outcome as JSON (no health values or tokens), or null. */
    suspend fun serverSyncResult(): String? = store.data.first()[SERVER_SYNC_RESULT]

    suspend fun setServerSyncResult(json: String?) = store.edit { if (json == null) it.remove(SERVER_SYNC_RESULT) else it[SERVER_SYNC_RESULT] = json }

    companion object {
        /** Sent in the handshake until onboarding has collected the real profile. */
        val DEFAULT_PROFILE = UserProfile(170, 70, Sex.UNSPECIFIED, 35)

        private fun putInstant(p: MutablePreferences, key: Preferences.Key<Long>, at: Instant?) {
            if (at == null) p.remove(key) else p[key] = at.toEpochMilli()
        }

        /** The edit behind [setPairedRing]. Forgetting or replacing the ring also forgets its battery and its alerts. */
        internal fun pairRing(p: MutablePreferences, ring: PairedRing?) {
            if (ring == null || ring.address != p[RING_ADDRESS]) {
                for (k in listOf(RING_BATTERY, RING_BATTERY_AT, RING_LOW_HELD_UNTIL, RING_LAST_ALERT_AT, RING_BEDTIME_SENT_AT, RING_UNLINKED_SINCE, RING_FLAT_AT, RING_LOW_AT)) p.remove(k)
                for (k in listOf(RING_LOW_NOTIFIED, RING_LOW_HELD, RING_FLAT_NOTIFIED, RING_FLAT_SHOWING, RING_RESTORE_LOW)) p.remove(k)
            }
            p.remove(RING_CAPS)
            p.remove(RING_MONITORING)
            p.remove(RING_MONITORING_AT)
            if (ring == null) {
                p.remove(RING_ADDRESS); p.remove(RING_FAMILY); p.remove(RING_MODEL)
            } else {
                p[RING_ADDRESS] = ring.address
                p[RING_FAMILY] = ring.familyId
                if (ring.modelName == null) p.remove(RING_MODEL) else p[RING_MODEL] = ring.modelName
            }
        }

        /** The edit behind [setOnboardingStep]. */
        internal fun recordOnboardingStep(p: MutablePreferences, route: String) { p[ONBOARDING_STEP] = route }

        /** The edit behind [postponeOnboarding]. */
        internal fun postponeOnboarding(p: MutablePreferences) { p[ONBOARDING_POSTPONED] = true }

        /** The edit behind [completeOnboarding]: the version, onboarded, and the postponed flag and step cleared. */
        internal fun completeOnboarding(p: MutablePreferences, version: Int) {
            p[ONBOARDING_VERSION] = version
            p[ONBOARDED] = true
            p.remove(ONBOARDING_POSTPONED)
            p.remove(ONBOARDING_STEP)
        }

        /** The edit behind [recordRingMonitoringAccepted]. */
        internal fun recordAccepted(p: MutablePreferences, c: MonitoringConfig, at: Instant) {
            if (c.settings.isEmpty()) return
            val before = MonitoringCodec.decode(p[RING_MONITORING])?.settings.orEmpty()
            p[RING_MONITORING] = MonitoringCodec.encode(MonitoringConfig(before + c.settings))
            p[RING_MONITORING_AT] = at.toEpochMilli()
        }

        /** Maps stored preferences to a snapshot. Rings paired before family ids were stored read as YCBT. */
        internal fun snapshotOf(p: Preferences): SettingsSnapshot {
            val d = SettingsSnapshot()
            val address = p[RING_ADDRESS]
            return SettingsSnapshot(
                profile = profileOf(p),
                name = p[NAME]?.takeIf { it.isNotBlank() },
                ringAddress = address,
                ringFamilyId = p[RING_FAMILY] ?: address?.let { PairedRing.LEGACY_FAMILY_ID },
                ringModelName = p[RING_MODEL],
                ringCapabilities = CapabilitiesCodec.decode(p[RING_CAPS]),
                ringName = p[RING_NAME],
                ringFirmware = p[RING_FIRMWARE],
                ringBatteryPct = p[RING_BATTERY],
                hrIntervalMin = p[HR_INTERVAL] ?: d.hrIntervalMin,
                spo2Overnight = p[SPO2_OVERNIGHT] ?: d.spo2Overnight,
                ringMonitoringAccepted = MonitoringCodec.decode(p[RING_MONITORING]),
                ringMonitoringAcceptedAt = p[RING_MONITORING_AT]?.let(Instant::ofEpochMilli),
                ringMonitoringWanted = MonitoringCodec.decode(p[RING_MONITORING_WANTED]),
                stepGoalBase = p[STEP_GOAL] ?: d.stepGoalBase,
                sleepGoalMin = p[SLEEP_GOAL] ?: d.sleepGoalMin,
                bedtimeTarget = p[BEDTIME]?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: d.bedtimeTarget,
                useMacBridge = p[USE_MAC_BRIDGE] ?: d.useMacBridge,
                batteryPromptAsked = p[BATTERY_PROMPT_ASKED] ?: d.batteryPromptAsked,
                lastSyncedAt = p[LAST_SYNCED_AT]?.let(Instant::ofEpochMilli),
                coexistenceBannerDismissedAt = p[BANNER_DISMISSED_AT]?.let(Instant::ofEpochMilli),
                appLockEnabled = p[APP_LOCK_ENABLED] ?: d.appLockEnabled,
                lockAfterSec = p[LOCK_AFTER_SEC] ?: d.lockAfterSec,
                updateAutoCheck = p[UPDATE_AUTO_CHECK] ?: d.updateAutoCheck,
                updateLastCheckAt = p[UPDATE_LAST_CHECK]?.let(Instant::ofEpochMilli),
                updateLastSeenVersion = p[UPDATE_SEEN_VERSION],
                pairedScale = p[SCALE_ADDRESS]?.let { a -> p[SCALE_FAMILY]?.let { f -> PairedScale(f, a, p[SCALE_MODEL]) } },
                scaleBatteryPct = p[SCALE_BATTERY],
                birthDate = p[BIRTH_DATE]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                waistCm = p[WAIST]?.toDouble(),
                fatOffsetPct = p[FAT_OFFSET]?.toDouble() ?: 0.0,
                fatOffsetMethod = p[FAT_OFFSET_METHOD],
                fatOffsetDate = p[FAT_OFFSET_DATE]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                fatEquationEastAsian = p[FAT_EAST_ASIAN] ?: false,
                bmrAthletic = p[BMR_ATHLETIC] ?: false,
                coachGoalsStored = CoachGoals.decodeKinds(p[GOAL_KINDS])?.let { kinds ->
                    CoachGoals(
                        kinds, p[GOAL_TARGET_KG]?.toDouble(),
                        p[WAKE_TIME]?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: CoachGoals.DEFAULT_WAKE,
                    )
                },
                goalsAsked = p[GOALS_ASKED] ?: false,
                waistUpdatedOn = p[WAIST_ON]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                reminders = ReminderPrefs(
                    ReminderPrefs.decode(p[REMINDERS]),
                    p[QUIET_START]?.let { runCatching { LocalTime.parse(it) }.getOrNull() },
                    p[QUIET_END]?.let { runCatching { LocalTime.parse(it) }.getOrNull() },
                ),
                notificationsAsked = p[NOTIFICATIONS_ASKED] ?: false,
                ringBatteryAt = p[RING_BATTERY_AT]?.let(Instant::ofEpochMilli),
                scaleBatteryAt = p[SCALE_BATTERY_AT]?.let(Instant::ofEpochMilli),
                batteryAlerts = p[BATTERY_ALERTS] ?: true,
                ringLowThreshold = p[RING_LOW_THRESHOLD] ?: d.ringLowThreshold,
                ringLowNotified = p[RING_LOW_NOTIFIED] ?: false,
                ringLowHeld = p[RING_LOW_HELD] ?: false,
                ringLowHeldUntil = p[RING_LOW_HELD_UNTIL]?.let(Instant::ofEpochMilli),
                ringFlatNotified = p[RING_FLAT_NOTIFIED] ?: false,
                ringLastAlertAt = p[RING_LAST_ALERT_AT]?.let(Instant::ofEpochMilli),
                ringBedtimeSentAt = p[RING_BEDTIME_SENT_AT]?.let(Instant::ofEpochMilli),
                ringFlatShowing = p[RING_FLAT_SHOWING] ?: false,
                ringFlatAt = p[RING_FLAT_AT]?.let(Instant::ofEpochMilli),
                ringLowAt = p[RING_LOW_AT]?.let(Instant::ofEpochMilli),
                ringRestoreLow = p[RING_RESTORE_LOW] ?: false,
                ringUnlinkedSince = p[RING_UNLINKED_SINCE]?.let(Instant::ofEpochMilli),
                scaleLowNotified = p[SCALE_LOW_NOTIFIED] ?: false,
                scaleFailedConnects = p[SCALE_FAILS] ?: 0,
                onboarded = p[ONBOARDED] ?: false,
                onboardingStarted = p[ONBOARDING_STARTED] ?: false,
                checkInLog = p[CHECK_IN_LOG],
                checkInStats = p[CHECK_IN_STATS],
                whatsNewSeen = p[WHATS_NEW_SEEN],
                scaleWanted = p[SCALE_WANTED] ?: false,
                onboardingVersion = p[ONBOARDING_VERSION] ?: 0,
                onboardingPostponed = p[ONBOARDING_POSTPONED] ?: false,
                onboardingStep = p[ONBOARDING_STEP],
                onboardingUpgrade = p[ONBOARDING_UPGRADE],
                activityLevel = dev.avijit.orbithealth.coach.ActivityLevel.fromName(p[ACTIVITY_LEVEL]),
                coachIntroSeen = p[COACH_INTRO_SEEN] ?: false,
            )
        }

        private fun profileOf(p: Preferences): UserProfile? {
            val h = p[HEIGHT] ?: return null
            val w = p[WEIGHT] ?: return null
            val a = p[AGE] ?: return null
            val sex = p[SEX]?.let { runCatching { Sex.valueOf(it) }.getOrNull() } ?: Sex.UNSPECIFIED
            return UserProfile(h, w, sex, a)
        }

        private val NAME = stringPreferencesKey("profile_name")
        private val SERVER_SYNC_RESULT = stringPreferencesKey("server_sync_result")
        private val HEIGHT = intPreferencesKey("profile_height_cm")
        private val WEIGHT = intPreferencesKey("profile_weight_kg")
        private val SEX = stringPreferencesKey("profile_sex")
        private val AGE = intPreferencesKey("profile_age")
        private val RING_ADDRESS = stringPreferencesKey("ring_address")
        private val RING_FAMILY = stringPreferencesKey("ring_family_id")
        private val RING_MODEL = stringPreferencesKey("ring_model_name")
        private val RING_CAPS = stringPreferencesKey("ring_capabilities_json")
        private val RING_MONITORING = stringPreferencesKey("ring_monitoring_accepted_json")
        private val RING_MONITORING_AT = longPreferencesKey("ring_monitoring_accepted_at_ms")
        private val RING_MONITORING_WANTED = stringPreferencesKey("ring_monitoring_wanted_json")
        private val RING_NAME = stringPreferencesKey("ring_name")
        private val RING_FIRMWARE = stringPreferencesKey("ring_firmware")
        private val RING_BATTERY = intPreferencesKey("ring_battery_pct")
        private val HR_INTERVAL = intPreferencesKey("hr_interval_min")
        private val SPO2_OVERNIGHT = booleanPreferencesKey("spo2_overnight")
        private val STEP_GOAL = intPreferencesKey("step_goal_base")
        private val SLEEP_GOAL = intPreferencesKey("sleep_goal_min")
        private val BEDTIME = stringPreferencesKey("bedtime_target")
        private val USE_MAC_BRIDGE = booleanPreferencesKey("use_mac_bridge")
        private val BATTERY_PROMPT_ASKED = booleanPreferencesKey("battery_prompt_asked")
        private val LAST_SYNCED_AT = longPreferencesKey("last_synced_at_ms")
        private val BANNER_DISMISSED_AT = longPreferencesKey("coexistence_banner_dismissed_at_ms")
        private val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        private val LOCK_AFTER_SEC = intPreferencesKey("lock_after_sec")
        private val UPDATE_AUTO_CHECK = booleanPreferencesKey("update_auto_check")
        private val UPDATE_LAST_CHECK = longPreferencesKey("update_last_check_ms")
        private val UPDATE_SEEN_VERSION = stringPreferencesKey("update_last_seen_version")
        private val SCALE_ADDRESS = stringPreferencesKey("scale_address")
        private val SCALE_FAMILY = stringPreferencesKey("scale_family_id")
        private val SCALE_MODEL = stringPreferencesKey("scale_model_name")
        private val SCALE_BATTERY = intPreferencesKey("scale_battery_pct")
        private val BIRTH_DATE = stringPreferencesKey("profile_birth_date")
        private val WAIST = floatPreferencesKey("profile_waist_cm")
        private val FAT_OFFSET = floatPreferencesKey("body_fat_offset_pct")
        private val FAT_OFFSET_METHOD = stringPreferencesKey("body_fat_offset_method")
        private val FAT_OFFSET_DATE = stringPreferencesKey("body_fat_offset_date")
        private val FAT_EAST_ASIAN = booleanPreferencesKey("body_fat_east_asian")
        private val BMR_ATHLETIC = booleanPreferencesKey("bmr_athletic")
        private val WAIST_ON = stringPreferencesKey("profile_waist_on")
        private val GOAL_KINDS = stringPreferencesKey("coach_goal_kinds")
        private val GOAL_TARGET_KG = floatPreferencesKey("coach_goal_target_kg")
        private val WAKE_TIME = stringPreferencesKey("coach_wake_time")
        private val GOALS_ASKED = booleanPreferencesKey("coach_goals_asked")
        private val REMINDERS = stringPreferencesKey("coach_reminders")
        private val QUIET_START = stringPreferencesKey("coach_quiet_start")
        private val QUIET_END = stringPreferencesKey("coach_quiet_end")
        private val NOTIFICATIONS_ASKED = booleanPreferencesKey("coach_notifications_asked")
        private val RING_BATTERY_AT = longPreferencesKey("ring_battery_at_ms")
        private val SCALE_BATTERY_AT = longPreferencesKey("scale_battery_at_ms")
        private val BATTERY_ALERTS = booleanPreferencesKey("battery_alerts")
        private val RING_LOW_THRESHOLD = intPreferencesKey("ring_low_threshold")
        private val RING_LOW_NOTIFIED = booleanPreferencesKey("ring_low_notified")
        private val RING_LOW_HELD = booleanPreferencesKey("ring_low_held")
        private val RING_LOW_HELD_UNTIL = longPreferencesKey("ring_low_held_until_ms")
        private val RING_FLAT_NOTIFIED = booleanPreferencesKey("ring_flat_notified")
        private val RING_LAST_ALERT_AT = longPreferencesKey("ring_last_alert_at_ms")
        private val RING_BEDTIME_SENT_AT = longPreferencesKey("ring_bedtime_sent_at_ms")
        private val RING_FLAT_SHOWING = booleanPreferencesKey("ring_flat_showing")
        private val RING_FLAT_AT = longPreferencesKey("ring_flat_at_ms")
        private val RING_LOW_AT = longPreferencesKey("ring_low_at_ms")
        /** RingState.replaceFlat (R115). Stored under its fix round 2 name. */
        private val RING_RESTORE_LOW = booleanPreferencesKey("ring_restore_low")
        private val RING_UNLINKED_SINCE = longPreferencesKey("ring_unlinked_since_ms")
        private val SCALE_LOW_NOTIFIED = booleanPreferencesKey("scale_low_notified")
        private val SCALE_FAILS = intPreferencesKey("scale_failed_connects")
        private val ONBOARDED = booleanPreferencesKey("experience_onboarded")
        private val ONBOARDING_STARTED = booleanPreferencesKey("experience_onboarding_started")
        private val CHECK_IN_LOG = stringPreferencesKey("experience_check_in_log")
        private val CHECK_IN_STATS = stringPreferencesKey("experience_check_in_stats")
        private val WHATS_NEW_SEEN = stringPreferencesKey("experience_whats_new_seen")
        private val SCALE_WANTED = booleanPreferencesKey("experience_scale_wanted")
        private val ONBOARDING_VERSION = intPreferencesKey("experience_onboarding_version")
        private val ONBOARDING_POSTPONED = booleanPreferencesKey("experience_onboarding_postponed")
        private val ONBOARDING_STEP = stringPreferencesKey("experience_onboarding_step")
        private val ONBOARDING_UPGRADE = booleanPreferencesKey("experience_onboarding_upgrade")
        private val ACTIVITY_LEVEL = stringPreferencesKey("profile_activity_level")
        private val COACH_INTRO_SEEN = booleanPreferencesKey("coach_intro_seen")
    }
}
