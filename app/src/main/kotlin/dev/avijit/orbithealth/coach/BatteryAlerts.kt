package dev.avijit.orbithealth.coach

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Low-battery alerts for the ring and the scale ("Device battery" channel). Pure decisions, so the once-per-discharge,
 * freshness, quiet-hours, bedtime-check and flat-ring rules are unit-tested; [BatteryNotifier] does the Android side.
 * A ring level is only ever called current ("is at X%") when [RingBatteryStatus.isCurrent].
 */
object BatteryAlerts {
    const val RING_DEFAULT_THRESHOLD = 25
    /** The ring alert re-arms only once the battery is back above threshold + this. */
    const val REARM_MARGIN = 10
    /** A reading older than this says nothing about the ring now. */
    val FRESH: Duration = Duration.ofHours(6)
    /** "Close to bedtime" for the smart message. */
    val NEAR_BEDTIME: Duration = Duration.ofHours(3)
    const val SCALE_LOW_PCT = 20
    /** New batteries: the scale alert re-arms above this. */
    const val SCALE_REARM_PCT = 30
    /** Failed weigh-in connections in a row before the "check the batteries" hint. */
    const val SCALE_FAILS_HINT = 3

    /** A reading this old or older is too old for the bedtime check or the flat-ring alert. */
    val RECENT: Duration = Duration.ofHours(24)
    /** Unlinked this long after a low reading, with reconnects failing: the ring may be flat or out of range. */
    val UNLINKED_FOR: Duration = Duration.ofMinutes(30)
    /** The bedtime check runs this long before bedtime. */
    val BEDTIME_CHECK_BEFORE: Duration = Duration.ofMinutes(90)
    /** The bedtime check keeps at least this long before quiet hours start (it moves earlier if it would be closer). */
    val BEFORE_QUIET: Duration = Duration.ofMinutes(15)
    /**
     * A bedtime check that runs late (an inexact alarm, a restart, a lost alarm caught up at a sync attempt) is still
     * sent up to this long after its time: silently if quiet hours have begun (R103). Later than that it is skipped.
     */
    val BEDTIME_LATE: Duration = Duration.ofMinutes(60)
    /**
     * The bedtime check warns at or below the higher of the user's threshold and this. 40% is a cautious default, NOT a
     * measured value: we haven't measured how much charge the ring uses overnight. It only aims to leave a margin for a
     * whole night of sleep tracking, and should be revised once real overnight drain is known.
     */
    const val BEDTIME_PCT = 40
    /** Rule 4's level, like the bedtime check's (R104): the higher of the user's threshold and [BEDTIME_PCT]. */
    fun flatPct(threshold: Int): Int = maxOf(threshold, BEDTIME_PCT)

    /** No bedtime check within this long after a low or flat alert (it would repeat it). */
    val AFTER_LOW_ALERT: Duration = Duration.ofHours(3)
    /** No flat-ring alert within this long after the last one, even once the ring has been back in between (R113). */
    val FLAT_AGAIN_AFTER: Duration = Duration.ofHours(3)
    /** No flat-ring alert within this long after a bedtime notice (for the same reading: see [checkFlat]). */
    val FLAT_AFTER_BEDTIME: Duration = Duration.ofMinutes(30)
    /** At most one bedtime check a night: none within this long of the last one. */
    val BEDTIME_ONCE: Duration = Duration.ofHours(20)
    /** How long "tonight" lasts after the bedtime check when no quiet hours are set ([tonightsCheck]). */
    val NIGHT_WITHOUT_QUIET: Duration = Duration.ofHours(12)

    /**
     * What the ring alerts remember (stored, so it survives process death). [notified]: the low alert went out this
     * discharge (either wording, or a flat-ring alert at or below the threshold), re-armed above threshold +
     * [REARM_MARGIN]; [flatNotified]: the flat-ring alert went out and the ring hasn't been back since (re-armed when it
     * is, but never repeated within [FLAT_AGAIN_AFTER] of [flatAt]). [held]: an alert waits for quiet hours to end, due
     * at [heldUntil] (outside quiet hours it is always deliverable, whatever that says). [lastAlertAt]: the latest low or
     * flat alert that still counts for the bedtime check (a flat notice withdrawn on reconnect doesn't); [lowAt]: the
     * latest low alert; [bedtimeSentAt]: the latest bedtime check. [flatShowing]: the ring notice is the flat one.
     * [replaceFlat]: the ring is back after a flat notice, so the next current reading replaces it with the honest status
     * ([honestStatus], R115).
     */
    data class RingState(
        val notified: Boolean = false,
        val held: Boolean = false,
        val heldUntil: Instant? = null,
        val flatNotified: Boolean = false,
        val lastAlertAt: Instant? = null,
        val bedtimeSentAt: Instant? = null,
        val flatShowing: Boolean = false,
        val flatAt: Instant? = null,
        val lowAt: Instant? = null,
        val replaceFlat: Boolean = false,
    )

    /**
     * What the app knows about the ring now. [linked]: SyncEngine holds a handshaken link (never inferred from a paired
     * address). [unlinkedSince]: when the link was last lost (stored). [exclusive]: the app alone tries to reach the ring
     * (EXCLUSIVE, and the vendor app isn't holding it), so failing reconnects mean something. [bluetoothOn]: the
     * adapter is on and the app may use it. [enabled]: battery alerts are on and notifications are allowed.
     * [connectFailing]: SyncEngine's latest attempt couldn't reach the ring at all (false before any attempt).
     */
    data class RingSituation(
        val paired: Boolean,
        val pct: Int?,
        val at: Instant?,
        val linked: Boolean,
        val unlinkedSince: Instant?,
        val exclusive: Boolean,
        val bluetoothOn: Boolean,
        val threshold: Int,
        val enabled: Boolean,
        val quiet: Pair<LocalTime, LocalTime>,
        val bedtime: LocalTime,
        val connectFailing: Boolean,
    )

    /** The words of a ring notification. Never "is at X%" unless the reading is current. */
    sealed interface RingMessage {
        val title: String
        val body: String

        /** A current reading at or below the threshold. */
        data class Low(val pct: Int, val nearBedtime: Boolean) : RingMessage {
            override val title get() = ringTitle()
            override val body get() = ringMessage(pct, nearBedtime)
        }

        /** Low when last seen, but not current and not (yet) a flat-ring case: when it was seen, never "is at". */
        data class LastSeen(val pct: Int, val age: String?) : RingMessage {
            override val title get() = ringTitle()
            override val body get() = "Your ring was at $pct% when last seen${age?.let { ", $it" } ?: ""} · charge it so tonight's sleep is recorded."
        }

        /** Rule 4: unlinked for [UNLINKED_FOR] after a low reading. */
        data class Flat(val pct: Int, val age: String?) : RingMessage {
            override val title get() = FLAT_TITLE
            override val body get() = flatMessage(pct, age)
        }

        /** The bedtime check. [age] is null when the reading is current. */
        data class Bedtime(val pct: Int, val age: String?, val current: Boolean) : RingMessage {
            override val title get() = BEDTIME_TITLE
            override val body get() =
                if (current) "Your ring is at $pct% · charge it before bed so tonight's sleep is recorded."
                else "Your ring was at $pct% when last seen${age?.let { ", $it" } ?: ""} · charge it before bed so tonight's sleep is recorded."
        }
    }

    sealed interface RingAction {
        data object None : RingAction
        /**
         * Post [message]. [silent]: no sound or vibration. Inside quiet hours (a late bedtime check, or the honest status
         * after a reconnect), and when the honest status repeats words the owner already had ([honestStatus]).
         */
        data class Notify(val message: RingMessage, val silent: Boolean = false) : RingAction
        /** Withdraw the ring notice: the ring was recharged. */
        data object Clear : RingAction
        /** Held for quiet hours: re-checked at [until]. */
        data class Hold(val until: ZonedDateTime) : RingAction
    }

    const val FLAT_TITLE = "Ring may be flat"
    const val BEDTIME_TITLE = "Charge your ring before bed"

    /** "Your ring may be flat or out of range · last seen at 20%, 1 hr ago." */
    fun flatMessage(pct: Int, age: String?): String = "Your ring may be flat or out of range · last seen at $pct%${age?.let { ", $it" } ?: ""}."

    /** A fresh reading at or below the threshold (Today's "Charge your ring" action). */
    fun ringLow(pct: Int?, at: Instant?, now: Instant, threshold: Int): Boolean =
        pct != null && at != null && pct <= threshold && Duration.between(at, now) < FRESH

    /** Within [NEAR_BEDTIME] before the bedtime (bedtimes after midnight included). */
    fun nearBedtime(now: LocalTime, bedtime: LocalTime): Boolean {
        val mins = Math.floorMod(bedtime.toSecondOfDay() - now.toSecondOfDay(), 24 * 3600) / 60
        return mins <= NEAR_BEDTIME.toMinutes()
    }

    /** The reading's age, or null when unknown ([at] null or in the future). */
    fun age(at: Instant?, now: Instant): Duration? = at?.let { Duration.between(it, now) }?.takeIf { !it.isNegative }

    /** Under [RECENT] old (an unknown age is not recent). */
    fun recent(at: Instant?, now: Instant): Boolean = age(at, now)?.let { it < RECENT } == true

    /**
     * Rule 4: the last reading is at or below [flatPct] and under 24 hours old, a ring is paired, the app alone tries to
     * reach it, Bluetooth is usable, the latest reconnect attempt failed to connect, and the link has been lost for
     * [UNLINKED_FOR]. Bluetooth off or no permission is not a flat ring.
     */
    fun mayBeFlat(sit: RingSituation, now: Instant): Boolean {
        val pct = sit.pct ?: return false
        val since = sit.unlinkedSince ?: return false
        return sit.paired && !sit.linked && sit.exclusive && sit.bluetoothOn && sit.connectFailing && pct <= flatPct(sit.threshold) &&
            recent(sit.at, now) && !Duration.between(since, now).isNegative && Duration.between(since, now) >= UNLINKED_FOR
    }

    /**
     * The 30 minutes don't count while Bluetooth is unusable: they start again from now (and if the stored drop time
     * is in the future, unknown). Before this process has made an attempt the clock is kept: rule 4 just can't fire
     * until an attempt fails, and the first that does alerts if the drop is 30 minutes old (fix round 2, Minor 1).
     */
    fun restartUnlinkedClock(sit: RingSituation, now: Instant): Boolean {
        val since = sit.unlinkedSince ?: return false
        return sit.paired && !sit.linked && (!sit.bluetoothOn || since.isAfter(now))
    }

    /**
     * The flat-ring alarm is worth a wake-up only while rule 4 could still fire on it: a ring paired, alerts on, the app
     * alone reaching for it, Bluetooth usable, the last reading at or below [flatPct] and under 24 hours old, and the
     * flat alert not already sent. Otherwise no alarm, so nothing re-arms itself every 30 minutes (Minor 1).
     */
    fun flatAlarmWanted(sit: RingSituation, state: RingState, now: Instant): Boolean {
        val pct = sit.pct ?: return false
        return sit.paired && sit.enabled && sit.exclusive && sit.bluetoothOn && !state.flatNotified &&
            pct <= flatPct(sit.threshold) && recent(sit.at, now)
    }

    /**
     * When only a time block stops rule 4 (within [FLAT_AGAIN_AFTER] of the last flat alert, or [FLAT_AFTER_BEDTIME] of a
     * bedtime notice), the moment the last block ends, so the flat-ring alarm can be armed for it (fix round 3, Minor
     * 1). Null when something else stops it, or nothing does.
     */
    fun flatRecheckAt(now: ZonedDateTime, sit: RingSituation, state: RingState): Instant? {
        val n = now.toInstant()
        if (state.flatNotified || !sit.enabled || !mayBeFlat(sit, n)) return null
        return listOfNotNull(
            state.flatAt?.takeIf { within(it, n, FLAT_AGAIN_AFTER) }?.plus(FLAT_AGAIN_AFTER),
            state.bedtimeSentAt?.takeIf { within(it, n, FLAT_AFTER_BEDTIME) }?.plus(FLAT_AFTER_BEDTIME),
        ).maxOrNull()
    }

    /**
     * The ring is back (the link came up, or a reading came over it): the flat alert re-arms (R113 point 3). If the
     * flat notice is showing it stops counting for the bedtime check (point 2), and stays on the shade until the next
     * current reading replaces it with the honest status ([honestStatus], R115; fix round 4).
     */
    fun onReconnect(@Suppress("UNUSED_PARAMETER") now: ZonedDateTime, sit: RingSituation, state: RingState): Pair<RingState, RingAction> =
        reconnected(sit, state) to RingAction.None

    private fun reconnected(sit: RingSituation, state: RingState): RingState {
        val rearmed = state.copy(flatNotified = false)
        if (!state.flatShowing) return rearmed
        return rearmed.copy(flatShowing = false, lastAlertAt = state.lowAt, replaceFlat = true)
    }

    /**
     * R115, the one rule for a ring that is back after a flat notice: notice 7300 is replaced with the honest status from
     * the fresh reading.
     * - At or below the threshold: the low words. Silent if the low alert already went out; otherwise this is the low
     *   alert, with sound, or inside quiet hours silent now and held until they end.
     * - Otherwise, at or below max(threshold, [BEDTIME_PCT]) on tonight's night ([tonightsCheck]): the bedtime words.
     *   Silent if tonight's check went out. If the flat notice held it back, it runs now (silent in quiet hours), and
     *   counts as sent at tonight's check time.
     * - Otherwise: cancelled.
     */
    private fun honestStatus(now: ZonedDateTime, sit: RingSituation, state: RingState): Pair<RingState, RingAction> {
        val pct = sit.pct!!
        val s = state.copy(replaceFlat = false)
        if (!sit.enabled) return s to RingAction.Clear
        val quiet = inQuiet(now, sit)
        if (pct <= sit.threshold) {
            val words = RingAction.Notify(describe(pct, sit.at, now, sit), silent = s.notified || quiet)
            return when {
                s.notified -> s
                !quiet -> sentLow(s, now)
                s.held -> s
                else -> s.copy(held = true, heldUntil = nextAt(now, sit.quiet.second).toInstant())
            } to words
        }
        val above = s.copy(held = false, heldUntil = null)
        val check = tonightsCheck(now, sit)?.toInstant()
        if (check != null && pct <= maxOf(sit.threshold, BEDTIME_PCT)) {
            if (s.bedtimeSentAt?.isBefore(check) == false) return above to RingAction.Notify(RingMessage.Bedtime(pct, null, current = true), silent = true)
            if (s.flatAt?.isAfter(check.minus(AFTER_LOW_ALERT)) == true) {
                val (ran, action) = bedtimeCheck(now, sit, above)
                // Stamped with the check time it stands for, so "once a night" never reaches the next evening (fix round 4).
                if (action is RingAction.Notify) return ran.copy(bedtimeSentAt = check) to action
            }
        }
        return above to RingAction.Clear
    }

    /**
     * Tonight's bedtime check time, while its night lasts: from the check until quiet hours end (12 hours without quiet
     * hours). Null outside that.
     */
    fun tonightsCheck(now: ZonedDateTime, sit: RingSituation): ZonedDateTime? {
        val check = lastBedtimeCheck(now, sit.bedtime, sit.quiet)
        val end = if (sit.quiet.first == sit.quiet.second) check.plus(NIGHT_WITHOUT_QUIET) else nextAt(check, sit.quiet.second)
        return check.takeIf { now.isBefore(end) }
    }

    /** The next [t] after [now] in [now]'s zone (a time skipped by a clock change moves later, as java.time does). */
    fun nextAt(now: ZonedDateTime, t: LocalTime): ZonedDateTime {
        val today = now.toLocalDate().atTime(t).atZone(now.zone)
        return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(t).atZone(now.zone)
    }

    /**
     * When the daily bedtime check runs: [BEDTIME_CHECK_BEFORE] before bedtime, or [BEFORE_QUIET] before quiet hours
     * start if that would be inside them or less than [BEFORE_QUIET] before them.
     */
    fun bedtimeCheckTime(bedtime: LocalTime, quiet: Pair<LocalTime, LocalTime>): LocalTime {
        val t = bedtime.minus(BEDTIME_CHECK_BEFORE)
        val (start, end) = quiet
        if (start == end) return t // no quiet hours
        val toQuiet = Math.floorMod(start.toSecondOfDay() - t.toSecondOfDay(), 24 * 3600)
        val tooClose = toQuiet < BEFORE_QUIET.seconds
        return if (ReminderSchedule.inQuietHours(t, start, end) || tooClose) start.minus(BEFORE_QUIET) else t
    }

    /** The next bedtime check after [now]. */
    fun nextBedtimeCheck(now: ZonedDateTime, bedtime: LocalTime, quiet: Pair<LocalTime, LocalTime>): ZonedDateTime =
        nextAt(now, bedtimeCheckTime(bedtime, quiet))

    private fun inQuiet(now: ZonedDateTime, sit: RingSituation) = ReminderSchedule.inQuietHours(now.toLocalTime(), sit.quiet.first, sit.quiet.second)

    private fun ago(at: Instant?, now: Instant): String? = age(at, now)?.let { RingBatteryStatus.ago(at!!, now) }

    /**
     * A held alert that may go out now: outside quiet hours a hold is always deliverable, whatever its stored time says
     * (a clock correction, a time-zone change or shorter quiet hours can leave that time far ahead).
     */
    fun heldOverdue(state: RingState, now: ZonedDateTime, sit: RingSituation): Boolean = state.held && !inQuiet(now, sit)

    /** The low alert sent: posted now, nothing held. */
    private fun sentLow(state: RingState, now: ZonedDateTime) = state.copy(
        notified = true, held = false, heldUntil = null, lastAlertAt = now.toInstant(), lowAt = now.toInstant(),
        flatShowing = false, replaceFlat = false,
    )

    /** The flat-ring alert sent. Above the threshold it isn't the low alert, which can still follow (R113 point 1). */
    private fun sentFlat(state: RingState, now: ZonedDateTime, sit: RingSituation) = state.copy(
        notified = state.notified || sit.pct?.let { it <= sit.threshold } == true, held = false, heldUntil = null,
        flatNotified = true, lastAlertAt = now.toInstant(), flatAt = now.toInstant(), flatShowing = true, replaceFlat = false,
    )

    /** The flat alert went out within [FLAT_AGAIN_AFTER]. */
    private fun flatRecently(state: RingState, now: Instant) = state.flatAt?.let { within(it, now, FLAT_AGAIN_AFTER) } == true

    private fun hold(state: RingState, now: ZonedDateTime, sit: RingSituation): Pair<RingState, RingAction> {
        val until = nextAt(now, sit.quiet.second)
        return state.copy(held = true, heldUntil = until.toInstant()) to RingAction.Hold(until)
    }

    /**
     * A new reading (already stored in [sit]): once per discharge, fresh readings only, held through quiet hours. A
     * reading over a link means the ring is back ([onReconnect]); a current one after a flat notice gives [honestStatus]. Above [flatPct] + [REARM_MARGIN] (recharged) both
     * alerts re-arm and the ring notice is withdrawn; above threshold + [REARM_MARGIN] the low alert re-arms; above the
     * threshold a held alert is dropped.
     */
    fun onRing(now: ZonedDateTime, sit: RingSituation, before: RingState): Pair<RingState, RingAction> {
        val pct = sit.pct ?: return before to RingAction.None
        val at = sit.at ?: return before to RingAction.None
        val n = now.toInstant()
        val back = if (sit.linked) reconnected(sit, before) else before
        if (pct > flatPct(sit.threshold) + REARM_MARGIN) {
            return back.copy(notified = false, flatNotified = false, held = false, heldUntil = null, flatShowing = false, replaceFlat = false) to RingAction.Clear
        }
        val rearmed = pct > sit.threshold + REARM_MARGIN
        val state = if (rearmed) back.copy(notified = false, held = false, heldUntil = null) else back
        if (state.replaceFlat && RingBatteryStatus.isCurrent(sit.linked, at, n)) return honestStatus(now, sit, state)
        if (rearmed) return state to RingAction.None
        if (age(at, n)?.let { it < FRESH } != true) return state to RingAction.None
        if (pct > sit.threshold) return state.copy(held = false, heldUntil = null) to RingAction.None
        if (heldOverdue(state, now, sit)) return deliverHeld(now, sit, state)
        if (state.notified || state.held || !sit.enabled) return state to RingAction.None
        if (inQuiet(now, sit)) return hold(state, now, sit)
        return sentLow(state, now) to RingAction.Notify(describe(pct, at, now, sit))
    }

    /** The words for a low reading: current, flat-ring, or when it was last seen. */
    private fun describe(pct: Int, at: Instant?, now: ZonedDateTime, sit: RingSituation): RingMessage {
        val n = now.toInstant()
        return when {
            RingBatteryStatus.isCurrent(sit.linked, at, n) -> RingMessage.Low(pct, nearBedtime(now.toLocalTime(), sit.bedtime))
            mayBeFlat(sit, n) -> RingMessage.Flat(pct, ago(at, n))
            else -> RingMessage.LastSeen(pct, ago(at, n))
        }
    }

    /**
     * Rule 4, checked when the link has been lost for [UNLINKED_FOR], at each sync attempt and when sync starts: once
     * until the ring is back, never within [FLAT_AGAIN_AFTER] of the last one, held through quiet hours (and then sent
     * only if the ring is still unlinked). It replaces the low alert (same notification), so the two never repeat each
     * other. Not within [FLAT_AFTER_BEDTIME] after a bedtime notice (Minor 5): that notice was about the same reading,
     * since a newer one would need the link, and then another 30 minutes unlinked before rule 4 could hold.
     */
    fun checkFlat(now: ZonedDateTime, sit: RingSituation, state: RingState): Pair<RingState, RingAction> {
        val n = now.toInstant()
        if (heldOverdue(state, now, sit)) return deliverHeld(now, sit, state)
        if (state.flatNotified || flatRecently(state, n) || !sit.enabled || !mayBeFlat(sit, n)) return state to RingAction.None
        if (state.bedtimeSentAt?.let { within(it, n, FLAT_AFTER_BEDTIME) } == true) return state to RingAction.None
        if (inQuiet(now, sit)) return if (state.held) state to RingAction.None else hold(state, now, sit)
        return sentFlat(state, now, sit) to RingAction.Notify(RingMessage.Flat(sit.pct!!, ago(sit.at, n)))
    }

    /**
     * A held alert is due: the state is checked again. Linked with a current low reading: "is at X%" (if the low alert
     * hasn't gone out). Otherwise the flat-ring words if rule 4 holds, else when it was last seen. Never sent if
     * notifications are off (then cleared without counting as sent), if the ring was charged (above the threshold, or
     * above [flatPct] for the flat-ring words), or if the reading is 24 hours old. Still in quiet hours: held again
     * until they end in [now]'s zone.
     */
    fun deliverHeld(now: ZonedDateTime, sit: RingSituation, state: RingState): Pair<RingState, RingAction> {
        if (!state.held) return state to RingAction.None
        if (inQuiet(now, sit)) return hold(state, now, sit)
        val dropped = state.copy(held = false, heldUntil = null)
        val pct = sit.pct
        val n = now.toInstant()
        if (!sit.enabled || !sit.paired || pct == null || age(sit.at, n)?.let { it >= RECENT } == true) return dropped to RingAction.None
        if (pct > sit.threshold && !mayBeFlat(sit, n)) return dropped to RingAction.None
        val message = describe(pct, sit.at, now, sit)
        return when (message) {
            is RingMessage.Flat -> if (state.flatNotified || flatRecently(state, n)) dropped to RingAction.None else sentFlat(state, now, sit) to RingAction.Notify(message)
            else -> if (state.notified) dropped to RingAction.None else sentLow(state, now) to RingAction.Notify(message)
        }
    }

    /** The latest bedtime check time at or before [now] (tonight's once it has passed, else last night's). */
    fun lastBedtimeCheck(now: ZonedDateTime, bedtime: LocalTime, quiet: Pair<LocalTime, LocalTime>): ZonedDateTime {
        val t = bedtimeCheckTime(bedtime, quiet)
        val today = now.toLocalDate().atTime(t).atZone(now.zone)
        return if (today.isAfter(now)) now.toLocalDate().minusDays(1).atTime(t).atZone(now.zone) else today
    }

    /**
     * The daily bedtime check, from its alarm, a re-arm (after a reboot, update, clock change or app start) or a sync
     * attempt, so a late or lost alarm is caught up (R103). It is due from its time until [BEDTIME_LATE] after it; then
     * alerts on, a ring paired, the last reading under 24 hours old and at or below max(threshold, [BEDTIME_PCT]). At
     * most one a night and none within 3 hours of a low or flat alert. Inside quiet hours (only when late) it is silent.
     */
    fun bedtimeCheckDue(now: ZonedDateTime, sit: RingSituation, state: RingState): Pair<RingState, RingAction> {
        val late = Duration.between(lastBedtimeCheck(now, sit.bedtime, sit.quiet).toInstant(), now.toInstant())
        if (late.isNegative || late > BEDTIME_LATE) return state to RingAction.None
        return bedtimeCheck(now, sit, state)
    }

    private fun bedtimeCheck(now: ZonedDateTime, sit: RingSituation, state: RingState): Pair<RingState, RingAction> {
        val n = now.toInstant()
        val pct = sit.pct ?: return state to RingAction.None
        if (!sit.enabled || !sit.paired || !recent(sit.at, n)) return state to RingAction.None
        if (pct > maxOf(sit.threshold, BEDTIME_PCT)) return state to RingAction.None
        if (state.bedtimeSentAt?.let { within(it, n, BEDTIME_ONCE) } == true) return state to RingAction.None
        if (state.lastAlertAt?.let { within(it, n, AFTER_LOW_ALERT) } == true) return state to RingAction.None
        val current = RingBatteryStatus.isCurrent(sit.linked, sit.at, n)
        val message = RingMessage.Bedtime(pct, if (current) null else ago(sit.at, n), current)
        return state.copy(bedtimeSentAt = n, flatShowing = false, replaceFlat = false) to RingAction.Notify(message, silent = inQuiet(now, sit))
    }

    /** [then] is less than [d] before [now]. A [then] in the future is unknown, so not within (Minor 5). */
    private fun within(then: Instant, now: Instant, d: Duration): Boolean {
        val gap = Duration.between(then, now)
        return !gap.isNegative && gap < d
    }

    /** Plan's "Charge your ring" (rule 7): a fresh low reading, or rule 4's condition. */
    fun chargeFirst(sit: RingSituation, now: Instant): Boolean =
        sit.paired && (ringLow(sit.pct, sit.at, now, sit.threshold) || mayBeFlat(sit, now))

    fun ringTitle(): String = "Ring battery low"

    fun ringMessage(pct: Int, nearBedtime: Boolean): String =
        if (nearBedtime) "Your ring is at $pct% and bedtime is close · charge it now so tonight's sleep is recorded."
        else "Your ring is at $pct% · charge it today so tonight's sleep is recorded."

    /** The scale is low: its own [lowFlag], or a trusted percentage at or below [SCALE_LOW_PCT]. */
    fun scaleLow(pct: Int?, percentTrusted: Boolean, lowFlag: Boolean = false): Boolean =
        lowFlag || (percentTrusted && pct != null && pct <= SCALE_LOW_PCT)

    /** (notified after, notify now): once per set of batteries; re-armed when a trusted reading is back above 30%. */
    fun onScale(pct: Int?, percentTrusted: Boolean, lowFlag: Boolean, notified: Boolean, enabled: Boolean): Pair<Boolean, Boolean> {
        if (!scaleLow(pct, percentTrusted, lowFlag)) {
            val rearm = percentTrusted && pct != null && pct > SCALE_REARM_PCT
            return (notified && !rearm) to false
        }
        if (notified || !enabled) return notified to false
        return true to true
    }

    const val SCALE_TITLE = "Scale batteries low"
    const val SCALE_MESSAGE = "Your scale's batteries are low · replace them soon so weigh-ins keep working."
    const val SCALE_HINT = "Your scale hasn't connected for the last few weigh-ins. Its batteries may be low: try fresh ones."

    /** The Weight & body warning, if any: a known low battery, else (no usable level) the failed-connections hint. */
    fun weightWarning(pct: Int?, percentTrusted: Boolean, fails: Int): String? = when {
        scaleLow(pct, percentTrusted) -> SCALE_MESSAGE
        !percentTrusted && fails >= SCALE_FAILS_HINT -> SCALE_HINT
        else -> null
    }
}
