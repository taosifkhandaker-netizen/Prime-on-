package com.usbtracker.local

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

/** Wait briefly before resolving completed sessions; raw retention is a separate 24-hour rule. */
private const val SESSION_RESOLUTION_GRACE_MS = 30L * 60L * 1000L
private const val RAW_DATA_RETENTION_MS = 24L * 60L * 60L * 1000L
private const val SCREEN_ON_POWER_HISTORY_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L

data class TrackingHistoryClearPreview(
    val screenSessions: Int,
    val appSessions: Int,
    val processedUsageEvents: Int,
    val appBatterySamples: Int,
    val batteryAppSessionRows: Int,
    val dailyAggregateRows: Int,
    val hourlyAggregateRows: Int,
    val batteryAttributionIntervals: Int,
    val devicePowerIntervals: Int,
    val appPowerIntervals: Int,
    val appPowerStreaks: Int,
    val boundaryScreenSessions: Int,
    val boundaryAppSessions: Int,
    val openScreenSessions: Int,
    val openAppSessions: Int,
    val batteryBaselineInRange: Boolean,
    val remainingDischargeBaselineInRange: Boolean
) {
    val overlappingSessions: Int get() = screenSessions + appSessions
}

data class TrackingHistoryClearResult(
    val preview: TrackingHistoryClearPreview,
    val batteryBaselineCleared: Boolean,
    val remainingDischargeBaselineCleared: Boolean
)

/** Stores event-derived screen-interactive and foreground-app intervals locally. */
class UsageAnalyticsDb(context: Context) : SQLiteOpenHelper(context, "usage_analytics.db", null, 20) {
    private val appContext = context.applicationContext
    private var legacyEventCacheDate: LocalDate? = null
    private var legacyEventCacheAt = 0L
    private var legacyEventCachePackages: Set<String> = emptySet()
    private var legacyEventCache: Map<String, Map<Long, Long>> = emptyMap()
    override fun onCreate(db: SQLiteDatabase) {
        createUsageTables(db)
        ensureAppSessionProcessingColumns(db)
        ensureSessionGapAttributionColumns(db)
        createProcessedEventsTable(db)
        createDailyAggregateTables(db)
        createBatteryTables(db)
        createHourlyTables(db)
        createProcessingTables(db)
        createReliabilityStateTables(db)
        createDeviceBatteryTables(db)
        createMatchedBatteryTables(db)
        ensureEnergyColumns(db)
        createRemainingDischargeTables(db)
        ensureRawRetentionColumns(db)
        createAppPowerStreakTable(db)
        ensureEnergyAttributionDurationColumns(db)
        createPowerIntervalTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createProcessedEventsTable(db)
        if (oldVersion < 3) {
            createDailyAggregateTables(db)
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_screen_end ON screen_sessions(ended_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_end ON app_sessions(ended_at)")
        }
        if (oldVersion < 4) createBatteryTables(db)
        if (oldVersion < 5) createHourlyTables(db)
        if (oldVersion < 6) {
            ensureAppSessionProcessingColumns(db)
            // Sessions already present at upgrade predate the new interval ledger. Their old
            // battery attribution window cannot be reconstructed reliably, so keep their usage
            // but explicitly resolve the battery side as unavailable.
            db.execSQL("UPDATE app_sessions SET battery_resolution='UNAVAILABLE' WHERE ended_at IS NOT NULL")
            createProcessingTables(db)
        }
        if (oldVersion < 7) createReliabilityStateTables(db)
        if (oldVersion < 8) createDeviceBatteryTables(db)
        if (oldVersion < 9) ensureBatteryAttributionTimeColumn(db)
        if (oldVersion < 10) createMatchedBatteryTables(db)
        if (oldVersion < 11) createBatteryAppSessionTable(db)
        if (oldVersion < 12) ensureEnergyColumns(db)
        if (oldVersion < 13) createRemainingDischargeTables(db)
        if (oldVersion < 14) ensureEnergyColumns(db)
        if (oldVersion < 15) ensureRawRetentionColumns(db)
        if (oldVersion < 16) createAppPowerStreakTable(db)
        if (oldVersion < 17) {
            ensureEnergyAttributionDurationColumns(db)
            seedAppPowerStreaksFromRetainedSessions(db)
        }
        if (oldVersion < 18) createPowerIntervalTables(db)
        if (oldVersion < 20) ensureSessionGapAttributionColumns(db)
    }

    /** Interval-level energy records are used only for rolling windows and screen-on averages. */
    private fun createPowerIntervalTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS device_power_intervals (
            interval_start INTEGER NOT NULL,
            segment_start INTEGER NOT NULL,
            segment_end INTEGER NOT NULL,
            device_joules REAL NOT NULL CHECK(device_joules > 0),
            energy_coverage_ms INTEGER NOT NULL CHECK(energy_coverage_ms > 0),
            screen_on_joules REAL NOT NULL DEFAULT 0 CHECK(screen_on_joules >= 0),
            screen_on_energy_ms INTEGER NOT NULL DEFAULT 0 CHECK(screen_on_energy_ms >= 0),
            PRIMARY KEY(interval_start, segment_start)
        )""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_device_power_intervals_end ON device_power_intervals(segment_end)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS app_power_intervals (
            interval_start INTEGER NOT NULL,
            segment_start INTEGER NOT NULL,
            package_name TEXT NOT NULL,
            app_session_id INTEGER NOT NULL,
            overlap_start INTEGER NOT NULL,
            overlap_end INTEGER NOT NULL,
            consumed_joules REAL NOT NULL CHECK(consumed_joules > 0),
            energy_attribution_ms INTEGER NOT NULL CHECK(energy_attribution_ms > 0),
            PRIMARY KEY(interval_start, segment_start, package_name, app_session_id)
        )""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_power_intervals_package_end ON app_power_intervals(package_name, overlap_end)")
    }

    /** Durable per-app rolling power average. A foreground return inside ten minutes continues the same use streak. */
    private fun createAppPowerStreakTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS app_power_streaks (
            package_name TEXT PRIMARY KEY NOT NULL,
            last_session_id INTEGER NOT NULL,
            last_session_started_at INTEGER NOT NULL,
            last_session_end_at INTEGER,
            streak_started_at INTEGER NOT NULL,
            attributed_joules REAL NOT NULL DEFAULT 0 CHECK(attributed_joules >= 0),
            energy_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(energy_attribution_ms >= 0),
            energy_sample_count INTEGER NOT NULL DEFAULT 0 CHECK(energy_sample_count >= 0),
            last_sampled_at INTEGER NOT NULL DEFAULT 0
        )""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_power_streak_last_session ON app_power_streaks(last_session_id)")
    }

    /** Tracks only the foreground milliseconds for which a valid Joules estimate was stored. */
    private fun ensureEnergyAttributionDurationColumns(db: SQLiteDatabase) {
        listOf("hourly_app_usage", "hourly_matched_app_battery_usage").forEach { table ->
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
            if ("energy_attribution_ms" !in columns) {
                db.execSQL("ALTER TABLE $table ADD COLUMN energy_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(energy_attribution_ms >= 0)")
            }
            // Older versions displayed average W using battery attribution time. Backfill that
            // same historic denominator so existing Joules remain comparable after the upgrade.
            // New estimates write exact valid-energy coverage from this version onward.
            db.execSQL("UPDATE $table SET energy_attribution_ms=battery_attribution_ms " +
                "WHERE energy_attribution_ms=0 AND energy_sample_count>0 AND consumed_joules>0 " +
                "AND battery_attribution_ms>0")
        }
    }

    /** Seed the new persistent streak ledger from session rows that have not yet expired. */
    private fun seedAppPowerStreaksFromRetainedSessions(db: SQLiteDatabase) {
        data class RetainedSession(
            val id: Long,
            val packageName: String,
            val startedAt: Long,
            val endedAt: Long?,
            val joules: Double,
            val attributionMillis: Long,
            val energySamples: Int,
            val lastSampledAt: Long
        )
        val grouped = linkedMapOf<String, MutableList<RetainedSession>>()
        db.rawQuery(
            "SELECT s.id,s.package_name,s.started_at,s.ended_at," +
                "COALESCE(b.attributed_joules,0),COALESCE(b.attribution_ms,0)," +
                "COALESCE(b.energy_sample_count,0),COALESCE(b.last_sampled_at,0) " +
                "FROM app_sessions s LEFT JOIN battery_app_sessions b ON b.app_session_id=s.id " +
                "ORDER BY s.package_name,s.started_at,s.id",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val pkg = c.getString(1)
                if (pkg.isBlank()) continue
                grouped.getOrPut(pkg) { mutableListOf() } += RetainedSession(
                    id = c.getLong(0), packageName = pkg, startedAt = c.getLong(2),
                    endedAt = if (c.isNull(3)) null else c.getLong(3),
                    joules = c.getDouble(4).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                    attributionMillis = c.getLong(5).coerceAtLeast(0L),
                    energySamples = c.getInt(6).coerceAtLeast(0),
                    lastSampledAt = c.getLong(7).coerceAtLeast(0L)
                )
            }
        }
        grouped.forEach { (pkg, sessions) ->
            if (sessions.isEmpty()) return@forEach
            var streakStartedAt = sessions.first().startedAt
            var streakJoules = 0.0
            var streakEnergyMillis = 0L
            var streakEnergySamples = 0
            var previous: RetainedSession? = null
            sessions.forEach { session ->
                val previousEnd = previous?.endedAt
                val gap = previousEnd?.let { session.startedAt - it }
                val joins = previous != null && gap != null && gap >= 0L && gap < APP_POWER_SESSION_GAP_MS
                if (!joins) {
                    streakStartedAt = session.startedAt
                    streakJoules = 0.0
                    streakEnergyMillis = 0L
                    streakEnergySamples = 0
                }
                if (session.energySamples > 0 && session.joules > 0.000001 && session.attributionMillis > 0L) {
                    streakJoules += session.joules
                    streakEnergyMillis += session.attributionMillis
                    streakEnergySamples += session.energySamples
                }
                previous = session
            }
            val latest = sessions.last()
            val values = ContentValues().apply {
                put("package_name", pkg)
                put("last_session_id", latest.id)
                put("last_session_started_at", latest.startedAt)
                if (latest.endedAt == null) putNull("last_session_end_at") else put("last_session_end_at", latest.endedAt)
                put("streak_started_at", streakStartedAt)
                put("attributed_joules", streakJoules)
                put("energy_attribution_ms", streakEnergyMillis)
                put("energy_sample_count", streakEnergySamples)
                put("last_sampled_at", latest.lastSampledAt)
            }
            db.insertWithOnConflict("app_power_streaks", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    /** Adds only compact energy totals/coverage metadata to the existing attribution tables. */
    private fun ensureEnergyColumns(db: SQLiteDatabase) {
        fun ensure(table: String, column: String, definition: String) {
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
            if (column !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
        }
        listOf(
            "battery_app_sessions" to listOf(
                "attributed_joules" to "REAL",
                "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0",
                // Legacy attribution bookkeeping retained for existing database compatibility.
                // The gap-attribution algorithm no longer uses a one-sample tail entitlement.
                "last_sampled_at" to "INTEGER NOT NULL DEFAULT 0",
                "last_overlap_ms" to "INTEGER NOT NULL DEFAULT 0",
                "tail_sample_consumed" to "INTEGER NOT NULL DEFAULT 0",
                "tail_sampled_at" to "INTEGER",
                "tail_sample_count" to "INTEGER NOT NULL DEFAULT 0"
            ),
            "hourly_app_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
            "hourly_device_battery_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
            "hourly_matched_device_battery_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
            "hourly_matched_app_battery_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
            "battery_sampling_state" to listOf("voltage_mv" to "INTEGER")
        ).forEach { (table, columns) -> columns.forEach { (name, type) -> ensure(table, name, type) } }
    }

    /** Adds a separate duration for foreground time that overlaps a committed battery-mAh interval. */
    private fun ensureBatteryAttributionTimeColumn(db: SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(hourly_app_usage)", null).use { c ->
            while (c.moveToNext()) columns += c.getString(1)
        }
        if ("battery_attribution_ms" !in columns) {
            db.execSQL("ALTER TABLE hourly_app_usage ADD COLUMN battery_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(battery_attribution_ms >= 0)")
        }
    }

    private fun createUsageTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS screen_sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, started_at INTEGER NOT NULL, ended_at INTEGER, usage_compacted INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS app_sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, package_name TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER, usage_compacted INTEGER NOT NULL DEFAULT 0, battery_resolution TEXT NOT NULL DEFAULT 'PENDING', battery_has_attribution INTEGER NOT NULL DEFAULT 0, gap_end_at INTEGER, gap_screen_compacted_until INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_screen_start ON screen_sessions(started_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_screen_end ON screen_sessions(ended_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_start ON app_sessions(started_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_end ON app_sessions(ended_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_package ON app_sessions(package_name, started_at)")
    }

    private fun createProcessedEventsTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS processed_usage_events (event_key TEXT PRIMARY KEY, event_time INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_event_time ON processed_usage_events(event_time)")
    }

    private fun createDailyAggregateTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS daily_screen_usage (
                usage_date TEXT PRIMARY KEY NOT NULL,
                total_ms INTEGER NOT NULL DEFAULT 0 CHECK(total_ms >= 0),
                first_started_at INTEGER
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS daily_app_usage (
                usage_date TEXT NOT NULL,
                package_name TEXT NOT NULL,
                total_ms INTEGER NOT NULL DEFAULT 0 CHECK(total_ms >= 0),
                session_count INTEGER NOT NULL DEFAULT 0 CHECK(session_count >= 0),
                first_started_at INTEGER,
                last_used INTEGER,
                PRIMARY KEY(usage_date, package_name)
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_daily_screen_date ON daily_screen_usage(usage_date)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_daily_app_package_date ON daily_app_usage(package_name, usage_date)")
    }

    private fun createBatteryTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS battery_power_baselines (stat_key TEXT PRIMARY KEY NOT NULL, power_mah REAL NOT NULL)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS app_battery_samples (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package_name TEXT NOT NULL,
                sampled_at INTEGER NOT NULL,
                consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                source TEXT NOT NULL,
                confidence INTEGER NOT NULL DEFAULT 1 CHECK(confidence BETWEEN 0 AND 2),
                compacted_at INTEGER
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_time ON app_battery_samples(sampled_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_package_time ON app_battery_samples(package_name, sampled_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_compacted ON app_battery_samples(compacted_at, sampled_at)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS daily_app_battery_usage (
                usage_date TEXT NOT NULL,
                package_name TEXT NOT NULL,
                consumed_mah REAL NOT NULL DEFAULT 0,
                sample_count INTEGER NOT NULL DEFAULT 0,
                confidence_sum INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(usage_date, package_name)
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_daily_battery_package_date ON daily_app_battery_usage(package_name, usage_date)")
        createBatteryAppSessionTable(db)
    }

    private fun createBatteryAppSessionTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS battery_app_sessions (
            app_session_id INTEGER PRIMARY KEY NOT NULL,
            package_name TEXT NOT NULL,
            started_at INTEGER NOT NULL,
            ended_at INTEGER,
            attributed_mah REAL NOT NULL DEFAULT 0,
            attribution_ms INTEGER NOT NULL DEFAULT 0,
            sample_count INTEGER NOT NULL DEFAULT 0,
            source TEXT NOT NULL,
            confidence INTEGER NOT NULL DEFAULT 1,
            attributed_joules REAL,
            energy_sample_count INTEGER NOT NULL DEFAULT 0,
            last_sampled_at INTEGER NOT NULL DEFAULT 0,
            last_overlap_ms INTEGER NOT NULL DEFAULT 0,
            tail_sample_consumed INTEGER NOT NULL DEFAULT 0,
            tail_sampled_at INTEGER,
            tail_sample_count INTEGER NOT NULL DEFAULT 0
        )""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_app_session_package_time ON battery_app_sessions(package_name, started_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_app_session_tail ON battery_app_sessions(last_sampled_at, tail_sample_consumed)")
    }

    /** Permanent, sparse hourly aggregates. A row exists only when that hour contains real data. */
    private fun createHourlyTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hourly_screen_usage (
                hour_start INTEGER PRIMARY KEY NOT NULL,
                total_ms INTEGER NOT NULL DEFAULT 0 CHECK(total_ms >= 0),
                first_started_at INTEGER
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hourly_app_usage (
                hour_start INTEGER NOT NULL,
                package_name TEXT NOT NULL,
                total_ms INTEGER NOT NULL DEFAULT 0 CHECK(total_ms >= 0),
                session_count INTEGER NOT NULL DEFAULT 0 CHECK(session_count >= 0),
                first_started_at INTEGER,
                last_used INTEGER,
                consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                battery_sample_count INTEGER NOT NULL DEFAULT 0 CHECK(battery_sample_count >= 0),
                confidence_sum INTEGER NOT NULL DEFAULT 0 CHECK(confidence_sum >= 0),
                battery_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(battery_attribution_ms >= 0),
                energy_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(energy_attribution_ms >= 0),
                consumed_joules REAL,
                energy_sample_count INTEGER NOT NULL DEFAULT 0 CHECK(energy_sample_count >= 0),
                PRIMARY KEY(hour_start, package_name)
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_hourly_app_package_time ON hourly_app_usage(package_name, hour_start)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hourly_tracking_health (
                hour_start INTEGER PRIMARY KEY NOT NULL,
                usage_coverage_ms INTEGER NOT NULL DEFAULT 0 CHECK(usage_coverage_ms >= 0),
                battery_coverage_ms INTEGER NOT NULL DEFAULT 0 CHECK(battery_coverage_ms >= 0),
                last_heartbeat_at INTEGER,
                gap_count INTEGER NOT NULL DEFAULT 0 CHECK(gap_count >= 0),
                usage_gap_count INTEGER NOT NULL DEFAULT 0 CHECK(usage_gap_count >= 0),
                battery_gap_count INTEGER NOT NULL DEFAULT 0 CHECK(battery_gap_count >= 0),
                usage_status TEXT NOT NULL DEFAULT 'UNKNOWN',
                battery_status TEXT NOT NULL DEFAULT 'UNKNOWN',
                permission_status TEXT NOT NULL DEFAULT 'UNKNOWN'
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS tracking_runtime_state (
                state_id INTEGER PRIMARY KEY CHECK(state_id=1),
                last_heartbeat_at INTEGER NOT NULL,
                usage_available INTEGER NOT NULL DEFAULT 0,
                battery_available INTEGER NOT NULL DEFAULT 0,
                permission_available INTEGER NOT NULL DEFAULT 0
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_hourly_tracking_time ON hourly_tracking_health(hour_start)")
    }

    /** Whole-device discharge totals are kept separately from per-app foreground attribution. */
    private fun createDeviceBatteryTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hourly_device_battery_usage (
                hour_start INTEGER PRIMARY KEY NOT NULL,
                consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                sample_count INTEGER NOT NULL DEFAULT 0 CHECK(sample_count >= 0),
                confidence_sum INTEGER NOT NULL DEFAULT 0 CHECK(confidence_sum >= 0),
                first_sampled_at INTEGER NOT NULL,
                last_sampled_at INTEGER NOT NULL,
                consumed_joules REAL,
                energy_sample_count INTEGER NOT NULL DEFAULT 0 CHECK(energy_sample_count >= 0)
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_hourly_device_battery_time ON hourly_device_battery_usage(hour_start)")
    }

    /** Separate hourly whole-device discharge ledger based on Android remaining-charge counter. */
    private fun createRemainingDischargeTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS hourly_remaining_discharge (
            hour_start INTEGER PRIMARY KEY NOT NULL,
            on_screen_mah REAL NOT NULL DEFAULT 0 CHECK(on_screen_mah >= 0),
            off_screen_mah REAL NOT NULL DEFAULT 0 CHECK(off_screen_mah >= 0),
            whole_device_mah REAL NOT NULL DEFAULT 0 CHECK(whole_device_mah >= 0),
            sample_count INTEGER NOT NULL DEFAULT 0,
            first_sampled_at INTEGER NOT NULL,
            last_sampled_at INTEGER NOT NULL
        )""".trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_remaining_discharge_hour ON hourly_remaining_discharge(hour_start)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS remaining_discharge_state (
            state_id INTEGER PRIMARY KEY CHECK(state_id=1), sampled_at INTEGER NOT NULL,
            elapsed_realtime_ms INTEGER NOT NULL, charge_counter_uah INTEGER NOT NULL,
            screen_on INTEGER NOT NULL, plugged INTEGER NOT NULL
        )""".trimIndent())
    }

    /**
     * Additive V74 ledger for device/app estimates produced by the same live sampling interval.
     * The legacy hourly tables remain untouched and continue to hold all historical estimates.
     * These compact hourly rows let reconciliation safely include the first sampled hour without
     * treating pre-baseline legacy app estimates as matched to newer device readings.
     */
    private fun createMatchedBatteryTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hourly_matched_device_battery_usage (
                hour_start INTEGER PRIMARY KEY NOT NULL,
                consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                sample_count INTEGER NOT NULL DEFAULT 0 CHECK(sample_count >= 0),
                confidence_sum INTEGER NOT NULL DEFAULT 0 CHECK(confidence_sum >= 0),
                first_sampled_at INTEGER NOT NULL,
                last_sampled_at INTEGER NOT NULL,
                consumed_joules REAL,
                energy_sample_count INTEGER NOT NULL DEFAULT 0 CHECK(energy_sample_count >= 0)
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_matched_device_battery_time ON hourly_matched_device_battery_usage(hour_start)")
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS hourly_matched_app_battery_usage (
                hour_start INTEGER NOT NULL,
                package_name TEXT NOT NULL,
                consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                sample_count INTEGER NOT NULL DEFAULT 0 CHECK(sample_count >= 0),
                confidence_sum INTEGER NOT NULL DEFAULT 0 CHECK(confidence_sum >= 0),
                battery_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(battery_attribution_ms >= 0),
                energy_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(energy_attribution_ms >= 0),
                consumed_joules REAL,
                energy_sample_count INTEGER NOT NULL DEFAULT 0 CHECK(energy_sample_count >= 0),
                PRIMARY KEY(hour_start, package_name)
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_matched_app_battery_package_time ON hourly_matched_app_battery_usage(package_name, hour_start)")
    }

    /** Idempotency ledger for battery intervals; prevents retries from adding the same mAh twice. */
    private fun createProcessingTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS battery_attribution_intervals (
                interval_start INTEGER PRIMARY KEY NOT NULL,
                interval_end INTEGER NOT NULL,
                resolution TEXT NOT NULL
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_processing_state ON app_sessions(usage_compacted, battery_resolution, ended_at)")
    }

    /** Additive crash-recovery state; it contains only transient sampling and boot metadata. */
    private fun createReliabilityStateTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS battery_sampling_state (
                state_id INTEGER PRIMARY KEY CHECK(state_id=1),
                sampled_at INTEGER NOT NULL,
                current_ua INTEGER,
                charge_counter_uah INTEGER,
                voltage_mv INTEGER
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS tracking_boot_state (
                state_id INTEGER PRIMARY KEY CHECK(state_id=1),
                boot_count INTEGER NOT NULL DEFAULT -1,
                boot_time_estimate INTEGER NOT NULL,
                watermark_reset_pending INTEGER NOT NULL DEFAULT 0 CHECK(watermark_reset_pending IN (0,1))
            )""".trimIndent()
        )
    }

    /** Additive markers let us aggregate once while retaining raw rows for 24 hours. */
    private fun ensureRawRetentionColumns(db: SQLiteDatabase) {
        fun ensure(table: String, column: String, definition: String) {
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
            if (column !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
        }
        ensure("screen_sessions", "usage_compacted", "INTEGER NOT NULL DEFAULT 0")
        ensure("app_battery_samples", "compacted_at", "INTEGER")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_screen_processing_state ON screen_sessions(usage_compacted, ended_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_compacted ON app_battery_samples(compacted_at, sampled_at)")
    }

    /** Deletes session details only after hourly data and the complete following gap are compacted. */
    private fun deleteExpiredAppSessionDetails(db: SQLiteDatabase, retentionCutoff: Long): Int {
        // Keep an ended session for a full retention window after its gap is closed. A late
        // successor may close a gap long after the app itself ended; the next battery sample
        // still needs the owner row to attribute the final interval up to that successor.
        val eligible = "usage_compacted=1 AND battery_resolution<>'PENDING' AND ended_at IS NOT NULL AND ended_at<=? " +
            "AND gap_end_at IS NOT NULL AND gap_end_at<=? AND gap_screen_compacted_until>=gap_end_at "
        val args = arrayOf(retentionCutoff.toString(), retentionCutoff.toString())
        val invalid = "ended_at IS NOT NULL AND ended_at<=started_at AND ended_at<=? AND battery_resolution<>'PENDING' " +
            "AND gap_end_at IS NOT NULL AND gap_end_at<=? AND gap_screen_compacted_until>=gap_end_at"
        val invalidDetails = db.delete("battery_app_sessions", "app_session_id IN (SELECT id FROM app_sessions WHERE $invalid)", args)
        val invalidSessions = db.delete("app_sessions", invalid, args)
        val detailRows = db.delete("battery_app_sessions", "app_session_id IN (SELECT id FROM app_sessions WHERE $eligible)", args)
        val sessionRows = db.delete("app_sessions", eligible, args)
        // V102 could leave a detached session-level attribution row after deleting its parent.
        // Keep these legacy orphans for at least 24 hours after the best persisted end/start time.
        val orphanRows = db.delete(
            "battery_app_sessions",
            "app_session_id NOT IN (SELECT id FROM app_sessions) AND ended_at IS NOT NULL AND ended_at<=?",
            args
        )
        return invalidDetails + invalidSessions + detailRows + sessionRows + orphanRows
    }

    private fun ensureAppSessionProcessingColumns(db: SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(app_sessions)", null).use { c ->
            while (c.moveToNext()) columns += c.getString(1)
        }
        if ("usage_compacted" !in columns) {
            db.execSQL("ALTER TABLE app_sessions ADD COLUMN usage_compacted INTEGER NOT NULL DEFAULT 0")
        }
        if ("battery_resolution" !in columns) {
            db.execSQL("ALTER TABLE app_sessions ADD COLUMN battery_resolution TEXT NOT NULL DEFAULT 'PENDING'")
        }
        if ("battery_has_attribution" !in columns) {
            db.execSQL("ALTER TABLE app_sessions ADD COLUMN battery_has_attribution INTEGER NOT NULL DEFAULT 0")
        }
    }

    /** Stores the next-session boundary and the screen-on portion already compacted for each gap. */
    private fun ensureSessionGapAttributionColumns(db: SQLiteDatabase) {
        val columns = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(app_sessions)", null).use { c ->
            while (c.moveToNext()) columns += c.getString(1)
        }
        if ("gap_end_at" !in columns) {
            db.execSQL("ALTER TABLE app_sessions ADD COLUMN gap_end_at INTEGER")
            // Reconstruct completed gaps from retained session rows. The latest completed session
            // remains open-ended until a successor is observed.
            db.execSQL("""UPDATE app_sessions SET gap_end_at=(
                SELECT MIN(next.started_at) FROM app_sessions next
                WHERE next.started_at>app_sessions.ended_at
                   OR (next.started_at=app_sessions.ended_at AND next.id>app_sessions.id)
            ) WHERE ended_at IS NOT NULL""")
        }
        if ("gap_screen_compacted_until" !in columns) {
            db.execSQL("ALTER TABLE app_sessions ADD COLUMN gap_screen_compacted_until INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE app_sessions SET gap_screen_compacted_until=ended_at WHERE ended_at IS NOT NULL")
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_session_gap_end ON app_sessions(gap_end_at, gap_screen_compacted_until)")
    }

    @Synchronized fun pruneProcessedEvents(before: Long) {
        writableDatabase.delete("processed_usage_events", "event_time < ?", arrayOf(before.toString()))
    }

    @Synchronized fun hasOpenScreen(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM screen_sessions WHERE ended_at IS NULL LIMIT 1", null).use { it.moveToFirst() }

    @Synchronized fun hasOpenApp(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM app_sessions WHERE ended_at IS NULL LIMIT 1", null).use { it.moveToFirst() }

    data class HourlyAppLine(
        val packageName: String,
        var usageMillis: Long,
        var launches: Int,
        var consumedMah: Double,
        var batteryAttributionMillis: Long = 0L,
        var consumedJoules: Double = 0.0,
        var batterySampleCount: Int = 0,
        var energySampleCount: Int = 0,
        var energyAttributionMillis: Long = 0L,
        var reconstructedFromUsageEvents: Boolean = false
    )
    data class LegacyDailySummary(val appUsageMillis: Long, val screenMillis: Long, val batteryMah: Double)
    data class HourlyActivity(
        val hourStart: Long,
        val screenMillis: Long,
        val apps: List<HourlyAppLine>,
        val usageCoverageMillis: Long,
        val batteryCoverageMillis: Long,
        val expectedCoverageMillis: Long,
        val usageGapCount: Int,
        val batteryGapCount: Int,
        val usageStatus: String,
        val batteryStatus: String,
        val permissionStatus: String,
        val status: String
    )
    data class UsageCoverage(
        val coveredMillis: Long,
        val expectedMillis: Long,
        val gapCount: Int,
        val status: String
    )

    /**
     * Closes any session that survived a device reboot at the last trustworthy monitoring
     * heartbeat (not the next boot time), and records a coverage interruption. Existing
     * aggregates and historical rows are not rewritten.
     */
    @Synchronized fun reconcileTrackingBoot(
        bootCount: Int,
        bootTimeEstimate: Long,
        now: Long,
        legacyBatteryBaselineAt: Long = 0L,
        forceBootBoundary: Boolean = false
    ): Boolean {
        require(bootTimeEstimate > 0L && now >= bootTimeEstimate)
        val db = writableDatabase
        db.beginTransaction()
        try {
            var hasState = false
            var previousBootCount = -1
            var previousBootTime = 0L
            var recoveryPending = false
            db.rawQuery(
                "SELECT boot_count, boot_time_estimate, watermark_reset_pending FROM tracking_boot_state WHERE state_id=1",
                null
            ).use { c ->
                if (c.moveToFirst()) {
                    hasState = true
                    previousBootCount = c.getInt(0)
                    previousBootTime = c.getLong(1)
                    recoveryPending = c.getInt(2) != 0
                }
            }
            val openSessionsPrecedeBoot = db.rawQuery(
                "SELECT 1 FROM screen_sessions WHERE ended_at IS NULL AND started_at<? " +
                    "UNION ALL SELECT 1 FROM app_sessions WHERE ended_at IS NULL AND started_at<? LIMIT 1",
                arrayOf(bootTimeEstimate.toString(), bootTimeEstimate.toString())
            ).use { it.moveToFirst() }
            // The next boot timestamp is NOT a safe session end: it would include the entire
            // powered-off interval. Use the last heartbeat persisted while monitoring was alive.
            var lastTrustedHeartbeatAt = 0L
            db.rawQuery(
                "SELECT last_heartbeat_at FROM tracking_runtime_state WHERE state_id=1",
                null
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) lastTrustedHeartbeatAt = c.getLong(0) }
            val bootChanged = forceBootBoundary || when {
                hasState && bootCount >= 0 && previousBootCount >= 0 -> bootCount != previousBootCount
                hasState -> kotlin.math.abs(bootTimeEstimate - previousBootTime) > 120_000L
                else -> openSessionsPrecedeBoot ||
                    (legacyBatteryBaselineAt > 0L && legacyBatteryBaselineAt < bootTimeEstimate - 60_000L)
            }
            if (bootChanged) {
                // Close at the last known monitoring heartbeat, not at the next boot boundary.
                // If no trustworthy heartbeat exists, clamp each open session to its own start
                // (zero measured duration) rather than inventing powered-off usage.
                val safeCloseAt = if (lastTrustedHeartbeatAt > 0L) {
                    minOf(lastTrustedHeartbeatAt, bootTimeEstimate)
                } else 0L
                db.execSQL(
                    "UPDATE screen_sessions SET ended_at=MAX(started_at, ?) WHERE ended_at IS NULL",
                    arrayOf(safeCloseAt)
                )
                db.execSQL(
                    "UPDATE app_sessions SET ended_at=MAX(started_at, ?) WHERE ended_at IS NULL",
                    arrayOf(safeCloseAt)
                )
                syncBatteryAppSessionEnds(db)
                // Reset battery interval state in the same transaction as boot closure. A crash
                // cannot leave a pre-reboot sensor baseline paired with post-reboot sessions.
                resetBatterySamplingStateInTransaction(db)
                val affectedHours = linkedSetOf(
                    hourStartFor(lastTrustedHeartbeatAt.takeIf { it > 0L } ?: bootTimeEstimate),
                    hourStartFor(bootTimeEstimate),
                    hourStartFor(now)
                )
                affectedHours.forEach { affectedHour ->
                    ensureHourlyHealthRow(db, affectedHour)
                    db.execSQL(
                        "UPDATE hourly_tracking_health SET gap_count=gap_count+1, " +
                            "usage_gap_count=usage_gap_count+1, battery_gap_count=battery_gap_count+1 " +
                            "WHERE hour_start=?",
                        arrayOf(affectedHour)
                    )
                }
            }
            val pendingAfterUpdate = bootChanged || recoveryPending
            // Do not rewrite this row on every battery sample (default 5 seconds). That would
            // create needless flash writes. Persist once on first observation or a new boot.
            if (!hasState || bootChanged) {
                val state = ContentValues().apply {
                    put("state_id", 1)
                    put("boot_count", bootCount)
                    put("boot_time_estimate", bootTimeEstimate)
                    put("watermark_reset_pending", if (pendingAfterUpdate) 1 else 0)
                }
                check(db.insertWithOnConflict(
                    "tracking_boot_state", null, state, SQLiteDatabase.CONFLICT_REPLACE
                ) != -1L) { "Could not persist tracking boot state" }
            }
            db.setTransactionSuccessful()
            return pendingAfterUpdate
        } finally {
            db.endTransaction()
        }
    }

    /** Marks boot recovery complete only after its SharedPreferences watermark reset is durable. */
    @Synchronized fun completeTrackingBootRecovery() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE tracking_boot_state SET watermark_reset_pending=0 WHERE state_id=1")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Records continuous-monitoring evidence. Coverage is credited only when consecutive
     * successful heartbeats are close enough that the interval can reasonably be trusted.
     */
    @Synchronized fun recordUsageHeartbeat(
        at: Long,
        usageAvailable: Boolean,
        batteryEnabled: Boolean,
        permissionAvailable: Boolean,
        maxGapMillis: Long = 90_000L
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            var previousAt = 0L
            var previousUsage = false
            var previousPermission = false
            db.rawQuery(
                "SELECT last_heartbeat_at, usage_available, permission_available FROM tracking_runtime_state WHERE state_id=1",
                null
            ).use { c ->
                if (c.moveToFirst()) {
                    previousAt = c.getLong(0)
                    previousUsage = c.getInt(1) != 0
                    previousPermission = c.getInt(2) != 0
                }
            }
            val gap = if (previousAt > 0L) at - previousAt else 0L
            val wasTracking = previousUsage && previousPermission
            val isTracking = usageAvailable && permissionAvailable
            if (gap > 0L && gap <= maxGapMillis && wasTracking && isTracking) {
                addHourlyCoverage(db, previousAt, at, "usage_coverage_ms")
            } else {
                // Count the start of an interruption once, not on every heartbeat while the
                // permission/service remains unavailable. A first-ever heartbeat is also not
                // proof of coverage for the earlier part of that hour.
                val initialUnknown = previousAt <= 0L && isTracking
                val invalidGap = previousAt > 0L && (gap < 0L || gap > maxGapMillis) && (wasTracking || isTracking)
                val trackingStopped = previousAt > 0L && wasTracking && !isTracking
                val trackingResumed = previousAt > 0L && !wasTracking && isTracking
                if (initialUnknown || invalidGap || trackingStopped || trackingResumed) {
                    val affectedHours = linkedSetOf(hourStartFor(at))
                    if (previousAt > 0L && (invalidGap || trackingStopped || trackingResumed)) {
                        affectedHours += hourStartFor(previousAt)
                    }
                    affectedHours.forEach { affectedHour ->
                        ensureHourlyHealthRow(db, affectedHour)
                        db.execSQL("UPDATE hourly_tracking_health SET gap_count=gap_count+1, usage_gap_count=usage_gap_count+1 WHERE hour_start=?", arrayOf(affectedHour))
                    }
                }
            }

            val hour = hourStartFor(at)
            ensureHourlyHealthRow(db, hour)
            db.execSQL(
                "UPDATE hourly_tracking_health SET last_heartbeat_at=?, usage_status=?, battery_status=?, permission_status=? WHERE hour_start=?",
                arrayOf(at, if (usageAvailable && permissionAvailable) "AVAILABLE" else "UNAVAILABLE",
                    if (batteryEnabled) "ENABLED" else "DISABLED",
                    if (permissionAvailable) "GRANTED" else "MISSING", hour)
            )
            db.execSQL(
                "INSERT OR REPLACE INTO tracking_runtime_state(state_id,last_heartbeat_at,usage_available,battery_available,permission_available) VALUES(1,?,?,?,?)",
                arrayOf(at, if (usageAvailable) 1 else 0, if (batteryEnabled) 1 else 0, if (permissionAvailable) 1 else 0)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Records whether battery sampling was actually available during a bounded interval. */
    @Synchronized fun recordBatteryCoverage(startAt: Long, endAt: Long, available: Boolean, status: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            recordBatteryCoverageInTransaction(db, startAt, endAt, available, status)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Caller owns the transaction; this lets a battery sample and its coverage commit atomically. */
    private fun recordBatteryCoverageInTransaction(
        db: SQLiteDatabase,
        startAt: Long,
        endAt: Long,
        available: Boolean,
        status: String
    ) {
        // Coverage uses [startAt, endAt), so an interval ending exactly on an hour boundary
        // belongs to the preceding hour for its final status update.
        val statusHour = hourStartFor(if (endAt > startAt) endAt - 1L else endAt)
        ensureHourlyHealthRow(db, statusHour)
        if (available && endAt > startAt && endAt - startAt <= MAX_BATTERY_HEALTH_GAP_MS) {
            addHourlyCoverage(db, startAt, endAt, "battery_coverage_ms")
        } else if (endAt > startAt && endAt - startAt > MAX_BATTERY_HEALTH_GAP_MS) {
            val affectedHours = linkedSetOf(statusHour, hourStartFor(startAt))
            affectedHours.forEach { affectedHour ->
                ensureHourlyHealthRow(db, affectedHour)
                db.execSQL("UPDATE hourly_tracking_health SET gap_count=gap_count+1, battery_gap_count=battery_gap_count+1 WHERE hour_start=?", arrayOf(affectedHour))
            }
        }
        db.execSQL("UPDATE hourly_tracking_health SET battery_status=? WHERE hour_start=?", arrayOf(status, statusHour))
    }

    private fun ensureHourlyHealthRow(db: SQLiteDatabase, hourStart: Long) {
        db.execSQL("INSERT OR IGNORE INTO hourly_tracking_health(hour_start) VALUES(?)", arrayOf(hourStart))
    }

    private fun addHourlyCoverage(db: SQLiteDatabase, startAt: Long, endAt: Long, column: String) {
        require(column == "usage_coverage_ms" || column == "battery_coverage_ms")
        splitIntervalIntoHours(startAt, endAt, ZoneId.systemDefault()).forEach { segment ->
            ensureHourlyHealthRow(db, segment.hourStart)
            val duration = segment.endAt - segment.startAt
            val statusUpdate = when (column) {
                "usage_coverage_ms" -> ", usage_status='AVAILABLE', permission_status='GRANTED'"
                "battery_coverage_ms" -> ", battery_status='AVAILABLE'"
                else -> ""
            }
            db.execSQL(
                "UPDATE hourly_tracking_health SET $column=MIN(3600000,$column+?)$statusUpdate WHERE hour_start=?",
                arrayOf(duration, segment.hourStart)
            )
        }
    }

    /** Historical daily aggregates kept during migration; their original hour distribution is unknown. */
    @Synchronized fun legacyDailySummaryForDate(date: LocalDate): LegacyDailySummary = withConsistentRead { database ->
        val dateText = date.toString()
        val screen = database.rawQuery(
            "SELECT COALESCE(SUM(total_ms),0) FROM daily_screen_usage WHERE usage_date=?",
            arrayOf(dateText)
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        val apps = database.rawQuery(
            "SELECT COALESCE(SUM(total_ms),0) FROM daily_app_usage WHERE usage_date=?",
            arrayOf(dateText)
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        val battery = database.rawQuery(
            "SELECT COALESCE(SUM(consumed_mah),0) FROM daily_app_battery_usage WHERE usage_date=?",
            arrayOf(dateText)
        ).use { c -> if (c.moveToFirst()) c.getDouble(0) else 0.0 }
        LegacyDailySummary(apps, screen, battery)
    }

    /** Returns a complete local-day timeline, synthesizing empty UI slots without database rows. */
    @Synchronized fun hourlyActivityForDate(date: LocalDate, now: Long = System.currentTimeMillis()): List<HourlyActivity> {
        val zone = ZoneId.systemDefault()
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val result = linkedMapOf<Long, MutableHourlyActivity>()
        var position = dayStart
        while (position < dayEnd) {
            val localHour = Instant.ofEpochMilli(position).atZone(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS)
            var boundary = localHour.plusHours(1L).toInstant().toEpochMilli()
            if (boundary <= position) boundary = position + HOUR_MILLIS
            val end = minOf(boundary, dayEnd)
            result[position] = MutableHourlyActivity(position, expectedMillis = minOf(end, now).minus(position).coerceAtLeast(0L))
            position = end
        }
        if (result.isEmpty()) return emptyList()

        withConsistentRead { database ->
            // Query the complete local-day epoch range, then normalize each stored key to the
            // current local clock hour. Older releases or a device-time-zone change can leave
            // hour_start values that are not an exact match for today's local boundary. A direct
            // result[hour_start] lookup silently drops those valid aggregates from both detailed
            // hourly screens even though period totals still include them.
            database.rawQuery(
                "SELECT hour_start,total_ms FROM hourly_screen_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(dayStart.toString(), dayEnd.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val localHourStart = hourStartFor(c.getLong(0), zone)
                    result[localHourStart]?.let { row -> row.screenMillis += c.getLong(1) }
                }
            }
            // Unprocessed screen sessions are shown until their hourly transaction commits.
            val screenSql = "SELECT started_at,ended_at FROM screen_sessions WHERE usage_compacted=0 AND started_at<? AND COALESCE(ended_at,CAST(? AS INTEGER))>?"
            database.rawQuery(screenSql, arrayOf(dayEnd.toString(), now.toString(), dayStart.toString())).use { c ->
                while (c.moveToNext()) {
                    val start = c.getLong(0)
                    val end = minOf(if (c.isNull(1)) now else c.getLong(1), now)
                    if (end <= start) continue
                    splitIntervalIntoHours(maxOf(start, dayStart), minOf(end, dayEnd), zone).forEach { segment ->
                        result[segment.hourStart]?.let { row -> row.screenMillis += segment.endAt - segment.startAt }
                    }
                }
            }
            database.rawQuery(
                "SELECT hour_start,package_name,total_ms,session_count,consumed_mah,battery_attribution_ms,battery_sample_count,consumed_joules,energy_sample_count,energy_attribution_ms FROM hourly_app_usage WHERE hour_start>=? AND hour_start<? ORDER BY hour_start, total_ms DESC",
                arrayOf(dayStart.toString(), dayEnd.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val localHourStart = hourStartFor(c.getLong(0), zone)
                    result[localHourStart]?.apps?.add(HourlyAppLine(
                        c.getString(1), c.getLong(2), c.getInt(3), c.getDouble(4), c.getLong(5),
                        if (c.isNull(7)) 0.0 else c.getDouble(7).coerceAtLeast(0.0), c.getInt(6), c.getInt(8), c.getLong(9).coerceAtLeast(0L)
                    ))
                }
            }
            // A session may remain temporarily for battery attribution after its usage has
            // already been aggregated. Exclude it here to prevent duplicate usage totals.
            val sql = "SELECT package_name,started_at,ended_at FROM app_sessions WHERE usage_compacted=0 AND started_at<? AND COALESCE(ended_at,CAST(? AS INTEGER))>?"
            database.rawQuery(sql, arrayOf(dayEnd.toString(), now.toString(), dayStart.toString())).use { c ->
                while (c.moveToNext()) {
                    val pkg = c.getString(0)
                    val start = c.getLong(1)
                    val end = minOf(if (c.isNull(2)) now else c.getLong(2), now)
                    if (end <= start) continue
                    splitIntervalIntoHours(maxOf(start, dayStart), minOf(end, dayEnd), zone).forEach { segment ->
                        val line = result[segment.hourStart]?.apps?.firstOrNull { it.packageName == pkg }
                        if (line != null) {
                            line.usageMillis += segment.endAt - segment.startAt
                            if (start >= segment.startAt && start < segment.endAt) line.launches += 1
                        } else {
                            result[segment.hourStart]?.apps?.add(HourlyAppLine(pkg, segment.endAt - segment.startAt,
                                if (start >= segment.startAt && start < segment.endAt) 1 else 0, 0.0))
                        }
                    }
                }
            }
            // Match period totals by including screen-on portions of app-owned session gaps.
            // These intervals are included by appTotalsBetween/appUsageBetween, but used to be
            // absent from hourlyActivityForDate until compaction moved them into hourly_app_usage.
            // That mismatch made hourly app cards show zero even while rankings had usage data.
            appGapScreenSegmentsBetween(database, dayStart, minOf(dayEnd, now + 1L), now).forEach { gap ->
                splitIntervalIntoHours(
                    maxOf(gap.startAt, dayStart),
                    minOf(gap.endAt, dayEnd, now),
                    zone
                ).forEach gapHour@ { segment ->
                    val apps = result[segment.hourStart]?.apps ?: return@gapHour
                    val existing = apps.firstOrNull { it.packageName == gap.packageName }
                    if (existing != null) {
                        existing.usageMillis += segment.endAt - segment.startAt
                    } else {
                        apps.add(HourlyAppLine(
                            gap.packageName,
                            segment.endAt - segment.startAt,
                            0,
                            0.0
                        ))
                    }
                }
            }

            // Older versions wrote battery estimates into raw sample rows. Keep any remaining
            // legacy rows visible until their hourly write commits and the source row is removed.
            database.rawQuery(
                "SELECT package_name,sampled_at,consumed_mah FROM app_battery_samples WHERE compacted_at IS NULL AND sampled_at>=? AND sampled_at<? ORDER BY sampled_at",
                arrayOf(dayStart.toString(), minOf(dayEnd, now + 1L).toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val pkg = c.getString(0)
                    val sampleHour = hourStartFor(c.getLong(1), zone)
                    val mah = c.getDouble(2)
                    val apps = result[sampleHour]?.apps ?: continue
                    val line = apps.firstOrNull { it.packageName == pkg }
                    if (line != null) line.consumedMah += mah
                    else apps.add(HourlyAppLine(pkg, 0L, 0, mah))
                }
            }
            database.rawQuery(
                "SELECT hour_start,usage_coverage_ms,battery_coverage_ms,usage_gap_count,battery_gap_count,usage_status,battery_status,permission_status FROM hourly_tracking_health WHERE hour_start>=? AND hour_start<?",
                arrayOf(dayStart.toString(), dayEnd.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val localHourStart = hourStartFor(c.getLong(0), zone)
                    result[localHourStart]?.let { row ->
                        row.coverageMillis = c.getLong(1)
                        row.batteryCoverageMillis = c.getLong(2)
                        row.usageGapCount = c.getInt(3)
                        row.batteryGapCount = c.getInt(4)
                        row.usageStatus = c.getString(5)
                        row.batteryStatus = c.getString(6)
                        row.permissionStatus = c.getString(7)
                    }
                }
            }
            // Period totals count every screen session and hourly aggregate. Hour slots can
            // still miss part of that total when a stored key does not land on a generated
            // clock-hour boundary. Put the missing time back before the UI reads the slots.
            reconcileHourlyScreenToDayTotal(database, result, dayStart, dayEnd, now)
        }
        val hourlyRows = result.values.map { row ->
            val status = when {
                row.expectedMillis <= 0L -> "FUTURE"
                row.coverageMillis >= row.expectedMillis.coerceAtLeast(1L) * 95L / 100L && row.usageGapCount == 0 -> "VERIFIED"
                row.coverageMillis > 0L -> "PARTIAL"
                else -> "UNKNOWN"
            }
            HourlyActivity(row.hourStart, row.screenMillis, row.apps.sortedByDescending { it.usageMillis },
                row.coverageMillis, row.batteryCoverageMillis, row.expectedMillis, row.usageGapCount, row.batteryGapCount,
                row.usageStatus, row.batteryStatus, row.permissionStatus, status)
        }
        // Old daily-only rows have no timestamps. Where Android still retains timestamped
        // foreground events, recover their real hour placement for display without writing the
        // reconstructed values into SQLite or double-counting them in period totals.
        return mergeMissingHourlyUsageFromSystemEvents(date, hourlyRows, now)
    }

    private fun mergeMissingHourlyUsageFromSystemEvents(
        date: LocalDate,
        rows: List<HourlyActivity>,
        now: Long
    ): List<HourlyActivity> {
        if (rows.isEmpty()) return rows
        val zone = ZoneId.systemDefault()
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val queryEnd = minOf(dayEnd, now)
        if (queryEnd <= dayStart) return rows

        // Do not limit recovery to rows imported from the legacy daily archive. A mismatch can
        // also arise when an app's daily total is present through session/gap accounting while
        // the corresponding hourly app rows were not written by an earlier collector run.
        // Use the same canonical total source as the app details card to identify every package
        // whose hourly display is short, then recover only the missing part from Android events.
        val dailyTotals = try {
            appTotalsBetween(dayStart, minOf(dayEnd, now + 1L), now)
                .associate { it.packageName to it.millis.coerceAtLeast(0L) }
        } catch (_: Exception) {
            emptyMap()
        }
        if (dailyTotals.isEmpty()) return rows

        val existingByPackage = rows.flatMap { it.apps }
            .groupBy { it.packageName }
            .mapValues { (_, lines) -> lines.sumOf { it.usageMillis.coerceAtLeast(0L) } }
        val missingByPackage = dailyTotals.filter { (packageName, total) ->
            packageName.isNotBlank() && total > (existingByPackage[packageName] ?: 0L) + 999L
        }
        if (missingByPackage.isEmpty()) return rows

        val reconstructed = loadLegacyHourlyUsageEvents(
            date, dayStart, queryEnd, zone, now, missingByPackage.keys
        )
        if (reconstructed.isEmpty()) return rows

        // Recovered events can overlap an already stored session/aggregate. Merge by the larger
        // per-hour value, not by addition, and cap the added amount at the exact daily shortfall.
        // That prevents a UsageEvents replay from inflating the app's existing daily total.
        val remainingByPackage = missingByPackage.mapValues { (packageName, total) ->
            (total - (existingByPackage[packageName] ?: 0L)).coerceAtLeast(0L)
        }.toMutableMap()
        return rows.map { hour ->
            val mergedApps = hour.apps.toMutableList()
            reconstructed.forEach packageLoop@ { (packageName, perHour) ->
                var remaining = remainingByPackage[packageName] ?: return@packageLoop
                if (remaining <= 0L) return@packageLoop
                val recoveredMillis = perHour[hour.hourStart]?.coerceAtLeast(0L) ?: return@packageLoop
                val current = mergedApps.firstOrNull { it.packageName == packageName }
                val currentMillis = current?.usageMillis?.coerceAtLeast(0L) ?: 0L
                val wantedIncrease = (recoveredMillis - currentMillis).coerceAtLeast(0L)
                val increase = minOf(wantedIncrease, remaining)
                if (increase <= 0L) return@packageLoop

                if (current == null) {
                    mergedApps += HourlyAppLine(
                        packageName = packageName,
                        usageMillis = increase,
                        launches = 0,
                        consumedMah = 0.0,
                        reconstructedFromUsageEvents = true
                    )
                } else {
                    current.usageMillis += increase
                    current.reconstructedFromUsageEvents = true
                }
                remaining -= increase
                remainingByPackage[packageName] = remaining
            }
            hour.copy(apps = mergedApps.sortedByDescending { it.usageMillis })
        }
    }

    /**
     * Reconstructs legacy per-app hour buckets from Android's timestamped activity events.
     * This is an in-memory display fallback only: it never writes reconstructed durations to
     * the database. Results are cached briefly because the live timeline refreshes frequently.
     */
    private fun loadLegacyHourlyUsageEvents(
        date: LocalDate,
        dayStart: Long,
        queryEnd: Long,
        zone: ZoneId,
        now: Long,
        targetPackages: Set<String>
    ): Map<String, Map<Long, Long>> {
        if (targetPackages.isEmpty() || !hasUsageStatsAccess()) return emptyMap()
        if (legacyEventCacheDate == date && targetPackages.all { it in legacyEventCachePackages } &&
            now >= legacyEventCacheAt && now - legacyEventCacheAt < 20_000L) {
            return legacyEventCache
        }
        val manager = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return emptyMap()
        val reconstructed = linkedMapOf<String, MutableMap<Long, Long>>()
        val activePackages = linkedSetOf<String>()
        val openIntervals = linkedMapOf<String, Long>()
        var screenInteractive: Boolean? = null

        fun openActiveIntervals(at: Long) {
            activePackages.forEach { packageName ->
                if (!openIntervals.containsKey(packageName)) openIntervals[packageName] = at
            }
        }

        fun closeInterval(packageName: String, at: Long) {
            val openedAt = openIntervals.remove(packageName) ?: return
            val clippedStart = maxOf(openedAt, dayStart)
            val clippedEnd = minOf(at, queryEnd)
            if (clippedEnd <= clippedStart) return
            splitIntervalIntoHours(clippedStart, clippedEnd, zone).forEach { segment ->
                val byHour = reconstructed.getOrPut(packageName) { linkedMapOf() }
                byHour[segment.hourStart] = (byHour[segment.hourStart] ?: 0L) + (segment.endAt - segment.startAt)
            }
        }

        fun closeAllIntervals(at: Long) {
            openIntervals.keys.toList().forEach { closeInterval(it, at) }
        }

        val result = try {
            val queryStart = (dayStart - 24L * 60L * 60L * 1000L).coerceAtLeast(0L)
            val events = manager.queryEvents(queryStart, queryEnd)
            val event = UsageEvents.Event()
            val resumedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                UsageEvents.Event.ACTIVITY_RESUMED else UsageEvents.Event.MOVE_TO_FOREGROUND
            val pausedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                UsageEvents.Event.ACTIVITY_PAUSED else UsageEvents.Event.MOVE_TO_BACKGROUND
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val timestamp = event.timeStamp
                if (timestamp <= 0L || timestamp > queryEnd) continue
                val packageName = event.packageName.orEmpty()
                when (event.eventType) {
                    UsageEvents.Event.SCREEN_INTERACTIVE -> {
                        screenInteractive = true
                        openActiveIntervals(timestamp)
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        closeAllIntervals(timestamp)
                        screenInteractive = false
                    }
                    resumedType -> if (packageName in targetPackages) {
                        val wasActive = activePackages.contains(packageName)
                        activePackages.add(packageName)
                        if (!wasActive && screenInteractive != false) {
                            // A resumed activity is evidence that the display is interactive
                            // on builds that omit SCREEN_INTERACTIVE events.
                            if (screenInteractive == null) screenInteractive = true
                            if (screenInteractive == true) openIntervals[packageName] = timestamp
                        }
                    }
                    pausedType -> if (packageName in targetPackages) {
                        closeInterval(packageName, timestamp)
                        activePackages.remove(packageName)
                    }
                }
            }
            closeAllIntervals(queryEnd)
            reconstructed.mapValues { (_, hours) -> hours.toMap() }
        } catch (_: SecurityException) {
            emptyMap()
        } catch (_: RuntimeException) {
            emptyMap()
        }
        legacyEventCacheDate = date
        legacyEventCacheAt = now
        legacyEventCachePackages = targetPackages.toSet()
        legacyEventCache = result
        return result
    }

    private fun hasUsageStatsAccess(): Boolean = try {
        val ops = appContext.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), appContext.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    /**
     * Makes the 24 clock-hour slots add up to the same screen-on total as Today / the
     * period summary. Missing time is applied first to hours where foreground apps ran
     * longer than the recorded screen-on figure, then to the most recent elapsed hour
     * that still has room. A slot never grows past the time that has actually elapsed.
     */
    private fun reconcileHourlyScreenToDayTotal(
        database: SQLiteDatabase,
        rows: Map<Long, MutableHourlyActivity>,
        dayStart: Long,
        dayEnd: Long,
        now: Long
    ) {
        val safeEnd = minOf(dayEnd, now)
        if (safeEnd <= dayStart || rows.isEmpty()) return
        val expression = "COALESCE(SUM(MAX(0, MIN(COALESCE(ended_at,CAST(? AS INTEGER)),CAST(? AS INTEGER))-MAX(started_at,CAST(? AS INTEGER)))),0)"
        val raw = database.rawQuery(
            "SELECT $expression FROM screen_sessions WHERE usage_compacted=0",
            arrayOf(now.toString(), safeEnd.toString(), dayStart.toString())
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
        val hourlyEnd = minOf(dayEnd, safeEnd + 1L)
        val hourly = database.rawQuery(
            "SELECT COALESCE(SUM(total_ms),0) FROM hourly_screen_usage WHERE hour_start>=? AND hour_start<?",
            arrayOf(dayStart.toString(), hourlyEnd.toString())
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
        var missing = (raw + hourly).coerceAtLeast(0L) - rows.values.sumOf { it.screenMillis }
        if (missing <= 0L) return

        fun appMillis(row: MutableHourlyActivity): Long = row.apps.sumOf { it.usageMillis.coerceAtLeast(0L) }
        val elapsed = rows.values.filter { it.expectedMillis > it.screenMillis.coerceAtLeast(0L) && it.expectedMillis > 0L }

        fun fillProportional(targets: List<MutableHourlyActivity>, ceiling: (MutableHourlyActivity) -> Long) {
            var guard = 0
            while (missing > 0L && guard++ < 4) {
                val open = targets.filter { ceiling(it) > it.screenMillis }
                if (open.isEmpty()) return
                val room = open.sumOf { ceiling(it) - it.screenMillis }
                if (room <= 0L) return
                if (missing >= room) {
                    open.forEach { row ->
                        missing -= ceiling(row) - row.screenMillis
                        row.screenMillis = ceiling(row)
                    }
                    return
                }
                var left = missing
                open.forEachIndexed { index, row ->
                    val capacity = ceiling(row) - row.screenMillis
                    val share = if (index == open.lastIndex) left else missing * capacity / room
                    val add = minOf(capacity, share.coerceAtLeast(0L), left)
                    row.screenMillis += add
                    left -= add
                }
                missing = left
                if (left <= 0L) return
            }
        }

        fun fillGreedy(targets: List<MutableHourlyActivity>, ceiling: (MutableHourlyActivity) -> Long) {
            for (row in targets) {
                if (missing <= 0L) return
                val room = (ceiling(row) - row.screenMillis).coerceAtLeast(0L)
                if (room <= 0L) continue
                val add = minOf(room, missing)
                row.screenMillis += add
                missing -= add
            }
        }

        fillProportional(elapsed.filter { appMillis(it) > it.screenMillis }) { row ->
            minOf(row.expectedMillis, maxOf(row.screenMillis, appMillis(row)))
        }
        fillGreedy(elapsed.sortedByDescending { it.hourStart }) { row -> row.expectedMillis }
    }

    private data class MutableHourlyActivity(
        val hourStart: Long,
        var screenMillis: Long = 0L,
        val apps: MutableList<HourlyAppLine> = mutableListOf(),
        var coverageMillis: Long = 0L,
        var batteryCoverageMillis: Long = 0L,
        var expectedMillis: Long = 0L,
        var usageGapCount: Int = 0,
        var batteryGapCount: Int = 0,
        var usageStatus: String = "UNKNOWN",
        var batteryStatus: String = "UNKNOWN",
        var permissionStatus: String = "UNKNOWN"
    )

    /** Returns the exact foreground-app session currently recorded by the analytics collector. */
    @Synchronized fun currentOpenAppSession(): AppSession? = readableDatabase.rawQuery(
        "SELECT package_name, started_at, ended_at FROM app_sessions WHERE ended_at IS NULL ORDER BY started_at DESC LIMIT 1",
        null
    ).use { cursor ->
        if (!cursor.moveToFirst()) null
        else AppSession(cursor.getString(0), cursor.getLong(1), if (cursor.isNull(2)) null else cursor.getLong(2))
    }

    /**
     * Returns battery attribution accumulated by the exact currently-open app session.
     * This deliberately avoids hourly aggregates, which cannot be clipped accurately to a
     * short foreground-session window and may include time from earlier apps in that hour.
     */
    @Synchronized fun currentAppSessionBatteryUsage(packageName: String, startedAt: Long): AppBatteryUsage? {
        if (packageName.isBlank() || startedAt <= 0L) return null
        return readableDatabase.rawQuery(
            "SELECT bas.attributed_mah,bas.sample_count,bas.attribution_ms " +
                "FROM battery_app_sessions bas " +
                "JOIN app_sessions s ON s.id=bas.app_session_id " +
                "WHERE bas.package_name=? AND bas.started_at=? AND s.ended_at IS NULL " +
                "ORDER BY bas.app_session_id DESC LIMIT 1",
            arrayOf(packageName, startedAt.toString())
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else AppBatteryUsage(
                consumedMah = cursor.getDouble(0).coerceAtLeast(0.0),
                sampleCount = cursor.getInt(1).coerceAtLeast(0),
                averageConfidence = 0.0,
                batteryAttributionMillis = cursor.getLong(2).coerceAtLeast(0L)
            )
        }
    }

    @Synchronized fun openScreen(at: Long) {
        synchronized(SCREEN_SESSION_LOCK) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                openScreenInTransaction(db, at)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun openScreenInTransaction(db: SQLiteDatabase, at: Long) {
        val exists = db.rawQuery("SELECT 1 FROM screen_sessions WHERE ended_at IS NULL LIMIT 1", null).use { it.moveToFirst() }
        if (!exists) {
            val rowId = db.insertOrThrow("screen_sessions", null, ContentValues().apply { put("started_at", at) })
            check(rowId > 0L) { "Could not persist screen session start" }
        }
    }

    private fun closeScreenInTransaction(db: SQLiteDatabase, at: Long): Boolean {
        val hadOpen = db.rawQuery("SELECT 1 FROM screen_sessions WHERE ended_at IS NULL LIMIT 1", null).use { it.moveToFirst() }
        if (hadOpen) db.execSQL("UPDATE screen_sessions SET ended_at=MAX(started_at, ?) WHERE ended_at IS NULL", arrayOf(at))
        return hadOpen
    }

    @Synchronized fun closeScreen(at: Long): Boolean = synchronized(SCREEN_SESSION_LOCK) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val changed = closeScreenInTransaction(db, at)
            db.setTransactionSuccessful()
            changed
        } finally {
            db.endTransaction()
        }
    }

    /** Keeps exactly one foreground package open, even when the UsageEvents and Accessibility collectors write concurrently. */
    @Synchronized fun openApp(pkg: String, at: Long): Boolean {
        if (pkg.isBlank()) return false
        return synchronized(APP_SESSION_LOCK) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val closedPreviousSession = openAppInTransaction(db, pkg, at)
                db.setTransactionSuccessful()
                closedPreviousSession
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun openAppInTransaction(db: SQLiteDatabase, pkg: String, at: Long): Boolean {
        val current = db.rawQuery(
            "SELECT package_name FROM app_sessions WHERE ended_at IS NULL ORDER BY started_at DESC LIMIT 1",
            null
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        if (current == pkg) return false
        val closedPreviousSession = current != null
        // Do not advance gap_screen_compacted_until here. The screen-on portion of the
        // newly opened attribution gap must first be written by compactAppGapScreenUsage().
        db.execSQL("""UPDATE app_sessions SET ended_at=MAX(started_at, ?), gap_end_at=NULL
            WHERE ended_at IS NULL""", arrayOf(at))
        syncBatteryAppSessionEnds(db)
        val rowId = db.insertOrThrow("app_sessions", null, ContentValues().apply {
            put("package_name", pkg)
            put("started_at", at)
        })
        check(rowId > 0L) { "Could not persist app session start" }
        // A newly observed session closes the previous session's pending attribution gap.
        // Its screen-on portion is compacted separately; its battery interval portions are
        // allocated by the same session timeline used below.
        val finalizedGap = db.update(
            "app_sessions",
            ContentValues().apply { put("gap_end_at", at.coerceAtLeast(0L)) },
            "id=(SELECT id FROM app_sessions WHERE ended_at IS NOT NULL AND gap_end_at IS NULL AND id<>? AND ended_at<=? ORDER BY ended_at DESC,id DESC LIMIT 1)",
            arrayOf(rowId.toString(), at.toString())
        ) > 0
        beginAppPowerStreakSession(db, pkg, rowId, at)
        return closedPreviousSession || finalizedGap
    }

    /**
     * Advance the current-app power streak as soon as a foreground session opens, not only
     * after its first successful battery allocation. This preserves the correct latest exit
     * time even when a short session has no usable battery sample before the next app switch.
     */
    private fun beginAppPowerStreakSession(
        db: SQLiteDatabase,
        packageName: String,
        sessionId: Long,
        startedAt: Long
    ) {
        if (packageName.isBlank() || sessionId <= 0L || startedAt <= 0L) return
        data class PreviousStreak(
            val sessionEndAt: Long?,
            val streakStartedAt: Long,
            val joules: Double,
            val energyMillis: Long,
            val energySamples: Int,
            val lastSampledAt: Long
        )
        val previous = db.rawQuery(
            "SELECT last_session_end_at,streak_started_at,attributed_joules,energy_attribution_ms,energy_sample_count,last_sampled_at " +
                "FROM app_power_streaks WHERE package_name=?",
            arrayOf(packageName)
        ).use { c ->
            if (!c.moveToFirst()) null else PreviousStreak(
                if (c.isNull(0)) null else c.getLong(0), c.getLong(1),
                c.getDouble(2).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                c.getLong(3).coerceAtLeast(0L), c.getInt(4).coerceAtLeast(0), c.getLong(5).coerceAtLeast(0L)
            )
        }
        val gap = previous?.sessionEndAt?.let { startedAt - it }
        val joinsPreviousStreak = previous != null && gap != null && gap >= 0L && gap < APP_POWER_SESSION_GAP_MS
        val values = ContentValues().apply {
            put("package_name", packageName)
            put("last_session_id", sessionId)
            put("last_session_started_at", startedAt)
            putNull("last_session_end_at")
            put("streak_started_at", if (joinsPreviousStreak) previous!!.streakStartedAt else startedAt)
            put("attributed_joules", if (joinsPreviousStreak) previous!!.joules else 0.0)
            put("energy_attribution_ms", if (joinsPreviousStreak) previous!!.energyMillis else 0L)
            put("energy_sample_count", if (joinsPreviousStreak) previous!!.energySamples else 0)
            put("last_sampled_at", if (joinsPreviousStreak) previous!!.lastSampledAt else 0L)
        }
        check(db.insertWithOnConflict("app_power_streaks", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
            "Could not start current-app power streak"
        }
    }

    private fun closeAppInTransaction(db: SQLiteDatabase, at: Long, packageName: String? = null): Boolean {
        val targetPackage = packageName?.takeIf { it.isNotBlank() }
        val hasMatchingOpen = if (targetPackage == null) {
            db.rawQuery("SELECT 1 FROM app_sessions WHERE ended_at IS NULL LIMIT 1", null).use { it.moveToFirst() }
        } else {
            db.rawQuery(
                "SELECT 1 FROM app_sessions WHERE ended_at IS NULL AND package_name=? LIMIT 1",
                arrayOf(targetPackage)
            ).use { it.moveToFirst() }
        }
        if (hasMatchingOpen) {
            if (targetPackage == null) {
                // Keep the screen-gap compaction cursor at its last committed position.
                // compactAppGapScreenUsage() advances it only after writing the gap to hourly rows.
                db.execSQL("""UPDATE app_sessions SET ended_at=MAX(started_at, ?), gap_end_at=NULL
                    WHERE ended_at IS NULL""", arrayOf(at))
            } else {
                db.execSQL(
                    "UPDATE app_sessions SET ended_at=MAX(started_at, ?), gap_end_at=NULL WHERE ended_at IS NULL AND package_name=?",
                    arrayOf(at, targetPackage)
                )
            }
            syncBatteryAppSessionEnds(db)
        }
        return hasMatchingOpen
    }

    /** A PAUSED event only closes the matching package when UsageEvents is the active app detector. */
    @Synchronized fun closeApp(at: Long, packageName: String? = null): Boolean = synchronized(APP_SESSION_LOCK) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val changed = closeAppInTransaction(db, at, packageName)
            db.setTransactionSuccessful()
            changed
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Atomically records an event's idempotency key and applies its session transition. If any
     * session write fails, the event key rolls back too, allowing the collector to retry it.
     */
    @Synchronized fun applyUsageEventAtomically(
        eventKey: String,
        eventTime: Long,
        eventType: Int,
        screenInteractiveType: Int,
        screenNonInteractiveType: Int,
        appResumedType: Int,
        appPausedType: Int,
        packageName: String,
        accessibilityOwnsSessionTracking: Boolean
    ): UsageEventApplyResult = synchronized(SCREEN_SESSION_LOCK) {
        synchronized(APP_SESSION_LOCK) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val marker = ContentValues().apply {
                    put("event_key", eventKey)
                    put("event_time", eventTime)
                }
                val inserted = db.insertWithOnConflict(
                    "processed_usage_events", null, marker, SQLiteDatabase.CONFLICT_IGNORE
                )
                val duplicate = if (inserted == -1L) {
                    db.rawQuery(
                        "SELECT 1 FROM processed_usage_events WHERE event_key=? LIMIT 1",
                        arrayOf(eventKey)
                    ).use { it.moveToFirst() }
                } else false
                if (inserted == -1L && !duplicate) {
                    throw IllegalStateException("Could not persist UsageEvents idempotency marker")
                }
                val result = if (duplicate) {
                    UsageEventApplyResult(false, false)
                } else {
                    var completed = false
                    if (!accessibilityOwnsSessionTracking) {
                        when (eventType) {
                            screenInteractiveType -> openScreenInTransaction(db, eventTime)
                            screenNonInteractiveType -> {
                                completed = closeScreenInTransaction(db, eventTime) || completed
                                completed = closeAppInTransaction(db, eventTime) || completed
                            }
                            appResumedType -> if (packageName.isNotBlank()) {
                                completed = openAppInTransaction(db, packageName, eventTime) || completed
                            }
                            appPausedType -> if (packageName.isNotBlank()) {
                                completed = closeAppInTransaction(db, eventTime, packageName) || completed
                            }
                        }
                    }
                    UsageEventApplyResult(true, completed)
                }
                // A duplicate is a successful no-op. Any exception before this point rolls the
                // marker back together with the session writes.
                db.setTransactionSuccessful()
                result
            } finally {
                db.endTransaction()
            }
        }
    }

    data class Totals(val today: Long, val week: Long, val month: Long, val year: Long, val lifetime: Long)
    data class ScreenRangeSummary(val totalMillis: Long, val dailyAverageMillis: Long, val dayCount: Int)
    data class ScreenDayTotal(val date: LocalDate, val totalMillis: Long)
    data class HourlyScreenUsage(val hourMillis: List<Long>, val totalMillis: Long, val dayCount: Int)
    data class AppDayTotal(val date: LocalDate, val totalMillis: Long)
    data class AppTotal(val packageName: String, val millis: Long, val launches: Int, val lastUsed: Long)
    data class AppSession(val packageName: String, val startedAt: Long, val endedAt: Long?)
    data class AppBatteryUsage(
        val consumedMah: Double,
        val sampleCount: Int,
        val averageConfidence: Double,
        val batteryAttributionMillis: Long = 0L,
        val consumedJoules: Double = 0.0,
        val energySampleCount: Int = 0,
        val energyAttributionMillis: Long = 0L
    )
    data class DeviceBatteryUsage(
        val consumedMah: Double,
        val sampleCount: Int,
        val averageConfidence: Double,
        val firstSampledAt: Long?
    )
    data class BatterySamplingBaseline(
        val sampledAt: Long,
        val currentMicroAmps: Long?,
        val chargeCounterMicroAh: Long?,
        val voltageMillivolts: Int? = null
    )
    data class UsageEventApplyResult(val newlyProcessed: Boolean, val sessionCompleted: Boolean)
    data class CompactionBatch(val compactedRows: Int, val hasMore: Boolean)

    /** Clears only the cumulative baseline; already-collected per-app history is retained. */
    /** Persist the independent remaining-mAh baseline; never touches attribution baselines. */
    @Synchronized fun remainingDischargeBaseline(): RemainingDischargeBaseline? {
        val db = readableDatabase
        return db.rawQuery("SELECT sampled_at,elapsed_realtime_ms,charge_counter_uah,screen_on,plugged FROM remaining_discharge_state WHERE state_id=1", null).use { c ->
            if (!c.moveToFirst()) null else RemainingDischargeBaseline(c.getLong(0), c.getLong(1), c.getLong(2), c.getInt(3)!=0, c.getInt(4)!=0)
        }
    }
    @Synchronized fun saveRemainingDischargeBaseline(b: RemainingDischargeBaseline) {
        val values = ContentValues().apply { put("state_id",1); put("sampled_at",b.sampledAt); put("elapsed_realtime_ms",b.elapsedRealtimeMs); put("charge_counter_uah",b.chargeCounterUah); put("screen_on",if(b.screenOn)1 else 0); put("plugged",if(b.plugged)1 else 0) }
        writableDatabase.insertWithOnConflict("remaining_discharge_state", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }
    @Synchronized fun addRemainingDischargeHourly(hourStart: Long, onMah: Double, offMah: Double, count: Int, firstAt: Long, lastAt: Long) {
        val db=writableDatabase; db.beginTransaction()
        try {
            db.execSQL("INSERT INTO hourly_remaining_discharge(hour_start,on_screen_mah,off_screen_mah,whole_device_mah,sample_count,first_sampled_at,last_sampled_at) VALUES(?,?,?,?,?,?,?) ON CONFLICT(hour_start) DO UPDATE SET on_screen_mah=on_screen_mah+excluded.on_screen_mah,off_screen_mah=off_screen_mah+excluded.off_screen_mah,whole_device_mah=whole_device_mah+excluded.whole_device_mah,sample_count=sample_count+excluded.sample_count,first_sampled_at=MIN(first_sampled_at,excluded.first_sampled_at),last_sampled_at=MAX(last_sampled_at,excluded.last_sampled_at)", arrayOf(hourStart,onMah,offMah,onMah+offMah,count,firstAt,lastAt))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    data class RemainingDischargeBaseline(val sampledAt:Long,val elapsedRealtimeMs:Long,val chargeCounterUah:Long,val screenOn:Boolean,val plugged:Boolean)

    @Synchronized fun clearBatteryPowerBaselines() {
        writableDatabase.delete("battery_power_baselines", null, null)
    }

    /**
     * Loads the authoritative SQLite sample baseline. The legacy SharedPreferences values are
     * copied only when the new row does not exist, so upgrading never discards the last sample.
     */
    @Synchronized fun loadOrMigrateBatterySamplingBaseline(
        legacySampledAt: Long,
        legacyCurrentMicroAmps: Long?,
        legacyChargeCounterMicroAh: Long?,
        legacyVoltageMillivolts: Int? = null
    ): BatterySamplingBaseline? {
        val db = writableDatabase
        db.beginTransaction()
        try {
            var baseline = readBatterySamplingBaseline(db)
            if (baseline == null && legacySampledAt > 0L) {
                saveBatterySamplingBaselineInTransaction(
                    db, legacySampledAt, legacyCurrentMicroAmps, legacyChargeCounterMicroAh, legacyVoltageMillivolts
                )
                baseline = readBatterySamplingBaseline(db)
            }
            db.setTransactionSuccessful()
            return baseline
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized fun saveBatterySamplingBaseline(
        sampledAt: Long,
        currentMicroAmps: Long?,
        chargeCounterMicroAh: Long?,
        voltageMillivolts: Int? = null
    ) {
        require(sampledAt > 0L)
        val db = writableDatabase
        db.beginTransaction()
        try {
            saveBatterySamplingBaselineInTransaction(db, sampledAt, currentMicroAmps, chargeCounterMicroAh, voltageMillivolts)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Persists a new baseline and the corresponding coverage outcome as one atomic operation. */
    @Synchronized fun saveBatterySamplingBaselineAndCoverage(
        sampledAt: Long,
        currentMicroAmps: Long?,
        chargeCounterMicroAh: Long?,
        coverageStartAt: Long,
        coverageEndAt: Long,
        coverageAvailable: Boolean,
        coverageStatus: String,
        voltageMillivolts: Int? = null
    ) {
        require(sampledAt > 0L)
        val db = writableDatabase
        db.beginTransaction()
        try {
            saveBatterySamplingBaselineInTransaction(db, sampledAt, currentMicroAmps, chargeCounterMicroAh, voltageMillivolts)
            recordBatteryCoverageInTransaction(
                db, coverageStartAt, coverageEndAt, coverageAvailable, coverageStatus
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Deletes screen, app-usage and battery tracking history while retaining the database schema.
     * USB peripheral records live in usb_counter.db and are not touched by this method.
     */
    @Synchronized fun clearAllTrackingHistory() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val historyTables = listOf(
                "screen_sessions",
                "app_sessions",
                "processed_usage_events",
                "daily_screen_usage",
                "daily_app_usage",
                "battery_power_baselines",
                "app_battery_samples",
                "daily_app_battery_usage",
                "battery_app_sessions",
                "app_power_streaks",
                "device_power_intervals",
                "app_power_intervals",
                "hourly_screen_usage",
                "hourly_app_usage",
                "hourly_tracking_health",
                "tracking_runtime_state",
                "hourly_device_battery_usage",
                "hourly_matched_device_battery_usage",
                "hourly_matched_app_battery_usage",
                "battery_attribution_intervals",
                "battery_sampling_state",
                "tracking_boot_state",
                "hourly_remaining_discharge",
                "remaining_discharge_state"
            )
            for (table in historyTables) db.delete(table, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Counts records that a local-calendar date-range clear will remove. */
    @Synchronized fun previewTrackingHistoryClear(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): TrackingHistoryClearPreview {
        require(startInclusive > 0L && endExclusive > startInclusive)
        return previewTrackingHistoryClear(writableDatabase, startInclusive, endExclusive, now)
    }

    private fun previewTrackingHistoryClear(
        db: SQLiteDatabase,
        startInclusive: Long,
        endExclusive: Long,
        now: Long
    ): TrackingHistoryClearPreview {
        fun count(table: String, where: String, args: Array<String>): Int =
            db.rawQuery("SELECT COUNT(*) FROM $table WHERE $where", args).use { c ->
                if (c.moveToFirst()) c.getLong(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0
            }
        val start = startInclusive.toString()
        val end = endExclusive.toString()
        val current = now.toString()
        val overlap = "started_at<? AND COALESCE(ended_at,?)>?"
        val overlapArgs = arrayOf(end, current, start)
        val appOverlap = "((started_at<? AND COALESCE(ended_at,?)>?) OR " +
            "(ended_at IS NOT NULL AND ended_at<? AND COALESCE(gap_end_at,?)>?))"
        val appOverlapArgs = arrayOf(end, current, start, end, current, start)
        val appIds = "SELECT id FROM app_sessions WHERE $appOverlap"
        val zone = ZoneId.systemDefault()
        val firstDate = Instant.ofEpochMilli(startInclusive).atZone(zone).toLocalDate().toString()
        val lastDate = Instant.ofEpochMilli(endExclusive - 1L).atZone(zone).toLocalDate().toString()
        val hourWhere = "hour_start>=? AND hour_start<?"
        val hourArgs = arrayOf(start, end)
        val dailyWhere = "usage_date>=? AND usage_date<=?"
        val dailyArgs = arrayOf(firstDate, lastDate)
        val hourlyTables = listOf(
            "hourly_screen_usage", "hourly_app_usage", "hourly_tracking_health",
            "hourly_device_battery_usage", "hourly_matched_device_battery_usage",
            "hourly_matched_app_battery_usage", "hourly_remaining_discharge"
        )
        val dailyTables = listOf("daily_screen_usage", "daily_app_usage", "daily_app_battery_usage")
        val hourlyCount = hourlyTables.sumOf { count(it, hourWhere, hourArgs) }
        val dailyCount = dailyTables.sumOf { count(it, dailyWhere, dailyArgs) }
        val appPowerWhere = "app_session_id IN ($appIds) OR (overlap_start<? AND overlap_end>?)"
        val appPowerArgs = appOverlapArgs + arrayOf(end, start)
        val batteryAppWhere = "app_session_id IN ($appIds) OR (started_at<? AND COALESCE(ended_at,?)>?)"
        val batteryAppArgs = appOverlapArgs + overlapArgs
        val streakWhere = "last_session_id IN ($appIds) OR (streak_started_at<? AND COALESCE(last_session_end_at,?)>?)"
        val streakArgs = appOverlapArgs + arrayOf(end, current, start)
        return TrackingHistoryClearPreview(
            screenSessions = count("screen_sessions", overlap, overlapArgs),
            appSessions = count("app_sessions", appOverlap, appOverlapArgs),
            processedUsageEvents = count("processed_usage_events", "event_time>=? AND event_time<?", hourArgs),
            appBatterySamples = count("app_battery_samples", "sampled_at>=? AND sampled_at<?", hourArgs),
            batteryAppSessionRows = count("battery_app_sessions", batteryAppWhere, batteryAppArgs),
            dailyAggregateRows = dailyCount,
            hourlyAggregateRows = hourlyCount,
            batteryAttributionIntervals = count("battery_attribution_intervals", "interval_start<? AND interval_end>?", arrayOf(end, start)),
            devicePowerIntervals = count("device_power_intervals", "segment_start<? AND segment_end>?", arrayOf(end, start)),
            appPowerIntervals = count("app_power_intervals", appPowerWhere, appPowerArgs),
            appPowerStreaks = count("app_power_streaks", streakWhere, streakArgs),
            boundaryScreenSessions = count("screen_sessions", "$overlap AND (started_at<? OR COALESCE(ended_at,?)>?)", overlapArgs + arrayOf(start, current, end)),
            boundaryAppSessions = count("app_sessions", "$appOverlap AND (started_at<? OR COALESCE(gap_end_at,?)>?)", appOverlapArgs + arrayOf(start, current, end)),
            openScreenSessions = count("screen_sessions", "started_at<? AND ended_at IS NULL", arrayOf(end)),
            openAppSessions = count("app_sessions", "started_at<? AND ended_at IS NULL", arrayOf(end)),
            batteryBaselineInRange = count("battery_sampling_state", "sampled_at>=? AND sampled_at<?", hourArgs) > 0,
            remainingDischargeBaselineInRange = count("remaining_discharge_state", "sampled_at>=? AND sampled_at<?", hourArgs) > 0
        )
    }

    /**
     * Deletes selected date buckets and every retained raw session that overlaps the range.
     * A session crossing either date boundary is deleted in full, as selected by the user.
     */
    @Synchronized fun clearTrackingHistoryBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): TrackingHistoryClearResult {
        require(startInclusive > 0L && endExclusive > startInclusive)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val preview = previewTrackingHistoryClear(db, startInclusive, endExclusive, now)
            val start = startInclusive.toString()
            val end = endExclusive.toString()
            val current = now.toString()
            val overlap = "started_at<? AND COALESCE(ended_at,?)>?"
            val overlapArgs = arrayOf(end, current, start)
            val appOverlap = "((started_at<? AND COALESCE(ended_at,?)>?) OR " +
                "(ended_at IS NOT NULL AND ended_at<? AND COALESCE(gap_end_at,?)>?))"
            val appOverlapArgs = arrayOf(end, current, start, end, current, start)
            val appIds = "SELECT id FROM app_sessions WHERE $appOverlap"
            val zone = ZoneId.systemDefault()
            val firstDate = Instant.ofEpochMilli(startInclusive).atZone(zone).toLocalDate().toString()
            val lastDate = Instant.ofEpochMilli(endExclusive - 1L).atZone(zone).toLocalDate().toString()
            val hourWhere = "hour_start>=? AND hour_start<?"
            val hourArgs = arrayOf(start, end)
            val dailyWhere = "usage_date>=? AND usage_date<=?"
            val dailyArgs = arrayOf(firstDate, lastDate)

            // Remove dependent app/session ledgers before their parent session rows.
            db.delete("battery_app_sessions",
                "app_session_id IN ($appIds) OR (started_at<? AND COALESCE(ended_at,?)>?)",
                appOverlapArgs + overlapArgs)
            db.delete("app_power_intervals",
                "app_session_id IN ($appIds) OR (overlap_start<? AND overlap_end>?)",
                appOverlapArgs + arrayOf(end, start))
            db.delete("app_power_streaks", "last_session_id IN ($appIds) OR (streak_started_at<? AND COALESCE(last_session_end_at,?)>?)",
                appOverlapArgs + arrayOf(end, current, start))
            db.delete("battery_attribution_intervals", "interval_start<? AND interval_end>?", arrayOf(end, start))
            db.delete("device_power_intervals", "segment_start<? AND segment_end>?", arrayOf(end, start))
            db.delete("app_battery_samples", "sampled_at>=? AND sampled_at<?", hourArgs)
            db.delete("processed_usage_events", "event_time>=? AND event_time<?", hourArgs)

            listOf("daily_screen_usage", "daily_app_usage", "daily_app_battery_usage").forEach {
                db.delete(it, dailyWhere, dailyArgs)
            }
            listOf(
                "hourly_screen_usage", "hourly_app_usage", "hourly_tracking_health",
                "hourly_device_battery_usage", "hourly_matched_device_battery_usage",
                "hourly_matched_app_battery_usage", "hourly_remaining_discharge"
            ).forEach { db.delete(it, hourWhere, hourArgs) }

            db.delete("screen_sessions", overlap, overlapArgs)
            db.delete("app_sessions", appOverlap, appOverlapArgs)
            db.delete("tracking_runtime_state", "last_heartbeat_at>=? AND last_heartbeat_at<?", hourArgs)
            if (preview.batteryBaselineInRange) db.delete("battery_sampling_state", "sampled_at>=? AND sampled_at<?", hourArgs)
            if (preview.remainingDischargeBaselineInRange) db.delete("remaining_discharge_state", "sampled_at>=? AND sampled_at<?", hourArgs)
            db.setTransactionSuccessful()
            return TrackingHistoryClearResult(
                preview,
                batteryBaselineCleared = preview.batteryBaselineInRange,
                remainingDischargeBaselineCleared = preview.remainingDischargeBaselineInRange
            )
        } finally {
            db.endTransaction()
        }
    }

    /** Clears only transient sampling/retry state, never hourly or legacy history. */
    @Synchronized fun resetBatterySamplingState() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            resetBatterySamplingStateInTransaction(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun resetBatterySamplingStateInTransaction(db: SQLiteDatabase) {
        // Screen/charging transitions establish a new measurement period. Gap ownership remains
        // tied to foreground-session boundaries, while the battery baseline is reset independently.
        // Legacy one-sample-tail columns are retained for old database/backup compatibility only.
        db.delete("battery_sampling_state", null, null)
        // A zero-timestamp row is an intentional reset tombstone. It prevents stale legacy
        // SharedPreferences values from being re-imported after a reset if their clear fails.
        val resetValues = ContentValues().apply {
            put("state_id", 1)
            put("sampled_at", 0L)
            putNull("current_ua")
            putNull("charge_counter_uah")
            putNull("voltage_mv")
        }
        check(db.insertOrThrow("battery_sampling_state", null, resetValues) > 0L) {
            "Could not persist battery sampling reset marker"
        }
        db.delete("battery_attribution_intervals", null, null)
    }

    private fun readBatterySamplingBaseline(db: SQLiteDatabase): BatterySamplingBaseline? =
        db.rawQuery(
            "SELECT sampled_at, current_ua, charge_counter_uah, voltage_mv FROM battery_sampling_state WHERE state_id=1",
            null
        ).use { c ->
            if (!c.moveToFirst()) null else BatterySamplingBaseline(
                sampledAt = c.getLong(0),
                currentMicroAmps = if (c.isNull(1)) null else c.getLong(1),
                chargeCounterMicroAh = if (c.isNull(2)) null else c.getLong(2),
                voltageMillivolts = if (c.isNull(3)) null else c.getInt(3)
            )
        }

    private fun saveBatterySamplingBaselineInTransaction(
        db: SQLiteDatabase,
        sampledAt: Long,
        currentMicroAmps: Long?,
        chargeCounterMicroAh: Long?,
        voltageMillivolts: Int? = null
    ) {
        val values = ContentValues().apply {
            put("state_id", 1)
            put("sampled_at", sampledAt)
            if (currentMicroAmps == null) putNull("current_ua") else put("current_ua", currentMicroAmps)
            if (chargeCounterMicroAh == null) putNull("charge_counter_uah") else put("charge_counter_uah", chargeCounterMicroAh)
            if (voltageMillivolts == null) putNull("voltage_mv") else put("voltage_mv", voltageMillivolts)
        }
        check(db.insertWithOnConflict(
            "battery_sampling_state", null, values, SQLiteDatabase.CONFLICT_REPLACE
        ) != -1L) { "Could not persist battery sampling baseline" }
    }

    /** Cumulative Android BatteryStats pwi values from the previous successful sample. */
    @Synchronized fun batteryPowerBaselines(): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        readableDatabase.rawQuery("SELECT stat_key, power_mah FROM battery_power_baselines", null).use { c ->
            while (c.moveToNext()) result[c.getString(0)] = c.getDouble(1)
        }
        return result
    }

    /** Atomically advances the BatteryStats baseline and stores positive per-package deltas. */
    @Synchronized fun storeBatterySnapshot(
        newBaselines: Map<String, Double>,
        packageDeltasMah: Map<String, Double>,
        sampledAt: Long,
        source: String,
        confidence: Int,
        joules: Double? = null
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("battery_power_baselines", null, null)
            val baselineStatement = db.compileStatement("INSERT INTO battery_power_baselines(stat_key, power_mah) VALUES(?, ?)")
            baselineStatement.use { st ->
                newBaselines.forEach { (key, value) ->
                    if (key.isBlank() || !value.isFinite() || value < 0.0) return@forEach
                    st.clearBindings()
                    st.bindString(1, key)
                    st.bindDouble(2, value)
                    st.executeInsert()
                }
            }
            packageDeltasMah.forEach { (pkg, mah) ->
                if (pkg.isBlank() || !mah.isFinite() || mah <= 0.0001) return@forEach
                addHourlyBatteryAggregate(db, hourStartFor(sampledAt), pkg, mah, confidence)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Returns the current package's rolling foreground-streak power average. Consecutive app
     * sessions are joined only when the recorded gap from the previous exit is under 10 minutes.
     * Time in the background is never added to the power denominator.
     */
    @Synchronized fun currentAppPowerStreakAverageW(
        packageName: String,
        currentSessionStartedAt: Long,
        now: Long = System.currentTimeMillis()
    ): Double? {
        if (packageName.isBlank() || currentSessionStartedAt <= 0L || currentSessionStartedAt > now) return null
        return withConsistentRead { database ->
            data class Streak(
                val sessionId: Long,
                val sessionStartedAt: Long,
                val sessionEndedAt: Long?,
                val joules: Double,
                val attributionMillis: Long,
                val energySamples: Int
            )
            val streak = database.rawQuery(
                "SELECT last_session_id,last_session_started_at,last_session_end_at,attributed_joules,energy_attribution_ms,energy_sample_count " +
                    "FROM app_power_streaks WHERE package_name=?",
                arrayOf(packageName)
            ).use { c ->
                if (!c.moveToFirst()) null else Streak(
                    c.getLong(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2),
                    c.getDouble(3).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                    c.getLong(4).coerceAtLeast(0L), c.getInt(5).coerceAtLeast(0)
                )
            } ?: return@withConsistentRead null

            val sameForegroundSession = streak.sessionStartedAt == currentSessionStartedAt
            if (!sameForegroundSession) {
                val endedAt = streak.sessionEndedAt ?: database.rawQuery(
                    "SELECT ended_at FROM app_sessions WHERE id=? AND package_name=?",
                    arrayOf(streak.sessionId.toString(), packageName)
                ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
                val gap = endedAt?.let { currentSessionStartedAt - it } ?: return@withConsistentRead null
                if (gap < 0L || gap >= APP_POWER_SESSION_GAP_MS) return@withConsistentRead null
            }
            if (streak.energySamples <= 0 || streak.attributionMillis <= 0L || streak.joules <= 0.000001) {
                return@withConsistentRead null
            }
            (streak.joules / (streak.attributionMillis / 1_000.0)).takeIf { it.isFinite() && it > 0.0 }
        }
    }

    /** Battery estimate assigned to one app over a half-open time range. */
    data class PowerAverage(val joules: Double, val coverageMillis: Long, val sampleCount: Int) {
        val watts: Double? get() = if (coverageMillis > 0L && joules.isFinite() && joules > 0.000001) {
            (joules / (coverageMillis / 1_000.0)).takeIf { it.isFinite() && it > 0.0 }
        } else null
    }

    /** Whole-device average power over valid energy coverage in the requested rolling window. */
    @Synchronized fun deviceAveragePowerW(startInclusive: Long, endExclusive: Long): Double? {
        if (endExclusive <= startInclusive) return null
        var joules = 0.0
        var coveredMillis = 0L
        var samples = 0
        readableDatabase.rawQuery(
            "SELECT segment_start,segment_end,device_joules,energy_coverage_ms FROM device_power_intervals " +
                "WHERE segment_end>? AND segment_start<? ORDER BY segment_start",
            arrayOf(startInclusive.toString(), endExclusive.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val rowStart = c.getLong(0)
                val rowEnd = c.getLong(1)
                val rowDuration = (rowEnd - rowStart).coerceAtLeast(0L)
                val overlap = (minOf(rowEnd, endExclusive) - maxOf(rowStart, startInclusive)).coerceAtLeast(0L)
                if (rowDuration <= 0L || overlap <= 0L) continue
                val ratio = overlap.toDouble() / rowDuration.toDouble()
                val rowJoules = c.getDouble(2).takeIf { it.isFinite() && it > 0.0 } ?: continue
                val rowCoverage = c.getLong(3).coerceAtLeast(0L)
                if (rowCoverage <= 0L) continue
                joules += rowJoules * ratio
                coveredMillis += (rowCoverage.toDouble() * ratio).toLong().coerceAtLeast(0L)
                samples++
            }
        }
        return PowerAverage(joules, coveredMillis, samples).watts
    }

    /** Screen-on device energy, valid coverage and row count for a requested time window. */
    @Synchronized fun screenOnPowerAverage(startInclusive: Long, endExclusive: Long): PowerAverage? {
        if (endExclusive <= startInclusive) return null
        var joules = 0.0
        var coveredMillis = 0L
        var samples = 0
        readableDatabase.rawQuery(
            "SELECT segment_start,segment_end,screen_on_joules,screen_on_energy_ms FROM device_power_intervals " +
                "WHERE segment_end>? AND segment_start<? ORDER BY segment_start",
            arrayOf(startInclusive.toString(), endExclusive.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val rowStart = c.getLong(0)
                val rowEnd = c.getLong(1)
                val rowDuration = (rowEnd - rowStart).coerceAtLeast(0L)
                val overlap = (minOf(rowEnd, endExclusive) - maxOf(rowStart, startInclusive)).coerceAtLeast(0L)
                if (rowDuration <= 0L || overlap <= 0L) continue
                val ratio = overlap.toDouble() / rowDuration.toDouble()
                val rowJoules = c.getDouble(2).takeIf { it.isFinite() && it > 0.0 } ?: continue
                val rowCoverage = c.getLong(3).coerceAtLeast(0L)
                if (rowCoverage <= 0L) continue
                joules += rowJoules * ratio
                coveredMillis += (rowCoverage.toDouble() * ratio).toLong().coerceAtLeast(0L)
                samples++
            }
        }
        return PowerAverage(joules, coveredMillis, samples)
    }

    /** Compatibility wrapper retained for existing UI and analytics callers. */
    @Synchronized fun screenOnAveragePowerW(startInclusive: Long, endExclusive: Long): Double? =
        screenOnPowerAverage(startInclusive, endExclusive)?.watts

    /** Current app energy, valid foreground attribution coverage and row count in a time window. */
    @Synchronized fun appPowerAverage(packageName: String, startInclusive: Long, endExclusive: Long): PowerAverage? {
        if (packageName.isBlank() || endExclusive <= startInclusive) return null
        var joules = 0.0
        var coveredMillis = 0L
        var samples = 0
        readableDatabase.rawQuery(
            "SELECT overlap_start,overlap_end,consumed_joules,energy_attribution_ms FROM app_power_intervals " +
                "WHERE package_name=? AND overlap_end>? AND overlap_start<? ORDER BY overlap_start",
            arrayOf(packageName, startInclusive.toString(), endExclusive.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val rowStart = c.getLong(0)
                val rowEnd = c.getLong(1)
                val rowDuration = (rowEnd - rowStart).coerceAtLeast(0L)
                val overlap = (minOf(rowEnd, endExclusive) - maxOf(rowStart, startInclusive)).coerceAtLeast(0L)
                if (rowDuration <= 0L || overlap <= 0L) continue
                val rowJoules = c.getDouble(2).takeIf { it.isFinite() && it > 0.0 } ?: continue
                val rowCoverage = c.getLong(3).coerceAtLeast(0L)
                if (rowCoverage <= 0L) continue
                val ratio = overlap.toDouble() / rowDuration.toDouble()
                joules += rowJoules * ratio
                coveredMillis += (rowCoverage.toDouble() * ratio).toLong().coerceAtLeast(0L)
                samples++
            }
        }
        return PowerAverage(joules, coveredMillis, samples)
    }

    /** Compatibility wrapper retained for existing UI and analytics callers. */
    @Synchronized fun appAveragePowerW(packageName: String, startInclusive: Long, endExclusive: Long): Double? =
        appPowerAverage(packageName, startInclusive, endExclusive)?.watts

    @Synchronized fun appBatteryUsageBetween(
        packageName: String,
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): AppBatteryUsage {
        if (packageName.isBlank() || endExclusive <= startInclusive) return AppBatteryUsage(0.0, 0, 0.0)
        return batteryReconciliationBetween(startInclusive, endExclusive, now).apps[packageName]
            ?: AppBatteryUsage(0.0, 0, 0.0)
    }

    /** Returns per-app battery totals reconciled to same-hour whole-device discharge. */
    @Synchronized fun appBatteryUsageTotalsBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): Map<String, AppBatteryUsage> {
        if (endExclusive <= startInclusive) return emptyMap()
        return batteryReconciliationBetween(startInclusive, endExclusive, now).apps
    }

    /** Whole-device discharge for the same local-hour range used by app battery aggregates. */
    @Synchronized fun deviceBatteryUsageBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): DeviceBatteryUsage {
        if (endExclusive <= startInclusive) return DeviceBatteryUsage(0.0, 0, 0.0, null)
        val safeEnd = minOf(endExclusive, now + 1L)
        if (safeEnd <= startInclusive) return DeviceBatteryUsage(0.0, 0, 0.0, null)
        return withConsistentRead { database ->
            database.rawQuery(
                "SELECT COALESCE(SUM(consumed_mah),0), COALESCE(SUM(sample_count),0), " +
                    "COALESCE(SUM(confidence_sum),0), " +
                    "(SELECT MIN(first_sampled_at) FROM hourly_device_battery_usage) " +
                    "FROM hourly_device_battery_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(hourStartFor(startInclusive).toString(), (hourStartFor(safeEnd - 1L) + HOUR_MILLIS).toString())
            ).use { c ->
                if (!c.moveToFirst()) DeviceBatteryUsage(0.0, 0, 0.0, null)
                else {
                    val count = c.getInt(1)
                    DeviceBatteryUsage(
                        c.getDouble(0).coerceAtLeast(0.0), count,
                        if (count > 0) c.getDouble(2) / count.toDouble() else 0.0,
                        if (c.isNull(3)) null else c.getLong(3)
                    )
                }
            }
        }
    }

    data class BatteryDayTotal(
        val date: LocalDate,
        val appAttributedMah: Double,
        val deviceDischargeMah: Double,
        val appAttributedJoules: Double = 0.0,
        val deviceDischargeJoules: Double = 0.0,
        val unallocatedJoules: Double = 0.0
    )

    /**
     * Read-only reconciliation of app estimates against whole-device discharge, aligned by
     * local hour. Legacy app estimates in hours without device samples are preserved separately.
     * Historical rows are never rewritten by this calculation.
     */
    data class BatteryReconciliation(
        val deviceDischargeMah: Double,
        val appAttributedMah: Double,
        val unallocatedDeviceMah: Double,
        val unmatchedLegacyAppMah: Double,
        val adjustedOverAttributionMah: Double,
        val appAttributionMillis: Long,
        val deviceSampleCount: Int,
        val apps: Map<String, AppBatteryUsage>,
        val dailyTotals: List<BatteryDayTotal>,
        val deviceDischargeJoules: Double = 0.0,
        val appAttributedJoules: Double = 0.0,
        val unallocatedDeviceJoules: Double = 0.0,
        val unmatchedLegacyAppJoules: Double = 0.0,
        val adjustedOverAttributionJoules: Double = 0.0,
        val deviceEnergySampleCount: Int = 0,
        val appEnergySampleCount: Int = 0,
        val appAttributionSampleCount: Int = 0,
        val appEnergyAttributionMillis: Long = 0L
    )

    /**
     * Reconciles app-attributed estimates to whole-device discharge in each local hour.
     * V74 interval-paired hourly rows can be matched immediately, including inside the first
     * sampled hour. Historical/legacy rows keep the conservative V73 handling because their
     * exact sampling interval cannot be reconstructed. No source rows are modified or deleted.
     */
    @Synchronized fun batteryReconciliationBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): BatteryReconciliation {
        if (endExclusive <= startInclusive) {
            return BatteryReconciliation(0.0, 0.0, 0.0, 0.0, 0.0, 0L, 0, emptyMap(), emptyList())
        }
        val safeEnd = minOf(endExclusive, now + 1L)
        if (safeEnd <= startInclusive) {
            return BatteryReconciliation(0.0, 0.0, 0.0, 0.0, 0.0, 0L, 0, emptyMap(), emptyList())
        }
        val zone = ZoneId.systemDefault()
        val firstHour = hourStartFor(startInclusive)
        val endHour = hourStartFor(safeEnd - 1L) + HOUR_MILLIS

        data class MutableApp(
            var mah: Double = 0.0,
            var count: Int = 0,
            var confidenceSum: Double = 0.0,
            var attributionMillis: Long = 0L,
            var energyAttributionMillis: Long = 0L,
            var joules: Double = 0.0,
            var energyCount: Int = 0
        )
        data class MutableDevice(
            var mah: Double = 0.0, var count: Int = 0, var firstSampledAt: Long = 0L,
            var joules: Double = 0.0, var energyCount: Int = 0
        )
        data class MutableDay(
            var appMah: Double = 0.0, var deviceMah: Double = 0.0,
            var appJoules: Double = 0.0, var deviceJoules: Double = 0.0, var unallocatedJoules: Double = 0.0
        )

        return withConsistentRead { database ->
            val appsByHour = linkedMapOf<Long, LinkedHashMap<String, MutableApp>>()
            val devicesByHour = linkedMapOf<Long, MutableDevice>()
            val matchedAppsByHour = linkedMapOf<Long, LinkedHashMap<String, MutableApp>>()
            val matchedDevicesByHour = linkedMapOf<Long, MutableDevice>()

            database.rawQuery(
                "SELECT hour_start,package_name,consumed_mah,battery_sample_count,confidence_sum,battery_attribution_ms," +
                    "consumed_joules,energy_sample_count,energy_attribution_ms FROM hourly_app_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(firstHour.toString(), endHour.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val hour = c.getLong(0)
                    val pkg = c.getString(1)
                    val item = appsByHour.getOrPut(hour) { linkedMapOf() }
                        .getOrPut(pkg) { MutableApp() }
                    item.mah += c.getDouble(2).coerceAtLeast(0.0)
                    item.count += c.getInt(3).coerceAtLeast(0)
                    item.confidenceSum += c.getDouble(4).coerceAtLeast(0.0)
                    item.attributionMillis += c.getLong(5).coerceAtLeast(0L)
                    if (!c.isNull(6)) item.joules += c.getDouble(6).coerceAtLeast(0.0)
                    item.energyCount += c.getInt(7).coerceAtLeast(0)
                    item.energyAttributionMillis += c.getLong(8).coerceAtLeast(0L)
                }
            }

            // Raw rows were written by older releases. Include them by their sample hour; they
            // will be marked unmatched when that hour has no whole-device sample.
            database.rawQuery(
                "SELECT package_name,sampled_at,consumed_mah,confidence FROM app_battery_samples " +
                    "WHERE compacted_at IS NULL AND sampled_at>=? AND sampled_at<? ORDER BY sampled_at",
                arrayOf(startInclusive.toString(), safeEnd.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val hour = hourStartFor(c.getLong(1), zone)
                    val pkg = c.getString(0)
                    val item = appsByHour.getOrPut(hour) { linkedMapOf() }
                        .getOrPut(pkg) { MutableApp() }
                    item.mah += c.getDouble(2).coerceAtLeast(0.0)
                    item.count += 1
                    item.confidenceSum += c.getInt(3).coerceAtLeast(0).toDouble()
                }
            }

            val firstDeviceSampleHour = database.rawQuery(
                "SELECT MIN(first_sampled_at) FROM hourly_device_battery_usage", null
            ).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) hourStartFor(c.getLong(0), zone) else null
            }
            database.rawQuery(
                "SELECT hour_start,consumed_mah,sample_count,first_sampled_at,consumed_joules,energy_sample_count FROM hourly_device_battery_usage " +
                    "WHERE hour_start>=? AND hour_start<?",
                arrayOf(firstHour.toString(), endHour.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    devicesByHour[c.getLong(0)] = MutableDevice(
                        c.getDouble(1).coerceAtLeast(0.0), c.getInt(2).coerceAtLeast(0), c.getLong(3),
                        if (c.isNull(4)) 0.0 else c.getDouble(4).coerceAtLeast(0.0), c.getInt(5).coerceAtLeast(0)
                    )
                }
            }

            // V74 stores parallel compact summaries only for app/device estimates written from
            // the same sampling transaction. This makes the first sampled hour safe to match,
            // while older V73 and earlier app estimates remain separately identifiable.
            database.rawQuery(
                "SELECT hour_start,package_name,consumed_mah,sample_count,confidence_sum,battery_attribution_ms," +
                    "consumed_joules,energy_sample_count,energy_attribution_ms FROM hourly_matched_app_battery_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(firstHour.toString(), endHour.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val hour = c.getLong(0)
                    val pkg = c.getString(1)
                    val item = matchedAppsByHour.getOrPut(hour) { linkedMapOf() }
                        .getOrPut(pkg) { MutableApp() }
                    item.mah += c.getDouble(2).coerceAtLeast(0.0)
                    item.count += c.getInt(3).coerceAtLeast(0)
                    item.confidenceSum += c.getDouble(4).coerceAtLeast(0.0)
                    item.attributionMillis += c.getLong(5).coerceAtLeast(0L)
                    if (!c.isNull(6)) item.joules += c.getDouble(6).coerceAtLeast(0.0)
                    item.energyCount += c.getInt(7).coerceAtLeast(0)
                    item.energyAttributionMillis += c.getLong(8).coerceAtLeast(0L)
                }
            }
            database.rawQuery(
                "SELECT hour_start,consumed_mah,sample_count,first_sampled_at,consumed_joules,energy_sample_count FROM hourly_matched_device_battery_usage " +
                    "WHERE hour_start>=? AND hour_start<?",
                arrayOf(firstHour.toString(), endHour.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    matchedDevicesByHour[c.getLong(0)] = MutableDevice(
                        c.getDouble(1).coerceAtLeast(0.0), c.getInt(2).coerceAtLeast(0), c.getLong(3),
                        if (c.isNull(4)) 0.0 else c.getDouble(4).coerceAtLeast(0.0), c.getInt(5).coerceAtLeast(0)
                    )
                }
            }

            val packageTotals = linkedMapOf<String, MutableApp>()
            val days = linkedMapOf<LocalDate, MutableDay>()
            var totalDevice = 0.0
            var totalMatchedApps = 0.0
            var unallocated = 0.0
            var unmatchedLegacy = 0.0
            var adjustedOver = 0.0
            var attributionMillis = 0L
            var deviceSampleCount = 0
            var totalDeviceJoules = 0.0
            var totalAppJoules = 0.0
            var unallocatedJoules = 0.0
            var unmatchedLegacyJoules = 0.0
            var adjustedOverJoules = 0.0
            var deviceEnergySampleCount = 0

            val allHours = (devicesByHour.keys + appsByHour.keys).toSortedSet()
            allHours.forEach { hour ->
                val date = Instant.ofEpochMilli(hour).atZone(zone).toLocalDate()
                val daily = days.getOrPut(date) { MutableDay() }
                val device = devicesByHour[hour]
                val appRows = appsByHour[hour].orEmpty()
                val rawAppMah = appRows.values.sumOf { it.mah.coerceAtLeast(0.0) }
                val rawAppJoules = appRows.values.sumOf { it.joules.coerceAtLeast(0.0) }

                if (device == null || device.mah <= 0.000001) {
                    unmatchedLegacy += rawAppMah
                    unmatchedLegacyJoules += rawAppJoules
                    return@forEach
                }

                totalDevice += device.mah
                deviceSampleCount += device.count
                daily.deviceMah += device.mah
                totalDeviceJoules += device.joules
                deviceEnergySampleCount += device.energyCount
                daily.deviceJoules += device.joules

                val pairedDevice = matchedDevicesByHour[hour]
                if (pairedDevice != null && pairedDevice.mah > 0.000001) {
                    val pairedApps = matchedAppsByHour[hour].orEmpty()
                    val pairedRawAppMah = pairedApps.values.sumOf { it.mah.coerceAtLeast(0.0) }
                    val pairedDeviceMah = minOf(pairedDevice.mah, device.mah)
                    val pairedAllowedAppMah = minOf(pairedRawAppMah, pairedDeviceMah)
                    val pairedFactor = if (pairedRawAppMah > 0.000001) {
                        pairedAllowedAppMah / pairedRawAppMah
                    } else 0.0

                    totalMatchedApps += pairedAllowedAppMah
                    daily.appMah += pairedAllowedAppMah
                    adjustedOver += (pairedRawAppMah - pairedAllowedAppMah).coerceAtLeast(0.0)
                    unallocated += (device.mah - pairedAllowedAppMah).coerceAtLeast(0.0)

                    val pairedDeviceJoules = minOf(pairedDevice.joules, device.joules)
                    val pairedRawAppJoules = pairedApps.values.sumOf { it.joules.coerceAtLeast(0.0) }
                    val pairedAllowedAppJoules = minOf(pairedRawAppJoules, pairedDeviceJoules)
                    val pairedEnergyFactor = if (pairedRawAppJoules > 0.000001) pairedAllowedAppJoules / pairedRawAppJoules else 0.0
                    totalAppJoules += pairedAllowedAppJoules
                    daily.appJoules += pairedAllowedAppJoules
                    val pairedUnallocatedJoules = (device.joules - pairedAllowedAppJoules).coerceAtLeast(0.0)
                    unallocatedJoules += pairedUnallocatedJoules
                    daily.unallocatedJoules += pairedUnallocatedJoules
                    adjustedOverJoules += (pairedRawAppJoules - pairedAllowedAppJoules).coerceAtLeast(0.0)

                    // Keep V73 and earlier records separate even when they share this clock hour.
                    // Only the V74 summary written alongside the corresponding device interval
                    // is eligible to contribute to the reconciled app ranking here.
                    unmatchedLegacy += (rawAppMah - pairedRawAppMah).coerceAtLeast(0.0)
                    unmatchedLegacyJoules += (rawAppJoules - pairedRawAppJoules).coerceAtLeast(0.0)

                    val pairedRawAttributionMillis = pairedApps.values.sumOf {
                        it.attributionMillis.coerceAtLeast(0L)
                    }
                    val pairedAllowedAttributionMillis = minOf(pairedRawAttributionMillis, HOUR_MILLIS)
                    var allocatedPairedAttributionMillis = 0L
                    val pairedRawEnergyAttributionMillis = pairedApps.values.sumOf {
                        it.energyAttributionMillis.coerceAtLeast(0L)
                    }
                    val pairedAllowedEnergyAttributionMillis =
                        (minOf(pairedRawEnergyAttributionMillis, HOUR_MILLIS).toDouble() * pairedEnergyFactor)
                            .roundToLong().coerceAtLeast(0L)
                    var allocatedPairedEnergyAttributionMillis = 0L
                    pairedApps.entries.forEachIndexed { index, (pkg, item) ->
                        val scaledMah = item.mah.coerceAtLeast(0.0) * pairedFactor
                        val remainingAttribution = (pairedAllowedAttributionMillis - allocatedPairedAttributionMillis)
                            .coerceAtLeast(0L)
                        val appAttributionMillis = if (pairedRawAttributionMillis <= 0L) 0L
                        else if (index == pairedApps.size - 1) remainingAttribution
                        else (pairedAllowedAttributionMillis.toDouble() *
                            item.attributionMillis.coerceAtLeast(0L).toDouble() /
                            pairedRawAttributionMillis.toDouble()).roundToLong().coerceIn(0L, remainingAttribution)
                        allocatedPairedAttributionMillis += appAttributionMillis
                        val remainingEnergyAttribution =
                            (pairedAllowedEnergyAttributionMillis - allocatedPairedEnergyAttributionMillis).coerceAtLeast(0L)
                        val appEnergyAttributionMillis = if (pairedRawEnergyAttributionMillis <= 0L) 0L
                        else if (index == pairedApps.size - 1) remainingEnergyAttribution
                        else (pairedAllowedEnergyAttributionMillis.toDouble() *
                            item.energyAttributionMillis.coerceAtLeast(0L).toDouble() /
                            pairedRawEnergyAttributionMillis.toDouble()).roundToLong()
                            .coerceIn(0L, remainingEnergyAttribution)
                        allocatedPairedEnergyAttributionMillis += appEnergyAttributionMillis
                        if (scaledMah <= 0.000001 && appAttributionMillis <= 0L && appEnergyAttributionMillis <= 0L) return@forEachIndexed
                        val total = packageTotals.getOrPut(pkg) { MutableApp() }
                        total.mah += scaledMah
                        total.count += item.count
                        total.confidenceSum += item.confidenceSum
                        total.attributionMillis += appAttributionMillis
                        total.energyAttributionMillis += appEnergyAttributionMillis
                        total.joules += item.joules.coerceAtLeast(0.0) * pairedEnergyFactor
                        total.energyCount += item.energyCount
                        attributionMillis += appAttributionMillis
                    }
                    return@forEach
                }

                // The first device-sampling hour can contain app history collected before the
                // whole-device baseline existed. Keep that app history as unmatched rather
                // than treating the partial device hour as a full comparison window.
                if (hour == firstDeviceSampleHour) {
                    unmatchedLegacy += rawAppMah
                    unmatchedLegacyJoules += rawAppJoules
                    unallocated += device.mah
                    unallocatedJoules += device.joules
                    daily.unallocatedJoules += device.joules
                    return@forEach
                }
                val allowedAppMah = minOf(rawAppMah, device.mah)
                val factor = if (rawAppMah > 0.000001) allowedAppMah / rawAppMah else 0.0
                totalMatchedApps += allowedAppMah
                daily.appMah += allowedAppMah
                adjustedOver += (rawAppMah - allowedAppMah).coerceAtLeast(0.0)
                unallocated += (device.mah - allowedAppMah).coerceAtLeast(0.0)
                val allowedAppJoules = minOf(rawAppJoules, device.joules)
                val energyFactor = if (rawAppJoules > 0.000001) allowedAppJoules / rawAppJoules else 0.0
                totalAppJoules += allowedAppJoules
                daily.appJoules += allowedAppJoules
                val hourUnallocatedJoules = (device.joules - allowedAppJoules).coerceAtLeast(0.0)
                unallocatedJoules += hourUnallocatedJoules
                daily.unallocatedJoules += hourUnallocatedJoules
                adjustedOverJoules += (rawAppJoules - allowedAppJoules).coerceAtLeast(0.0)

                val rawHourAttributionMillis = appRows.values.sumOf { it.attributionMillis.coerceAtLeast(0L) }
                val allowedHourAttributionMillis = minOf(rawHourAttributionMillis, HOUR_MILLIS)
                var allocatedHourAttributionMillis = 0L
                val rawHourEnergyAttributionMillis = appRows.values.sumOf { it.energyAttributionMillis.coerceAtLeast(0L) }
                val allowedHourEnergyAttributionMillis =
                    (minOf(rawHourEnergyAttributionMillis, HOUR_MILLIS).toDouble() * energyFactor)
                        .roundToLong().coerceAtLeast(0L)
                var allocatedHourEnergyAttributionMillis = 0L
                appRows.entries.forEachIndexed { index, (pkg, item) ->
                    val scaledMah = item.mah.coerceAtLeast(0.0) * factor
                    val remainingAttribution = (allowedHourAttributionMillis - allocatedHourAttributionMillis).coerceAtLeast(0L)
                    val appAttributionMillis = if (rawHourAttributionMillis <= 0L) 0L else if (index == appRows.size - 1) {
                        remainingAttribution
                    } else {
                        (allowedHourAttributionMillis.toDouble() * item.attributionMillis.coerceAtLeast(0L).toDouble() /
                            rawHourAttributionMillis.toDouble()).roundToLong().coerceIn(0L, remainingAttribution)
                    }
                    allocatedHourAttributionMillis += appAttributionMillis
                    val remainingEnergyAttribution =
                        (allowedHourEnergyAttributionMillis - allocatedHourEnergyAttributionMillis).coerceAtLeast(0L)
                    val appEnergyAttributionMillis = if (rawHourEnergyAttributionMillis <= 0L) 0L
                    else if (index == appRows.size - 1) remainingEnergyAttribution
                    else (allowedHourEnergyAttributionMillis.toDouble() *
                        item.energyAttributionMillis.coerceAtLeast(0L).toDouble() /
                        rawHourEnergyAttributionMillis.toDouble()).roundToLong()
                        .coerceIn(0L, remainingEnergyAttribution)
                    allocatedHourEnergyAttributionMillis += appEnergyAttributionMillis
                    if (scaledMah <= 0.000001 && appAttributionMillis <= 0L && appEnergyAttributionMillis <= 0L) return@forEachIndexed
                    val total = packageTotals.getOrPut(pkg) { MutableApp() }
                    total.mah += scaledMah
                    total.count += item.count
                    total.confidenceSum += item.confidenceSum
                    total.attributionMillis += appAttributionMillis
                    total.energyAttributionMillis += appEnergyAttributionMillis
                    total.joules += item.joules.coerceAtLeast(0.0) * energyFactor
                    total.energyCount += item.energyCount
                    attributionMillis += appAttributionMillis
                }
            }

            val appResults = packageTotals.mapValues { (_, item) ->
                AppBatteryUsage(
                    consumedMah = item.mah.coerceAtLeast(0.0),
                    sampleCount = item.count,
                    averageConfidence = if (item.count > 0) item.confidenceSum / item.count.toDouble() else 0.0,
                    batteryAttributionMillis = item.attributionMillis,
                    consumedJoules = item.joules.coerceAtLeast(0.0),
                    energySampleCount = item.energyCount,
                    energyAttributionMillis = item.energyAttributionMillis
                )
            }.filterValues { it.consumedMah > 0.000001 }

            BatteryReconciliation(
                deviceDischargeMah = totalDevice,
                appAttributedMah = totalMatchedApps,
                unallocatedDeviceMah = unallocated,
                unmatchedLegacyAppMah = unmatchedLegacy,
                adjustedOverAttributionMah = adjustedOver,
                appAttributionMillis = attributionMillis,
                deviceSampleCount = deviceSampleCount,
                apps = appResults,
                dailyTotals = days.filterValues { it.deviceMah > 0.000001 }.map { (date, value) ->
                    BatteryDayTotal(date, value.appMah, value.deviceMah, value.appJoules, value.deviceJoules, value.unallocatedJoules)
                }.sortedBy { it.date },
                deviceDischargeJoules = totalDeviceJoules,
                appAttributedJoules = totalAppJoules,
                unallocatedDeviceJoules = unallocatedJoules,
                unmatchedLegacyAppJoules = unmatchedLegacyJoules,
                adjustedOverAttributionJoules = adjustedOverJoules,
                deviceEnergySampleCount = deviceEnergySampleCount,
                appEnergySampleCount = packageTotals.values.sumOf { it.energyCount.coerceAtLeast(0) },
                appAttributionSampleCount = packageTotals.values.sumOf { it.count.coerceAtLeast(0) },
                appEnergyAttributionMillis = packageTotals.values.sumOf { it.energyAttributionMillis.coerceAtLeast(0L) }
            )
        }
    }

    /** Returns reconciled local-calendar-day totals; historical source rows remain untouched. */
    @Synchronized fun batteryDayTotalsBetween(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): List<BatteryDayTotal> = batteryReconciliationBetween(startInclusive, endExclusive, now).dailyTotals

    /** Returns each app's foreground duration within a sample interval. Open sessions are clipped to now. */
    @Synchronized fun appForegroundOverlapsBetween(startInclusive: Long, endExclusive: Long, now: Long = System.currentTimeMillis()): Map<String, Long> {
        if (endExclusive <= startInclusive) return emptyMap()
        val result = linkedMapOf<String, Long>()
        appSessionOverlapsWithin(readableDatabase, startInclusive, endExclusive, now).forEach { slice ->
            result[slice.packageName] = (result[slice.packageName] ?: 0L) + slice.overlapMillis
        }
        return result
    }

    /** Persists interval estimates directly into sparse hourly app rows. */
    @Synchronized fun storeForegroundBatteryDeltas(
        foregroundPackages: Set<String>,
        sampledAt: Long,
        source: String,
        confidence: Int,
        intervalStartAt: Long = sampledAt,
        resolution: String = "UNAVAILABLE",
        batteryCoverageAvailable: Boolean = false,
        batteryCoverageStatus: String = "UNAVAILABLE",
        totalDeviceDischargeMah: Double? = null,
        totalDeviceDischargeJoules: Double? = null,
        nextBaselineCurrentMicroAmps: Long?,
        nextBaselineChargeCounterMicroAh: Long?,
        nextBaselineVoltageMillivolts: Int? = null
    ): Boolean {
        require(resolution == "ATTRIBUTED" || resolution == "UNAVAILABLE")
        if (sampledAt <= intervalStartAt) return false
        val db = writableDatabase
        val zone = ZoneId.systemDefault()
        val completedSessionCutoff = (sampledAt - SESSION_RESOLUTION_GRACE_MS).coerceAtLeast(0L)
        val segments = splitIntervalIntoHours(intervalStartAt, sampledAt, zone)
        db.beginTransaction()
        try {
            // A single-row retry journal prevents one physical battery interval being committed twice.
            db.delete("battery_attribution_intervals", "interval_start<>?", arrayOf(intervalStartAt.toString()))
            val intervalValues = ContentValues().apply {
                put("interval_start", intervalStartAt)
                put("interval_end", sampledAt)
                put("resolution", resolution)
            }
            val inserted = db.insertWithOnConflict(
                "battery_attribution_intervals", null, intervalValues, SQLiteDatabase.CONFLICT_IGNORE
            )
            val intervalAlreadyCommitted = if (inserted == -1L) {
                db.rawQuery(
                    "SELECT 1 FROM battery_attribution_intervals WHERE interval_start=? LIMIT 1",
                    arrayOf(intervalStartAt.toString())
                ).use { it.moveToFirst() }
            } else false
            if (inserted == -1L && !intervalAlreadyCommitted) {
                throw IllegalStateException("Could not persist battery interval idempotency marker")
            }
            if (intervalAlreadyCommitted) {
                val resolvedAttributed = db.update(
                    "app_sessions", ContentValues().apply { put("battery_resolution", "ATTRIBUTED") },
                    "ended_at IS NOT NULL AND ended_at<=? AND battery_has_attribution=1 AND battery_resolution='PENDING'",
                    arrayOf(completedSessionCutoff.toString())
                )
                val resolvedUnavailable = db.update(
                    "app_sessions", ContentValues().apply { put("battery_resolution", "UNAVAILABLE") },
                    "ended_at IS NOT NULL AND ended_at<=? AND battery_resolution='PENDING'",
                    arrayOf(completedSessionCutoff.toString())
                )
                saveBatterySamplingBaselineInTransaction(
                    db, sampledAt, nextBaselineCurrentMicroAmps, nextBaselineChargeCounterMicroAh, nextBaselineVoltageMillivolts
                )
                db.setTransactionSuccessful()
                return resolvedAttributed + resolvedUnavailable > 0
            }

            recordBatteryCoverageInTransaction(
                db, intervalStartAt, sampledAt, batteryCoverageAvailable, batteryCoverageStatus
            )
            val safeDeviceMah = totalDeviceDischargeMah?.takeIf { it.isFinite() && it > 0.00001 }
            val safeDeviceJoules = totalDeviceDischargeJoules?.takeIf { it.isFinite() && it > 0.00001 }
            val intervalDuration = (sampledAt - intervalStartAt).toDouble()
            var actuallyAttributed = false
            val attributedSessionIds = linkedSetOf<Long>()

            if (safeDeviceMah != null) {
                segments.forEach { segment ->
                    val segmentDuration = (segment.endAt - segment.startAt).coerceAtLeast(0L)
                    if (segmentDuration <= 0L) return@forEach
                    val segmentDeviceMah = safeDeviceMah * segmentDuration.toDouble() / intervalDuration
                    val segmentDeviceJoules = safeDeviceJoules?.let { it * segmentDuration.toDouble() / intervalDuration }
                    addDevicePowerInterval(db, intervalStartAt, segment.startAt, segment.endAt, segmentDeviceJoules, sampledAt)
                    if (segmentDeviceMah > 0.000001) {
                        addHourlyDeviceBatteryAggregate(
                            db, segment.hourStart, segmentDeviceMah, confidence,
                            maxOf(intervalStartAt, segment.startAt), minOf(sampledAt, segment.endAt), segmentDeviceJoules
                        )
                        addHourlyMatchedDeviceBatteryAggregate(
                            db, segment.hourStart, segmentDeviceMah, confidence,
                            maxOf(intervalStartAt, segment.startAt), minOf(sampledAt, segment.endAt), segmentDeviceJoules
                        )
                    }
                    if (segmentDeviceMah <= 0.000001 || resolution != "ATTRIBUTED" || foregroundPackages.isEmpty()) return@forEach

                    // Every measured millisecond is owned either by the app actually foreground
                    // during it or by the immediately preceding ended session during the gap.
                    // There is no one-sample cap and no duplicate interval attribution.
                    val overlaps = appSessionOverlapsWithin(db, segment.startAt, segment.endAt, sampledAt)
                        .filter { it.packageName in foregroundPackages }
                    val totalOverlap = overlaps.fold(0L) { total, item ->
                        (total + item.overlapMillis).coerceAtMost(segmentDuration)
                    }
                    if (totalOverlap <= 0L) return@forEach
                    val activeMillis = minOf(totalOverlap, segmentDuration)
                    val activeMah = segmentDeviceMah * activeMillis.toDouble() / segmentDuration.toDouble()
                    val activeJoules = segmentDeviceJoules?.let { it * activeMillis.toDouble() / segmentDuration.toDouble() }
                    var allocatedMah = 0.0
                    var allocatedJoules = 0.0
                    var allocatedMillis = 0L
                    overlaps.forEachIndexed { index, overlap ->
                        val isLast = index == overlaps.lastIndex
                        val share = overlap.overlapMillis.toDouble() / totalOverlap.toDouble()
                        val partMah = if (isLast) (activeMah - allocatedMah).coerceAtLeast(0.0) else activeMah * share
                        val partJoules = activeJoules?.let {
                            if (isLast) (it - allocatedJoules).coerceAtLeast(0.0) else it * share
                        }
                        val remainingMillis = (activeMillis - allocatedMillis).coerceAtLeast(0L)
                        val partMillis = if (isLast) remainingMillis else
                            (activeMillis.toDouble() * share).roundToLong().coerceIn(0L, remainingMillis)
                        if (partMah > 0.000001 && partMillis > 0L) {
                            addAppPowerInterval(
                                db, intervalStartAt, segment.startAt, overlap.packageName, overlap.id,
                                overlap.overlapStartAt, overlap.overlapEndAt, partJoules, partMillis
                            )
                            addHourlyBatteryAggregate(
                                db, segment.hourStart, overlap.packageName, partMah, confidence, partMillis, partJoules
                            )
                            addHourlyMatchedAppBatteryAggregate(
                                db, segment.hourStart, overlap.packageName, partMah, confidence, partMillis, partJoules
                            )
                            addBatteryAppSessionEstimate(
                                db, overlap, partMah, partMillis, source, confidence, partJoules,
                                sampledAt = sampledAt
                            )
                            attributedSessionIds += overlap.id
                            allocatedMah += partMah
                            allocatedJoules += partJoules ?: 0.0
                            allocatedMillis += partMillis
                            actuallyAttributed = true
                        }
                    }
                }
            }

            attributedSessionIds.forEach { sessionId ->
                db.update(
                    "app_sessions",
                    ContentValues().apply {
                        put("battery_has_attribution", 1)
                        put("battery_resolution", "ATTRIBUTED")
                    },
                    "id=?", arrayOf(sessionId.toString())
                )
            }
            val committedResolution = if (actuallyAttributed) "ATTRIBUTED" else "UNAVAILABLE"
            db.update(
                "battery_attribution_intervals",
                ContentValues().apply { put("resolution", committedResolution) },
                "interval_start=?", arrayOf(intervalStartAt.toString())
            )
            val resolvedUnavailable = db.update(
                "app_sessions",
                ContentValues().apply { put("battery_resolution", "UNAVAILABLE") },
                "ended_at IS NOT NULL AND ended_at<=? AND battery_has_attribution=0 AND battery_resolution='PENDING'",
                arrayOf(completedSessionCutoff.toString())
            )
            val resolvedAttributed = db.update(
                "app_sessions",
                ContentValues().apply { put("battery_resolution", "ATTRIBUTED") },
                "ended_at IS NOT NULL AND ended_at<=? AND battery_has_attribution=1 AND battery_resolution='PENDING'",
                arrayOf(completedSessionCutoff.toString())
            )
            saveBatterySamplingBaselineInTransaction(
                db, sampledAt, nextBaselineCurrentMicroAmps, nextBaselineChargeCounterMicroAh, nextBaselineVoltageMillivolts
            )
            db.setTransactionSuccessful()
            return resolvedUnavailable + resolvedAttributed > 0
        } finally {
            db.endTransaction()
        }
    }

    /** Re-opens the battery-attribution stage for any app session still active when sampling resumes. */
    @Synchronized fun prepareOpenAppSessionsForBatterySampling(): Int {
        return writableDatabase.update(
            "app_sessions",
            ContentValues().apply { put("battery_resolution", "PENDING") },
            "ended_at IS NULL",
            null
        )
    }

    /** Resolves completed sessions when battery tracking is disabled or the sample interval is unusable. */
    @Synchronized fun resolveCompletedAppSessions(throughAt: Long, resolution: String = "UNAVAILABLE"): Int {
        require(resolution == "UNAVAILABLE" || resolution == "ATTRIBUTED")
        val db = writableDatabase
        val completedSessionCutoff = (throughAt - SESSION_RESOLUTION_GRACE_MS).coerceAtLeast(0L)
        db.beginTransaction()
        try {
            val resolved = db.update(
                "app_sessions",
                ContentValues().apply {
                    put("battery_resolution", if (resolution == "UNAVAILABLE") "ATTRIBUTED" else resolution)
                },
                if (resolution == "UNAVAILABLE") {
                    "ended_at IS NOT NULL AND ended_at<=? AND battery_has_attribution=1 AND battery_resolution='PENDING'"
                } else {
                    "ended_at IS NOT NULL AND ended_at<=? AND battery_resolution='PENDING'"
                },
                arrayOf(completedSessionCutoff.toString())
            )
            val unresolved = if (resolution == "UNAVAILABLE") db.update(
                "app_sessions",
                ContentValues().apply { put("battery_resolution", "UNAVAILABLE") },
                "ended_at IS NOT NULL AND ended_at<=? AND battery_resolution='PENDING'",
                arrayOf(completedSessionCutoff.toString())
            ) else 0
            db.setTransactionSuccessful()
            return resolved + unresolved
        } finally {
            db.endTransaction()
        }
    }

    /** One owned slice of the app timeline. Gaps after a completed session belong to that session. */
    private data class AppSessionOverlap(
        val id: Long,
        val packageName: String,
        val startedAt: Long,
        val endedAt: Long?,
        val overlapMillis: Long,
        val overlapStartAt: Long,
        val overlapEndAt: Long,
        val isGap: Boolean,
        val gapScreenCompactedUntil: Long
    )

    /**
     * Builds a non-overlapping ownership timeline for [startInclusive, endExclusive). Actual
     * foreground intervals belong to their session; every gap after a session ends belongs to
     * that ended session until its recorded successor starts. The last ended session owns its
     * live trailing gap as well. No fixed tail-sample limit exists.
     */
    private fun appSessionOverlapsWithin(
        db: SQLiteDatabase,
        startInclusive: Long,
        endExclusive: Long,
        now: Long,
        mergeAdjacentSameSession: Boolean = true
    ): List<AppSessionOverlap> {
        if (endExclusive <= startInclusive) return emptyList()
        data class SessionRow(
            val id: Long, val packageName: String, val startedAt: Long,
            val endedAt: Long?, val gapEndAt: Long?, val gapScreenCompactedUntil: Long
        )
        val rows = mutableListOf<SessionRow>()
        db.rawQuery(
            "SELECT id,package_name,started_at,ended_at,gap_end_at,gap_screen_compacted_until FROM app_sessions " +
                "WHERE started_at<? AND (ended_at IS NULL OR ended_at>? OR " +
                "(ended_at IS NOT NULL AND ended_at<=? AND (gap_end_at IS NULL OR gap_end_at>?))) " +
                "ORDER BY started_at,id",
            arrayOf(endExclusive.toString(), startInclusive.toString(), startInclusive.toString(), startInclusive.toString())
        ).use { c ->
            while (c.moveToNext()) rows += SessionRow(
                c.getLong(0), c.getString(1), c.getLong(2),
                if (c.isNull(3)) null else c.getLong(3),
                if (c.isNull(4)) null else c.getLong(4),
                c.getLong(5)
            )
        }
        val candidates = mutableListOf<AppSessionOverlap>()
        rows.forEach { row ->
            val activeStart = maxOf(startInclusive, row.startedAt)
            val activeEnd = minOf(endExclusive, row.endedAt ?: endExclusive)
            if (activeEnd > activeStart) candidates += AppSessionOverlap(
                row.id, row.packageName, row.startedAt, row.endedAt,
                activeEnd - activeStart, activeStart, activeEnd, false, row.gapScreenCompactedUntil
            )
            val ended = row.endedAt
            if (ended != null) {
                val gapStart = maxOf(startInclusive, ended)
                val gapEnd = minOf(endExclusive, row.gapEndAt ?: endExclusive)
                if (gapEnd > gapStart) candidates += AppSessionOverlap(
                    row.id, row.packageName, row.startedAt, ended,
                    gapEnd - gapStart, gapStart, gapEnd, true, row.gapScreenCompactedUntil
                )
            }
        }
        if (candidates.isEmpty()) return emptyList()

        // Resolve any legacy overlap deterministically: a real foreground session wins over a
        // gap owner; among same-type candidates, the most recently started/ended session wins.
        val boundaries = candidates.flatMap { listOf(it.overlapStartAt, it.overlapEndAt) }.distinct().sorted()
        val result = mutableListOf<AppSessionOverlap>()
        for (index in 0 until boundaries.lastIndex) {
            val pieceStart = boundaries[index]
            val pieceEnd = boundaries[index + 1]
            if (pieceEnd <= pieceStart) continue
            val covering = candidates.filter { it.overlapStartAt <= pieceStart && it.overlapEndAt >= pieceEnd }
            val owner = covering.filterNot { it.isGap }.maxWithOrNull(compareBy<AppSessionOverlap> { it.startedAt }.thenBy { it.id })
                ?: covering.filter { it.isGap }.maxWithOrNull(compareBy<AppSessionOverlap> { it.endedAt ?: Long.MIN_VALUE }.thenBy { it.id })
                ?: continue
            val last = result.lastOrNull()
            if (mergeAdjacentSameSession && last != null && last.id == owner.id && last.packageName == owner.packageName && last.overlapEndAt == pieceStart) {
                // Merge a session's foreground slice with its immediately following gap slice.
                // This also keeps each (sample, hour, app, session) power-interval key unique.
                result[result.lastIndex] = last.copy(
                    overlapMillis = last.overlapMillis + pieceEnd - pieceStart,
                    overlapEndAt = pieceEnd,
                    isGap = last.isGap && owner.isGap
                )
            } else {
                result += owner.copy(
                    overlapMillis = pieceEnd - pieceStart,
                    overlapStartAt = pieceStart,
                    overlapEndAt = pieceEnd
                )
            }
        }
        return result
    }

    private data class AppGapScreenSegment(val packageName: String, val startAt: Long, val endAt: Long)

    /** Screen-on-only portion of each not-yet-compacted app gap, for app screen-time totals. */
    private fun appGapScreenSegmentsBetween(
        db: SQLiteDatabase,
        startInclusive: Long,
        endExclusive: Long,
        now: Long,
        packageName: String? = null
    ): List<AppGapScreenSegment> {
        if (endExclusive <= startInclusive) return emptyList()
        val result = mutableListOf<AppGapScreenSegment>()
        // Use the same non-overlapping ownership decisions as battery attribution. Keep active
        // and gap slices separate here, then skip the portion already compacted into hourly rows.
        val gaps = appSessionOverlapsWithin(
            db, startInclusive, endExclusive, now, mergeAdjacentSameSession = false
        ).filter { it.isGap && (packageName.isNullOrBlank() || it.packageName == packageName) }
        gaps.forEach { gap ->
            val gapStart = maxOf(gap.overlapStartAt, gap.gapScreenCompactedUntil)
            val gapEnd = minOf(gap.overlapEndAt, now)
            if (gapEnd <= gapStart) return@forEach
            db.rawQuery(
                "SELECT started_at,ended_at FROM screen_sessions WHERE started_at<? AND COALESCE(ended_at,?)>? ORDER BY started_at",
                arrayOf(gapEnd.toString(), now.toString(), gapStart.toString())
            ).use { screens ->
                while (screens.moveToNext()) {
                    val screenStart = maxOf(gapStart, screens.getLong(0))
                    val screenEnd = minOf(gapEnd, if (screens.isNull(1)) now else screens.getLong(1))
                    if (screenEnd > screenStart) result += AppGapScreenSegment(gap.packageName, screenStart, screenEnd)
                }
            }
        }
        return result
    }

    /** Advances app-gap screen-time attribution into permanent hourly app aggregates exactly once. */
    private fun compactAppGapScreenUsage(db: SQLiteDatabase, now: Long, maxRows: Int): Int {
        data class GapRow(val id: Long, val packageName: String, val endedAt: Long, val compactedUntil: Long, val gapEndAt: Long?)
        val rows = mutableListOf<GapRow>()
        db.rawQuery(
            "SELECT id,package_name,ended_at,gap_screen_compacted_until,gap_end_at FROM app_sessions " +
                "WHERE ended_at IS NOT NULL AND gap_screen_compacted_until<MIN(COALESCE(gap_end_at,?),?) " +
                "ORDER BY ended_at,id LIMIT ?",
            arrayOf(now.toString(), now.toString(), maxRows.coerceAtLeast(1).toString())
        ).use { c ->
            while (c.moveToNext()) rows += GapRow(
                c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3),
                if (c.isNull(4)) null else c.getLong(4)
            )
        }
        var compacted = 0
        val zone = ZoneId.systemDefault()
        rows.forEach { gap ->
            val throughAt = minOf(gap.gapEndAt ?: now, now)
            val fromAt = maxOf(gap.endedAt, gap.compactedUntil)
            if (throughAt > fromAt) {
                // Compact only the portions this session actually owns according to the shared
                // active-first/latest-ended gap resolver. This avoids duplicate screen-time
                // aggregates when upgrading a database with overlapping legacy gap metadata.
                val ownedGapSlices = appSessionOverlapsWithin(
                    db, fromAt, throughAt, now, mergeAdjacentSameSession = false
                ).filter { it.id == gap.id && it.isGap }
                ownedGapSlices.forEach { owned ->
                    val screenRows = mutableListOf<Pair<Long, Long>>()
                    db.rawQuery(
                        "SELECT started_at,ended_at FROM screen_sessions WHERE started_at<? AND COALESCE(ended_at,?)>? ORDER BY started_at",
                        arrayOf(owned.overlapEndAt.toString(), now.toString(), owned.overlapStartAt.toString())
                    ).use { c -> while (c.moveToNext()) screenRows += c.getLong(0) to (if (c.isNull(1)) now else c.getLong(1)) }
                    screenRows.forEach screenLoop@ { (screenStart, screenEnd) ->
                        val overlapStart = maxOf(owned.overlapStartAt, screenStart)
                        val overlapEnd = minOf(owned.overlapEndAt, screenEnd)
                        if (overlapEnd <= overlapStart) return@screenLoop
                        splitIntervalIntoHours(overlapStart, overlapEnd, zone).forEach { piece ->
                            addHourlyAppAggregate(
                                db, piece.hourStart, gap.packageName, piece.endAt - piece.startAt,
                                startsInThisHour = false, startedAt = piece.startAt, lastUsedAt = piece.endAt
                            )
                        }
                    }
                }
            }
            check(db.update(
                "app_sessions", ContentValues().apply { put("gap_screen_compacted_until", throughAt) },
                "id=? AND gap_screen_compacted_until<?", arrayOf(gap.id.toString(), throughAt.toString())
            ) == 1) { "Could not advance app-gap screen attribution for session ${gap.id}" }
            compacted++
        }
        return compacted
    }

    private fun syncBatteryAppSessionEnds(db: SQLiteDatabase) {
        db.execSQL("""UPDATE battery_app_sessions
            SET ended_at=(SELECT app_sessions.ended_at FROM app_sessions
                         WHERE app_sessions.id=battery_app_sessions.app_session_id)
            WHERE ended_at IS NULL
              AND EXISTS (SELECT 1 FROM app_sessions
                          WHERE app_sessions.id=battery_app_sessions.app_session_id
                            AND app_sessions.ended_at IS NOT NULL)""")
        // Keep the 10-minute continuity window available after raw app_sessions are compacted.
        db.execSQL("""UPDATE app_power_streaks
            SET last_session_end_at=(SELECT app_sessions.ended_at FROM app_sessions
                                     WHERE app_sessions.id=app_power_streaks.last_session_id)
            WHERE EXISTS (SELECT 1 FROM app_sessions
                          WHERE app_sessions.id=app_power_streaks.last_session_id
                            AND app_sessions.ended_at IS NOT NULL)""")
    }

    private fun addBatteryAppSessionEstimate(
        db: SQLiteDatabase,
        overlap: AppSessionOverlap,
        mah: Double,
        millis: Long,
        source: String,
        confidence: Int,
        joules: Double? = null,
        sampledAt: Long
    ) {
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.0 }
        val values = ContentValues().apply {
            put("app_session_id", overlap.id)
            put("package_name", overlap.packageName)
            put("started_at", overlap.startedAt)
            if (overlap.endedAt == null) putNull("ended_at") else put("ended_at", overlap.endedAt)
            put("attributed_mah", mah)
            put("attribution_ms", millis)
            put("sample_count", 1)
            put("source", source)
            put("confidence", confidence)
            if (safeJoules == null) putNull("attributed_joules") else put("attributed_joules", safeJoules)
            put("energy_sample_count", if (safeJoules != null) 1 else 0)
        }
        val inserted = db.insertWithOnConflict("battery_app_sessions", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) {
            db.execSQL(
                "UPDATE battery_app_sessions SET attributed_mah=attributed_mah+?,attribution_ms=attribution_ms+?,sample_count=sample_count+1," +
                    "attributed_joules=CASE WHEN ? IS NOT NULL THEN COALESCE(attributed_joules,0)+? ELSE attributed_joules END," +
                    "energy_sample_count=energy_sample_count+?,source=?,confidence=MIN(confidence,?),ended_at=COALESCE(?,ended_at) " +
                    "WHERE app_session_id=?",
                arrayOf(mah, millis, safeJoules, safeJoules ?: 0.0,
                    if (safeJoules != null) 1 else 0, source, confidence, overlap.endedAt, overlap.id)
            )
        }
        updateAppPowerStreakEstimate(db, overlap, millis, safeJoules, sampledAt)
    }

    /** Updates the durable average independently of the 24-hour raw-session retention ledger. */
    private fun updateAppPowerStreakEstimate(
        db: SQLiteDatabase,
        overlap: AppSessionOverlap,
        attributionMillis: Long,
        joules: Double?,
        sampledAt: Long
    ) {
        if (overlap.packageName.isBlank() || overlap.id <= 0L || overlap.startedAt <= 0L) return
        data class Previous(
            val sessionId: Long,
            val sessionStartedAt: Long,
            val sessionEndedAt: Long?,
            val streakStartedAt: Long,
            val joules: Double,
            val attributionMillis: Long,
            val energySamples: Int
        )
        val previous = db.rawQuery(
            "SELECT last_session_id,last_session_started_at,last_session_end_at,streak_started_at,attributed_joules,energy_attribution_ms,energy_sample_count " +
                "FROM app_power_streaks WHERE package_name=?",
            arrayOf(overlap.packageName)
        ).use { c ->
            if (!c.moveToFirst()) null else Previous(
                c.getLong(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2), c.getLong(3),
                c.getDouble(4).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                c.getLong(5).coerceAtLeast(0L), c.getInt(6).coerceAtLeast(0)
            )
        }
        val sameSession = previous?.sessionId == overlap.id
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.000001 }
        val safeEnergyMillis = if (safeJoules != null) attributionMillis.coerceAtLeast(0L) else 0L

        // Gap attribution can be committed to an ended session after a later session of the
        // same package has already opened. Merge late energy only when it belongs to the same
        // existing ten-minute power streak; never move the latest-session pointer backwards.
        if (previous != null && !sameSession && overlap.startedAt < previous.sessionStartedAt) {
            val gapToLatest = overlap.endedAt?.let { previous.sessionStartedAt - it }
            val belongsToLatestStreak = gapToLatest != null && gapToLatest >= 0L &&
                gapToLatest < APP_POWER_SESSION_GAP_MS
            if (belongsToLatestStreak && safeJoules != null && safeEnergyMillis > 0L) {
                val lateValues = ContentValues().apply {
                    put("package_name", overlap.packageName)
                    put("last_session_id", previous.sessionId)
                    put("last_session_started_at", previous.sessionStartedAt)
                    if (previous.sessionEndedAt == null) putNull("last_session_end_at")
                    else put("last_session_end_at", previous.sessionEndedAt)
                    put("streak_started_at", previous.streakStartedAt)
                    put("attributed_joules", previous.joules + safeJoules)
                    put("energy_attribution_ms", previous.attributionMillis + safeEnergyMillis)
                    put("energy_sample_count", previous.energySamples + 1)
                    put("last_sampled_at", maxOf(sampledAt, previous.sessionStartedAt))
                }
                check(db.insertWithOnConflict("app_power_streaks", null, lateValues, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
                    "Could not merge late gap-attributed app power into its current streak"
                }
            }
            return
        }

        val previousEnd = previous?.sessionEndedAt ?: previous?.let { old ->
            db.rawQuery("SELECT ended_at FROM app_sessions WHERE id=?", arrayOf(old.sessionId.toString())).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }
        val gap = previousEnd?.let { overlap.startedAt - it }
        val joinsPreviousStreak = previous != null && (
            sameSession || (gap != null && gap >= 0L && gap < APP_POWER_SESSION_GAP_MS)
        )
        val baseJoules = if (joinsPreviousStreak) previous!!.joules else 0.0
        val baseMillis = if (joinsPreviousStreak) previous!!.attributionMillis else 0L
        val baseSamples = if (joinsPreviousStreak) previous!!.energySamples else 0
        val streakStartedAt = if (joinsPreviousStreak) previous!!.streakStartedAt else overlap.startedAt
        val finalEndAt = overlap.endedAt ?: if (sameSession) previous?.sessionEndedAt else null
        val values = ContentValues().apply {
            put("package_name", overlap.packageName)
            put("last_session_id", overlap.id)
            put("last_session_started_at", overlap.startedAt)
            if (finalEndAt == null) putNull("last_session_end_at") else put("last_session_end_at", finalEndAt)
            put("streak_started_at", streakStartedAt)
            put("attributed_joules", baseJoules + (safeJoules ?: 0.0))
            put("energy_attribution_ms", baseMillis + safeEnergyMillis)
            put("energy_sample_count", baseSamples + if (safeJoules != null && safeEnergyMillis > 0L) 1 else 0)
            put("last_sampled_at", sampledAt)
        }
        check(db.insertWithOnConflict("app_power_streaks", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
            "Could not persist current-app power streak"
        }
    }

    @Synchronized fun appForegroundOverlapBetween(packageName: String, startInclusive: Long, endExclusive: Long, now: Long = System.currentTimeMillis()): Long {
        if (endExclusive <= startInclusive) return 0L
        return appForegroundOverlapBetween(readableDatabase, packageName, startInclusive, endExclusive, now)
    }

    private fun appForegroundOverlapBetween(
        db: SQLiteDatabase, packageName: String, startInclusive: Long, endExclusive: Long, now: Long
    ): Long {
        if (packageName.isBlank() || endExclusive <= startInclusive) return 0L
        return appSessionOverlapsWithin(db, startInclusive, endExclusive, now)
            .filter { it.packageName == packageName }
            .sumOf { it.overlapMillis }
            .coerceAtLeast(0L)
    }

    private data class SessionToCompact(val id: Long, val startedAt: Long, val endedAt: Long)
    private data class AppSessionToCompact(val id: Long, val packageName: String, val startedAt: Long, val endedAt: Long)
    private data class BatterySampleToCompact(val id: Long, val packageName: String, val sampledAt: Long, val consumedMah: Double, val confidence: Int)
    private data class HourSegment(val hourStart: Long, val startAt: Long, val endAt: Long)

    /**
     * Converts completed raw records into permanent hourly aggregates exactly once. Raw session
     * and sample rows remain available for 24 hours after their parent session ends and its
     * following attribution gap closes, then are pruned only after aggregation is complete.
     */
    @Synchronized fun compactRawRecordsToHourly(
        now: Long = System.currentTimeMillis(),
        maxSessions: Int = 200,
        batteryAttributionEnabled: Boolean = true
    ): CompactionBatch {
        val zone = ZoneId.systemDefault()
        val safeBatchSize = maxSessions.coerceIn(1, 1_000)
        val compactionCutoff = (now - SESSION_RESOLUTION_GRACE_MS).coerceAtLeast(0L)
        val retentionCutoff = (now - RAW_DATA_RETENTION_MS).coerceAtLeast(0L)
        val db = writableDatabase
        var compacted = 0

        db.beginTransaction()
        try {
            // Invalid/zero-length sessions have no usage to aggregate. Retain their raw identity
            // until the same 24-hour expiry boundary instead of deleting them after 30 minutes.
            val screenRows = mutableListOf<SessionToCompact>()
            db.rawQuery(
                "SELECT id, started_at, ended_at FROM screen_sessions " +
                    "WHERE usage_compacted=0 AND ended_at IS NOT NULL AND ended_at > started_at AND ended_at<=? " +
                    "ORDER BY ended_at, id LIMIT ?",
                arrayOf(compactionCutoff.toString(), safeBatchSize.toString())
            ).use { c ->
                while (c.moveToNext()) screenRows += SessionToCompact(c.getLong(0), c.getLong(1), c.getLong(2))
            }
            for (session in screenRows) {
                val hourly = splitSessionByHour(session.startedAt, session.endedAt, zone) ?: continue
                hourly.forEach { (hourStart, duration) -> addHourlyScreenAggregate(db, hourStart, duration, session.startedAt) }
                check(db.update(
                    "screen_sessions", ContentValues().apply { put("usage_compacted", 1) },
                    "id=? AND usage_compacted=0", arrayOf(session.id.toString())
                ) == 1) { "Could not mark screen session ${session.id} as usage-compacted" }
                compacted++
            }

            val remainingCapacity = (safeBatchSize - compacted).coerceAtLeast(0)
            if (remainingCapacity > 0) {
                val appRows = mutableListOf<AppSessionToCompact>()
                db.rawQuery(
                    "SELECT id, package_name, started_at, ended_at FROM app_sessions " +
                        "WHERE ended_at IS NOT NULL AND ended_at > started_at AND usage_compacted=0 " +
                        "ORDER BY ended_at, id LIMIT ?",
                    arrayOf(remainingCapacity.toString())
                ).use { c ->
                    while (c.moveToNext()) appRows += AppSessionToCompact(c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3))
                }
                for (session in appRows) {
                    val segments = splitIntervalIntoHours(session.startedAt, session.endedAt, zone)
                    if (segments.isEmpty() || segments.sumOf { it.endAt - it.startAt } != session.endedAt - session.startedAt) continue
                    val launchHour = hourStartFor(session.startedAt)
                    segments.forEach { segment ->
                        addHourlyAppAggregate(
                            db = db,
                            hourStart = segment.hourStart,
                            packageName = session.packageName,
                            duration = segment.endAt - segment.startAt,
                            startsInThisHour = segment.hourStart == launchHour,
                            startedAt = session.startedAt,
                            lastUsedAt = segment.endAt
                        )
                    }
                    check(db.update("app_sessions", ContentValues().apply { put("usage_compacted", 1) }, "id=? AND usage_compacted=0", arrayOf(session.id.toString())) == 1) {
                        "Could not mark app session ${session.id} as usage-compacted"
                    }
                    compacted++
                }
            }
            val remainingGapCapacity = (safeBatchSize - compacted).coerceAtLeast(1)
            compacted += compactAppGapScreenUsage(db, now, remainingGapCapacity)

            if (!batteryAttributionEnabled) {
                db.execSQL(
                    "UPDATE app_sessions SET battery_resolution=CASE WHEN battery_has_attribution=1 THEN 'ATTRIBUTED' ELSE 'UNAVAILABLE' END WHERE battery_resolution='PENDING'"
                )
            }
            // Battery samples from older app versions are legacy raw records. Preserve them until
            // their hourly write succeeds, regardless of age.
            val batteryRows = mutableListOf<BatterySampleToCompact>()
            db.rawQuery(
                "SELECT id, package_name, sampled_at, consumed_mah, confidence FROM app_battery_samples " +
                    "WHERE compacted_at IS NULL ORDER BY sampled_at, id LIMIT ?",
                arrayOf((safeBatchSize * 10).toString())
            ).use { c ->
                while (c.moveToNext()) batteryRows += BatterySampleToCompact(c.getLong(0), c.getString(1), c.getLong(2), c.getDouble(3), c.getInt(4))
            }
            for (sample in batteryRows) {
                // Legacy samples lack the beginning of their measurement interval. Their
                // historical placement is therefore approximate: use the sample timestamp's hour.
                addHourlyBatteryAggregate(db, hourStartFor(sample.sampledAt), sample.packageName, sample.consumedMah, sample.confidence)
                check(db.update(
                    "app_battery_samples", ContentValues().apply { put("compacted_at", now) },
                    "id=? AND compacted_at IS NULL", arrayOf(sample.id.toString())
                ) == 1) { "Could not mark legacy battery sample ${sample.id} as compacted" }
                compacted++
            }
            db.execSQL("""UPDATE app_sessions SET battery_resolution=
                CASE WHEN battery_has_attribution=1 THEN 'ATTRIBUTED' ELSE 'UNAVAILABLE' END
                WHERE ended_at IS NOT NULL AND ended_at<=? AND battery_resolution='PENDING'""",
                arrayOf(retentionCutoff))

            // Keep screen-session rows for the full retention window, but never count them again.
            db.delete(
                "screen_sessions",
                "ended_at IS NOT NULL AND ended_at<=? AND (usage_compacted=1 OR ended_at<=started_at)",
                arrayOf(retentionCutoff.toString())
            )
            // Legacy app samples have no direct session_id. Associate them with the completed
            // same-package session containing the sample when possible; otherwise retain for at
            // least 24 hours from sampled_at. Active sessions always block deletion.
            db.delete(
                "app_battery_samples",
                "compacted_at IS NOT NULL AND COALESCE((SELECT MAX(parent.ended_at) FROM app_sessions parent " +
                    "WHERE parent.package_name=app_battery_samples.package_name " +
                    "AND parent.ended_at IS NOT NULL AND parent.started_at<=app_battery_samples.sampled_at " +
                    "AND parent.ended_at>=app_battery_samples.sampled_at), sampled_at)<=? " +
                    "AND NOT EXISTS (SELECT 1 FROM app_sessions active " +
                    "WHERE active.package_name=app_battery_samples.package_name " +
                    "AND active.started_at<=app_battery_samples.sampled_at AND active.ended_at IS NULL)",
                arrayOf(retentionCutoff.toString())
            )
            // Parent session rows are removed last, after raw samples have used their end times.
            deleteExpiredAppSessionDetails(db, retentionCutoff)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        val hasMore = hasEligibleRawRecords()
        return CompactionBatch(compacted, hasMore)
    }

    @Synchronized private fun hasEligibleRawRecords(): Boolean {
        val sql = "SELECT 1 FROM screen_sessions WHERE usage_compacted=0 AND ended_at IS NOT NULL AND ended_at > started_at " +
            "UNION ALL SELECT 1 FROM app_sessions WHERE ended_at IS NOT NULL AND ended_at > started_at AND usage_compacted=0 " +
            "UNION ALL SELECT 1 FROM app_sessions WHERE ended_at IS NOT NULL AND gap_end_at IS NOT NULL AND gap_screen_compacted_until<gap_end_at " +
            "UNION ALL SELECT 1 FROM app_battery_samples WHERE compacted_at IS NULL LIMIT 1"
        return readableDatabase.rawQuery(sql, null).use { it.moveToFirst() }
    }

    /** Returns the epoch timestamp at the start of the local clock hour containing [at]. */
    private fun hourStartFor(at: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(at).atZone(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS).toInstant().toEpochMilli()

    /** Splits [start, end) at actual elapsed instants corresponding to local hour boundaries. */
    private fun splitIntervalIntoHours(start: Long, end: Long, zone: ZoneId): List<HourSegment> {
        if (end <= start) return emptyList()
        val result = mutableListOf<HourSegment>()
        var position = start
        var guard = 0L
        while (position < end && guard < MAX_SPLIT_HOURS) {
            val localHour = Instant.ofEpochMilli(position).atZone(zone).truncatedTo(java.time.temporal.ChronoUnit.HOURS)
            var boundary = localHour.plusHours(1L).toInstant().toEpochMilli()
            if (boundary <= position) boundary = position + HOUR_MILLIS
            val segmentEnd = minOf(end, boundary)
            result += HourSegment(hourStartFor(position, zone), position, segmentEnd)
            position = segmentEnd
            guard++
        }
        return if (position == end) result else emptyList()
    }

    private fun splitSessionByHour(start: Long, end: Long, zone: ZoneId): Map<Long, Long>? {
        if (end <= start) return null
        val segments = splitIntervalIntoHours(start, end, zone)
        if (segments.isEmpty()) return null
        val result = linkedMapOf<Long, Long>()
        segments.forEach { segment -> result[segment.hourStart] = (result[segment.hourStart] ?: 0L) + (segment.endAt - segment.startAt) }
        return if (result.values.sum() == end - start) result else null
    }

    private fun addHourlyScreenAggregate(db: SQLiteDatabase, hourStart: Long, duration: Long, startedAt: Long) {
        val updated = db.compileStatement(
            "UPDATE hourly_screen_usage SET total_ms=total_ms+?, " +
                "first_started_at=CASE WHEN first_started_at IS NULL THEN ? ELSE MIN(first_started_at, ?) END WHERE hour_start=?"
        ).use { st ->
            st.bindLong(1, duration)
            st.bindLong(2, startedAt)
            st.bindLong(3, startedAt)
            st.bindLong(4, hourStart)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            val values = ContentValues().apply {
                put("hour_start", hourStart)
                put("total_ms", duration)
                put("first_started_at", startedAt)
            }
            check(db.insertOrThrow("hourly_screen_usage", null, values) != -1L) { "Could not save hourly screen aggregate" }
        }
    }

    private fun addHourlyAppAggregate(
        db: SQLiteDatabase,
        hourStart: Long,
        packageName: String,
        duration: Long,
        startsInThisHour: Boolean,
        startedAt: Long,
        lastUsedAt: Long
    ) {
        val starts = if (startsInThisHour) 1L else 0L
        val updated = db.compileStatement(
            "UPDATE hourly_app_usage SET total_ms=total_ms+?, session_count=session_count+?, " +
                "first_started_at=CASE WHEN ?=0 THEN first_started_at WHEN first_started_at IS NULL THEN ? ELSE MIN(first_started_at, ?) END, " +
                "last_used=CASE WHEN last_used IS NULL THEN ? ELSE MAX(last_used, ?) END " +
                "WHERE hour_start=? AND package_name=?"
        ).use { st ->
            st.bindLong(1, duration)
            st.bindLong(2, starts)
            st.bindLong(3, starts)
            st.bindLong(4, startedAt)
            st.bindLong(5, startedAt)
            st.bindLong(6, lastUsedAt)
            st.bindLong(7, lastUsedAt)
            st.bindLong(8, hourStart)
            st.bindString(9, packageName)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            val values = ContentValues().apply {
                put("hour_start", hourStart)
                put("package_name", packageName)
                put("total_ms", duration)
                put("session_count", starts.toInt())
                if (startsInThisHour) put("first_started_at", startedAt) else putNull("first_started_at")
                put("last_used", lastUsedAt)
            }
            check(db.insertOrThrow("hourly_app_usage", null, values) != -1L) { "Could not save hourly app aggregate" }
        }
    }

    private fun screenSessionOverlapMillis(db: SQLiteDatabase, startAt: Long, endAt: Long, now: Long): Long {
        if (endAt <= startAt) return 0L
        var total = 0L
        db.rawQuery(
            "SELECT started_at,ended_at FROM screen_sessions WHERE started_at<? AND COALESCE(ended_at,?)>?",
            arrayOf(endAt.toString(), now.toString(), startAt.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val sessionStart = c.getLong(0)
                val sessionEnd = if (c.isNull(1)) now else c.getLong(1)
                val overlap = (minOf(endAt, sessionEnd) - maxOf(startAt, sessionStart)).coerceAtLeast(0L)
                total = (total + overlap).coerceAtMost(endAt - startAt)
            }
        }
        return total
    }

    private fun addDevicePowerInterval(
        db: SQLiteDatabase,
        intervalStart: Long,
        segmentStart: Long,
        segmentEnd: Long,
        joules: Double?,
        sampledAt: Long
    ) {
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.000001 } ?: return
        val duration = (segmentEnd - segmentStart).coerceAtLeast(0L)
        if (duration <= 0L) return
        val screenOnMillis = screenSessionOverlapMillis(db, segmentStart, segmentEnd, sampledAt)
        val screenOnJoules = safeJoules * screenOnMillis.toDouble() / duration.toDouble()
        val values = ContentValues().apply {
            put("interval_start", intervalStart)
            put("segment_start", segmentStart)
            put("segment_end", segmentEnd)
            put("device_joules", safeJoules)
            put("energy_coverage_ms", duration)
            put("screen_on_joules", screenOnJoules.coerceAtLeast(0.0))
            put("screen_on_energy_ms", screenOnMillis)
        }
        check(db.insertWithOnConflict("device_power_intervals", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
            "Could not persist device power interval"
        }
        // Keep whole-device screen-on energy long enough for the rolling 30-day runtime
        // average. These intervals are written only from unplugged discharge samples.
        db.delete(
            "device_power_intervals",
            "segment_end<?",
            arrayOf((sampledAt - SCREEN_ON_POWER_HISTORY_RETENTION_MS).toString())
        )
        db.delete("app_power_intervals", "overlap_end<?", arrayOf((sampledAt - 600_000L).toString()))
    }

    private fun addAppPowerInterval(
        db: SQLiteDatabase,
        intervalStart: Long,
        segmentStart: Long,
        packageName: String,
        appSessionId: Long,
        overlapStart: Long,
        overlapEnd: Long,
        joules: Double?,
        attributionMillis: Long
    ) {
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.000001 } ?: return
        if (packageName.isBlank() || appSessionId <= 0L || overlapEnd <= overlapStart || attributionMillis <= 0L) return
        val values = ContentValues().apply {
            put("interval_start", intervalStart)
            put("segment_start", segmentStart)
            put("package_name", packageName)
            put("app_session_id", appSessionId)
            put("overlap_start", overlapStart)
            put("overlap_end", overlapEnd)
            put("consumed_joules", safeJoules)
            put("energy_attribution_ms", attributionMillis)
        }
        check(db.insertWithOnConflict("app_power_intervals", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) {
            "Could not persist app power interval"
        }
    }

    private fun addHourlyDeviceBatteryAggregate(
        db: SQLiteDatabase,
        hourStart: Long,
        mah: Double,
        confidence: Int,
        sampledStartAt: Long,
        sampledEndAt: Long,
        joules: Double? = null
    ) {
        val safeMah = mah.coerceAtLeast(0.0)
        if (safeMah <= 0.000001 || sampledEndAt <= sampledStartAt) return
        val safeConfidence = confidence.coerceIn(0, 2)
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.0 }
        val updated = db.compileStatement(
            "UPDATE hourly_device_battery_usage SET consumed_mah=consumed_mah+?, " +
                "sample_count=sample_count+1, confidence_sum=confidence_sum+?, " +
                "consumed_joules=CASE WHEN ?=1 THEN COALESCE(consumed_joules,0)+? ELSE consumed_joules END, " +
                "energy_sample_count=energy_sample_count+?, " +
                "first_sampled_at=MIN(first_sampled_at,?), last_sampled_at=MAX(last_sampled_at,?) " +
                "WHERE hour_start=?"
        ).use { st ->
            st.bindDouble(1, safeMah)
            st.bindLong(2, safeConfidence.toLong())
            st.bindLong(3, if (safeJoules != null) 1L else 0L)
            st.bindDouble(4, safeJoules ?: 0.0)
            st.bindLong(5, if (safeJoules != null) 1L else 0L)
            st.bindLong(6, sampledStartAt)
            st.bindLong(7, sampledEndAt)
            st.bindLong(8, hourStart)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            val values = ContentValues().apply {
                put("hour_start", hourStart)
                put("consumed_mah", safeMah)
                put("sample_count", 1)
                put("confidence_sum", safeConfidence)
                if (safeJoules == null) putNull("consumed_joules") else put("consumed_joules", safeJoules)
                put("energy_sample_count", if (safeJoules != null) 1 else 0)
                put("first_sampled_at", sampledStartAt)
                put("last_sampled_at", sampledEndAt)
            }
            check(db.insertOrThrow("hourly_device_battery_usage", null, values) != -1L) {
                "Could not save hourly whole-device battery aggregate"
            }
        }
    }

    /** Stores the V74 portion of the device total that has interval-aligned app measurements. */
    private fun addHourlyMatchedDeviceBatteryAggregate(
        db: SQLiteDatabase,
        hourStart: Long,
        mah: Double,
        confidence: Int,
        sampledStartAt: Long,
        sampledEndAt: Long,
        joules: Double? = null
    ) {
        val safeMah = mah.coerceAtLeast(0.0)
        if (safeMah <= 0.000001 || sampledEndAt <= sampledStartAt) return
        val safeConfidence = confidence.coerceIn(0, 2)
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.0 }
        val updated = db.compileStatement(
            "UPDATE hourly_matched_device_battery_usage SET consumed_mah=consumed_mah+?, " +
                "sample_count=sample_count+1, confidence_sum=confidence_sum+?, " +
                "consumed_joules=CASE WHEN ?=1 THEN COALESCE(consumed_joules,0)+? ELSE consumed_joules END, " +
                "energy_sample_count=energy_sample_count+?, " +
                "first_sampled_at=MIN(first_sampled_at,?), last_sampled_at=MAX(last_sampled_at,?) " +
                "WHERE hour_start=?"
        ).use { st ->
            st.bindDouble(1, safeMah)
            st.bindLong(2, safeConfidence.toLong())
            st.bindLong(3, if (safeJoules != null) 1L else 0L)
            st.bindDouble(4, safeJoules ?: 0.0)
            st.bindLong(5, if (safeJoules != null) 1L else 0L)
            st.bindLong(6, sampledStartAt)
            st.bindLong(7, sampledEndAt)
            st.bindLong(8, hourStart)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            val values = ContentValues().apply {
                put("hour_start", hourStart)
                put("consumed_mah", safeMah)
                put("sample_count", 1)
                put("confidence_sum", safeConfidence)
                if (safeJoules == null) putNull("consumed_joules") else put("consumed_joules", safeJoules)
                put("energy_sample_count", if (safeJoules != null) 1 else 0)
                put("first_sampled_at", sampledStartAt)
                put("last_sampled_at", sampledEndAt)
            }
            check(db.insertOrThrow("hourly_matched_device_battery_usage", null, values) != -1L) {
                "Could not save interval-matched hourly device battery aggregate"
            }
        }
    }

    private fun addHourlyBatteryAggregate(
        db: SQLiteDatabase,
        hourStart: Long,
        packageName: String,
        mah: Double,
        confidence: Int,
        batteryAttributionMillis: Long = 0L,
        joules: Double? = null
    ) {
        val safeMah = mah.coerceAtLeast(0.0)
        if (safeMah <= 0.000001) return
        val safeConfidence = confidence.coerceIn(0, 2)
        val safeAttributionMillis = batteryAttributionMillis.coerceAtLeast(0L)
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.0 }
        val updated = db.compileStatement(
            "UPDATE hourly_app_usage SET consumed_mah=consumed_mah+?, battery_sample_count=battery_sample_count+1, " +
                "confidence_sum=confidence_sum+?, battery_attribution_ms=battery_attribution_ms+?, " +
                "energy_attribution_ms=energy_attribution_ms+?, " +
                "consumed_joules=CASE WHEN ?=1 THEN COALESCE(consumed_joules,0)+? ELSE consumed_joules END, " +
                "energy_sample_count=energy_sample_count+? " +
                "WHERE hour_start=? AND package_name=?"
        ).use { st ->
            st.bindDouble(1, safeMah)
            st.bindLong(2, safeConfidence.toLong())
            st.bindLong(3, safeAttributionMillis)
            st.bindLong(4, if (safeJoules != null) safeAttributionMillis else 0L)
            st.bindLong(5, if (safeJoules != null) 1L else 0L)
            st.bindDouble(6, safeJoules ?: 0.0)
            st.bindLong(7, if (safeJoules != null) 1L else 0L)
            st.bindLong(8, hourStart)
            st.bindString(9, packageName)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            val values = ContentValues().apply {
                put("hour_start", hourStart)
                put("package_name", packageName)
                put("consumed_mah", safeMah)
                put("battery_sample_count", 1)
                put("confidence_sum", safeConfidence)
                put("battery_attribution_ms", safeAttributionMillis)
                put("energy_attribution_ms", if (safeJoules != null) safeAttributionMillis else 0L)
                if (safeJoules == null) putNull("consumed_joules") else put("consumed_joules", safeJoules)
                put("energy_sample_count", if (safeJoules != null) 1 else 0)
            }
            check(db.insertOrThrow("hourly_app_usage", null, values) != -1L) { "Could not save hourly battery aggregate" }
        }
    }

    /** Stores app allocations from the same live interval as the paired device sample. */
    private fun addHourlyMatchedAppBatteryAggregate(
        db: SQLiteDatabase,
        hourStart: Long,
        packageName: String,
        mah: Double,
        confidence: Int,
        batteryAttributionMillis: Long,
        joules: Double? = null
    ) {
        val safeMah = mah.coerceAtLeast(0.0)
        if (safeMah <= 0.000001 || packageName.isBlank()) return
        val safeConfidence = confidence.coerceIn(0, 2)
        val safeAttributionMillis = batteryAttributionMillis.coerceAtLeast(0L)
        val safeJoules = joules?.takeIf { it.isFinite() && it > 0.0 }
        val updated = db.compileStatement(
            "UPDATE hourly_matched_app_battery_usage SET consumed_mah=consumed_mah+?, " +
                "sample_count=sample_count+1, confidence_sum=confidence_sum+?, " +
                "battery_attribution_ms=battery_attribution_ms+?, " +
                "energy_attribution_ms=energy_attribution_ms+?, " +
                "consumed_joules=CASE WHEN ?=1 THEN COALESCE(consumed_joules,0)+? ELSE consumed_joules END, " +
                "energy_sample_count=energy_sample_count+? WHERE hour_start=? AND package_name=?"
        ).use { st ->
            st.bindDouble(1, safeMah)
            st.bindLong(2, safeConfidence.toLong())
            st.bindLong(3, safeAttributionMillis)
            st.bindLong(4, if (safeJoules != null) safeAttributionMillis else 0L)
            st.bindLong(5, if (safeJoules != null) 1L else 0L)
            st.bindDouble(6, safeJoules ?: 0.0)
            st.bindLong(7, if (safeJoules != null) 1L else 0L)
            st.bindLong(8, hourStart)
            st.bindString(9, packageName)
            st.executeUpdateDelete()
        }
        if (updated == 0) {
            val values = ContentValues().apply {
                put("hour_start", hourStart)
                put("package_name", packageName)
                put("consumed_mah", safeMah)
                put("sample_count", 1)
                put("confidence_sum", safeConfidence)
                put("battery_attribution_ms", safeAttributionMillis)
                put("energy_attribution_ms", if (safeJoules != null) safeAttributionMillis else 0L)
                if (safeJoules == null) putNull("consumed_joules") else put("consumed_joules", safeJoules)
                put("energy_sample_count", if (safeJoules != null) 1 else 0)
            }
            check(db.insertOrThrow("hourly_matched_app_battery_usage", null, values) != -1L) {
                "Could not save interval-matched app battery aggregate"
            }
        }
    }

    /** Reads raw and aggregated records from one SQLite snapshot while compaction may be running. */
    private fun <T> withConsistentRead(block: (SQLiteDatabase) -> T): T {
        val db = readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Summarizes usage-monitoring coverage for a calendar-aligned range. Positive recorded
     * usage remains usable even when coverage is incomplete; this status is used only to
     * decide whether an empty period can honestly be labelled as zero activity.
     */
    @Synchronized fun usageCoverageForRange(
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): UsageCoverage {
        val safeEnd = minOf(endExclusive, now)
        val expected = (safeEnd - startInclusive).coerceAtLeast(0L)
        if (expected <= 0L) return UsageCoverage(0L, 0L, 0, "FUTURE")
        val firstHour = hourStartFor(startInclusive)
        val lastHour = hourStartFor(safeEnd - 1L)
        return withConsistentRead { database ->
            var covered = 0L
            var gaps = 0
            database.rawQuery(
                "SELECT COALESCE(SUM(usage_coverage_ms),0), COALESCE(SUM(usage_gap_count),0) " +
                    "FROM hourly_tracking_health WHERE hour_start BETWEEN ? AND ?",
                arrayOf(firstHour.toString(), lastHour.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    covered = c.getLong(0).coerceAtLeast(0L)
                    gaps = c.getInt(1).coerceAtLeast(0)
                }
            }
            val status = when {
                covered >= expected * 95L / 100L && gaps == 0 -> "VERIFIED"
                covered > 0L -> "PARTIAL"
                else -> "UNKNOWN"
            }
            UsageCoverage(covered, expected, gaps, status)
        }
    }

    /** Returns day-level coverage summaries without requiring a separate query for each day. */
    @Synchronized fun usageCoverageByDate(
        startDate: LocalDate,
        endDate: LocalDate,
        now: Long = System.currentTimeMillis()
    ): Map<LocalDate, UsageCoverage> {
        if (endDate.isBefore(startDate)) return emptyMap()
        val zone = ZoneId.systemDefault()
        val startMillis = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMillis = endDate.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
        data class CoverageAccumulator(var covered: Long = 0L, var gaps: Int = 0)
        return withConsistentRead { database ->
            val byDate = linkedMapOf<LocalDate, CoverageAccumulator>()
            database.rawQuery(
                "SELECT hour_start, usage_coverage_ms, usage_gap_count FROM hourly_tracking_health " +
                    "WHERE hour_start>=? AND hour_start<?",
                arrayOf(startMillis.toString(), endMillis.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val date = Instant.ofEpochMilli(c.getLong(0)).atZone(zone).toLocalDate()
                    val item = byDate.getOrPut(date) { CoverageAccumulator() }
                    item.covered += c.getLong(1).coerceAtLeast(0L)
                    item.gaps += c.getInt(2).coerceAtLeast(0)
                }
            }
            val result = linkedMapOf<LocalDate, UsageCoverage>()
            var date = startDate
            while (!date.isAfter(endDate)) {
                val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val dayEnd = date.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
                val expected = (minOf(dayEnd, now) - dayStart).coerceAtLeast(0L)
                val item = byDate[date] ?: CoverageAccumulator()
                val status = when {
                    expected <= 0L -> "FUTURE"
                    item.covered >= expected * 95L / 100L && item.gaps == 0 -> "VERIFIED"
                    item.covered > 0L -> "PARTIAL"
                    else -> "UNKNOWN"
                }
                result[date] = UsageCoverage(item.covered, expected, item.gaps, status)
                date = date.plusDays(1L)
            }
            result
        }
    }

    /** Builds calendar-day screen totals from hourly history plus sessions not yet compacted. */
    @Synchronized fun dailyScreenTotals(startDate: LocalDate, endDate: LocalDate, now: Long = System.currentTimeMillis()): List<ScreenDayTotal> {
        if (endDate.isBefore(startDate)) return emptyList()
        return withConsistentRead { database ->
            val zone = ZoneId.systemDefault()
            val startMillis = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val endMillis = endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val totals = linkedMapOf<LocalDate, Long>()
            var day = startDate
            while (!day.isAfter(endDate)) { totals[day] = 0L; day = day.plusDays(1) }
            database.rawQuery(
                "SELECT hour_start,total_ms FROM hourly_screen_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(startMillis.toString(), endMillis.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val date = Instant.ofEpochMilli(c.getLong(0)).atZone(zone).toLocalDate()
                    totals[date] = (totals[date] ?: 0L) + c.getLong(1)
                }
            }
            val sql = "SELECT started_at,ended_at FROM screen_sessions WHERE usage_compacted=0 AND started_at<? AND COALESCE(ended_at,CAST(? AS INTEGER))>?"
            database.rawQuery(sql, arrayOf(endMillis.toString(), now.toString(), startMillis.toString())).use { c ->
                while (c.moveToNext()) {
                    val sessionStart = c.getLong(0)
                    val sessionEnd = minOf(if (c.isNull(1)) now else c.getLong(1), now)
                    if (sessionEnd <= sessionStart) continue
                    var date = Instant.ofEpochMilli(maxOf(sessionStart, startMillis)).atZone(zone).toLocalDate()
                    val lastDate = Instant.ofEpochMilli(minOf(sessionEnd - 1L, endMillis - 1L)).atZone(zone).toLocalDate()
                    while (!date.isAfter(lastDate)) {
                        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                        val nextDay = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                        totals[date] = (totals[date] ?: 0L) + maxOf(0L, minOf(sessionEnd, nextDay) - maxOf(sessionStart, dayStart))
                        date = date.plusDays(1)
                    }
                }
            }
            totals.entries.map { ScreenDayTotal(it.key, it.value) }.asReversed()
        }
    }

    private fun addGapSegmentsToDailyTotals(
        db: SQLiteDatabase,
        startMillis: Long,
        endMillis: Long,
        now: Long,
        totals: MutableMap<LocalDate, Long>,
        packageName: String? = null
    ) {
        val zone = ZoneId.systemDefault()
        appGapScreenSegmentsBetween(db, startMillis, endMillis, now, packageName).forEach { segment ->
            var position = segment.startAt
            while (position < segment.endAt) {
                val date = Instant.ofEpochMilli(position).atZone(zone).toLocalDate()
                val nextDate = date.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
                val pieceEnd = minOf(segment.endAt, nextDate)
                totals[date] = (totals[date] ?: 0L) + (pieceEnd - position)
                position = pieceEnd
            }
        }
    }

    /** Builds app calendar-day totals from hourly history, raw sessions, gap ownership and legacy daily archives. */
    @Synchronized fun dailyAppUsageTotals(startDate: LocalDate, endDate: LocalDate, now: Long = System.currentTimeMillis()): List<AppDayTotal> {
        if (endDate.isBefore(startDate)) return emptyList()
        return withConsistentRead { database ->
            val zone = ZoneId.systemDefault()
            val startMillis = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val endMillis = endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val totals = linkedMapOf<LocalDate, Long>()
            var day = startDate
            while (!day.isAfter(endDate)) { totals[day] = 0L; day = day.plusDays(1) }
            database.rawQuery(
                "SELECT hour_start,total_ms FROM hourly_app_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(startMillis.toString(), endMillis.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val date = Instant.ofEpochMilli(c.getLong(0)).atZone(zone).toLocalDate()
                    totals[date] = (totals[date] ?: 0L) + c.getLong(1)
                }
            }
            val sql = "SELECT started_at,ended_at FROM app_sessions WHERE usage_compacted=0 AND started_at<? AND COALESCE(ended_at,CAST(? AS INTEGER))>?"
            database.rawQuery(sql, arrayOf(endMillis.toString(), now.toString(), startMillis.toString())).use { c ->
                while (c.moveToNext()) {
                    val sessionStart = c.getLong(0)
                    val sessionEnd = minOf(if (c.isNull(1)) now else c.getLong(1), now)
                    if (sessionEnd <= sessionStart) continue
                    var date = Instant.ofEpochMilli(maxOf(sessionStart, startMillis)).atZone(zone).toLocalDate()
                    val lastDate = Instant.ofEpochMilli(minOf(sessionEnd - 1L, endMillis - 1L)).atZone(zone).toLocalDate()
                    while (!date.isAfter(lastDate)) {
                        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                        val nextDay = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                        totals[date] = (totals[date] ?: 0L) + maxOf(0L, minOf(sessionEnd, nextDay) - maxOf(sessionStart, dayStart))
                        date = date.plusDays(1)
                    }
                }
            }
            addGapSegmentsToDailyTotals(database, startMillis, minOf(endMillis, now), now, totals)
            legacyDailyAppTotalsInRange(database, startMillis, minOf(endMillis, now + 1L), now = now).forEach { legacy ->
                totals[legacy.date] = (totals[legacy.date] ?: 0L) + legacy.millis
            }
            totals.entries.map { AppDayTotal(it.key, it.value) }.asReversed()
        }
    }

    /** Builds one app's day totals, including archived per-app daily records. */
    @Synchronized fun dailyAppUsageTotalsForPackage(
        packageName: String,
        startDate: LocalDate,
        endDate: LocalDate,
        now: Long = System.currentTimeMillis()
    ): List<AppDayTotal> {
        if (packageName.isBlank() || endDate.isBefore(startDate)) return emptyList()
        return withConsistentRead { database ->
            val zone = ZoneId.systemDefault()
            val startMillis = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val endMillis = endDate.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
            val totals = linkedMapOf<LocalDate, Long>()
            var day = startDate
            while (!day.isAfter(endDate)) { totals[day] = 0L; day = day.plusDays(1) }
            database.rawQuery(
                "SELECT hour_start,total_ms FROM hourly_app_usage WHERE package_name=? AND hour_start>=? AND hour_start<?",
                arrayOf(packageName, startMillis.toString(), endMillis.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val date = Instant.ofEpochMilli(c.getLong(0)).atZone(zone).toLocalDate()
                    totals[date] = (totals[date] ?: 0L) + c.getLong(1)
                }
            }
            val sql = "SELECT started_at,ended_at FROM app_sessions WHERE usage_compacted=0 AND package_name=? AND started_at<? AND COALESCE(ended_at,CAST(? AS INTEGER))>?"
            database.rawQuery(sql, arrayOf(packageName, endMillis.toString(), now.toString(), startMillis.toString())).use { c ->
                while (c.moveToNext()) {
                    val sessionStart = c.getLong(0)
                    val sessionEnd = minOf(if (c.isNull(1)) now else c.getLong(1), now)
                    if (sessionEnd <= sessionStart) continue
                    var date = Instant.ofEpochMilli(maxOf(sessionStart, startMillis)).atZone(zone).toLocalDate()
                    val lastDate = Instant.ofEpochMilli(minOf(sessionEnd - 1L, endMillis - 1L)).atZone(zone).toLocalDate()
                    while (!date.isAfter(lastDate)) {
                        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                        val nextDay = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                        totals[date] = (totals[date] ?: 0L) + maxOf(0L, minOf(sessionEnd, nextDay) - maxOf(sessionStart, dayStart))
                        date = date.plusDays(1)
                    }
                }
            }
            addGapSegmentsToDailyTotals(database, startMillis, minOf(endMillis, now), now, totals, packageName)
            legacyDailyAppTotalsInRange(database, startMillis, minOf(endMillis, now + 1L), packageName, now).forEach { legacy ->
                totals[legacy.date] = (totals[legacy.date] ?: 0L) + legacy.millis
            }
            totals.entries.map { AppDayTotal(it.key, it.value) }.asReversed()
        }
    }

    private fun starts(now: Long): LongArray {
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return longArrayOf(
            date.atStartOfDay(zone).toInstant().toEpochMilli(),
            date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY)).atStartOfDay(zone).toInstant().toEpochMilli(),
            date.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            date.withDayOfYear(1).atStartOfDay(zone).toInstant().toEpochMilli()
        )
    }

    @Synchronized fun screenTotals(now: Long = System.currentTimeMillis()): Totals = withConsistentRead { database ->
        val periodStarts = starts(now)
        val expression = "COALESCE(SUM(MAX(0, MIN(COALESCE(ended_at,CAST(? AS INTEGER)),CAST(? AS INTEGER))-MAX(started_at,CAST(? AS INTEGER)))),0)"
        val sql = "SELECT $expression,$expression,$expression,$expression,$expression FROM screen_sessions WHERE usage_compacted=0"
        val args = arrayOf(
            now.toString(), now.toString(), periodStarts[0].toString(),
            now.toString(), now.toString(), periodStarts[1].toString(),
            now.toString(), now.toString(), periodStarts[2].toString(),
            now.toString(), now.toString(), periodStarts[3].toString(),
            now.toString(), now.toString(), "0"
        )
        val raw = database.rawQuery(sql, args).use { c ->
            if (c.moveToFirst()) Totals(c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getLong(4)) else Totals(0L,0L,0L,0L,0L)
        }
        fun hourlySum(start: Long): Long = database.rawQuery(
            "SELECT COALESCE(SUM(total_ms),0) FROM hourly_screen_usage WHERE hour_start>=? AND hour_start<?",
            arrayOf(start.toString(), (now + 1L).toString())
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        raw.copy(
            today = raw.today + hourlySum(periodStarts[0]),
            week = raw.week + hourlySum(periodStarts[1]),
            month = raw.month + hourlySum(periodStarts[2]),
            year = raw.year + hourlySum(periodStarts[3]),
            lifetime = raw.lifetime + database.rawQuery("SELECT COALESCE(SUM(total_ms),0) FROM hourly_screen_usage", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        )
    }

    /** Earliest timestamp with detailed hourly history or an unprocessed screen session. */
    @Synchronized fun firstScreenStart(): Long? = readableDatabase.rawQuery(
        "SELECT MIN(first_at) FROM (SELECT started_at AS first_at FROM screen_sessions UNION ALL SELECT first_started_at FROM hourly_screen_usage)", null
    ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }



    /** Earliest timestamp with usable hour-of-day detail, from hourly aggregates or retained sessions. */
    @Synchronized fun firstRawScreenStart(): Long? = readableDatabase.rawQuery(
        "SELECT MIN(first_at) FROM (SELECT started_at AS first_at FROM screen_sessions UNION ALL SELECT first_started_at FROM hourly_screen_usage)", null
    ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    /** Earliest evidenced monitoring hour, including days with verified zero screen-on use. */
    @Synchronized fun firstUsageCoverageStart(): Long? = readableDatabase.rawQuery(
        "SELECT MIN(hour_start) FROM hourly_tracking_health WHERE usage_coverage_ms>0", null
    ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    /**
     * Builds a 24-hour profile from every calendar date in the requested range. Coverage records
     * do not gate screen-time display or averaging: a date without stored screen-on intervals
     * contributes zero recorded milliseconds to each clock hour.
     */
    @Synchronized fun hourlyScreenUsageByLocalHour(
        startDate: LocalDate,
        endDateExclusive: LocalDate,
        now: Long = System.currentTimeMillis()
    ): HourlyScreenUsage {
        val hourTotals = MutableList(24) { 0L }
        if (!endDateExclusive.isAfter(startDate)) return HourlyScreenUsage(hourTotals, 0L, 0)
        val dayCount = ChronoUnit.DAYS.between(startDate, endDateExclusive).coerceAtLeast(1L).toInt()
        val zone = ZoneId.systemDefault()
        val startMillis = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val requestedEndMillis = endDateExclusive.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMillis = minOf(requestedEndMillis, now)
        if (endMillis <= startMillis) return HourlyScreenUsage(hourTotals, 0L, dayCount)

        withConsistentRead { db ->
            db.rawQuery(
                "SELECT hour_start,total_ms FROM hourly_screen_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(startMillis.toString(), endMillis.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val local = Instant.ofEpochMilli(c.getLong(0)).atZone(zone)
                    hourTotals[local.hour.coerceIn(0, 23)] += c.getLong(1)
                }
            }
            val sql = "SELECT started_at, ended_at FROM screen_sessions " +
                "WHERE usage_compacted=0 AND started_at < CAST(? AS INTEGER) AND COALESCE(ended_at, CAST(? AS INTEGER)) > CAST(? AS INTEGER)"
            db.rawQuery(sql, arrayOf(endMillis.toString(), now.toString(), startMillis.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val originalStart = cursor.getLong(0)
                    val originalEnd = if (cursor.isNull(1)) now else cursor.getLong(1)
                    var position = maxOf(originalStart, startMillis)
                    val sessionEnd = minOf(originalEnd, endMillis, now)
                    if (sessionEnd <= position) continue
                    while (position < sessionEnd) {
                        val local = Instant.ofEpochMilli(position).atZone(zone)
                        var nextHourBoundary = local.truncatedTo(java.time.temporal.ChronoUnit.HOURS)
                            .plusHours(1).toInstant().toEpochMilli()
                        if (nextHourBoundary <= position) nextHourBoundary = position + 1L
                        val pieceEnd = minOf(sessionEnd, nextHourBoundary)
                        if (pieceEnd <= position) break
                        hourTotals[local.hour.coerceIn(0, 23)] += pieceEnd - position
                        position = pieceEnd
                    }
                }
            }
        }
        return HourlyScreenUsage(hourTotals, hourTotals.sum(), dayCount)
    }

    /** Sums screen-interactive intervals from hourly history and unprocessed sessions only. */
    @Synchronized fun screenRangeSummary(startInclusive: Long, endExclusive: Long, dayCount: Int, now: Long = System.currentTimeMillis()): ScreenRangeSummary {
        val safeEnd = minOf(endExclusive, now)
        val days = dayCount.coerceAtLeast(1)
        if (safeEnd <= startInclusive) return ScreenRangeSummary(0L, 0L, days)
        return withConsistentRead { database ->
            val rawSql = "SELECT COALESCE(SUM(MAX(0, MIN(COALESCE(ended_at,CAST(? AS INTEGER)),CAST(? AS INTEGER))-MAX(started_at,CAST(? AS INTEGER)))),0) " +
                "FROM screen_sessions WHERE usage_compacted=0 AND started_at<CAST(? AS INTEGER) AND COALESCE(ended_at,CAST(? AS INTEGER))>CAST(? AS INTEGER)"
            val raw = database.rawQuery(rawSql, arrayOf(now.toString(), safeEnd.toString(), startInclusive.toString(), safeEnd.toString(), now.toString(), startInclusive.toString())).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
            val hourly = database.rawQuery(
                "SELECT COALESCE(SUM(total_ms),0) FROM hourly_screen_usage WHERE hour_start>=? AND hour_start<?",
                arrayOf(hourStartFor(startInclusive).toString(), (hourStartFor(safeEnd - 1L) + HOUR_MILLIS).toString())
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
            val total = raw + hourly
            ScreenRangeSummary(total, total / days, days)
        }
    }

    private data class MutableAppTotal(var millis: Long, var launches: Int, var lastUsed: Long)
    private data class LegacyDailyAppTotal(
        val date: LocalDate,
        val packageName: String,
        val millis: Long,
        val launches: Int,
        val lastUsed: Long
    )

    /** Reads archived per-app daily records for full days and the elapsed portion of the current day. */
    private fun legacyDailyAppTotalsInRange(
        database: SQLiteDatabase,
        startInclusive: Long,
        endExclusive: Long,
        packageName: String? = null,
        now: Long = System.currentTimeMillis()
    ): List<LegacyDailyAppTotal> {
        if (endExclusive <= startInclusive) return emptyList()
        val zone = ZoneId.systemDefault()
        val firstDate = Instant.ofEpochMilli(startInclusive).atZone(zone).toLocalDate()
        val lastDate = Instant.ofEpochMilli(endExclusive - 1L).atZone(zone).toLocalDate()
        val sql = if (packageName == null) {
            "SELECT usage_date,package_name,total_ms,session_count,last_used FROM daily_app_usage " +
                "WHERE usage_date>=? AND usage_date<=? ORDER BY usage_date,package_name"
        } else {
            "SELECT usage_date,package_name,total_ms,session_count,last_used FROM daily_app_usage " +
                "WHERE package_name=? AND usage_date>=? AND usage_date<=? ORDER BY usage_date"
        }
        val args = if (packageName == null) {
            arrayOf(firstDate.toString(), lastDate.toString())
        } else {
            arrayOf(packageName, firstDate.toString(), lastDate.toString())
        }
        val result = mutableListOf<LegacyDailyAppTotal>()
        database.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val date = runCatching { LocalDate.parse(c.getString(0)) }.getOrNull() ?: continue
                val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val dayEnd = date.plusDays(1L).atStartOfDay(zone).toInstant().toEpochMilli()
                // A daily-only value cannot be clipped to a partial historical day without inventing a split.
                // The current-day archive is still included when this range starts at local midnight.
                val fullDayIncluded = dayStart >= startInclusive && dayEnd <= endExclusive
                val currentDayIncluded = date == Instant.ofEpochMilli(now).atZone(zone).toLocalDate() &&
                    dayStart >= startInclusive && endExclusive > dayStart
                if (!fullDayIncluded && !currentDayIncluded) continue
                result += LegacyDailyAppTotal(
                    date = date,
                    packageName = c.getString(1),
                    millis = c.getLong(2).coerceAtLeast(0L),
                    launches = c.getInt(3).coerceAtLeast(0),
                    lastUsed = if (c.isNull(4)) dayEnd - 1L else c.getLong(4).coerceAtLeast(0L)
                )
            }
        }
        return result
    }

    /** Returns all archived per-app daily rows for a date; no hourly split is inferred. */
    @Synchronized fun legacyAppUsageForDate(date: LocalDate): List<AppTotal> = withConsistentRead { database ->
        database.rawQuery(
            "SELECT package_name,total_ms,session_count,last_used FROM daily_app_usage WHERE usage_date=? ORDER BY total_ms DESC,package_name",
            arrayOf(date.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(AppTotal(
                        packageName = c.getString(0),
                        millis = c.getLong(1).coerceAtLeast(0L),
                        launches = c.getInt(2).coerceAtLeast(0),
                        lastUsed = if (c.isNull(3)) 0L else c.getLong(3).coerceAtLeast(0L)
                    ))
                }
            }
        }
    }

    @Synchronized fun appTotals(periodStart: Long?, now: Long = System.currentTimeMillis()): List<AppTotal> = withConsistentRead { database ->
        val start = periodStart ?: 0L
        val combined = linkedMapOf<String, MutableAppTotal>()
        val hourlySql = "SELECT package_name,SUM(total_ms),SUM(session_count),MAX(last_used) FROM hourly_app_usage" +
            if (periodStart == null) " GROUP BY package_name" else " WHERE hour_start>=? AND hour_start<? GROUP BY package_name"
        val hourlyArgs = if (periodStart == null) null else arrayOf(start.toString(), (now + 1L).toString())
        database.rawQuery(hourlySql, hourlyArgs).use { c ->
            while (c.moveToNext()) combined[c.getString(0)] = MutableAppTotal(c.getLong(1), c.getInt(2), if (c.isNull(3)) 0L else c.getLong(3))
        }
        val rawSql = "SELECT package_name," +
            "SUM(MAX(0,MIN(COALESCE(ended_at,CAST(? AS INTEGER)),CAST(? AS INTEGER))-MAX(started_at,CAST(? AS INTEGER))))," +
            "SUM(CASE WHEN started_at>=CAST(? AS INTEGER) AND started_at<CAST(? AS INTEGER) THEN 1 ELSE 0 END)," +
            "MAX(CASE WHEN started_at>=CAST(? AS INTEGER) AND started_at<CAST(? AS INTEGER) THEN started_at END) " +
            "FROM app_sessions WHERE usage_compacted=0 AND COALESCE(ended_at,CAST(? AS INTEGER))>CAST(? AS INTEGER) GROUP BY package_name"
        database.rawQuery(rawSql, arrayOf(
            now.toString(), now.toString(), start.toString(), start.toString(), now.toString(), start.toString(), now.toString(), now.toString(), start.toString()
        )).use { c ->
            while (c.moveToNext()) {
                val pkg = c.getString(0); val current = combined[pkg]
                val value = MutableAppTotal(c.getLong(1), c.getInt(2), if (c.isNull(3)) 0L else c.getLong(3))
                if (current == null) combined[pkg] = value else {
                    current.millis += value.millis; current.launches += value.launches; current.lastUsed = maxOf(current.lastUsed, value.lastUsed)
                }
            }
        }
        appGapScreenSegmentsBetween(database, start, now + 1L, now).forEach { gap ->
            val value = combined.getOrPut(gap.packageName) { MutableAppTotal(0L, 0, 0L) }
            value.millis += gap.endAt - gap.startAt
            value.lastUsed = maxOf(value.lastUsed, gap.endAt)
        }
        legacyDailyAppTotalsInRange(database, start, now + 1L, now = now).forEach { legacy ->
            val value = combined.getOrPut(legacy.packageName) { MutableAppTotal(0L, 0, 0L) }
            value.millis += legacy.millis
            value.launches += legacy.launches
            value.lastUsed = maxOf(value.lastUsed, legacy.lastUsed)
        }
        combined.map { (pkg, value) -> AppTotal(pkg, value.millis, value.launches, value.lastUsed) }.sortedByDescending { it.millis }
    }

    /** App ranking totals over an exact calendar range, including legacy daily-only records. */
    @Synchronized fun appTotalsBetween(startInclusive: Long, endExclusive: Long, now: Long = System.currentTimeMillis()): List<AppTotal> {
        if (endExclusive <= startInclusive) return emptyList()
        val safeEnd = minOf(endExclusive, now + 1L)
        if (safeEnd <= startInclusive) return emptyList()
        return withConsistentRead { database ->
            val combined = linkedMapOf<String, MutableAppTotal>()
            database.rawQuery(
                "SELECT package_name,SUM(total_ms),SUM(session_count),MAX(last_used) FROM hourly_app_usage WHERE hour_start>=? AND hour_start<? GROUP BY package_name",
                arrayOf(hourStartFor(startInclusive).toString(), (hourStartFor(safeEnd - 1L) + HOUR_MILLIS).toString())
            ).use { c -> while (c.moveToNext()) combined[c.getString(0)] = MutableAppTotal(c.getLong(1), c.getInt(2), if (c.isNull(3)) 0L else c.getLong(3)) }
            val rawSql = "SELECT package_name," +
                "SUM(MAX(0,MIN(COALESCE(ended_at,CAST(? AS INTEGER)),CAST(? AS INTEGER))-MAX(started_at,CAST(? AS INTEGER))))," +
                "SUM(CASE WHEN started_at>=CAST(? AS INTEGER) AND started_at<CAST(? AS INTEGER) THEN 1 ELSE 0 END)," +
                "MAX(CASE WHEN started_at>=CAST(? AS INTEGER) AND started_at<CAST(? AS INTEGER) THEN started_at END) " +
                "FROM app_sessions WHERE usage_compacted=0 AND started_at<CAST(? AS INTEGER) AND COALESCE(ended_at,CAST(? AS INTEGER))>CAST(? AS INTEGER) GROUP BY package_name"
            database.rawQuery(rawSql, arrayOf(
                now.toString(), safeEnd.toString(), startInclusive.toString(), startInclusive.toString(), safeEnd.toString(),
                startInclusive.toString(), safeEnd.toString(), safeEnd.toString(), now.toString(), startInclusive.toString()
            )).use { c ->
                while (c.moveToNext()) {
                    val pkg=c.getString(0); val current=combined[pkg]
                    val value=MutableAppTotal(c.getLong(1),c.getInt(2),if(c.isNull(3)) 0L else c.getLong(3))
                    if(current==null) combined[pkg]=value else { current.millis+=value.millis; current.launches+=value.launches; current.lastUsed=maxOf(current.lastUsed,value.lastUsed) }
                }
            }
            appGapScreenSegmentsBetween(database, startInclusive, safeEnd, now).forEach { gap ->
                val value = combined.getOrPut(gap.packageName) { MutableAppTotal(0L, 0, 0L) }
                value.millis += gap.endAt - gap.startAt
                value.lastUsed = maxOf(value.lastUsed, gap.endAt)
            }
            legacyDailyAppTotalsInRange(database, startInclusive, safeEnd, now = now).forEach { legacy ->
                val value = combined.getOrPut(legacy.packageName) { MutableAppTotal(0L, 0, 0L) }
                value.millis += legacy.millis
                value.launches += legacy.launches
                value.lastUsed = maxOf(value.lastUsed, legacy.lastUsed)
            }
            combined.map { (pkg,value) -> AppTotal(pkg,value.millis,value.launches,value.lastUsed) }.sortedByDescending { it.millis }
        }
    }

    /** App foreground duration from hourly history, raw sessions, gap ownership and full-day legacy records. */
    @Synchronized fun appUsageBetween(packageName: String, startInclusive: Long, endExclusive: Long, now: Long = System.currentTimeMillis()): Long {
        if (packageName.isBlank() || endExclusive <= startInclusive) return 0L
        val safeEnd = minOf(endExclusive, now + 1L)
        if (safeEnd <= startInclusive) return 0L
        return withConsistentRead { database ->
            val rawSql = "SELECT COALESCE(SUM(MAX(0,MIN(COALESCE(ended_at,CAST(? AS INTEGER)),CAST(? AS INTEGER))-MAX(started_at,CAST(? AS INTEGER)))),0) " +
                "FROM app_sessions WHERE usage_compacted=0 AND package_name=? AND started_at<CAST(? AS INTEGER) AND COALESCE(ended_at,CAST(? AS INTEGER))>CAST(? AS INTEGER)"
            val raw = database.rawQuery(rawSql, arrayOf(now.toString(), safeEnd.toString(), startInclusive.toString(), packageName, safeEnd.toString(), now.toString(), startInclusive.toString())).use { c -> if(c.moveToFirst()) c.getLong(0) else 0L }
            val hourly = database.rawQuery(
                "SELECT COALESCE(SUM(total_ms),0) FROM hourly_app_usage WHERE package_name=? AND hour_start>=? AND hour_start<?",
                arrayOf(packageName, hourStartFor(startInclusive).toString(), (hourStartFor(safeEnd - 1L) + HOUR_MILLIS).toString())
            ).use { c -> if(c.moveToFirst()) c.getLong(0) else 0L }
            val gapMillis = appGapScreenSegmentsBetween(database, startInclusive, safeEnd, now, packageName)
                .sumOf { (it.endAt - it.startAt).coerceAtLeast(0L) }
            val legacyDaily = legacyDailyAppTotalsInRange(database, startInclusive, safeEnd, packageName, now)
                .sumOf { it.millis }
            raw + hourly + gapMillis + legacyDaily
        }
    }



    @Synchronized fun firstAppStart(packageName: String): Long? {
        if (packageName.isBlank()) return null
        val database = readableDatabase
        val detailedStart = database.rawQuery(
            "SELECT MIN(first_at) FROM (" +
                "SELECT started_at AS first_at FROM app_sessions WHERE package_name=? UNION ALL " +
                "SELECT first_started_at FROM hourly_app_usage WHERE package_name=? UNION ALL " +
                "SELECT first_started_at FROM daily_app_usage WHERE package_name=? AND first_started_at IS NOT NULL)",
            arrayOf(packageName, packageName, packageName)
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
        val legacyDateStart = database.rawQuery(
            "SELECT MIN(usage_date) FROM daily_app_usage WHERE package_name=?",
            arrayOf(packageName)
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) {
                runCatching { LocalDate.parse(c.getString(0)).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
            } else null
        }
        return listOfNotNull(detailedStart, legacyDateStart).minOrNull()
    }

    @Synchronized fun recentAppSessions(periodStart: Long?, now: Long = System.currentTimeMillis(), limit: Int = 12): List<AppSession> {
        val start = periodStart ?: 0L
        val result = mutableListOf<AppSession>()
        readableDatabase.rawQuery(
            "SELECT package_name, started_at, ended_at FROM app_sessions WHERE COALESCE(ended_at, CAST(? AS INTEGER)) > CAST(? AS INTEGER) ORDER BY started_at DESC LIMIT CAST(? AS INTEGER)",
            arrayOf(now.toString(), start.toString(), limit.toString())
        ).use { c -> while (c.moveToNext()) result += AppSession(c.getString(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2)) }
        return result
    }

    @Synchronized fun recentAppSessionsBetween(startInclusive: Long, endExclusive: Long, now: Long = System.currentTimeMillis(), limit: Int = 12): List<AppSession> {
        val result = mutableListOf<AppSession>()
        if (endExclusive <= startInclusive) return result
        readableDatabase.rawQuery(
            "SELECT package_name, started_at, ended_at FROM app_sessions WHERE started_at < CAST(? AS INTEGER) AND COALESCE(ended_at, CAST(? AS INTEGER)) > CAST(? AS INTEGER) ORDER BY started_at DESC LIMIT CAST(? AS INTEGER)",
            arrayOf(endExclusive.toString(), now.toString(), startInclusive.toString(), limit.toString())
        ).use { c -> while (c.moveToNext()) result += AppSession(c.getString(0), c.getLong(1), if (c.isNull(2)) null else c.getLong(2)) }
        return result
    }

    fun periodStart(period: String, now: Long = System.currentTimeMillis()): Long? {
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (period) {
            "Today" -> date.atStartOfDay(zone).toInstant().toEpochMilli()
            "This week" -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY)).atStartOfDay(zone).toInstant().toEpochMilli()
            "This month" -> date.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
            "This year" -> date.withDayOfYear(1).atStartOfDay(zone).toInstant().toEpochMilli()
            else -> null
        }
    }

    companion object {
        private val SCREEN_SESSION_LOCK = Any()
        private val APP_SESSION_LOCK = Any()
        private const val MAX_SPLIT_HOURS = 40_000L * 24L
        private const val HOUR_MILLIS = 60L * 60L * 1000L
        private const val APP_POWER_SESSION_GAP_MS = 10L * 60L * 1000L
        private const val MAX_BATTERY_HEALTH_GAP_MS = 120_000L
    }
}

/** Pulls Android's timestamped UsageEvents into local intervals. Calls from the Activity and service share one lock. */
class UsageEventCollector(private val context: Context, private val db: UsageAnalyticsDb) {
    private val prefs = context.getSharedPreferences("usage_analytics_state", Context.MODE_PRIVATE)

    /** Starts collection from the reset moment instead of replaying pre-reset UsageEvents. */
    fun <T> runExclusively(block: () -> T): T = ForegroundAttributionCoordinator.withAttributionLock {
        synchronized(COLLECTION_LOCK) { block() }
    }

    fun resetCollectionWatermark(atMillis: Long = System.currentTimeMillis()) =
        ForegroundAttributionCoordinator.withAttributionLock {
            synchronized(COLLECTION_LOCK) {
                check(prefs.edit().putLong("last_event_time", atMillis.coerceAtLeast(1L)).commit()) {
                    "Could not reset usage-event collection watermark"
                }
            }
        }

    fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun usageAccessIntent(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    /** Seeds a fresh current-app session after today's history was deliberately cleared. */
    fun seedCurrentForegroundSession(at: Long = System.currentTimeMillis()): Boolean =
        ForegroundAttributionCoordinator.withAttributionLock {
            synchronized(COLLECTION_LOCK) {
                if (!hasUsageAccess()) {
                    false
                } else {
                    val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                    if (!power.isInteractive) {
                        true
                    } else {
                        try {
                            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                            val events = manager.queryEvents((at - 24L * 60L * 60L * 1000L).coerceAtLeast(0L), at)
                            val event = UsageEvents.Event()
                            val resumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_RESUMED else UsageEvents.Event.MOVE_TO_FOREGROUND
                            val paused = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_PAUSED else UsageEvents.Event.MOVE_TO_BACKGROUND
                            var foregroundPackage: String? = null
                            while (events.hasNextEvent()) {
                                events.getNextEvent(event)
                                val pkg = event.packageName.orEmpty()
                                when {
                                    event.eventType == resumed && pkg.isNotBlank() -> foregroundPackage = pkg
                                    event.eventType == paused && pkg == foregroundPackage -> foregroundPackage = null
                                    event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE -> foregroundPackage = null
                                }
                            }
                            if (!foregroundPackage.isNullOrBlank()) {
                                if (!db.hasOpenScreen()) db.openScreen(at)
                                db.openApp(foregroundPackage!!, at)
                                UsageTrackingPrefs.clearCollectionError(context, "UsageEvents")
                                true
                            } else {
                                false
                            }
                        } catch (e: Exception) {
                            UsageTrackingPrefs.recordCollectionError(context, "UsageEvents", e)
                            false
                        }
                    }
                }
            }
        }

    fun collect(): Boolean = ForegroundAttributionCoordinator.withAttributionLock {
        synchronized(COLLECTION_LOCK) {
        val now = System.currentTimeMillis()
        try {
            UsageAnalyticsRecovery.reconcile(context, db)
        } catch (e: Exception) {
            // Do not collect new events until session and sampling state have been reconciled.
            UsageTrackingPrefs.recordCollectionError(context, "UsageEvents", e)
            return@synchronized false
        }
        val usageEventsPermission = hasUsageAccess()
        val accessibilityOwnsSessionTracking = ForegroundAccessibilityState.isAvailable(context)
        val permissionAvailable = usageEventsPermission || accessibilityOwnsSessionTracking
        if (!permissionAvailable) {
            try { db.recordUsageHeartbeat(now, false, BatteryTrackingPrefs.isEnabled(context), false) } catch (_: Exception) { }
            return@synchronized false
        }
        val continuousTracking = UsageTrackingPrefs.isEnabled(context) || accessibilityOwnsSessionTracking || BatteryTrackingPrefs.isEnabled(context)
        if (!usageEventsPermission && accessibilityOwnsSessionTracking) {
            // Accessibility supplies app/screen sessions itself; do not query UsageEvents without its grant.
            // Still repair a missing screen interval if the detector's poll has stalled.
            try {
                val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                if (power.isInteractive && !db.hasOpenScreen()) db.openScreen(now)
                else if (!power.isInteractive && db.hasOpenScreen()) {
                    val screenClosed = db.closeScreen(now)
                    val appClosed = db.closeApp(now)
                    if (screenClosed || appClosed) UsageCompactionScheduler.enqueueAfterSessionCompletion(context)
                }
            } catch (e: Exception) {
                UsageTrackingPrefs.recordCollectionError(context, "UsageEvents", e)
            }
            try { db.recordUsageHeartbeat(now, continuousTracking, BatteryTrackingPrefs.isEnabled(context), true) } catch (_: Exception) { }
            try { UsageCompactionScheduler.enqueue(context) } catch (_: Exception) { }
            return@synchronized true
        }
        val last = prefs.getLong("last_event_time", 0L)
        val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        // When the user-enabled Accessibility Service is connected, it owns both app focus
        // attribution and screen on/off intervals; UsageEvents remains the fallback source.

        if (last == 0L) {
            try {
                var startupSessionCompleted = false
                // Reliable totals start now. If a recent RESUMED event identifies the current foreground
                // package, begin that package's first interval instead of assuming this app is foreground.
                if (power.isInteractive) db.openScreen(now)
                var foregroundPackage: String? = null
                if (!accessibilityOwnsSessionTracking) {
                    try {
                        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                        val recent = manager.queryEvents((now - 30_000L).coerceAtLeast(0L), now)
                        val event = UsageEvents.Event()
                        val resumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_RESUMED else UsageEvents.Event.MOVE_TO_FOREGROUND
                        val paused = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_PAUSED else UsageEvents.Event.MOVE_TO_BACKGROUND
                        while (recent.hasNextEvent()) {
                            recent.getNextEvent(event)
                            val pkg = event.packageName.orEmpty()
                            if (event.eventType == resumed && pkg.isNotBlank()) foregroundPackage = pkg
                            else if (event.eventType == paused && pkg == foregroundPackage) foregroundPackage = null
                            else if (event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE) foregroundPackage = null
                        }
                    } catch (_: Exception) {
                        // A failed system query means no startup foreground package can be confirmed.
                        foregroundPackage = null
                    }
                    // Keep DB insert failures outside the system-query catch: without a durable
                    // session row, do not advance the event watermark past this startup point.
                    if (power.isInteractive && !foregroundPackage.isNullOrBlank()) {
                        startupSessionCompleted = db.openApp(foregroundPackage, now)
                    }
                }
                check(prefs.edit().putLong("last_event_time", now).commit()) {
                    "Could not persist initial usage-event watermark"
                }
                try { db.recordUsageHeartbeat(now, continuousTracking, BatteryTrackingPrefs.isEnabled(context), true) } catch (_: Exception) { }
                UsageTrackingPrefs.clearCollectionError(context, "UsageEvents")
                try {
                    if (startupSessionCompleted) UsageCompactionScheduler.enqueueAfterSessionCompletion(context)
                    else UsageCompactionScheduler.enqueue(context)
                } catch (_: Exception) { }
                return@synchronized true
            } catch (e: Exception) {
                UsageTrackingPrefs.recordCollectionError(context, "UsageEvents", e)
                return@synchronized false
            }
        }

        var sessionCompleted = false
        try {
            val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            // Re-query a small overlap window; a persistent event key removes duplicates and protects
            // events sharing the same millisecond timestamp.
            val queryStart = (last - 2_000L).coerceAtLeast(0L)
            val events = manager.queryEvents(queryStart, now)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val timestamp = event.timeStamp
                if (timestamp <= 0L || timestamp > now) continue
                val packageName = event.packageName.orEmpty()
                val className = event.className.orEmpty()
                // UsageEvents.Event.instanceId is not exposed by every compile SDK.
                // These stable event fields are sufficient for overlap-window deduplication.
                val eventKey = "$timestamp|${event.eventType}|$packageName|$className"
                val resumed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_RESUMED else UsageEvents.Event.MOVE_TO_FOREGROUND
                val paused = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) UsageEvents.Event.ACTIVITY_PAUSED else UsageEvents.Event.MOVE_TO_BACKGROUND
                val applied = db.applyUsageEventAtomically(
                    eventKey = eventKey,
                    eventTime = timestamp,
                    eventType = event.eventType,
                    screenInteractiveType = UsageEvents.Event.SCREEN_INTERACTIVE,
                    screenNonInteractiveType = UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                    appResumedType = resumed,
                    appPausedType = paused,
                    packageName = packageName,
                    accessibilityOwnsSessionTracking = accessibilityOwnsSessionTracking
                )
                if (!applied.newlyProcessed) continue
                sessionCompleted = sessionCompleted || applied.sessionCompleted
            }

            // Reconcile the open screen interval against the system's current interactive state.
            // This repairs a missed screen event without holding a wake lock.
            if (power.isInteractive && !db.hasOpenScreen()) db.openScreen(now)
            if (!power.isInteractive && db.hasOpenScreen()) {
                val screenClosed = db.closeScreen(now)
                val appClosed = db.closeApp(now)
                sessionCompleted = sessionCompleted || screenClosed || appClosed
            }

            check(prefs.edit().putLong("last_event_time", now).commit()) {
                "Could not persist usage-event watermark"
            }
            db.recordUsageHeartbeat(now, continuousTracking, BatteryTrackingPrefs.isEnabled(context), true)
            // Keep the two-second overlap keys across long collector outages. Pruning happens
            // only after the new watermark is durably committed, so replay after a crash is safe.
            db.pruneProcessedEvents(now - 2_000L)
            UsageTrackingPrefs.clearCollectionError(context, "UsageEvents")
            try {
                if (sessionCompleted) UsageCompactionScheduler.enqueueAfterSessionCompletion(context)
                else UsageCompactionScheduler.enqueue(context)
            } catch (_: Exception) { }
            true
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(context, "UsageEvents", e)
            try { db.recordUsageHeartbeat(now, false, BatteryTrackingPrefs.isEnabled(context), true) } catch (_: Exception) { }
            if (sessionCompleted) try { UsageCompactionScheduler.enqueueAfterSessionCompletion(context) } catch (_: Exception) { }
            // Keep the previous watermark so a later one-minute attempt can retry the unprocessed window.
            false
        }
        }
    }

    companion object {
        private val COLLECTION_LOCK = Any()
    }
}

/** Formats event-derived milliseconds at second precision. Sub-second values are truncated, not rounded up. */
fun formatUsageDuration(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
    val days = totalSeconds / 86_400L
    val hours = (totalSeconds / 3_600L) % 24L
    val minutes = (totalSeconds / 60L) % 60L
    val seconds = totalSeconds % 60L
    return when {
        days > 0 -> "${days}d ${hours}h ${minutes}m ${seconds}s"
        hours > 0 -> "${hours}h ${minutes}m ${seconds}s"
        minutes > 0 -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}
