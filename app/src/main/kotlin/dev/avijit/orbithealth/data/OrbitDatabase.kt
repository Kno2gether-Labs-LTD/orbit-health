package dev.avijit.orbithealth.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        SampleEntity::class, SleepSessionEntity::class, SleepSegmentEntity::class, WorkoutEntity::class,
        NetworkLogEntity::class, SleepEstimateEntity::class, BodyMeasurementEntity::class,
        FoodEntryEntity::class, FoodFavouriteEntity::class, ActionCompletionEntity::class, StreakEntity::class,
        SyncTombstoneEntity::class, UnassignedWeighInEntity::class,
        // v9 (0.9 coach platform)
        ProgramEntity::class, WorkoutSessionEntity::class, WorkoutSetEntity::class, ProposalEntity::class,
        CoachMemoryEntity::class, CheckInEntity::class, ExternalSampleEntity::class,
        // v9 (0.9 coach modes, places and the behaviour record). v9 is installed on a phone with real data: never change it.
        CoachModeEntity::class, PlaceEntity::class, MachineSettingEntity::class, BusyEventEntity::class,
        ProofEntity::class, InsightEventEntity::class, DietPrefsEntity::class,
        // v10 (0.10 cycle, partner sharing, pregnancy and ring battery)
        CycleDayEntity::class, CycleStateEntity::class, PartnerLinkEntity::class, RingBatteryEntity::class,
    ],
    version = OrbitDatabase.VERSION,
    exportSchema = true, // schema JSON lives in app/schemas; keep every version for migrations
)
abstract class OrbitDatabase : RoomDatabase() {
    abstract fun sampleDao(): SampleDao
    abstract fun sleepDao(): SleepDao
    abstract fun workoutDao(): WorkoutDao
    abstract fun networkLogDao(): NetworkLogDao
    abstract fun sleepEstimateDao(): SleepEstimateDao
    abstract fun bodyMeasurementDao(): BodyMeasurementDao
    abstract fun foodDao(): FoodDao
    abstract fun coachDao(): CoachDao
    abstract fun tombstoneDao(): TombstoneDao
    abstract fun unassignedWeighInDao(): UnassignedWeighInDao
    abstract fun trainingDao(): TrainingDao
    abstract fun proposalDao(): ProposalDao
    abstract fun memoryDao(): MemoryDao
    abstract fun checkInDao(): CheckInDao
    abstract fun externalSampleDao(): ExternalSampleDao
    abstract fun coachModeDao(): CoachModeDao
    abstract fun placeDao(): PlaceDao
    abstract fun proofDao(): ProofDao
    abstract fun insightDao(): InsightDao
    abstract fun dietPrefsDao(): DietPrefsDao
    abstract fun cycleDao(): CycleDao
    abstract fun ringBatteryDao(): RingBatteryDao

    companion object {
        /** Production: SQLCipher-encrypted with the Keystore-wrapped [DbKey]. */
        fun open(context: Context): OrbitDatabase {
            System.loadLibrary("sqlcipher")
            val app = context.applicationContext
            return Room.databaseBuilder(app, OrbitDatabase::class.java, "orbit.db")
                .openHelperFactory(SupportOpenHelperFactory(DbKey.get(app)))
                .addMigrations(*MIGRATIONS)
                .build()
        }

        /** v2 (Orbit Server): the `network_log` table. Health data tables are untouched. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `network_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`atMs` INTEGER NOT NULL, `host` TEXT NOT NULL, `purpose` TEXT NOT NULL, " +
                        "`bytesUp` INTEGER NOT NULL, `bytesDown` INTEGER NOT NULL, `ok` INTEGER NOT NULL)",
                )
            }
        }

        /** v3 (estimated sleep): the `sleep_estimates` table. Existing tables are untouched. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sleep_estimates` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `status` TEXT NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, " +
                        "`detectedStartMs` INTEGER NOT NULL, `detectedEndMs` INTEGER NOT NULL, `lowestHr` INTEGER, " +
                        "`lowestSpo2` INTEGER, `confidence` REAL NOT NULL, `createdAtMs` INTEGER NOT NULL, `decidedAtMs` INTEGER)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sleep_estimates_endMs` ON `sleep_estimates` (`endMs`)")
            }
        }

        /** v4 (body-composition scales): the `body_measurements` table. Existing tables are untouched. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `body_measurements` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`timestampMs` INTEGER NOT NULL, `weightKg` REAL NOT NULL, `impedanceOhm` INTEGER, `vendorBmi` REAL, " +
                        "`vendorFatPct` REAL, `source` TEXT NOT NULL, `deviceId` TEXT, `slot` INTEGER, " +
                        "`isOffline` INTEGER NOT NULL, `memberId` TEXT)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_body_measurements_timestampMs` ON `body_measurements` (`timestampMs`)")
            }
        }

        /**
         * v5 (coach): the food log (`food_entries`, `food_favourites`) and Today's plan (`action_completions`,
         * `streaks`). Goals and reminders live in settings. Existing tables are untouched.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `food_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`day` INTEGER NOT NULL, `atMs` INTEGER NOT NULL, `meal` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`portion` TEXT NOT NULL, `kcal` INTEGER, `proteinG` REAL, `carbsG` REAL, `fatG` REAL, " +
                        "`waterMl` INTEGER, `barcode` TEXT)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_entries_day` ON `food_entries` (`day`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_food_entries_atMs` ON `food_entries` (`atMs`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `food_favourites` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `portion` TEXT NOT NULL, `kcal` INTEGER, `proteinG` REAL, `carbsG` REAL, " +
                        "`fatG` REAL, `createdAtMs` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_food_favourites_name_portion` ON `food_favourites` (`name`, `portion`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `action_completions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `day` INTEGER NOT NULL, `atMs` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_action_completions_kind_day` ON `action_completions` (`kind`, `day`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `streaks` (`kind` TEXT NOT NULL, `current` INTEGER NOT NULL, " +
                        "`best` INTEGER NOT NULL, `lastDay` INTEGER NOT NULL, PRIMARY KEY(`kind`))",
                )
            }
        }

        /**
         * v6 (photo estimates): `food_entries` gains `source` (MANUAL, BARCODE for rows with a barcode, PHOTO_ESTIMATE),
         * `grams`, `gramsBasis` and `estimatedGrams`. Every existing row is kept.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `food_entries` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'MANUAL'")
                db.execSQL("ALTER TABLE `food_entries` ADD COLUMN `grams` REAL")
                db.execSQL("ALTER TABLE `food_entries` ADD COLUMN `gramsBasis` TEXT")
                db.execSQL("ALTER TABLE `food_entries` ADD COLUMN `estimatedGrams` REAL")
                db.execSQL("UPDATE `food_entries` SET `source` = 'BARCODE' WHERE `barcode` IS NOT NULL")
            }
        }

        /**
         * v7 (per-phone keys for the server push): `body_measurements` and `food_entries` gain a `uid` (filled with a
         * random 32-hex id for every existing row), and the `sync_tombstones` table holds deletions until the server
         * acknowledges them. Every existing row is kept.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (t in listOf("body_measurements", "food_entries")) {
                    db.execSQL("ALTER TABLE `$t` ADD COLUMN `uid` TEXT NOT NULL DEFAULT ''")
                    db.execSQL("UPDATE `$t` SET `uid` = lower(hex(randomblob(16))) WHERE `uid` = ''")
                }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sync_tombstones` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `uid` TEXT NOT NULL, `deletedAtMs` INTEGER NOT NULL)",
                )
            }
        }

        /**
         * v8 (scale multi-user): the `unassigned_weigh_ins` table, for stored scale records that didn't fit the owner's
         * weight, and the "Not me" tombstones that keep them from coming back. Existing tables are untouched.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `unassigned_weigh_ins` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`timestampMs` INTEGER NOT NULL, `weightKg` REAL NOT NULL, `impedanceOhm` INTEGER, `vendorBmi` REAL, " +
                        "`vendorFatPct` REAL, `deviceId` TEXT, `slot` INTEGER, `status` TEXT NOT NULL, " +
                        "`receivedAtMs` INTEGER NOT NULL, `decidedAtMs` INTEGER)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_unassigned_weigh_ins_timestampMs` ON `unassigned_weigh_ins` (`timestampMs`)")
            }
        }

        /**
         * v9 (0.9 coach platform): programmes, workouts and sets, proposals, the coach's memory, daily check-ins and
         * the canonical store for non-ring readings (`external_samples`). Existing tables are untouched.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in V9_SQL) db.execSQL(sql)
            }
        }

        /**
         * v10 (0.10): cycle days and settings, partner links and ring battery readings. If the "I'm pregnant" switch is
         * on, or its value can't be read, protection starts on. Existing tables are untouched.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in V10_SQL) db.execSQL(sql)
                db.execSQL(
                    "INSERT INTO `cycle_state` (`id`, `enabled`, `goal`, `fertileEstimates`, `paused`, `periodReminder`, " +
                        "`coachConsent`, `suggestionDismissed`, `dueFromScan`, `careMode`, `exerciseCleared`, `dismissedPrompts`) " +
                        "SELECT 1, 0, 'TRACK', 0, 0, 0, 0, 0, 0, " +
                        "EXISTS (SELECT 1 FROM `coach_mode` WHERE `id` = 1 AND (typeof(`pregnant`) != 'integer' OR `pregnant` != 0)), 0, ''",
                )
            }
        }

        /** The current schema version (tests assert migrations land here). */
        const val VERSION = 10

        /** Every schema step; never destructive (this database is the only copy of the user's history). */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)

        /** Tests: unencrypted in-memory database. */
        fun inMemory(context: Context): OrbitDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, OrbitDatabase::class.java).build()
    }
}

/** MIGRATION_8_9's statements: exactly the createSql of the exported v9 schema (9.json) for the new tables. */
internal val V9_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `programs` (`id` TEXT NOT NULL, `json` TEXT NOT NULL, `version` INTEGER NOT NULL, `active` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_programs_active` ON `programs` (`active`)",
    "CREATE TABLE IF NOT EXISTS `workout_sessions` (`uid` TEXT NOT NULL, `programId` TEXT, `sessionId` TEXT, `name` TEXT NOT NULL, `place` TEXT NOT NULL, `startedAtMs` INTEGER NOT NULL, `endedAtMs` INTEGER, `feeling` TEXT, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`uid`))",
    "CREATE INDEX IF NOT EXISTS `index_workout_sessions_startedAtMs` ON `workout_sessions` (`startedAtMs`)",
    "CREATE INDEX IF NOT EXISTS `index_workout_sessions_updatedAtMs` ON `workout_sessions` (`updatedAtMs`)",
    "CREATE TABLE IF NOT EXISTS `workout_sets` (`uid` TEXT NOT NULL, `sessionUid` TEXT NOT NULL, `exerciseId` TEXT NOT NULL, `setIndex` INTEGER NOT NULL, `reps` INTEGER NOT NULL, `loadKg` REAL, `rpe` INTEGER, `durationSec` INTEGER, `loggedAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `note` TEXT, PRIMARY KEY(`uid`))",
    "CREATE INDEX IF NOT EXISTS `index_workout_sets_sessionUid` ON `workout_sets` (`sessionUid`)",
    "CREATE INDEX IF NOT EXISTS `index_workout_sets_exerciseId_loggedAtMs` ON `workout_sets` (`exerciseId`, `loggedAtMs`)",
    "CREATE INDEX IF NOT EXISTS `index_workout_sets_updatedAtMs` ON `workout_sets` (`updatedAtMs`)",
    "CREATE TABLE IF NOT EXISTS `proposals` (`id` TEXT NOT NULL, `json` TEXT NOT NULL, `kind` TEXT NOT NULL, `summary` TEXT NOT NULL, `big` INTEGER NOT NULL, `status` TEXT NOT NULL, `source` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `appliedPreImageJson` TEXT, `appliedVersion` INTEGER, `ackPending` TEXT, `appliedProgramId` TEXT, PRIMARY KEY(`id`))",
    "CREATE INDEX IF NOT EXISTS `index_proposals_status` ON `proposals` (`status`)",
    "CREATE INDEX IF NOT EXISTS `index_proposals_createdAtMs` ON `proposals` (`createdAtMs`)",
    "CREATE TABLE IF NOT EXISTS `coach_memory` (`uid` TEXT NOT NULL, `text` TEXT NOT NULL, `kind` TEXT NOT NULL, `source` TEXT NOT NULL, `forgotten` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `dirty` INTEGER NOT NULL, `seq` INTEGER NOT NULL, PRIMARY KEY(`uid`))",
    "CREATE INDEX IF NOT EXISTS `index_coach_memory_forgotten_updatedAtMs` ON `coach_memory` (`forgotten`, `updatedAtMs`)",
    "CREATE TABLE IF NOT EXISTS `checkins` (`day` INTEGER NOT NULL, `mood` TEXT, `soreness` INTEGER, `notes` TEXT, `updatedAtMs` INTEGER NOT NULL, `feeling` TEXT, `pain` INTEGER NOT NULL, PRIMARY KEY(`day`))",
    "CREATE TABLE IF NOT EXISTS `external_samples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `metric` TEXT NOT NULL, `epochMs` INTEGER NOT NULL, `endMs` INTEGER, `minute` INTEGER NOT NULL, `value` REAL NOT NULL, `source` TEXT NOT NULL)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_external_samples_metric_epochMs_source` ON `external_samples` (`metric`, `epochMs`, `source`)",
    "CREATE INDEX IF NOT EXISTS `index_external_samples_metric_minute` ON `external_samples` (`metric`, `minute`)",
    "CREATE TABLE IF NOT EXISTS `coach_mode` (`id` INTEGER NOT NULL, `stateJson` TEXT, `pregnant` INTEGER NOT NULL, `eatingDisorderHistory` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `lastEvaluated` TEXT, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `places` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `kind` TEXT NOT NULL, `kit` TEXT NOT NULL, `usualHour` INTEGER, `usualMinutes` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `lastMinutes` INTEGER, `lastUnavailable` TEXT, `lastBusy` INTEGER NOT NULL, `lastUsedAtMs` INTEGER, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `machine_settings` (`placeId` TEXT NOT NULL, `exerciseId` TEXT NOT NULL, `text` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`placeId`, `exerciseId`))",
    "CREATE TABLE IF NOT EXISTS `busy_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `placeId` TEXT NOT NULL, `station` TEXT NOT NULL, `atMs` INTEGER NOT NULL, `choice` TEXT)",
    "CREATE INDEX IF NOT EXISTS `index_busy_events_placeId_atMs` ON `busy_events` (`placeId`, `atMs`)",
    "CREATE TABLE IF NOT EXISTS `proofs` (`uid` TEXT NOT NULL, `date` TEXT NOT NULL, `meal` TEXT NOT NULL, `kind` TEXT NOT NULL, `judged` INTEGER NOT NULL, `verdict` TEXT NOT NULL, `confidence` REAL NOT NULL, `grams` INTEGER, `readingGrams` INTEGER, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`uid`))",
    "CREATE INDEX IF NOT EXISTS `index_proofs_date` ON `proofs` (`date`)",
    "CREATE TABLE IF NOT EXISTS `insight_events` (`uid` TEXT NOT NULL, `atMs` INTEGER NOT NULL, `kind` TEXT NOT NULL, `mode` TEXT NOT NULL, `attrsJson` TEXT NOT NULL, `synced` INTEGER NOT NULL, PRIMARY KEY(`uid`))",
    "CREATE INDEX IF NOT EXISTS `index_insight_events_synced_atMs` ON `insight_events` (`synced`, `atMs`)",
    "CREATE INDEX IF NOT EXISTS `index_insight_events_atMs` ON `insight_events` (`atMs`)",
    "CREATE TABLE IF NOT EXISTS `diet_prefs` (`id` INTEGER NOT NULL, `cuisines` TEXT NOT NULL, `cuisineOther` TEXT NOT NULL, `rules` TEXT NOT NULL, `allergies` TEXT NOT NULL, `loved` TEXT NOT NULL, `avoided` TEXT NOT NULL, `mealTimes` TEXT NOT NULL, `factUids` TEXT NOT NULL, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
)

/** MIGRATION_9_10's new tables: exactly the createSql of the exported v10 schema (10.json). */
internal val V10_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `cycle_days` (`day` INTEGER NOT NULL, `flow` TEXT, `symptoms` TEXT NOT NULL, `bleedingBetween` INTEGER NOT NULL, `test` TEXT, `temperatureC` REAL, `note` TEXT, PRIMARY KEY(`day`))",
    "CREATE TABLE IF NOT EXISTS `cycle_state` (`id` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, `goal` TEXT NOT NULL, `tryingSince` INTEGER, `usualLength` INTEGER, `declaredLastStart` INTEGER, `fertileEstimates` INTEGER NOT NULL, `ignoreBefore` INTEGER, `pregnancyEndedOn` INTEGER, `paused` INTEGER NOT NULL, `periodReminder` INTEGER NOT NULL, `coachConsent` INTEGER NOT NULL, `suggestionDismissed` INTEGER NOT NULL, `dueDay` INTEGER, `dueFromScan` INTEGER NOT NULL, `careMode` INTEGER NOT NULL, `exerciseCleared` INTEGER NOT NULL, `dismissedPrompts` TEXT NOT NULL, `reminderSentFor` INTEGER, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `partner_links` (`role` TEXT NOT NULL, `linkId` BLOB NOT NULL, `secretKey` BLOB NOT NULL, `name` TEXT NOT NULL, `confirmed` INTEGER NOT NULL, `shareFertile` INTEGER NOT NULL, `sharePeriod` INTEGER NOT NULL, `shareWeek` INTEGER NOT NULL, `seq` INTEGER NOT NULL, `lastUpdate` TEXT, `lastSentAsOf` INTEGER, `lastSentExpires` INTEGER, `reminder` INTEGER NOT NULL, PRIMARY KEY(`role`))",
    "CREATE TABLE IF NOT EXISTS `ring_battery` (`atMs` INTEGER NOT NULL, `pct` INTEGER NOT NULL, PRIMARY KEY(`atMs`))",
)
