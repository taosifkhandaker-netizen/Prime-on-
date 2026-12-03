package com.usbtracker.local

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Portable, user-controlled backup of databases and app preferences. */
object BackupManager {
    private const val FORMAT = "USB_COUNTER_BACKUP_V1"
    private val databaseNames = listOf("usb_counter.db", "usage_analytics.db", "battery_health.db")
    private val requiredDatabaseNames = listOf("usb_counter.db", "usage_analytics.db")
    private val preferenceNames = listOf("usb_counter_settings", "floating_timer_settings", "floating_info_window_settings", "usage_tracking_settings", "usage_analytics_state", "battery_tracking_settings", "battery_health_settings")

    fun create(context: Context, destination: Uri) {
        UsageCompactionMutex.lock.lock()
        try {
            BatteryHealth.withExclusiveAccess {
            // Flush SQLite WAL files into the main database before copying.
            databaseNames.filter { name -> context.getDatabasePath(name).exists() }.forEach { name ->
                val file = context.getDatabasePath(name)
                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { cursor ->
                        require(cursor.moveToFirst() && cursor.getInt(0) == 0) { "Could not safely checkpoint database: $name" }
                    }
                }
            }
            val resolver = context.contentResolver
            val output = resolver.openOutputStream(destination, "w") ?: error("Could not open backup destination")
            ZipOutputStream(BufferedOutputStream(output)).use { zip ->
                zip.putNextEntry(ZipEntry("backup_format.txt"))
                zip.write(FORMAT.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                databaseNames.forEach { name ->
                    val file = context.getDatabasePath(name)
                    if (file.exists()) addFile(zip, file, "databases/$name")
                }
                val preferences = JSONObject()
                preferenceNames.forEach { prefName ->
                    val values = JSONObject()
                    context.getSharedPreferences(prefName, Context.MODE_PRIVATE).all.forEach { (key, value) ->
                        if (prefName != "battery_health_settings" || key != "pending_session") {
                            when (value) {
                                is Set<*> -> values.put(key, JSONArray(value.map { it.toString() }))
                                is String, is Boolean, is Int, is Long, is Float -> values.put(key, value)
                            }
                        }
                    }
                    preferences.put(prefName, values)
                }
                zip.putNextEntry(ZipEntry("preferences.json"))
                zip.write(preferences.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            }
        } finally {
            UsageCompactionMutex.lock.unlock()
        }
    }

    /** Validates the archive and staged SQLite files before replacing app data. */
    fun restore(context: Context, source: Uri) {
        val staging = File(context.cacheDir, "restore_staging").apply {
            deleteRecursively(); mkdirs()
        }
        try {
            val input = context.contentResolver.openInputStream(source) ?: error("Could not read backup file")
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    require(!name.startsWith("/") && !name.contains("..") && !entry.isDirectory) { "Invalid backup entry" }
                    if (name == "backup_format.txt" || name == "preferences.json" || name in databaseNames.map { "databases/$it" }) {
                        val out = File(staging, name)
                        out.parentFile?.mkdirs()
                        out.outputStream().use { target -> zip.copyTo(target) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            val marker = File(staging, "backup_format.txt")
            require(marker.exists() && marker.readText(Charsets.UTF_8) == FORMAT) { "This is not a supported Prime ON backup" }
            require(requiredDatabaseNames.all { File(staging, "databases/$it").exists() }) { "Backup is incomplete: required database is missing" }
            val preferencesFile = File(staging, "preferences.json")
            require(preferencesFile.exists()) { "Backup is incomplete: settings are missing" }
            val preferencesJson = JSONObject(preferencesFile.readText(Charsets.UTF_8))
            databaseNames.filter { File(staging, "databases/$it").exists() }.forEach { name ->
                val staged = File(staging, "databases/$name")
                SQLiteDatabase.openDatabase(staged.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("PRAGMA integrity_check", null).use { c ->
                        require(c.moveToFirst() && c.getString(0) == "ok") { "Backup database is damaged: $name" }
                    }
                }
            }
            // Upgrade the staged usage DB first. A schema migration failure therefore cannot
            // replace the currently installed database with a backup that this app cannot open.
            migrateStagedUsageDatabase(File(staging, "databases/usage_analytics.db"))
            val stagedHealthDatabase = File(staging, "databases/battery_health.db")
            if (stagedHealthDatabase.exists()) migrateStagedBatteryHealthDatabase(stagedHealthDatabase)
            // Restore database files only after active helpers/services are closed. The same gate
            // used by the compaction worker prevents replacing a database during its transaction.
            UsageCompactionMutex.lock.lock()
            try {
                BatteryHealth.withExclusiveAccess {
                    databaseNames.filter { File(staging, "databases/$it").exists() }.forEach { name ->
                        val target = context.getDatabasePath(name)
                        target.parentFile?.mkdirs()
                        File(staging, "databases/$name").copyTo(target, overwrite = true)
                        File(target.path + "-wal").delete()
                        File(target.path + "-shm").delete()
                        File(target.path + "-journal").delete()
                    }
                }
                // An older backup may contain usage DB schema v2. Run the additive migration
                // before allowing the worker or UI to open the restored database concurrently.
                val migratedUsageDb = UsageAnalyticsDb(context)
                try {
                    migratedUsageDb.writableDatabase
                } finally {
                    migratedUsageDb.close()
                }
            } finally {
                UsageCompactionMutex.lock.unlock()
            }
            if (stagedHealthDatabase.exists()) {
                context.getSharedPreferences("battery_health_settings", Context.MODE_PRIVATE).edit().remove("pending_session").commit()
            }
            preferenceNames.forEach { prefName ->
                // Backups created before Battery Health support do not contain this preference file.
                if (!preferencesJson.has(prefName)) return@forEach
                val values = preferencesJson.optJSONObject(prefName) ?: JSONObject()
                val editor = context.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear()
                val keys = values.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    when (val value = values.get(key)) {
                        is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value)
                        is Long -> editor.putLong(key, value)
                        is Double -> editor.putFloat(key, value.toFloat())
                        is String -> editor.putString(key, value)
                        is JSONArray -> editor.putStringSet(key, (0 until value.length()).map { value.getString(it) }.toSet())
                    }
                }
                check(editor.commit()) { "Could not restore settings: $prefName" }
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Applies the additive Battery Health schema migration before a restored DB replaces live history. */
    private fun migrateStagedBatteryHealthDatabase(file: File) {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val oldVersion = db.version
            require(oldVersion <= 9) { "This backup uses a newer Battery Health database schema ($oldVersion)" }
            val hasSessions = db.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='sessions'", null
            ).use { c -> c.moveToFirst() && c.getInt(0) == 1 }
            require(hasSessions) { "Backup Battery Health database is missing its sessions table" }
            if (oldVersion < 2) {
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c ->
                    while (c.moveToNext()) columns += c.getString(1)
                }
                if ("start_temp_tenths" !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN start_temp_tenths INTEGER")
                if ("end_temp_tenths" !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN end_temp_tenths INTEGER")
                if ("start_voltage_mv" !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN start_voltage_mv INTEGER")
                if ("end_voltage_mv" !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN end_voltage_mv INTEGER")
                db.version = 2
            }
            if (oldVersion < 3) {
                val additions = linkedMapOf(
                    "total_mah" to "REAL NOT NULL DEFAULT 0",
                    "current_integrated_mah" to "REAL NOT NULL DEFAULT 0",
                    "counter_fallback_mah" to "REAL NOT NULL DEFAULT 0",
                    "duration_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "observed_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "current_observed_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "power_observed_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "rate_mah_per_hour" to "REAL",
                    "avg_current_ma" to "REAL",
                    "avg_power_w" to "REAL",
                    "max_1s_avg_power_w" to "REAL",
                    "energy_wh" to "REAL NOT NULL DEFAULT 0",
                    "counter_delta_mah" to "REAL",
                    "avg_voltage_mv" to "REAL",
                    "avg_temp_tenths" to "INTEGER",
                    "max_temp_tenths" to "INTEGER",
                    "source" to "TEXT",
                    "end_source" to "TEXT",
                    "integration_source" to "TEXT NOT NULL DEFAULT 'NONE'",
                    "sample_count" to "INTEGER NOT NULL DEFAULT 0",
                    "gap_count" to "INTEGER NOT NULL DEFAULT 0",
                    "session_status" to "TEXT NOT NULL DEFAULT 'COMPLETE'"
                )
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                additions.forEach { (name, type) -> if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type") }
                db.execSQL("""CREATE TABLE IF NOT EXISTS battery_session_samples(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    session_id INTEGER NOT NULL,
                    sampled_at INTEGER NOT NULL,
                    elapsed_realtime_ms INTEGER NOT NULL,
                    interval_ms INTEGER NOT NULL DEFAULT 0,
                    gap_before INTEGER NOT NULL DEFAULT 0,
                    level INTEGER NOT NULL,
                    current_ma REAL,
                    voltage_mv INTEGER,
                    temp_tenths INTEGER,
                    charge_counter_uah INTEGER,
                    power_w REAL,
                    power_1s_avg_w REAL,
                    source TEXT
                )""".trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_session_samples_time ON battery_session_samples(session_id, elapsed_realtime_ms)")
                db.execSQL("""UPDATE sessions SET
                    counter_delta_mah=CASE
                        WHEN start_counter_uah IS NULL OR end_counter_uah IS NULL THEN NULL
                        WHEN kind='CHARGE' AND end_counter_uah>start_counter_uah THEN (end_counter_uah-start_counter_uah)/1000.0
                        WHEN kind='DISCHARGE' AND start_counter_uah>end_counter_uah THEN (start_counter_uah-end_counter_uah)/1000.0
                        ELSE NULL END,
                    total_mah=CASE
                        WHEN kind='CHARGE' AND end_counter_uah>start_counter_uah THEN (end_counter_uah-start_counter_uah)/1000.0
                        WHEN kind='DISCHARGE' AND start_counter_uah>end_counter_uah THEN (start_counter_uah-end_counter_uah)/1000.0
                        ELSE 0 END,
                    counter_fallback_mah=CASE
                        WHEN kind='CHARGE' AND end_counter_uah>start_counter_uah THEN (end_counter_uah-start_counter_uah)/1000.0
                        WHEN kind='DISCHARGE' AND start_counter_uah>end_counter_uah THEN (start_counter_uah-end_counter_uah)/1000.0
                        ELSE 0 END,
                    duration_ms=MAX(0,ended_at-started_at),observed_ms=MAX(0,ended_at-started_at),
                    rate_mah_per_hour=CASE WHEN ended_at>started_at AND ((kind='CHARGE' AND end_counter_uah>start_counter_uah) OR (kind='DISCHARGE' AND start_counter_uah>end_counter_uah)) THEN (CASE WHEN kind='CHARGE' THEN end_counter_uah-start_counter_uah ELSE start_counter_uah-end_counter_uah END)/1000.0*3600000.0/(ended_at-started_at) ELSE NULL END,
                    avg_current_ma=CASE WHEN ended_at>started_at AND ((kind='CHARGE' AND end_counter_uah>start_counter_uah) OR (kind='DISCHARGE' AND start_counter_uah>end_counter_uah)) THEN (CASE WHEN kind='CHARGE' THEN end_counter_uah-start_counter_uah ELSE start_counter_uah-end_counter_uah END)/1000.0*3600000.0/(ended_at-started_at) ELSE NULL END,
                    integration_source=CASE WHEN (kind='CHARGE' AND end_counter_uah>start_counter_uah) OR (kind='DISCHARGE' AND start_counter_uah>end_counter_uah) THEN 'LEGACY_CHARGE_COUNTER' ELSE 'UNAVAILABLE' END
                    WHERE session_status<>'ACTIVE'""")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_health_sessions_kind_end ON sessions(kind, ended_at DESC)")
                db.version = 3
            }
            if (oldVersion < 4) {
                val additions = linkedMapOf(
                    "accumulated_counter_delta_uah" to "INTEGER NOT NULL DEFAULT 0",
                    "counter_valid_segments" to "INTEGER NOT NULL DEFAULT 0",
                    "segment_count" to "INTEGER NOT NULL DEFAULT 0"
                )
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                additions.forEach { (name, type) -> if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type") }
                db.execSQL("""UPDATE sessions SET
                    segment_count=CASE WHEN delta_percent>0 OR counter_delta_mah>0 THEN 1 ELSE 0 END,
                    counter_valid_segments=CASE WHEN counter_delta_mah>0 THEN 1 ELSE 0 END,
                    accumulated_counter_delta_uah=CASE WHEN counter_delta_mah>0 THEN CAST(counter_delta_mah*1000 AS INTEGER) ELSE 0 END
                    WHERE session_status<>'ACTIVE'""")
                db.version = 4
            }
            if (oldVersion < 5) {
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                if ("estimation_method" !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN estimation_method TEXT")
                db.execSQL("""CREATE TABLE IF NOT EXISTS battery_session_thresholds(
                    session_id INTEGER NOT NULL,
                    progress_percent INTEGER NOT NULL,
                    absolute_level INTEGER NOT NULL,
                    captured_total_mah REAL,
                    sampled_at INTEGER NOT NULL,
                    measurement_valid INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY(session_id, progress_percent)
                )""".trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_session_thresholds_progress ON battery_session_thresholds(session_id, progress_percent DESC)")
                db.version = 5
            }
            if (oldVersion < 6) {
                val additions = linkedMapOf(
                    "cycle_count" to "INTEGER",
                    "screen_on_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "screen_off_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "screen_on_power_min_w" to "REAL",
                    "screen_on_power_max_w" to "REAL",
                    "screen_on_power_sum_w" to "REAL NOT NULL DEFAULT 0",
                    "screen_on_power_count" to "INTEGER NOT NULL DEFAULT 0",
                    "screen_off_power_min_w" to "REAL",
                    "screen_off_power_max_w" to "REAL",
                    "screen_off_power_sum_w" to "REAL NOT NULL DEFAULT 0",
                    "screen_off_power_count" to "INTEGER NOT NULL DEFAULT 0"
                )
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                additions.forEach { (name, type) -> if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type") }
                db.version = 6
            }
            if (oldVersion < 7) {
                val additions = linkedMapOf(
                    "screen_on_discharge_mah" to "REAL NOT NULL DEFAULT 0",
                    "screen_off_discharge_mah" to "REAL NOT NULL DEFAULT 0",
                    "capacity_point_count" to "INTEGER NOT NULL DEFAULT 0",
                    "capacity_soc_span" to "INTEGER NOT NULL DEFAULT 0",
                    "capacity_fit_mad" to "REAL"
                )
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                additions.forEach { (name, type) -> if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type") }
                val sampleColumns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(battery_session_samples)", null).use { c -> while (c.moveToNext()) sampleColumns += c.getString(1) }
                if ("screen_on" !in sampleColumns) db.execSQL("ALTER TABLE battery_session_samples ADD COLUMN screen_on INTEGER NOT NULL DEFAULT 1")
                db.version = 7
            }
            if (oldVersion < 8) {
                val additions = linkedMapOf(
                    "discharge_energy_wh" to "REAL NOT NULL DEFAULT 0",
                    "discharge_power_observed_ms" to "INTEGER NOT NULL DEFAULT 0",
                    "discharge_power_interval_count" to "INTEGER NOT NULL DEFAULT 0"
                )
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                additions.forEach { (name, type) -> if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type") }
                // Match the live BatteryHealth v8 migration for any active discharge records
                // carried by a backup. Restored active sessions are interrupted below, but their
                // already-recorded discharge energy should still be preserved.
                val activeIds = mutableListOf<Long>()
                db.rawQuery(
                    "SELECT id FROM sessions WHERE kind='DISCHARGE' AND session_status='ACTIVE' AND discharge_power_interval_count=0",
                    null
                ).use { c -> while (c.moveToNext()) activeIds += c.getLong(0) }
                activeIds.forEach { sessionId ->
                    var previousPower: Double? = null
                    var energyWh = 0.0
                    var observedMillis = 0L
                    var intervalCount = 0
                    db.rawQuery(
                        "SELECT interval_ms,gap_before,power_w FROM battery_session_samples WHERE session_id=? ORDER BY elapsed_realtime_ms",
                        arrayOf(sessionId.toString())
                    ).use { c ->
                        while (c.moveToNext()) {
                            val interval = c.getLong(0)
                            val gap = c.getInt(1) != 0
                            val currentPower = if (c.isNull(2)) null else c.getDouble(2)
                            if (!gap && interval in 1L..10_000L &&
                                previousPower?.let { it.isFinite() && it > 0.0 } == true &&
                                currentPower?.let { it.isFinite() && it > 0.0 } == true) {
                                val average = (previousPower!! + currentPower!!) / 2.0
                                val energy = average * interval.toDouble() / 3_600_000.0
                                if (energy.isFinite() && energy > 0.0) {
                                    energyWh += energy
                                    observedMillis += interval
                                    intervalCount++
                                }
                            }
                            previousPower = currentPower
                        }
                    }
                    if (energyWh > 0.0 && observedMillis > 0L && intervalCount > 0) {
                        db.execSQL(
                            "UPDATE sessions SET discharge_energy_wh=?,discharge_power_observed_ms=?,discharge_power_interval_count=? WHERE id=?",
                            arrayOf(energyWh, observedMillis, intervalCount, sessionId)
                        )
                    }
                }
                db.version = 8
            }
            if (oldVersion < 9) {
                val additions = linkedMapOf(
                    "remaining_estimated_capacity_mah" to "REAL",
                    "remaining_estimated_processed" to "INTEGER NOT NULL DEFAULT 0"
                )
                val columns = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                additions.forEach { (name, type) -> if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type") }
                db.version = 9
            }
            // A restored active session cannot be resumed because its live sampler state is local.
            db.execSQL("UPDATE sessions SET session_status='INTERRUPTED',verified=0,estimated_capacity_mah=NULL,reason='Session interrupted before this backup was restored' WHERE session_status='ACTIVE'")
            db.rawQuery("PRAGMA integrity_check", null).use { c ->
                require(c.moveToFirst() && c.getString(0) == "ok") { "Migrated Battery Health backup is damaged" }
            }
        }
    }

    /** Applies all additive usage-database migrations to the staged file before live replacement. */
    private fun migrateStagedUsageDatabase(file: File) {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val oldVersion = db.version
            require(oldVersion <= 20) { "This backup uses a newer usage database schema ($oldVersion)" }
            val requiredTables = db.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('screen_sessions','app_sessions')",
                null
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            require(requiredTables == 2) { "Backup usage database is missing required session tables" }

            if (oldVersion < 3) {
                db.beginTransaction()
                try {
                    if (oldVersion < 2) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS processed_usage_events (event_key TEXT PRIMARY KEY, event_time INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS idx_usage_event_time ON processed_usage_events(event_time)")
                    }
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
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_screen_end ON screen_sessions(ended_at)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_end ON app_sessions(ended_at)")
                    db.version = 3
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 4) {
                db.beginTransaction()
                try {
                    db.execSQL("CREATE TABLE IF NOT EXISTS battery_power_baselines (stat_key TEXT PRIMARY KEY NOT NULL, power_mah REAL NOT NULL)")
                    db.execSQL(
                        """CREATE TABLE IF NOT EXISTS app_battery_samples (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            package_name TEXT NOT NULL,
                            sampled_at INTEGER NOT NULL,
                            consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                            source TEXT NOT NULL,
                            confidence INTEGER NOT NULL DEFAULT 1 CHECK(confidence BETWEEN 0 AND 2)
                        )""".trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_time ON app_battery_samples(sampled_at)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_package_time ON app_battery_samples(package_name, sampled_at)")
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
                    db.version = 4
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 5) {
                db.beginTransaction()
                try {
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
                    db.version = 5
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 6) {
                db.beginTransaction()
                try {
                    db.execSQL("ALTER TABLE app_sessions ADD COLUMN usage_compacted INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE app_sessions ADD COLUMN battery_resolution TEXT NOT NULL DEFAULT 'PENDING'")
                    db.execSQL("ALTER TABLE app_sessions ADD COLUMN battery_has_attribution INTEGER NOT NULL DEFAULT 0")
                    // Old completed sessions cannot be tied safely to the new battery interval
                    // ledger. Their usage is preserved, while battery history is marked unknown.
                    db.execSQL("UPDATE app_sessions SET battery_resolution='UNAVAILABLE' WHERE ended_at IS NOT NULL")
                    db.execSQL(
                        """CREATE TABLE IF NOT EXISTS battery_attribution_intervals (
                            interval_start INTEGER PRIMARY KEY NOT NULL,
                            interval_end INTEGER NOT NULL,
                            resolution TEXT NOT NULL
                        )""".trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_processing_state ON app_sessions(usage_compacted, battery_resolution, ended_at)")
                    db.version = 6
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 7) {
                db.beginTransaction()
                try {
                    // Keep staged-backup upgrades in sync with UsageAnalyticsDb.onUpgrade().
                    // These transient state tables are additive; existing history is untouched.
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
                    db.version = 7
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 8) {
                db.beginTransaction()
                try {
                    // Whole-device discharge history is additive and independent of existing
                    // per-app mAh. Older backups start collecting it after restore; no history
                    // is fabricated for periods before whole-device sampling existed.
                    db.execSQL(
                        """CREATE TABLE IF NOT EXISTS hourly_device_battery_usage (
                            hour_start INTEGER PRIMARY KEY NOT NULL,
                            consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                            sample_count INTEGER NOT NULL DEFAULT 0 CHECK(sample_count >= 0),
                            confidence_sum INTEGER NOT NULL DEFAULT 0 CHECK(confidence_sum >= 0),
                            first_sampled_at INTEGER NOT NULL,
                            last_sampled_at INTEGER NOT NULL
                        )""".trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_hourly_device_battery_time ON hourly_device_battery_usage(hour_start)")
                    db.version = 8
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 9) {
                db.beginTransaction()
                try {
                    // Battery-attribution duration is additive. Existing total app usage and
                    // historical mAh are preserved; older periods remain zero/unavailable
                    // because their exact eligible interval overlap cannot be reconstructed.
                    val columns = mutableSetOf<String>()
                    db.rawQuery("PRAGMA table_info(hourly_app_usage)", null).use { c ->
                        while (c.moveToNext()) columns += c.getString(1)
                    }
                    if ("battery_attribution_ms" !in columns) {
                        db.execSQL("ALTER TABLE hourly_app_usage ADD COLUMN battery_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(battery_attribution_ms >= 0)")
                    }
                    db.version = 9
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 10) {
                db.beginTransaction()
                try {
                    // V74 pairs newly sampled app allocations with the device discharge from
                    // the same transaction. These compact tables are additive; old hourly
                    // estimates remain intact and are still classified conservatively.
                    db.execSQL(
                        """CREATE TABLE IF NOT EXISTS hourly_matched_device_battery_usage (
                            hour_start INTEGER PRIMARY KEY NOT NULL,
                            consumed_mah REAL NOT NULL DEFAULT 0 CHECK(consumed_mah >= 0),
                            sample_count INTEGER NOT NULL DEFAULT 0 CHECK(sample_count >= 0),
                            confidence_sum INTEGER NOT NULL DEFAULT 0 CHECK(confidence_sum >= 0),
                            first_sampled_at INTEGER NOT NULL,
                            last_sampled_at INTEGER NOT NULL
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
                            PRIMARY KEY(hour_start, package_name)
                        )""".trimIndent()
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_matched_app_battery_package_time ON hourly_matched_app_battery_usage(package_name, hour_start)")
                    db.version = 10
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 11) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS battery_app_sessions (
                    app_session_id INTEGER PRIMARY KEY NOT NULL,
                    package_name TEXT NOT NULL,
                    started_at INTEGER NOT NULL,
                    ended_at INTEGER,
                    attributed_mah REAL NOT NULL DEFAULT 0,
                    attribution_ms INTEGER NOT NULL DEFAULT 0,
                    sample_count INTEGER NOT NULL DEFAULT 0,
                    source TEXT NOT NULL,
                    confidence INTEGER NOT NULL DEFAULT 1
                )""".trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_app_session_package_time ON battery_app_sessions(package_name, started_at)")
                db.version = 11
            }
            if (oldVersion < 12) {
                // Energy accounting is additive to the existing mAh/session/hourly schema.
                // NULL Joule totals deliberately preserve the distinction between old mAh-only
                // records and new records with measured energy; no historical energy is invented.
                fun ensureColumn(table: String, column: String, definition: String) {
                    val columns = mutableSetOf<String>()
                    db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                    if (column !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
                }
                listOf(
                    "battery_app_sessions" to listOf("attributed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
                    "hourly_app_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
                    "hourly_device_battery_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
                    "hourly_matched_device_battery_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
                    "hourly_matched_app_battery_usage" to listOf("consumed_joules" to "REAL", "energy_sample_count" to "INTEGER NOT NULL DEFAULT 0"),
                    "battery_sampling_state" to listOf("voltage_mv" to "INTEGER")
                ).forEach { (table, fields) -> fields.forEach { (column, definition) -> ensureColumn(table, column, definition) } }
                db.version = 12
            }
            if (oldVersion < 13) {
                // V101's independent screen-on/off remaining-charge ledger.
                db.beginTransaction()
                try {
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
                    db.version = 13
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            if (oldVersion < 14) {
                // Legacy tail bookkeeping columns remain in older backups for schema compatibility.
                // The current foreground-attribution algorithm uses bounded session gaps instead.
                fun ensureColumn(table: String, column: String, definition: String) {
                    val columns = mutableSetOf<String>()
                    db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                    if (column !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
                }
                listOf(
                    "battery_app_sessions" to listOf(
                        "last_sampled_at" to "INTEGER NOT NULL DEFAULT 0",
                        "last_overlap_ms" to "INTEGER NOT NULL DEFAULT 0",
                        "tail_sample_consumed" to "INTEGER NOT NULL DEFAULT 0",
                        "tail_sampled_at" to "INTEGER",
                        "tail_sample_count" to "INTEGER NOT NULL DEFAULT 0"
                    )
                ).forEach { (table, fields) -> fields.forEach { (column, definition) -> ensureColumn(table, column, definition) } }
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_app_session_tail ON battery_app_sessions(last_sampled_at, tail_sample_consumed)")
                db.version = 14
            }
            if (oldVersion < 15) {
                db.beginTransaction()
                try {
                    fun ensureColumn(table: String, column: String, definition: String) {
                        val columns = mutableSetOf<String>()
                        db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                        if (column !in columns) db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
                    }
                    // V103 keeps session/sample raw rows for 24 hours while a marker prevents
                    // periodic compaction from adding the same source data to hourly totals twice.
                    ensureColumn("screen_sessions", "usage_compacted", "INTEGER NOT NULL DEFAULT 0")
                    ensureColumn("app_battery_samples", "compacted_at", "INTEGER")
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_screen_processing_state ON screen_sessions(usage_compacted, ended_at)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_battery_compacted ON app_battery_samples(compacted_at, sampled_at)")
                    db.version = 15
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 16) {
                // Durable rolling app-power data survives the 24-hour deletion of raw app sessions.
                db.beginTransaction()
                try {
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
                    db.version = 16
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 17) {
                db.beginTransaction()
                try {
                    listOf("hourly_app_usage", "hourly_matched_app_battery_usage").forEach { table ->
                        val columns = mutableSetOf<String>()
                        db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
                        if ("energy_attribution_ms" !in columns) {
                            db.execSQL("ALTER TABLE $table ADD COLUMN energy_attribution_ms INTEGER NOT NULL DEFAULT 0 CHECK(energy_attribution_ms >= 0)")
                        }
                        // Preserve the legacy denominator used by earlier average-W summaries.
                        // New data stores exact valid-energy coverage separately.
                        db.execSQL("UPDATE $table SET energy_attribution_ms=battery_attribution_ms " +
                            "WHERE energy_attribution_ms=0 AND energy_sample_count>0 AND consumed_joules>0 " +
                            "AND battery_attribution_ms>0")
                    }
                    // Seed the durable ten-minute app-use streak from retained source sessions.
                    // This mirrors UsageAnalyticsDb's v16->v17 migration because this staged DB
                    // is marked v17 before the live helper opens it after restore.
                    data class RetainedSession(
                        val id: Long, val packageName: String, val startedAt: Long, val endedAt: Long?,
                        val joules: Double, val attributionMillis: Long, val energySamples: Int,
                        val lastSampledAt: Long
                    )
                    val retainedByPackage = linkedMapOf<String, MutableList<RetainedSession>>()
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
                            if (pkg.isNullOrBlank()) continue
                            retainedByPackage.getOrPut(pkg) { mutableListOf() } += RetainedSession(
                                c.getLong(0), pkg, c.getLong(2), if (c.isNull(3)) null else c.getLong(3),
                                c.getDouble(4).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                                c.getLong(5).coerceAtLeast(0L), c.getInt(6).coerceAtLeast(0),
                                c.getLong(7).coerceAtLeast(0L)
                            )
                        }
                    }
                    retainedByPackage.forEach { (pkg, sessions) ->
                        if (sessions.isEmpty()) return@forEach
                        var streakStartedAt = sessions.first().startedAt
                        var streakJoules = 0.0
                        var streakEnergyMillis = 0L
                        var streakEnergySamples = 0
                        var previous: RetainedSession? = null
                        sessions.forEach { session ->
                            val gap = previous?.endedAt?.let { session.startedAt - it }
                            val joins = previous != null && gap != null && gap >= 0L && gap < 600_000L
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
                    db.version = 17
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 18) {
                db.beginTransaction()
                try {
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
                    // No interval history is fabricated: v17 backups contain hourly totals only.
                    db.version = 18
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            if (oldVersion < 20) {
                db.beginTransaction()
                try {
                    val appColumns = mutableSetOf<String>()
                    db.rawQuery("PRAGMA table_info(app_sessions)", null).use { c ->
                        while (c.moveToNext()) appColumns += c.getString(1)
                    }
                    if ("gap_end_at" !in appColumns) {
                        db.execSQL("ALTER TABLE app_sessions ADD COLUMN gap_end_at INTEGER")
                        db.execSQL("""UPDATE app_sessions SET gap_end_at=(
                            SELECT MIN(next.started_at) FROM app_sessions next
                            WHERE next.started_at>app_sessions.ended_at
                               OR (next.started_at=app_sessions.ended_at AND next.id>app_sessions.id)
                        ) WHERE ended_at IS NOT NULL""")
                    }
                    if ("gap_screen_compacted_until" !in appColumns) {
                        db.execSQL("ALTER TABLE app_sessions ADD COLUMN gap_screen_compacted_until INTEGER NOT NULL DEFAULT 0")
                        db.execSQL("UPDATE app_sessions SET gap_screen_compacted_until=ended_at WHERE ended_at IS NOT NULL")
                    }
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_session_gap_end ON app_sessions(gap_end_at, gap_screen_compacted_until)")
                    db.version = 20
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            db.rawQuery("PRAGMA integrity_check", null).use { c ->
                require(c.moveToFirst() && c.getString(0) == "ok") { "Migrated backup usage database failed integrity check" }
            }
        }
    }

    private fun addFile(zip: ZipOutputStream, file: File, entryName: String) {
        zip.putNextEntry(ZipEntry(entryName))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
}
