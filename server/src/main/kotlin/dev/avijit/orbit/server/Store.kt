package dev.avijit.orbit.server

import dev.avijit.orbithealth.sync.AccessLogEntry
import dev.avijit.orbithealth.sync.BodyEstimatesDto
import dev.avijit.orbithealth.sync.BreathingNightDto
import dev.avijit.orbithealth.sync.CompletionDto
import dev.avijit.orbithealth.sync.DeviceInfoDto
import dev.avijit.orbithealth.sync.FoodEntryDto
import dev.avijit.orbithealth.sync.InsightEventDto
import dev.avijit.orbithealth.sync.MemoryFactDto
import dev.avijit.orbithealth.sync.ProposalDto
import dev.avijit.orbithealth.sync.WorkoutSessionDto
import dev.avijit.orbithealth.sync.WorkoutSetDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import dev.avijit.orbithealth.sync.WeighInDto
import dev.avijit.orbithealth.sync.SampleDto
import dev.avijit.orbithealth.sync.SegmentDto
import dev.avijit.orbithealth.sync.SleepDto
import org.sqlite.SQLiteConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.LocalDate
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class DeviceRow(
    val id: String, val name: String, val tokenHash: String, val scopes: Set<String>,
    val createdMs: Long, val lastSeenMs: Long?, val revoked: Boolean,
    /** The phone's IANA zone from its latest ingest that carried a valid one (null before that). */
    val zone: String? = null,
)

data class AgentTokenRow(
    val id: String, val name: String, val tokenHash: String, val scopes: Set<String>,
    val createdMs: Long, val revoked: Boolean,
)

data class DeviceInfoRow(val deviceId: String, val ringId: Int, val firmware: String, val battery: Int, val atMs: Long)

data class InsertCounts(val new: Int, val dup: Int)

/** One behaviour-record event and the phone that sent it. */
data class InsightRow(val deviceId: String?, val event: InsightEventDto)

/** One proof photo's judgement (0.9 modes). [judged] false: no model, a failure or a timeout (never a miss). */
data class ProofJudgementRow(
    val deviceId: String?, val atMs: Long, val kind: String, val judged: Boolean, val verdict: String, val confidence: Double, val model: String?,
)

/**
 * SQLite store (`orbit.db`, 0600). WAL mode, foreign keys on, parameterized statements only.
 *
 * Writes go through one connection under a lock (SQLite allows one writer); each read opens its own short-lived
 * connection, so reads run concurrently with each other and with the writer under WAL.
 *
 * Same idempotent keys as the app: samples (metric, epoch_ms); sleep sessions by start; segments by
 * (session start, segment start). Conflict rules match the app's SampleRepository.
 */
class Store(
    private val dbFile: Path,
    /** Memory tombstones one device may hold; past it its oldest tombstones are pruned (real facts never are). */
    private val maxTombstonesPerDevice: Int = MAX_TOMBSTONES_PER_DEVICE,
) : AutoCloseable {
    val dbPath: Path get() = dbFile
    private val url = "jdbc:sqlite:${dbFile.toAbsolutePath()}"
    private val writeLock = ReentrantLock()
    private val writer: Connection

    init {
        createPrivateFile(dbFile)
        writer = open()
        writeLock.withLock {
            writer.createStatement().use { st ->
                SCHEMA.forEach { st.execute(it) }
                // v1 → v2: the device row remembers the zone of its latest ingest (used for local days everywhere).
                val cols = st.executeQuery("PRAGMA table_info(devices)").use { rs -> buildSet { while (rs.next()) add(rs.getString("name")) } }
                if ("zone" !in cols) st.execute("ALTER TABLE devices ADD COLUMN zone TEXT")
                if ("zone_ms" !in cols) st.execute("ALTER TABLE devices ADD COLUMN zone_ms INTEGER")
                // v2 → v3 (protocol 2): new tables only (weigh_ins, waist_checkins, food_entries, coach_completions,
                // breathing_nights, snapshots), created by SCHEMA above with IF NOT EXISTS. Existing tables are untouched.
                val food = st.executeQuery("PRAGMA table_info(food_entries)").use { rs -> buildSet { while (rs.next()) add(rs.getString("name")) } }
                if ("grams" !in food) st.execute("ALTER TABLE food_entries ADD COLUMN grams REAL")
                if ("grams_basis" !in food) st.execute("ALTER TABLE food_entries ADD COLUMN grams_basis TEXT")
                if ("estimated_grams" !in food) st.execute("ALTER TABLE food_entries ADD COLUMN estimated_grams REAL")
                // v3 → v4: rows are keyed per device by the phone's uid (ukey), so a phone only ever replaces or deletes
                // its own rows. Rows stored before get a unique legacy key; nothing is deleted.
                for (t in listOf("weigh_ins", "food_entries")) {
                    val cols2 = st.executeQuery("PRAGMA table_info($t)").use { rs -> buildSet { while (rs.next()) add(rs.getString("name")) } }
                    if ("ukey" !in cols2) st.execute("ALTER TABLE $t ADD COLUMN ukey TEXT")
                    st.execute("UPDATE $t SET ukey = 'legacy:' || id WHERE ukey IS NULL")
                    st.execute("CREATE UNIQUE INDEX IF NOT EXISTS ${t}_ukey ON $t(device_id, ukey)")
                }
                // v4 -> v5 (0.9 coach platform): new tables only (workout_sessions, workout_sets, coach_memory,
                // coach_proposals), created by SCHEMA above with IF NOT EXISTS. Existing tables are untouched. Early v5
                // databases (before the change sequence) get the seq column; their rows are numbered once, in time order.
                for (t in listOf("coach_memory", "coach_proposals")) {
                    val cols5 = st.executeQuery("PRAGMA table_info($t)").use { rs -> buildSet { while (rs.next()) add(rs.getString("name")) } }
                    if ("seq" !in cols5) {
                        st.execute("ALTER TABLE $t ADD COLUMN seq INTEGER NOT NULL DEFAULT 0")
                        val key = if (t == "coach_memory") "uid" else "id"
                        st.execute("UPDATE $t SET seq = (SELECT COUNT(*) FROM $t x WHERE x.updated_ms < $t.updated_ms OR (x.updated_ms = $t.updated_ms AND x.$key <= $t.$key)) + " +
                            "COALESCE((SELECT value FROM seq_counters WHERE name = 'coach'), 0)")
                        st.execute("INSERT INTO seq_counters(name, value) VALUES ('coach', (SELECT COALESCE(MAX(seq), 0) FROM $t)) " +
                            "ON CONFLICT(name) DO UPDATE SET value = MAX(value, excluded.value)")
                    }
                    st.execute("CREATE INDEX IF NOT EXISTS ${t}_seq ON $t(seq)")
                }
                st.execute("PRAGMA user_version = $SCHEMA_VERSION")
            }
        }
        for (suffix in listOf("-wal", "-shm")) tightenIfPosix(Paths.get(dbFile.toString() + suffix))
    }

    override fun close() = writeLock.withLock { writer.close() }

    // ---- devices ----

    fun insertDevice(d: DeviceRow) = write { c ->
        c.prepareStatement(
            "INSERT INTO devices(id, name, token_hash, scopes, created_ms, last_seen_ms, revoked) VALUES (?,?,?,?,?,?,?)",
        ).use { it.bind(d.id, d.name, d.tokenHash, d.scopes.joinScopes(), d.createdMs, d.lastSeenMs, d.revoked.int).executeUpdate() }
    }

    fun deviceByTokenHash(hash: String): DeviceRow? =
        read { c -> c.query("SELECT * FROM devices WHERE token_hash = ?", hash) { it.device() }.firstOrNull() }

    fun device(id: String): DeviceRow? =
        read { c -> c.query("SELECT * FROM devices WHERE id = ?", id) { it.device() }.firstOrNull() }

    fun listDevices(): List<DeviceRow> = read { c -> c.query("SELECT * FROM devices ORDER BY created_ms") { it.device() } }

    fun revokeDevice(id: String): Boolean = write { c -> c.update("UPDATE devices SET revoked = 1 WHERE id = ?", id) == 1 }

    fun touchDevice(id: String, nowMs: Long) = write { c -> c.update("UPDATE devices SET last_seen_ms = ? WHERE id = ?", nowMs, id) }

    /** Remembers [zone] as the device's zone, reported at [nowMs] (its latest ingest). */
    fun setDeviceZone(id: String, zone: String, nowMs: Long) =
        write { c -> c.update("UPDATE devices SET zone = ?, zone_ms = ? WHERE id = ?", zone, nowMs, id) }

    /** The zone from the most recent ingest of any active device; null when none has reported one. */
    fun latestDeviceZone(): String? = read { c ->
        c.query("SELECT zone FROM devices WHERE zone IS NOT NULL AND revoked = 0 ORDER BY zone_ms DESC LIMIT 1") { it.getString(1) }.firstOrNull()
    }

    fun updateDeviceScopes(id: String, scopes: Set<String>): Boolean =
        write { c -> c.update("UPDATE devices SET scopes = ? WHERE id = ?", scopes.joinScopes(), id) == 1 }

    // ---- pairing tokens (single use, expiring) ----

    fun insertPairToken(tokenHash: String, expiresMs: Long) =
        write { c -> c.update("INSERT INTO pair_tokens(token_hash, expires_ms, used) VALUES (?,?,0)", tokenHash, expiresMs) }

    /** Atomically marks the token used; true only for an existing, unused, unexpired token. */
    fun consumePairToken(tokenHash: String, nowMs: Long): Boolean = write { c ->
        c.update("UPDATE pair_tokens SET used = 1 WHERE token_hash = ? AND used = 0 AND expires_ms > ?", tokenHash, nowMs) == 1
    }

    fun purgePairTokens(nowMs: Long): Int =
        write { c -> c.update("DELETE FROM pair_tokens WHERE used = 1 OR expires_ms <= ?", nowMs) }

    fun pairTokenCount(): Int = read { c -> c.query("SELECT COUNT(*) FROM pair_tokens") { it.getInt(1) }.first() }

    // ---- agent tokens ----

    fun insertAgentToken(t: AgentTokenRow) = write { c ->
        c.update(
            "INSERT INTO agent_tokens(id, name, token_hash, scopes, created_ms, revoked) VALUES (?,?,?,?,?,?)",
            t.id, t.name, t.tokenHash, t.scopes.joinScopes(), t.createdMs, t.revoked.int,
        )
    }

    fun agentTokenByHash(hash: String): AgentTokenRow? =
        read { c -> c.query("SELECT * FROM agent_tokens WHERE token_hash = ?", hash) { it.agentToken() }.firstOrNull() }

    fun listAgentTokens(): List<AgentTokenRow> =
        read { c -> c.query("SELECT * FROM agent_tokens ORDER BY created_ms") { it.agentToken() } }

    fun revokeAgentToken(id: String): Boolean =
        write { c -> c.update("UPDATE agent_tokens SET revoked = 1 WHERE id = ?", id) == 1 }

    // ---- samples ----

    /** One transaction. Duplicates are ignored, except [MAX_WINS] metrics, which keep the larger value. */
    fun insertSamples(samples: List<SampleDto>, deviceId: String?): InsertCounts = transaction { c ->
        var new = 0
        c.prepareStatement(
            "INSERT OR IGNORE INTO samples(metric, epoch_ms, value, source, device_id) VALUES (?,?,?,?,?)",
        ).use { ins ->
            c.prepareStatement(
                "UPDATE samples SET value = ?, source = ? WHERE metric = ? AND epoch_ms = ? AND value < ?",
            ).use { raise ->
                for (s in samples) {
                    if (ins.bind(s.metric, s.epochMs, s.value, s.source, deviceId).executeUpdate() == 1) {
                        new++
                    } else if (s.metric in MAX_WINS) {
                        raise.bind(s.value, s.source, s.metric, s.epochMs, s.value).executeUpdate()
                    }
                }
            }
        }
        InsertCounts(new, samples.size - new)
    }

    fun samples(metric: String, fromMs: Long, toMs: Long): List<SampleDto> = read { c ->
        c.query("SELECT metric, epoch_ms, value, source FROM samples WHERE metric = ? AND epoch_ms BETWEEN ? AND ? ORDER BY epoch_ms",
            metric, fromMs, toMs) { SampleDto(it.getString(1), it.getLong(2), it.getDouble(3), it.getString(4)) }
    }

    fun latestEpochByMetric(): Map<String, Long> = read { c ->
        c.query("SELECT metric, MAX(epoch_ms) FROM samples GROUP BY metric") { it.getString(1) to it.getLong(2) }.toMap()
    }

    /** The newest sample of each metric. */
    fun latestSamples(): Map<String, SampleDto> = read { c ->
        // SQLite returns the bare columns from the row that holds MAX(epoch_ms).
        c.query("SELECT metric, MAX(epoch_ms), value, source FROM samples GROUP BY metric") {
            it.getString(1) to SampleDto(it.getString(1), it.getLong(2), it.getDouble(3), it.getString(4))
        }.toMap()
    }

    /** Streams every sample (by metric, then time) to [block] without loading them all; returns the count. */
    fun forEachSample(block: (SampleDto) -> Unit): Int = read { c ->
        var n = 0
        c.prepareStatement("SELECT metric, epoch_ms, value, source FROM samples ORDER BY metric, epoch_ms").use { st ->
            st.fetchSize = 1_000
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    block(SampleDto(rs.getString(1), rs.getLong(2), rs.getDouble(3), rs.getString(4)))
                    n++
                }
            }
        }
        n
    }

    fun metricCounts(): Map<String, Int> = read { c ->
        c.query("SELECT metric, COUNT(*) FROM samples GROUP BY metric") { it.getString(1) to it.getInt(2) }.toMap()
    }

    // ---- sleep ----

    /** One transaction. A re-sent session keeps the later end; only new segments are added. */
    fun insertSleep(sessions: List<SleepDto>, deviceId: String?): InsertCounts = transaction { c ->
        var new = 0
        c.prepareStatement("INSERT OR IGNORE INTO sleep_sessions(start_ms, end_ms, device_id) VALUES (?,?,?)").use { ins ->
            c.prepareStatement("UPDATE sleep_sessions SET end_ms = ? WHERE start_ms = ? AND end_ms < ?").use { extend ->
                c.prepareStatement(
                    "INSERT OR IGNORE INTO sleep_segments(session_start_ms, stage, start_ms, duration_sec) VALUES (?,?,?,?)",
                ).use { seg ->
                    for (s in sessions) {
                        if (ins.bind(s.startMs, s.endMs, deviceId).executeUpdate() == 1) new++
                        else extend.bind(s.endMs, s.startMs, s.endMs).executeUpdate()
                        for (g in s.segments) seg.bind(s.startMs, g.stage, g.startMs, g.durationSec).executeUpdate()
                    }
                }
            }
        }
        InsertCounts(new, sessions.size - new)
    }

    /** Sessions whose start lies in [fromMs, toMs], with their segments in time order. */
    fun sleepSessions(fromMs: Long, toMs: Long): List<SleepDto> = read { c ->
        val sessions = c.query("SELECT start_ms, end_ms FROM sleep_sessions WHERE start_ms BETWEEN ? AND ? ORDER BY start_ms",
            fromMs, toMs) { it.getLong(1) to it.getLong(2) }
        if (sessions.isEmpty()) return@read emptyList()
        val segs = c.query(
            "SELECT g.session_start_ms, g.stage, g.start_ms, g.duration_sec FROM sleep_segments g " +
                "JOIN sleep_sessions s ON s.start_ms = g.session_start_ms WHERE s.start_ms BETWEEN ? AND ? ORDER BY g.start_ms",
            fromMs, toMs,
        ) { it.getLong(1) to SegmentDto(it.getString(2), it.getLong(3), it.getInt(4)) }.groupBy({ it.first }, { it.second })
        sessions.map { (start, end) -> SleepDto(start, end, segs[start].orEmpty()) }
    }

    fun lastSleepStartMs(): Long? = read { c ->
        c.query("SELECT MAX(start_ms) FROM sleep_sessions") { r -> r.getLong(1).takeUnless { r.wasNull() } }.firstOrNull()
    }

    // ---- device info ----

    fun upsertDeviceInfo(deviceId: String, info: DeviceInfoDto, atMs: Long) = write { c ->
        c.update(
            "INSERT INTO device_info(device_id, ring_id, firmware, battery, at_ms) VALUES (?,?,?,?,?) " +
                "ON CONFLICT(device_id) DO UPDATE SET ring_id = excluded.ring_id, firmware = excluded.firmware, " +
                "battery = excluded.battery, at_ms = excluded.at_ms",
            deviceId, info.deviceId, info.firmware, info.batteryPct, atMs,
        )
    }

    fun deviceInfo(deviceId: String): DeviceInfoRow? = read { c ->
        c.query("SELECT device_id, ring_id, firmware, battery, at_ms FROM device_info WHERE device_id = ?", deviceId) {
            DeviceInfoRow(it.getString(1), it.getInt(2), it.getString(3), it.getInt(4), it.getLong(5))
        }.firstOrNull()
    }

    // ---- body (protocol 2) ----

    /**
     * One transaction: upserts [items] as [deviceId]'s rows, keyed by [keyOf] (the phone's uid). With [replace], this
     * device's own rows in [fromMs]..[toMs] that were not sent are removed too (a deletion on the phone); rows of other
     * devices, and of none, are never touched. Returns the rows stored.
     */
    fun syncWeighIns(deviceId: String?, fromMs: Long, toMs: Long, items: List<WeighInDto>, replace: Boolean): Int = transaction { c ->
        val keys = items.map(::weighInKey)
        if (replace) {
            val existing = c.query("SELECT id, ukey FROM weigh_ins WHERE device_id IS ? AND epoch_ms BETWEEN ? AND ?", deviceId, fromMs, toMs) {
                it.getLong(1) to it.getString(2)
            }
            val sent = keys.toSet()
            for ((id, k) in existing) if (k !in sent) c.update("DELETE FROM weigh_ins WHERE id = ?", id)
        }
        c.prepareStatement(
            "INSERT INTO weigh_ins(epoch_ms, weight_kg, impedance_ohm, vendor_bmi, vendor_fat_pct, source, offline, est_model, " +
                "est_fat_method, bmi, fat_pct, fat_mass_kg, fat_free_mass_kg, water_pct, muscle_mass_kg, bmr_kcal, waist_to_height, device_id, ukey) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(device_id, ukey) DO UPDATE SET epoch_ms = excluded.epoch_ms, " +
                "weight_kg = excluded.weight_kg, impedance_ohm = excluded.impedance_ohm, vendor_bmi = excluded.vendor_bmi, " +
                "vendor_fat_pct = excluded.vendor_fat_pct, source = excluded.source, offline = excluded.offline, est_model = excluded.est_model, " +
                "est_fat_method = excluded.est_fat_method, bmi = excluded.bmi, fat_pct = excluded.fat_pct, fat_mass_kg = excluded.fat_mass_kg, " +
                "fat_free_mass_kg = excluded.fat_free_mass_kg, water_pct = excluded.water_pct, muscle_mass_kg = excluded.muscle_mass_kg, " +
                "bmr_kcal = excluded.bmr_kcal, waist_to_height = excluded.waist_to_height",
        ).use { ins ->
            items.forEachIndexed { i, w ->
                val e = w.estimates
                ins.bind(
                    w.epochMs, w.weightKg, w.impedanceOhm, w.vendorBmi, w.vendorFatPct, w.source, w.offline, e?.model, e?.fatMethod,
                    e?.bmi, e?.fatPct, e?.fatMassKg, e?.fatFreeMassKg, e?.waterPct, e?.muscleMassKg, e?.bmrKcal, e?.waistToHeight, deviceId, keys[i],
                ).executeUpdate()
            }
        }
        items.size
    }

    /** Removes [deviceId]'s weigh-in with key [uid] (a tombstone from that phone); true when one was removed. */
    fun deleteWeighIn(deviceId: String, uid: String): Boolean =
        write { c -> c.update("DELETE FROM weigh_ins WHERE device_id = ? AND ukey = ?", deviceId, uid) > 0 }

    /** Weigh-ins in [fromMs]..[toMs], oldest first. */
    fun weighIns(fromMs: Long, toMs: Long): List<WeighInDto> = read { c ->
        c.query("SELECT * FROM weigh_ins WHERE epoch_ms BETWEEN ? AND ? ORDER BY epoch_ms, id", fromMs, toMs) { it.weighIn() }
    }

    fun lastWeighInMs(): Long? = read { c -> c.query("SELECT MAX(epoch_ms) FROM weigh_ins") { r -> r.getLong(1).takeUnless { r.wasNull() } }.first() }

    fun weighInCount(): Int = read { c -> c.query("SELECT COUNT(*) FROM weigh_ins") { it.getInt(1) }.first() }

    /** The waist measured on local [day] (one per day; a later check-in that day replaces it). */
    fun upsertWaist(day: LocalDate, cm: Double, deviceId: String?) = write { c ->
        c.update(
            "INSERT INTO waist_checkins(day, cm, device_id) VALUES (?,?,?) ON CONFLICT(day) DO UPDATE SET cm = excluded.cm, device_id = excluded.device_id",
            day.toEpochDay(), cm, deviceId,
        )
    }

    /** (local day, cm) in [from]..[to], oldest first. */
    fun waists(from: LocalDate, to: LocalDate): List<Pair<LocalDate, Double>> = read { c ->
        c.query("SELECT day, cm FROM waist_checkins WHERE day BETWEEN ? AND ? ORDER BY day", from.toEpochDay(), to.toEpochDay()) {
            LocalDate.ofEpochDay(it.getLong(1)) to it.getDouble(2)
        }
    }

    // ---- nutrition (protocol 2) ----

    /**
     * One transaction: upserts [entries] as [deviceId]'s rows keyed by uid; with [replace], this device's own other rows
     * on local days [from]..[to] are removed. Other devices' rows are never touched.
     */
    fun syncFood(deviceId: String?, from: LocalDate, to: LocalDate, entries: List<FoodEntryDto>, replace: Boolean): Int = transaction { c ->
        val keys = entries.map(::foodKey)
        if (replace) {
            val existing = c.query("SELECT id, ukey FROM food_entries WHERE device_id IS ? AND day BETWEEN ? AND ?", deviceId, from.toEpochDay(), to.toEpochDay()) {
                it.getLong(1) to it.getString(2)
            }
            val sent = keys.toSet()
            for ((id, k) in existing) if (k !in sent) c.update("DELETE FROM food_entries WHERE id = ?", id)
        }
        c.prepareStatement(
            "INSERT INTO food_entries(day, at_ms, meal, name, portion, kcal, protein_g, carbs_g, fat_g, water_ml, source, grams, " +
                "grams_basis, estimated_grams, device_id, ukey) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(device_id, ukey) DO UPDATE SET " +
                "day = excluded.day, at_ms = excluded.at_ms, meal = excluded.meal, name = excluded.name, portion = excluded.portion, " +
                "kcal = excluded.kcal, protein_g = excluded.protein_g, carbs_g = excluded.carbs_g, fat_g = excluded.fat_g, " +
                "water_ml = excluded.water_ml, source = excluded.source, grams = excluded.grams, grams_basis = excluded.grams_basis, " +
                "estimated_grams = excluded.estimated_grams",
        ).use { ins ->
            entries.forEachIndexed { i, e ->
                ins.bind(
                    LocalDate.parse(e.date).toEpochDay(), e.atMs, e.meal, e.name, e.portion, e.kcal, e.proteinG, e.carbsG, e.fatG,
                    e.waterMl, e.source, e.grams, e.gramsBasis, e.estimatedGrams, deviceId, keys[i],
                ).executeUpdate()
            }
        }
        entries.size
    }

    /** Removes [deviceId]'s food entry with key [uid]; true when one was removed. */
    fun deleteFood(deviceId: String, uid: String): Boolean =
        write { c -> c.update("DELETE FROM food_entries WHERE device_id = ? AND ukey = ?", deviceId, uid) > 0 }

    /** Food-log rows for local days [from]..[to], by day then time. */
    fun food(from: LocalDate, to: LocalDate): List<FoodEntryDto> = read { c ->
        c.query(
            "SELECT day, at_ms, meal, name, portion, kcal, protein_g, carbs_g, fat_g, water_ml, source, grams, grams_basis, estimated_grams FROM food_entries " +
                "WHERE day BETWEEN ? AND ? ORDER BY day, at_ms, id",
            from.toEpochDay(), to.toEpochDay(),
        ) {
            FoodEntryDto(
                LocalDate.ofEpochDay(it.getLong(1)).toString(), it.getLong(2), it.getString(3), it.getString(4), it.getString(5),
                it.intOrNull(6), it.doubleOrNull(7), it.doubleOrNull(8), it.doubleOrNull(9), it.intOrNull(10), it.getString(11),
                it.doubleOrNull(12), it.getString(13), it.doubleOrNull(14),
            )
        }
    }

    fun lastFoodDay(): LocalDate? = read { c ->
        c.query("SELECT MAX(day) FROM food_entries") { r -> r.getLong(1).takeUnless { r.wasNull() }?.let(LocalDate::ofEpochDay) }.first()
    }

    fun foodCount(): Int = read { c -> c.query("SELECT COUNT(*) FROM food_entries") { it.getInt(1) }.first() }

    // ---- coach (protocol 2) ----

    /** Adds completions (one per kind and day; repeats are ignored). Returns how many were new. */
    fun insertCompletions(items: List<CompletionDto>): Int = transaction { c ->
        var new = 0
        c.prepareStatement("INSERT OR IGNORE INTO coach_completions(kind, day, at_ms) VALUES (?,?,?)").use { ins ->
            for (x in items) if (ins.bind(x.kind, LocalDate.parse(x.date).toEpochDay(), x.atMs).executeUpdate() == 1) new++
        }
        new
    }

    /** Completions on local days [from]..[to], by day. */
    fun completions(from: LocalDate, to: LocalDate): List<CompletionDto> = read { c ->
        c.query("SELECT kind, day, at_ms FROM coach_completions WHERE day BETWEEN ? AND ? ORDER BY day, kind", from.toEpochDay(), to.toEpochDay()) {
            CompletionDto(it.getString(1), LocalDate.ofEpochDay(it.getLong(2)).toString(), it.getLong(3))
        }
    }

    fun lastCompletionDay(): LocalDate? = read { c ->
        c.query("SELECT MAX(day) FROM coach_completions") { r -> r.getLong(1).takeUnless { r.wasNull() }?.let(LocalDate::ofEpochDay) }.first()
    }

    // ---- breathing (protocol 2) ----

    /** Stores nights by start (a re-sent night replaces the earlier figures). */
    fun upsertBreathingNights(nights: List<BreathingNightDto>): Int = transaction { c ->
        c.prepareStatement(
            "INSERT INTO breathing_nights(start_ms, mean_spo2, lowest_spo2, samples, below_usual) VALUES (?,?,?,?,?) " +
                "ON CONFLICT(start_ms) DO UPDATE SET mean_spo2 = excluded.mean_spo2, lowest_spo2 = excluded.lowest_spo2, " +
                "samples = excluded.samples, below_usual = excluded.below_usual",
        ).use { ins -> for (n in nights) ins.bind(n.startMs, n.meanSpo2, n.lowestSpo2, n.samples, n.belowUsual).executeUpdate() }
        nights.size
    }

    fun breathingNights(fromMs: Long, toMs: Long): List<BreathingNightDto> = read { c ->
        c.query("SELECT start_ms, mean_spo2, lowest_spo2, samples, below_usual FROM breathing_nights WHERE start_ms BETWEEN ? AND ? ORDER BY start_ms", fromMs, toMs) {
            BreathingNightDto(it.getLong(1), it.getDouble(2), it.getDouble(3), it.getInt(4), it.getInt(5) != 0)
        }
    }

    // ---- snapshots (protocol 2: the latest coach goals and streaks, the latest breathing summary) ----

    /** Replaces the [kind] snapshot with [json] (always re-encoded from validated DTOs, never raw request text). */
    fun putSnapshot(kind: String, json: String, updatedMs: Long, deviceId: String?) = write { c ->
        c.update(
            "INSERT INTO snapshots(kind, json, updated_ms, device_id) VALUES (?,?,?,?) ON CONFLICT(kind) DO UPDATE SET " +
                "json = excluded.json, updated_ms = excluded.updated_ms, device_id = excluded.device_id",
            kind, json, updatedMs, deviceId,
        )
    }

    /** (json, updatedMs) of the [kind] snapshot, or null. */
    fun snapshot(kind: String): Pair<String, Long>? = read { c ->
        c.query("SELECT json, updated_ms FROM snapshots WHERE kind = ?", kind) { it.getString(1) to it.getLong(2) }.firstOrNull()
    }

    // ---- training (0.9) ----

    /**
     * One transaction: upserts [sessions] and [sets] as [deviceId]'s rows, keyed by the phone's uid; other devices'
     * rows are never touched. Returns (sessions, sets) stored.
     */
    fun syncWorkouts(deviceId: String, sessions: List<WorkoutSessionDto>, sets: List<WorkoutSetDto>): Pair<Int, Int> = transaction { c ->
        c.prepareStatement(
            "INSERT INTO workout_sessions(device_id, ukey, started_ms, ended_ms, program_id, session_id, location, feeling) VALUES (?,?,?,?,?,?,?,?) " +
                "ON CONFLICT(device_id, ukey) DO UPDATE SET started_ms = excluded.started_ms, ended_ms = excluded.ended_ms, " +
                "program_id = excluded.program_id, session_id = excluded.session_id, location = excluded.location, feeling = excluded.feeling",
        ).use { ins ->
            for (w in sessions) ins.bind(deviceId, w.uid, w.startedAt, w.endedAt, w.programId, w.sessionId, w.where, w.feeling).executeUpdate()
        }
        c.prepareStatement(
            "INSERT INTO workout_sets(device_id, ukey, session_ukey, exercise_id, set_index, reps, load_kg, rpe, duration_sec) VALUES (?,?,?,?,?,?,?,?,?) " +
                "ON CONFLICT(device_id, ukey) DO UPDATE SET session_ukey = excluded.session_ukey, exercise_id = excluded.exercise_id, " +
                "set_index = excluded.set_index, reps = excluded.reps, load_kg = excluded.load_kg, rpe = excluded.rpe, duration_sec = excluded.duration_sec",
        ).use { ins ->
            for (x in sets) ins.bind(deviceId, x.uid, x.sessionUid, x.exerciseId, x.setIndex, x.reps, x.loadKg, x.rpe, x.durationSec).executeUpdate()
        }
        sessions.size to sets.size
    }

    /** Removes [deviceId]'s workout [uid] and its sets (a tombstone from that phone); true when the workout existed. */
    fun deleteWorkoutSession(deviceId: String, uid: String): Boolean = transaction { c ->
        c.update("DELETE FROM workout_sets WHERE device_id = ? AND session_ukey = ?", deviceId, uid)
        c.update("DELETE FROM workout_sessions WHERE device_id = ? AND ukey = ?", deviceId, uid) > 0
    }

    fun deleteWorkoutSet(deviceId: String, uid: String): Boolean =
        write { c -> c.update("DELETE FROM workout_sets WHERE device_id = ? AND ukey = ?", deviceId, uid) > 0 }

    /** Workouts that started in [fromMs]..[toMs], oldest first. */
    fun workoutSessions(fromMs: Long, toMs: Long): List<WorkoutSessionDto> = read { c ->
        c.query(
            "SELECT ukey, started_ms, ended_ms, program_id, session_id, location, feeling FROM workout_sessions " +
                "WHERE started_ms BETWEEN ? AND ? ORDER BY started_ms, id", fromMs, toMs,
        ) { WorkoutSessionDto(it.getString(1), it.getLong(2), it.getLong(3), it.getString(4), it.getString(5), it.getString(6), it.getString(7)) }
    }

    /** Sets of the workouts that started in [fromMs]..[toMs], by workout time then set order. */
    fun workoutSets(fromMs: Long, toMs: Long): List<WorkoutSetDto> = read { c ->
        c.query(
            "SELECT x.ukey, x.session_ukey, x.exercise_id, x.set_index, x.reps, x.load_kg, x.rpe, x.duration_sec FROM workout_sets x " +
                "JOIN workout_sessions w ON w.device_id = x.device_id AND w.ukey = x.session_ukey " +
                "WHERE w.started_ms BETWEEN ? AND ? ORDER BY w.started_ms, x.session_ukey, x.set_index, x.id", fromMs, toMs,
        ) { WorkoutSetDto(it.getString(1), it.getString(2), it.getString(3), it.getInt(4), it.getInt(5), it.doubleOrNull(6), it.intOrNull(7), it.intOrNull(8)) }
    }

    fun lastWorkoutMs(): Long? = read { c -> c.query("SELECT MAX(started_ms) FROM workout_sessions") { r -> r.getLong(1).takeUnless { r.wasNull() } }.first() }

    // ---- coach memory (0.9): one shared store keyed by uid ----
    //
    // Every change to a fact or a proposal takes the next value of one server-assigned change sequence ([nextSeq]);
    // phones sync with `since=<seq>`, never with their own clocks.

    /**
     * Stores [f]. A tombstone always wins: once a uid is forgotten nothing can bring it back, whatever the timestamps,
     * and a forgotten [f] is stored (text wiped) even if the store holds a newer edit. Otherwise the newer
     * [MemoryFactDto.updatedAt] wins. True when stored.
     */
    fun upsertMemory(f: MemoryFactDto, deviceId: String?): Boolean = transaction { c ->
        val cur = c.query("SELECT updated_ms, forgotten FROM coach_memory WHERE uid = ?", f.uid) { it.getLong(1) to (it.getInt(2) != 0) }.firstOrNull()
        if (cur != null && cur.second) return@transaction false
        if (cur != null && !f.forgotten && cur.first >= f.updatedAt) return@transaction false
        val updated = if (cur != null && f.forgotten) maxOf(f.updatedAt, cur.first + 1) else f.updatedAt
        if (cur == null && f.forgotten) pruneTombstones(c, deviceId)
        c.update(
            "INSERT INTO coach_memory(uid, text, kind, source, created_ms, updated_ms, forgotten, device_id, seq) VALUES (?,?,?,?,?,?,?,?,?) " +
                "ON CONFLICT(uid) DO UPDATE SET text = excluded.text, kind = excluded.kind, source = excluded.source, " +
                "updated_ms = excluded.updated_ms, forgotten = excluded.forgotten, device_id = excluded.device_id, seq = excluded.seq",
            f.uid, if (f.forgotten) "" else f.text, f.kind, f.source, f.createdAt, updated, f.forgotten, deviceId, nextSeq(c),
        )
        true
    }

    /**
     * Forgets [uid] at [nowMs]: a tombstone with the text wiped. An unknown uid gets a tombstone too, so a delayed
     * re-send of that fact can never create it. True when something was newly forgotten, false when it already was.
     */
    fun forgetMemory(uid: String, nowMs: Long, deviceId: String? = null): Boolean = transaction { c ->
        val cur = c.query("SELECT updated_ms, forgotten FROM coach_memory WHERE uid = ?", uid) { it.getLong(1) to (it.getInt(2) != 0) }.firstOrNull()
        when {
            cur == null -> pruneTombstones(c, deviceId).let { c.update(
                "INSERT INTO coach_memory(uid, text, kind, source, created_ms, updated_ms, forgotten, device_id, seq) VALUES (?, '', ?, ?, ?, ?, 1, ?, ?)",
                uid, MemoryFactDto.OTHER, MemoryFactDto.SOURCE_USER, nowMs, nowMs, deviceId, nextSeq(c),
            ) }
            cur.second -> return@transaction false
            else -> c.update("UPDATE coach_memory SET forgotten = 1, text = '', updated_ms = ?, seq = ? WHERE uid = ?", maxOf(nowMs, cur.first + 1), nextSeq(c), uid)
        }
        true
    }

    /** Forgets every fact; returns how many. */
    fun forgetAllMemory(nowMs: Long): Int = transaction { c ->
        val uids = c.query("SELECT uid, updated_ms FROM coach_memory WHERE forgotten = 0 ORDER BY uid") { it.getString(1) to it.getLong(2) }
        for ((uid, at) in uids) c.update("UPDATE coach_memory SET forgotten = 1, text = '', updated_ms = ?, seq = ? WHERE uid = ?", maxOf(nowMs, at + 1), nextSeq(c), uid)
        uids.size
    }

    /** Facts whose change sequence is above [sinceSeq] (tombstones included), in sequence order, at most [limit]. */
    fun memoryFacts(sinceSeq: Long, limit: Int = 1_000): List<MemoryFactDto> = read { c ->
        c.query("SELECT * FROM coach_memory WHERE seq > ? ORDER BY seq LIMIT ?", sinceSeq, limit) { it.memoryFact() }
    }

    /** At most [limit] active facts, newest first. */
    fun activeMemory(limit: Int): List<MemoryFactDto> = read { c ->
        c.query("SELECT * FROM coach_memory WHERE forgotten = 0 ORDER BY updated_ms DESC, seq DESC LIMIT ?", limit) { it.memoryFact() }
    }

    fun memoryFact(uid: String): MemoryFactDto? = read { c -> c.query("SELECT * FROM coach_memory WHERE uid = ?", uid) { it.memoryFact() }.firstOrNull() }

    /** Active facts last written by [deviceId] (its row cap). */
    fun activeMemoryCount(deviceId: String): Int = read { c -> c.query("SELECT COUNT(*) FROM coach_memory WHERE forgotten = 0 AND device_id = ?", deviceId) { it.getInt(1) }.first() }

    /** The latest memory change sequence, or null before the first fact. */
    fun memorySeq(): Long? = read { c -> c.query("SELECT MAX(seq) FROM coach_memory") { r -> r.getLong(1).takeUnless { r.wasNull() } }.first() }

    // ---- coach proposals (0.9): stored for the phone to decide on; the server never applies them ----

    fun insertProposal(p: ProposalDto, deviceId: String?) = transaction { c ->
        c.update(
            "INSERT INTO coach_proposals(id, kind, summary, big, payload, created_ms, updated_ms, status, origin, device_id, seq) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            p.id, p.kind, p.summary, p.big, p.payload.toString(), p.createdAt, p.updatedAt, p.status, p.origin, deviceId, nextSeq(c),
        )
    }

    fun proposal(id: String): ProposalDto? = read { c -> c.query("SELECT * FROM coach_proposals WHERE id = ?", id) { it.proposal() }.firstOrNull() }

    /** Proposals whose change sequence is above [sinceSeq], in sequence order, at most [limit]; [hidden] kinds are left out. */
    fun proposals(sinceSeq: Long, limit: Int = 500, hidden: Set<String> = emptySet()): List<ProposalDto> = read { c ->
        val kinds = hidden.sorted()
        val notIn = if (kinds.isEmpty()) "" else " AND kind NOT IN (${kinds.joinToString(",") { "?" }})"
        c.query("SELECT * FROM coach_proposals WHERE seq > ?$notIn ORDER BY seq LIMIT ?", sinceSeq, *kinds.toTypedArray(), limit) { it.proposal() }
    }

    /** True when an identical proposal ([kind] and [payload] JSON) is still pending, so a suggestion is never stacked. */
    fun hasPendingProposal(kind: String, payload: String): Boolean = read { c ->
        c.query("SELECT 1 FROM coach_proposals WHERE kind = ? AND payload = ? AND status = ? LIMIT 1", kind, payload, ProposalDto.PENDING) { 1 }.isNotEmpty()
    }

    fun pendingProposalCount(): Int = read { c -> c.query("SELECT COUNT(*) FROM coach_proposals WHERE status = ?", ProposalDto.PENDING) { it.getInt(1) }.first() }

    enum class Ack { CHANGED, UNCHANGED, CONFLICT, UNKNOWN }

    /**
     * Records what the phone did with proposal [id], as one conditional update: PENDING → APPLIED or DECLINED,
     * APPLIED → UNDONE. Repeating the current status is [Ack.UNCHANGED]; any other move is [Ack.CONFLICT].
     */
    fun ackProposal(id: String, status: String, nowMs: Long): Ack = transaction { c ->
        val from = when (status) {
            ProposalDto.APPLIED, ProposalDto.DECLINED -> ProposalDto.PENDING
            ProposalDto.UNDONE -> ProposalDto.APPLIED
            else -> null
        }
        when (c.query("SELECT status FROM coach_proposals WHERE id = ?", id) { it.getString(1) }.firstOrNull()) {
            null -> Ack.UNKNOWN
            status -> Ack.UNCHANGED
            from -> {
                // Conditional on the status read above (one writer, inside this transaction), so a move is never applied twice.
                c.update("UPDATE coach_proposals SET status = ?, updated_ms = MAX(updated_ms + 1, ?), seq = ? WHERE id = ? AND status = ?",
                    status, nowMs, nextSeq(c), id, from)
                Ack.CHANGED
            }
            else -> Ack.CONFLICT
        }
    }

    /** The latest proposal change sequence, or null before the first proposal. */
    fun proposalsSeq(): Long? = read { c -> c.query("SELECT MAX(seq) FROM coach_proposals") { r -> r.getLong(1).takeUnless { r.wasNull() } }.first() }

    /** Every fact (tombstones included) and every proposal, for the dashboard's export. */
    fun allMemory(): List<MemoryFactDto> = read { c -> c.query("SELECT * FROM coach_memory ORDER BY seq") { it.memoryFact() } }
    fun allProposals(): List<ProposalDto> = read { c -> c.query("SELECT * FROM coach_proposals ORDER BY seq") { it.proposal() } }

    /**
     * Makes room for one more tombstone row from [deviceId]: deletes its oldest tombstones (by updated_ms) so at most
     * [maxTombstonesPerDevice] − 1 remain. Only rows with forgotten = 1 written by that device; real facts are never
     * touched. Workout tombstones delete rows outright and create none, so they need no bound.
     */
    private fun pruneTombstones(c: Connection, deviceId: String?) {
        if (deviceId == null) return
        val n = c.query("SELECT COUNT(*) FROM coach_memory WHERE forgotten = 1 AND device_id = ?", deviceId) { it.getInt(1) }.first()
        val excess = n - (maxTombstonesPerDevice - 1)
        if (excess <= 0) return
        c.update(
            "DELETE FROM coach_memory WHERE uid IN (SELECT uid FROM coach_memory WHERE forgotten = 1 AND device_id = ? ORDER BY updated_ms, seq LIMIT ?)",
            deviceId, excess,
        )
    }

    fun tombstoneCount(deviceId: String): Int =
        read { c -> c.query("SELECT COUNT(*) FROM coach_memory WHERE forgotten = 1 AND device_id = ?", deviceId) { it.getInt(1) }.first() }

    /** The next value of the coach change sequence (memory and proposals share it); call inside a write. */
    private fun nextSeq(c: Connection): Long {
        c.update("INSERT INTO seq_counters(name, value) VALUES ('coach', 1) ON CONFLICT(name) DO UPDATE SET value = value + 1")
        return c.query("SELECT value FROM seq_counters WHERE name = 'coach'") { it.getLong(1) }.first()
    }

    // ---- proof judgements (0.9 modes): the verdict only, never the photo ----

    fun insertProofJudgement(j: ProofJudgementRow) = write { c ->
        c.update(
            "INSERT INTO proof_judgements(device_id, at_ms, kind, judged, verdict, confidence, model) VALUES (?,?,?,?,?,?,?)",
            j.deviceId, j.atMs, j.kind, j.judged, j.verdict, j.confidence, j.model,
        )
    }

    /** Judgements made in [fromMs]..[toMs], oldest first. */
    fun proofJudgements(fromMs: Long, toMs: Long): List<ProofJudgementRow> = read { c ->
        c.query(
            "SELECT device_id, at_ms, kind, judged, verdict, confidence, model FROM proof_judgements WHERE at_ms BETWEEN ? AND ? ORDER BY at_ms, id",
            fromMs, toMs,
        ) { ProofJudgementRow(it.getString(1), it.getLong(2), it.getString(3), it.getInt(4) != 0, it.getString(5), it.getDouble(6), it.getString(7)) }
    }

    // ---- behaviour record (0.9 modes, insights scope): append-only, keyed by the phone's uid ----

    /** Stores [events] as [deviceId]'s; a uid already stored is left as it was (ingest is idempotent). Returns rows added. */
    fun insertInsights(deviceId: String?, events: List<InsightEventDto>): Int = transaction { c ->
        c.prepareStatement("INSERT INTO insight_events(uid, device_id, at_ms, kind, mode, attrs) VALUES (?,?,?,?,?,?) ON CONFLICT(uid) DO NOTHING").use { ins ->
            events.sumOf { e -> ins.bind(e.uid, deviceId, e.atMs, e.kind, e.mode, e.attrs.toString()).executeUpdate() }
        }
    }

    /** Events at [fromMs]..[toMs], oldest first. */
    fun insightEvents(fromMs: Long, toMs: Long): List<InsightRow> = read { c ->
        c.query("SELECT uid, device_id, at_ms, kind, mode, attrs FROM insight_events WHERE at_ms BETWEEN ? AND ? ORDER BY at_ms, uid", fromMs, toMs) {
            InsightRow(it.getString(2), InsightEventDto(it.getString(1), it.getLong(3), it.getString(4), it.getString(5), Json.parseToJsonElement(it.getString(6)).jsonObject))
        }
    }

    fun insightCount(): Int = read { c -> c.query("SELECT COUNT(*) FROM insight_events") { it.getInt(1) }.first() }

    // ---- access log ----

    fun appendAccessLog(atMs: Long, actor: String, action: String, detail: String, rows: Int) = write { c ->
        c.update("INSERT INTO access_log(at_ms, actor, action, detail, rows) VALUES (?,?,?,?,?)", atMs, actor, action, detail, rows)
    }

    /** Newest first. */
    fun accessLog(limit: Int, sinceMs: Long = 0): List<AccessLogEntry> = read { c ->
        c.query("SELECT at_ms, actor, action, detail, rows FROM access_log WHERE at_ms >= ? ORDER BY at_ms DESC, id DESC LIMIT ?",
            sinceMs, limit.coerceIn(0, 10_000)) {
            AccessLogEntry(it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getInt(5))
        }
    }

    /** Newest first, [limit] rows after skipping [offset]. */
    fun accessLogPage(limit: Int, offset: Int): List<AccessLogEntry> = read { c ->
        c.query("SELECT at_ms, actor, action, detail, rows FROM access_log ORDER BY at_ms DESC, id DESC LIMIT ? OFFSET ?",
            limit.coerceIn(0, 10_000), offset.coerceAtLeast(0)) {
            AccessLogEntry(it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getInt(5))
        }
    }

    /** Streams the whole access log, oldest first, to [block] without loading it all; returns the count. */
    fun forEachAccessLog(block: (AccessLogEntry) -> Unit): Int = read { c ->
        var n = 0
        c.prepareStatement("SELECT at_ms, actor, action, detail, rows FROM access_log ORDER BY at_ms, id").use { st ->
            st.fetchSize = 1_000
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    block(AccessLogEntry(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5)))
                    n++
                }
            }
        }
        n
    }

    fun accessLogCount(sinceMs: Long = 0): Int = read { c ->
        c.query("SELECT COUNT(*) FROM access_log WHERE at_ms >= ?", sinceMs) { it.getInt(1) }.first()
    }

    // ---- settings ----

    fun getSetting(key: String): String? =
        read { c -> c.query("SELECT value FROM settings WHERE key = ?", key) { it.getString(1) }.firstOrNull() }

    fun putSetting(key: String, value: String) = write { c ->
        c.update("INSERT INTO settings(key, value) VALUES (?,?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", key, value)
    }

    fun deleteSetting(key: String) = write { c -> c.update("DELETE FROM settings WHERE key = ?", key) }

    /**
     * First-run setup in one transaction: when no admin password exists yet and [codeHash] equals the pending,
     * unexpired setup code's hash, stores [adminHash] and deletes the code. Concurrent attempts yield one winner.
     */
    fun completeSetup(codeHash: String, nowMs: Long, adminHash: String): SetupCode.Outcome = transaction { c ->
        fun get(k: String) = c.query("SELECT value FROM settings WHERE key = ?", k) { it.getString(1) }.firstOrNull()
        if (get(Settings.ADMIN_HASH) != null) return@transaction SetupCode.Outcome.ALREADY_SET_UP
        val stored = get(Settings.SETUP_CODE_HASH)
        val expires = get(Settings.SETUP_CODE_EXPIRES)?.toLongOrNull()
        val match = stored != null && expires != null && nowMs < expires &&
            java.security.MessageDigest.isEqual(stored.toByteArray(), codeHash.toByteArray())
        if (!match) return@transaction SetupCode.Outcome.BAD_CODE
        c.update("INSERT INTO settings(key, value) VALUES (?,?)", Settings.ADMIN_HASH, adminHash)
        c.update("DELETE FROM settings WHERE key IN (?, ?)", Settings.SETUP_CODE_HASH, Settings.SETUP_CODE_EXPIRES)
        SetupCode.Outcome.DONE
    }

    // ---- plumbing ----

    private fun open(): Connection {
        val cfg = SQLiteConfig().apply {
            setJournalMode(SQLiteConfig.JournalMode.WAL)
            enforceForeignKeys(true)
            setBusyTimeout(5_000)
            setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
        }
        return cfg.createConnection(url)
    }

    private fun <T> write(block: (Connection) -> T): T = writeLock.withLock { block(writer) }

    private fun <T> transaction(block: (Connection) -> T): T = writeLock.withLock {
        writer.autoCommit = false
        try {
            block(writer).also { writer.commit() }
        } catch (e: Throwable) {
            writer.rollback()
            throw e
        } finally {
            writer.autoCommit = true
        }
    }

    private fun <T> read(block: (Connection) -> T): T = open().use(block)

    private fun createPrivateFile(path: Path) {
        Files.createDirectories(path.toAbsolutePath().parent)
        val posix = path.fileSystem.supportedFileAttributeViews().contains("posix")
        if (!Files.exists(path)) {
            if (posix) Files.createFile(path, PosixFilePermissions.asFileAttribute(ServerHome.FILE_PERMS)) else Files.createFile(path)
        }
        tightenIfPosix(path)
    }

    private fun tightenIfPosix(path: Path) {
        if (path.fileSystem.supportedFileAttributeViews().contains("posix") && Files.exists(path)) {
            Files.setPosixFilePermissions(path, ServerHome.FILE_PERMS)
        }
    }

    companion object {
        /** Metrics whose stored value is raised when a larger value arrives for the same timestamp (as in the app). */
        val MAX_WINS = setOf("STEPS", "DISTANCE_M", "CALORIES_KCAL", "STEPS_DAY_TOTAL")

        const val SCHEMA_VERSION = 5

        /** Memory tombstones kept per device (DELETE of unknown uids and forgotten facts pushed in ingest). */
        const val MAX_TOMBSTONES_PER_DEVICE = 2_000

        /** The tables schema v5 added (0.9 coach platform). */
        val V5_TABLES = listOf("workout_sets", "workout_sessions", "coach_memory", "coach_proposals", "seq_counters")

        /** Tables the 0.9 modes build added to schema v5 (additive, `IF NOT EXISTS`). */
        val V5_MODE_TABLES = listOf("proof_judgements", "insight_events")

        /** A weigh-in's per-device key: the phone's uid, else its row id, else its time. */
        fun weighInKey(w: WeighInDto): String = w.uid ?: w.localId?.let { "local:$it" } ?: "t:${w.epochMs}"

        /** A food entry's per-device key: the phone's uid, else its row id, else its time and name. */
        fun foodKey(e: FoodEntryDto): String = e.uid ?: e.localId?.let { "local:$it" } ?: "t:${e.atMs}:${e.name}"

        private val SCHEMA = listOf(
            """CREATE TABLE IF NOT EXISTS devices(
                id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE, scopes TEXT NOT NULL,
                created_ms INTEGER NOT NULL, last_seen_ms INTEGER, revoked INTEGER NOT NULL DEFAULT 0)""",
            """CREATE TABLE IF NOT EXISTS pair_tokens(
                token_hash TEXT PRIMARY KEY, expires_ms INTEGER NOT NULL, used INTEGER NOT NULL DEFAULT 0)""",
            """CREATE TABLE IF NOT EXISTS agent_tokens(
                id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE, scopes TEXT NOT NULL,
                created_ms INTEGER NOT NULL, revoked INTEGER NOT NULL DEFAULT 0)""",
            """CREATE TABLE IF NOT EXISTS samples(
                metric TEXT NOT NULL, epoch_ms INTEGER NOT NULL, value REAL NOT NULL, source TEXT NOT NULL,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, UNIQUE(metric, epoch_ms))""",
            """CREATE TABLE IF NOT EXISTS sleep_sessions(
                start_ms INTEGER PRIMARY KEY, end_ms INTEGER NOT NULL,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL)""",
            """CREATE TABLE IF NOT EXISTS sleep_segments(
                session_start_ms INTEGER NOT NULL REFERENCES sleep_sessions(start_ms) ON DELETE CASCADE,
                stage TEXT NOT NULL, start_ms INTEGER NOT NULL, duration_sec INTEGER NOT NULL,
                UNIQUE(session_start_ms, start_ms))""",
            """CREATE TABLE IF NOT EXISTS device_info(
                device_id TEXT PRIMARY KEY REFERENCES devices(id) ON DELETE CASCADE, ring_id INTEGER NOT NULL,
                firmware TEXT NOT NULL, battery INTEGER NOT NULL, at_ms INTEGER NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS access_log(
                id INTEGER PRIMARY KEY AUTOINCREMENT, at_ms INTEGER NOT NULL, actor TEXT NOT NULL,
                action TEXT NOT NULL, detail TEXT NOT NULL, rows INTEGER NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS access_log_at ON access_log(at_ms)",
            "CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            // v3 (protocol 2): body, nutrition, coach and breathing. Additive only.
            """CREATE TABLE IF NOT EXISTS weigh_ins(
                id INTEGER PRIMARY KEY AUTOINCREMENT, epoch_ms INTEGER NOT NULL, weight_kg REAL NOT NULL, impedance_ohm INTEGER,
                vendor_bmi REAL, vendor_fat_pct REAL, source TEXT NOT NULL, offline INTEGER NOT NULL DEFAULT 0,
                est_model TEXT, est_fat_method TEXT, bmi REAL, fat_pct REAL, fat_mass_kg REAL, fat_free_mass_kg REAL,
                water_pct REAL, muscle_mass_kg REAL, bmr_kcal REAL, waist_to_height REAL,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL)""",
            "CREATE INDEX IF NOT EXISTS weigh_ins_at ON weigh_ins(epoch_ms)",
            """CREATE TABLE IF NOT EXISTS waist_checkins(
                day INTEGER PRIMARY KEY, cm REAL NOT NULL, device_id TEXT REFERENCES devices(id) ON DELETE SET NULL)""",
            """CREATE TABLE IF NOT EXISTS food_entries(
                id INTEGER PRIMARY KEY AUTOINCREMENT, day INTEGER NOT NULL, at_ms INTEGER NOT NULL, meal TEXT NOT NULL,
                name TEXT NOT NULL, portion TEXT NOT NULL, kcal INTEGER, protein_g REAL, carbs_g REAL, fat_g REAL,
                water_ml INTEGER, source TEXT NOT NULL, grams REAL, grams_basis TEXT, estimated_grams REAL,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL)""",
            "CREATE INDEX IF NOT EXISTS food_entries_day ON food_entries(day)",
            """CREATE TABLE IF NOT EXISTS coach_completions(
                kind TEXT NOT NULL, day INTEGER NOT NULL, at_ms INTEGER NOT NULL, UNIQUE(kind, day))""",
            """CREATE TABLE IF NOT EXISTS breathing_nights(
                start_ms INTEGER PRIMARY KEY, mean_spo2 REAL NOT NULL, lowest_spo2 REAL NOT NULL, samples INTEGER NOT NULL,
                below_usual INTEGER NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS snapshots(
                kind TEXT PRIMARY KEY, json TEXT NOT NULL, updated_ms INTEGER NOT NULL,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL)""",
            // v5 (0.9 coach platform): training per device (keyed by the phone's uid), shared coach memory, proposals.
            """CREATE TABLE IF NOT EXISTS workout_sessions(
                id INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, ukey TEXT NOT NULL,
                started_ms INTEGER NOT NULL, ended_ms INTEGER NOT NULL, program_id TEXT, session_id TEXT, location TEXT NOT NULL,
                feeling TEXT, UNIQUE(device_id, ukey))""",
            "CREATE INDEX IF NOT EXISTS workout_sessions_at ON workout_sessions(started_ms)",
            """CREATE TABLE IF NOT EXISTS workout_sets(
                id INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, ukey TEXT NOT NULL,
                session_ukey TEXT NOT NULL, exercise_id TEXT NOT NULL, set_index INTEGER NOT NULL, reps INTEGER NOT NULL,
                load_kg REAL, rpe INTEGER, duration_sec INTEGER, UNIQUE(device_id, ukey))""",
            "CREATE INDEX IF NOT EXISTS workout_sets_session ON workout_sets(device_id, session_ukey)",
            """CREATE TABLE IF NOT EXISTS coach_memory(
                uid TEXT PRIMARY KEY, text TEXT NOT NULL, kind TEXT NOT NULL, source TEXT NOT NULL, created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL, forgotten INTEGER NOT NULL DEFAULT 0,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, seq INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX IF NOT EXISTS coach_memory_updated ON coach_memory(updated_ms)",
            """CREATE TABLE IF NOT EXISTS coach_proposals(
                id TEXT PRIMARY KEY, kind TEXT NOT NULL, summary TEXT NOT NULL, big INTEGER NOT NULL, payload TEXT NOT NULL,
                created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL, status TEXT NOT NULL, origin TEXT NOT NULL,
                device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, seq INTEGER NOT NULL DEFAULT 0)""",
            "CREATE TABLE IF NOT EXISTS seq_counters(name TEXT PRIMARY KEY, value INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS coach_proposals_updated ON coach_proposals(updated_ms)",
            // v5, 0.9 modes (additive): proof judgements (never the photo) and the behaviour record (insights scope).
            """CREATE TABLE IF NOT EXISTS proof_judgements(
                id INTEGER PRIMARY KEY AUTOINCREMENT, device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, at_ms INTEGER NOT NULL,
                kind TEXT NOT NULL, judged INTEGER NOT NULL, verdict TEXT NOT NULL, confidence REAL NOT NULL, model TEXT)""",
            "CREATE INDEX IF NOT EXISTS proof_judgements_at ON proof_judgements(at_ms)",
            """CREATE TABLE IF NOT EXISTS insight_events(
                uid TEXT PRIMARY KEY, device_id TEXT REFERENCES devices(id) ON DELETE SET NULL, at_ms INTEGER NOT NULL,
                kind TEXT NOT NULL, mode TEXT NOT NULL, attrs TEXT NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS insight_events_at ON insight_events(at_ms)",
        )
    }
}

private val Boolean.int get() = if (this) 1 else 0

private fun Set<String>.joinScopes() = sorted().joinToString(",")
private fun String.splitScopes(): Set<String> = split(',').filter { it.isNotBlank() }.toSet()

private fun PreparedStatement.bind(vararg args: Any?): PreparedStatement {
    args.forEachIndexed { i, a ->
        val idx = i + 1
        when (a) {
            null -> setNull(idx, Types.NULL)
            is String -> setString(idx, a)
            is Int -> setInt(idx, a)
            is Long -> setLong(idx, a)
            is Double -> setDouble(idx, a)
            is Boolean -> setInt(idx, a.int)
            else -> throw IllegalArgumentException("unsupported SQL parameter type ${a::class}")
        }
    }
    return this
}

private fun Connection.update(sql: String, vararg args: Any?): Int = prepareStatement(sql).use { it.bind(*args).executeUpdate() }

private fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { st ->
        st.bind(*args).executeQuery().use { rs ->
            val out = ArrayList<T>()
            while (rs.next()) out += map(rs)
            out
        }
    }

private fun ResultSet.device() = DeviceRow(
    id = getString("id"), name = getString("name"), tokenHash = getString("token_hash"),
    scopes = getString("scopes").splitScopes(), createdMs = getLong("created_ms"),
    lastSeenMs = getLong("last_seen_ms").takeUnless { wasNull() }, revoked = getInt("revoked") != 0,
    zone = getString("zone"),
)

private fun ResultSet.intOrNull(i: Int): Int? = getInt(i).takeUnless { wasNull() }
private fun ResultSet.doubleOrNull(i: Int): Double? = getDouble(i).takeUnless { wasNull() }
private fun ResultSet.doubleOrNull(col: String): Double? = getDouble(col).takeUnless { wasNull() }

private fun ResultSet.weighIn(): WeighInDto {
    val model = getString("est_model")
    val est = if (model == null) null else BodyEstimatesDto(
        model = model, fatMethod = getString("est_fat_method").orEmpty(), bmi = getDouble("bmi"), fatPct = getDouble("fat_pct"),
        fatMassKg = getDouble("fat_mass_kg"), fatFreeMassKg = getDouble("fat_free_mass_kg"), waterPct = getDouble("water_pct"),
        muscleMassKg = doubleOrNull("muscle_mass_kg"), bmrKcal = getDouble("bmr_kcal"), waistToHeight = doubleOrNull("waist_to_height"),
    )
    return WeighInDto(
        epochMs = getLong("epoch_ms"), weightKg = getDouble("weight_kg"), impedanceOhm = getInt("impedance_ohm").takeUnless { wasNull() },
        vendorBmi = doubleOrNull("vendor_bmi"), vendorFatPct = doubleOrNull("vendor_fat_pct"), source = getString("source"),
        offline = getInt("offline") != 0, estimates = est,
    )
}

private fun ResultSet.memoryFact() = MemoryFactDto(
    uid = getString("uid"), text = getString("text"), kind = getString("kind"), source = getString("source"),
    createdAt = getLong("created_ms"), updatedAt = getLong("updated_ms"), forgotten = getInt("forgotten") != 0, seq = getLong("seq"),
)

private fun ResultSet.proposal() = ProposalDto(
    id = getString("id"), kind = getString("kind"), summary = getString("summary"), big = getInt("big") != 0,
    payload = Json.parseToJsonElement(getString("payload")).jsonObject, createdAt = getLong("created_ms"),
    status = getString("status"), updatedAt = getLong("updated_ms"), origin = getString("origin"), seq = getLong("seq"),
)

private fun ResultSet.agentToken() = AgentTokenRow(
    id = getString("id"), name = getString("name"), tokenHash = getString("token_hash"),
    scopes = getString("scopes").splitScopes(), createdMs = getLong("created_ms"), revoked = getInt("revoked") != 0,
)
