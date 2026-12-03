package com.usbtracker.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.BatteryManager
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Permanent charge/discharge session history and capacity-verification calculations. */
object BatteryHealth {
    const val DEFAULT_THRESHOLD = 40
    const val MIN_THRESHOLD = 40
    const val MAX_THRESHOLD = 80
    const val ROLLING_WINDOW_DAYS = 60
    private const val ROLLING_WINDOW_MS = ROLLING_WINDOW_DAYS * 24L * 60L * 60L * 1000L
    private const val PREFS = "battery_health_settings"
    private const val KEY_PENDING = "pending_session"
    private const val DB_VERSION = 9
    private const val MAX_INTEGRATION_GAP_MS = 10_000L
    private const val MAX_COUNTER_INTERVAL_MS = 48L * 60L * 60L * 1000L

    private class Db(c: Context) : SQLiteOpenHelper(c, "battery_health.db", null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE sessions(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                ended_at INTEGER NOT NULL,
                start_level INTEGER NOT NULL,
                end_level INTEGER NOT NULL,
                start_counter_uah INTEGER,
                end_counter_uah INTEGER,
                delta_percent INTEGER NOT NULL,
                estimated_capacity_mah REAL,
                estimation_method TEXT,
                verified INTEGER NOT NULL DEFAULT 0,
                reason TEXT NOT NULL,
                start_temp_tenths INTEGER,
                end_temp_tenths INTEGER,
                start_voltage_mv INTEGER,
                end_voltage_mv INTEGER,
                total_mah REAL NOT NULL DEFAULT 0,
                current_integrated_mah REAL NOT NULL DEFAULT 0,
                counter_fallback_mah REAL NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                observed_ms INTEGER NOT NULL DEFAULT 0,
                current_observed_ms INTEGER NOT NULL DEFAULT 0,
                power_observed_ms INTEGER NOT NULL DEFAULT 0,
                rate_mah_per_hour REAL,
                avg_current_ma REAL,
                avg_power_w REAL,
                max_1s_avg_power_w REAL,
                energy_wh REAL NOT NULL DEFAULT 0,
                discharge_energy_wh REAL NOT NULL DEFAULT 0,
                discharge_power_observed_ms INTEGER NOT NULL DEFAULT 0,
                discharge_power_interval_count INTEGER NOT NULL DEFAULT 0,
                counter_delta_mah REAL,
                avg_voltage_mv REAL,
                avg_temp_tenths INTEGER,
                max_temp_tenths INTEGER,
                source TEXT,
                end_source TEXT,
                integration_source TEXT NOT NULL DEFAULT 'NONE',
                sample_count INTEGER NOT NULL DEFAULT 0,
                gap_count INTEGER NOT NULL DEFAULT 0,
                session_status TEXT NOT NULL DEFAULT 'COMPLETE',
                accumulated_counter_delta_uah INTEGER NOT NULL DEFAULT 0,
                counter_valid_segments INTEGER NOT NULL DEFAULT 0,
                segment_count INTEGER NOT NULL DEFAULT 0,
                cycle_count INTEGER,
                screen_on_ms INTEGER NOT NULL DEFAULT 0,
                screen_off_ms INTEGER NOT NULL DEFAULT 0,
                screen_on_power_min_w REAL,
                screen_on_power_max_w REAL,
                screen_on_power_sum_w REAL NOT NULL DEFAULT 0,
                screen_on_power_count INTEGER NOT NULL DEFAULT 0,
                screen_off_power_min_w REAL,
                screen_off_power_max_w REAL,
                screen_off_power_sum_w REAL NOT NULL DEFAULT 0,
                screen_off_power_count INTEGER NOT NULL DEFAULT 0,
                screen_on_discharge_mah REAL NOT NULL DEFAULT 0,
                screen_off_discharge_mah REAL NOT NULL DEFAULT 0,
                capacity_point_count INTEGER NOT NULL DEFAULT 0,
                capacity_soc_span INTEGER NOT NULL DEFAULT 0,
                capacity_fit_mad REAL,
                remaining_estimated_capacity_mah REAL,
                remaining_estimated_processed INTEGER NOT NULL DEFAULT 0
            )""".trimIndent())
            createSampleTable(db)
            createThresholdCaptureTable(db)
            db.execSQL("CREATE INDEX idx_health_sessions_end ON sessions(ended_at DESC)")
            db.execSQL("CREATE INDEX idx_health_sessions_kind_end ON sessions(kind, ended_at DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                addColumnIfMissing(db, "start_temp_tenths", "INTEGER")
                addColumnIfMissing(db, "end_temp_tenths", "INTEGER")
                addColumnIfMissing(db, "start_voltage_mv", "INTEGER")
                addColumnIfMissing(db, "end_voltage_mv", "INTEGER")
            }
            if (oldVersion < 3) {
                addColumnIfMissing(db, "total_mah", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "current_integrated_mah", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "counter_fallback_mah", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "duration_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "observed_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "current_observed_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "power_observed_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "rate_mah_per_hour", "REAL")
                addColumnIfMissing(db, "avg_current_ma", "REAL")
                addColumnIfMissing(db, "avg_power_w", "REAL")
                addColumnIfMissing(db, "max_1s_avg_power_w", "REAL")
                addColumnIfMissing(db, "energy_wh", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "counter_delta_mah", "REAL")
                addColumnIfMissing(db, "avg_voltage_mv", "REAL")
                addColumnIfMissing(db, "avg_temp_tenths", "INTEGER")
                addColumnIfMissing(db, "max_temp_tenths", "INTEGER")
                addColumnIfMissing(db, "source", "TEXT")
                addColumnIfMissing(db, "end_source", "TEXT")
                addColumnIfMissing(db, "integration_source", "TEXT NOT NULL DEFAULT 'NONE'")
                addColumnIfMissing(db, "sample_count", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "gap_count", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "session_status", "TEXT NOT NULL DEFAULT 'COMPLETE'")
                createSampleTable(db)
                // Preserve V75's already-recorded sessions in the new mAh/rate columns.
                // The counter delta is direction-checked and remains a fallback, not added
                // on top of any current integration.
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
                    duration_ms=MAX(0,ended_at-started_at),
                    observed_ms=MAX(0,ended_at-started_at),
                    rate_mah_per_hour=CASE WHEN ended_at>started_at AND (
                        (kind='CHARGE' AND end_counter_uah>start_counter_uah) OR
                        (kind='DISCHARGE' AND start_counter_uah>end_counter_uah)
                    ) THEN (CASE WHEN kind='CHARGE' THEN end_counter_uah-start_counter_uah ELSE start_counter_uah-end_counter_uah END)/1000.0*3600000.0/(ended_at-started_at) ELSE NULL END,
                    avg_current_ma=CASE WHEN ended_at>started_at AND (
                        (kind='CHARGE' AND end_counter_uah>start_counter_uah) OR
                        (kind='DISCHARGE' AND start_counter_uah>end_counter_uah)
                    ) THEN (CASE WHEN kind='CHARGE' THEN end_counter_uah-start_counter_uah ELSE start_counter_uah-end_counter_uah END)/1000.0*3600000.0/(ended_at-started_at) ELSE NULL END,
                    integration_source=CASE
                        WHEN (kind='CHARGE' AND end_counter_uah>start_counter_uah) OR
                             (kind='DISCHARGE' AND start_counter_uah>end_counter_uah)
                        THEN 'LEGACY_CHARGE_COUNTER' ELSE 'UNAVAILABLE' END
                    WHERE session_status<>'ACTIVE'""")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_health_sessions_kind_end ON sessions(kind, ended_at DESC)")
            }
            if (oldVersion < 4) {
                addColumnIfMissing(db, "accumulated_counter_delta_uah", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "counter_valid_segments", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "segment_count", "INTEGER NOT NULL DEFAULT 0")
                // Existing V81 completed records represent one segment. Preserve their verified
                // capacity evidence so they remain eligible for the rolling estimate.
                db.execSQL("""UPDATE sessions SET
                    segment_count=CASE WHEN delta_percent>0 OR counter_delta_mah>0 THEN 1 ELSE 0 END,
                    counter_valid_segments=CASE WHEN counter_delta_mah>0 THEN 1 ELSE 0 END,
                    accumulated_counter_delta_uah=CASE WHEN counter_delta_mah>0 THEN CAST(counter_delta_mah*1000 AS INTEGER) ELSE 0 END
                    WHERE session_status<>'ACTIVE'""")
            }
            if (oldVersion < 5) {
                addColumnIfMissing(db, "estimation_method", "TEXT")
                createThresholdCaptureTable(db)
                // Existing records keep their historical V83 estimate for display, but are
                // intentionally excluded from the new first-threshold rolling estimate.
                // Their original samples cannot guarantee that the first threshold reading
                // was captured, so backfilling would create false precision.
            }
            if (oldVersion < 6) {
                addColumnIfMissing(db, "cycle_count", "INTEGER")
                addColumnIfMissing(db, "screen_on_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "screen_off_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "screen_on_power_min_w", "REAL")
                addColumnIfMissing(db, "screen_on_power_max_w", "REAL")
                addColumnIfMissing(db, "screen_on_power_sum_w", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "screen_on_power_count", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "screen_off_power_min_w", "REAL")
                addColumnIfMissing(db, "screen_off_power_max_w", "REAL")
                addColumnIfMissing(db, "screen_off_power_sum_w", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "screen_off_power_count", "INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 7) {
                addColumnIfMissing(db, "screen_on_discharge_mah", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "screen_off_discharge_mah", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "capacity_point_count", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "capacity_soc_span", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "capacity_fit_mad", "REAL")
                addSampleColumnIfMissing(db, "screen_on", "INTEGER NOT NULL DEFAULT 1")
            }
            if (oldVersion < 8) {
                // Keep discharging-session energy separate from the established charge-session
                // energy ledger. This powers Mode 4 without changing existing health estimates.
                addColumnIfMissing(db, "discharge_energy_wh", "REAL NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "discharge_power_observed_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "discharge_power_interval_count", "INTEGER NOT NULL DEFAULT 0")
                backfillActiveDischargePower(db)
            }
            if (oldVersion < 9) {
                // A separate multi-point estimate can now be collected from both charge and
                // discharge sessions without replacing the established Charging Health result.
                addColumnIfMissing(db, "remaining_estimated_capacity_mah", "REAL")
                addColumnIfMissing(db, "remaining_estimated_processed", "INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Backfills the still-open discharge session on upgrade from its already-saved samples. */
        private fun backfillActiveDischargePower(db: SQLiteDatabase) {
            val activeIds = mutableListOf<Long>()
            db.rawQuery(
                "SELECT id FROM sessions WHERE kind='DISCHARGE' AND session_status='ACTIVE' AND discharge_power_interval_count=0",
                null
            ).use { cursor -> while (cursor.moveToNext()) activeIds += cursor.getLong(0) }
            activeIds.forEach { sessionId ->
                var previousPower: Double? = null
                var energyWh = 0.0
                var observedMillis = 0L
                var intervalCount = 0
                db.rawQuery(
                    "SELECT interval_ms,gap_before,power_w FROM battery_session_samples WHERE session_id=? ORDER BY elapsed_realtime_ms",
                    arrayOf(sessionId.toString())
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val interval = cursor.getLong(0)
                        val gap = cursor.getInt(1) != 0
                        val currentPower = if (cursor.isNull(2)) null else cursor.getDouble(2)
                        if (!gap && interval in 1L..MAX_INTEGRATION_GAP_MS &&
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
        }

        private fun addColumnIfMissing(db: SQLiteDatabase, name: String, type: String) {
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(sessions)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
            if (name !in columns) db.execSQL("ALTER TABLE sessions ADD COLUMN $name $type")
        }

        private fun addSampleColumnIfMissing(db: SQLiteDatabase, name: String, type: String) {
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(battery_session_samples)", null).use { c -> while (c.moveToNext()) columns += c.getString(1) }
            if (name !in columns) db.execSQL("ALTER TABLE battery_session_samples ADD COLUMN $name $type")
        }

        private fun createThresholdCaptureTable(db: SQLiteDatabase) {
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
        }

        private fun createSampleTable(db: SQLiteDatabase) {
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
                source TEXT,
                screen_on INTEGER NOT NULL DEFAULT 1
            )""".trimIndent())
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_battery_session_samples_time ON battery_session_samples(session_id, elapsed_realtime_ms)")
        }
    }

    data class DirectionEstimate(
        val estimateMah: Double?,
        val verifiedCount: Int,
        val estimateSampleCount: Int,
        val primarySampleCount: Int = 0,
        val fallbackSampleCount: Int = 0
    )

    data class Summary(
        val charging: DirectionEstimate,
        val discharging: DirectionEstimate,
        val remainingEstimatedHealth: DirectionEstimate,
        val remainingEstimatedChargeSampleCount: Int,
        val remainingEstimatedDischargeSampleCount: Int,
        val combinedEstimateMah: Double?,
        val recordedCount: Int,
        val threshold: Int
    ) {
        // Compatibility accessors: the headline estimate is the combined result.
        val estimateMah: Double? get() = combinedEstimateMah
        val verifiedCount: Int get() = charging.verifiedCount + discharging.verifiedCount
        val estimateSampleCount: Int get() = charging.estimateSampleCount + discharging.estimateSampleCount
    }
    data class LiveState(
        val level: Int,
        val status: String,
        val plugged: Boolean,
        val source: String,
        val currentMa: Double?,
        val currentSource: String?,
        val chargeCounterMah: Double?,
        val temperatureC: Double?,
        val voltageV: Double?,
        val sessionKind: String?,
        val sessionStartedAt: Long?,
        val sessionStartLevel: Int?,
        val sessionChangePercent: Int?,
        val sessionElapsedMillis: Long?,
        val sessionMah: Double?,
        /** Cumulative percentage-point threshold associated with the first valid mAh capture. */
        val sessionThresholdPercent: Int?,
        /** mAh captured on the first valid sample at that cumulative whole-percent threshold. */
        val sessionThresholdMah: Double?,
        val cycleCount: Int?,
        val sessionStartRemainingMah: Double?,
        val sessionScreenOnMillis: Long,
        val sessionScreenOffMillis: Long,
        val sessionScreenOnDischargeMah: Double?,
        val sessionScreenOffDischargeMah: Double?,
        val sessionScreenOnPowerMinW: Double?,
        val sessionScreenOnPowerAvgW: Double?,
        val sessionScreenOnPowerMaxW: Double?,
        val sessionScreenOffPowerMinW: Double?,
        val sessionScreenOffPowerAvgW: Double?,
        val sessionScreenOffPowerMaxW: Double?,
        val liveCapacityMah: Double?,
        val liveCapacityPointCount: Int,
        val liveCapacitySocSpan: Int,
        val liveCapacityFitMadMah: Double?,
        val liveCapacityQualityAccepted: Boolean,
        /** Session charge/discharge rate from the session's measured mAh and elapsed duration. */
        val sessionAverageRateMahPerHour: Double?,
        /** Average battery-side power from integrated session energy / valid power-observation time. */
        val sessionAveragePowerW: Double?,
        /** Discharging-only average power, kept separate from the existing charge-session ledger. */
        val sessionDischargeAveragePowerW: Double?,
        val sessionDischargePowerObservedMillis: Long,
        val sessionDischargePowerSampleCount: Int
    )

    data class SessionRecord(
        val id: Long,
        val kind: String,
        val startedAt: Long,
        val endedAt: Long,
        val startLevel: Int,
        val endLevel: Int,
        val deltaPercent: Int,
        val totalMah: Double,
        val durationMs: Long,
        val rateMahPerHour: Double?,
        val avgCurrentMa: Double?,
        val avgPowerW: Double?,
        val maxOneSecondPowerW: Double?,
        val energyWh: Double,
        val counterDeltaMah: Double?,
        val avgVoltageMv: Double?,
        val avgTempTenths: Int?,
        val maxTempTenths: Int?,
        val source: String?,
        val integrationSource: String,
        val verified: Boolean,
        val reason: String,
        val status: String,
        val sampleCount: Int,
        val gapCount: Int,
        val screenOnMillis: Long,
        val screenOffMillis: Long,
        val screenOnPowerMinW: Double?,
        val screenOnPowerAvgW: Double?,
        val screenOnPowerMaxW: Double?,
        val screenOffPowerMinW: Double?,
        val screenOffPowerAvgW: Double?,
        val screenOffPowerMaxW: Double?,
        val cycleCount: Int?,
        val estimatedCapacityMah: Double?,
        val screenOnDischargeMah: Double,
        val screenOffDischargeMah: Double,
        val capacityPointCount: Int,
        val capacitySocSpan: Int,
        val capacityFitMadMah: Double?,
        val startRemainingMah: Double?,
        val endRemainingMah: Double?
    )

    data class SamplePoint(
        val sampledAt: Long,
        val currentMa: Double?,
        val voltageV: Double?,
        val temperatureC: Double?,
        val powerW: Double?,
        val oneSecondAveragePowerW: Double?,
        val level: Int,
        val gapBefore: Boolean
    )

    data class MultiPointCapacityEstimate(
        val capacityMah: Double?,
        val pointCount: Int,
        val socSpanPercent: Int,
        val medianAbsoluteResidualMah: Double?,
        val qualityAccepted: Boolean
    )

    private data class Pending(
        val kind: String,
        val startedAt: Long,
        val startLevel: Int,
        val startCounterUah: Long?,
        val startTemperatureTenths: Int?,
        val startVoltageMv: Int?,
        val sessionId: Long?
    )

    /** Serializes database backup/restore with session transitions and history queries. */
    fun <T> withExclusiveAccess(block: () -> T): T = synchronized(this) { block() }

    fun threshold(c: Context): Int = c.getSharedPreferences(PREFS, 0)
        .getInt("verification_threshold", DEFAULT_THRESHOLD).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)

    fun setThreshold(c: Context, value: Int) {
        c.getSharedPreferences(PREFS, 0).edit()
            .putInt("verification_threshold", value.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)).apply()
    }
    fun designCapacity(c: Context): Int = c.getSharedPreferences(PREFS, 0).getInt("design_capacity_mah", 0)
    fun setDesignCapacity(c: Context, value: Int) { c.getSharedPreferences(PREFS, 0).edit().putInt("design_capacity_mah", value.coerceIn(1000, 15000)).apply() }

    /** Called by power broadcasts; it requests the same shared reading used by the collector. */
    fun onPowerStateChanged(context: Context, expectedPlugged: Boolean? = null, now: Long = System.currentTimeMillis()) {
        BatteryTelemetryEngine.sample(context.applicationContext, now, expectedPlugged)
    }

    /** Establishes the first session baseline and repairs a missed power transition. */
    fun ensureSessionStarted(context: Context, now: Long = System.currentTimeMillis()) {
        BatteryTelemetryEngine.sample(context.applicationContext, now)
    }

    /** Persist exact screen-state boundaries; these timestamps remain valid across service restarts. */
    @Synchronized
    fun onScreenStateChanged(context: Context, screenOn: Boolean, now: Long = System.currentTimeMillis()) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("health_screen_state_on")) {
            prefs.edit().putBoolean("health_screen_state_on", screenOn)
                .putLong("health_screen_state_at", now).apply()
            return
        }
        val previousOn = prefs.getBoolean("health_screen_state_on", screenOn)
        val previousAt = prefs.getLong("health_screen_state_at", now)
        if (previousOn == screenOn) return // Do not reset the interval on service recreation.

        val pending = parsePending(prefs.getString(KEY_PENDING, null))
        val sessionStart = pending?.startedAt ?: now
        val elapsed = (now - maxOf(previousAt, sessionStart)).coerceAtLeast(0L)
        val id = pending?.sessionId
        if (id != null && id > 0L && elapsed > 0L) {
            val column = if (previousOn) "screen_on_ms" else "screen_off_ms"
            val helper = Db(context)
            try {
                helper.writableDatabase.execSQL(
                    "UPDATE sessions SET $column=$column+? WHERE id=? AND session_status='ACTIVE'",
                    arrayOf(elapsed, id)
                )
            } finally { helper.close() }
        }
        prefs.edit().putBoolean("health_screen_state_on", screenOn)
            .putLong("health_screen_state_at", now).apply()
    }

    /** Called only by the shared telemetry engine. */
    @Synchronized
    internal fun acceptTelemetry(context: Context, reading: BatteryTelemetry) {
        val c = context.applicationContext
        val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var pending = parsePending(prefs.getString(KEY_PENDING, null))
        val kind = if (reading.plugged) "CHARGE" else "DISCHARGE"

        if (pending == null) {
            pending = startSession(c, prefs, kind, reading)
        } else if (pending.kind != kind) {
            val activeId = ensureSessionRow(c, pending)
            finalizeSession(c, activeId, pending, reading)
            pending = startSession(c, prefs, kind, reading)
        } else {
            val pendingSessionId = pending.sessionId
            if (pendingSessionId == null || pendingSessionId <= 0L) {
                pending = pending.copy(sessionId = ensureSessionRow(c, pending))
                writePending(prefs, pending)
            }
        }
        val sessionId = pending.sessionId ?: return
        appendSample(c, sessionId, pending, reading)
    }

    private fun startSession(c: Context, prefs: android.content.SharedPreferences, kind: String, reading: BatteryTelemetry): Pending {
        val helper = Db(c)
        val id = try {
            val db = helper.writableDatabase
            // A matching session may resume within the two-minute continuity window.
            // The new segment receives a fresh level/counter baseline while retaining the
            // original session row, accumulated samples and verified-segment totals.
            val resumable = db.rawQuery(
                "SELECT id,ended_at FROM sessions WHERE kind=? AND session_status IN ('COMPLETE','INTERRUPTED') AND ended_at<=? AND ended_at>=? ORDER BY ended_at DESC,id DESC LIMIT 1",
                arrayOf(kind, reading.sampledAt.toString(), (reading.sampledAt - 120_000L).coerceAtLeast(0L).toString())
            ).use { cur -> if (cur.moveToFirst()) cur.getLong(0) to cur.getLong(1) else null }
            if (resumable != null) {
                val resumableId = resumable.first
                // Any opposite-direction records between the two matching segments were
                // brief interruptions, not independent capacity-verification samples.
                db.execSQL(
                    "UPDATE sessions SET verified=0,estimated_capacity_mah=NULL,estimation_method=NULL,reason='Brief opposite-direction interruption inside merged session' WHERE kind<>? AND session_status<>'ACTIVE' AND ended_at>? AND ended_at<=?",
                    arrayOf(kind, resumable.second, reading.sampledAt)
                )
                val resume = ContentValues().apply {
                    put("session_status", "ACTIVE")
                    put("verified", 0)
                    putNull("estimated_capacity_mah")
                    putNull("estimation_method")
                    put("reason", "Resumed within 2-minute continuity window")
                }
                db.update("sessions", resume, "id=?", arrayOf(resumableId.toString()))
                val p = Pending(kind, reading.sampledAt, reading.level, reading.chargeCounterMicroAh,
                    reading.temperatureTenths, reading.voltageMv, resumableId)
                writePending(prefs, p)
                return p
            }
            val values = ContentValues().apply {
                put("kind", kind); put("started_at", reading.sampledAt); put("ended_at", reading.sampledAt)
                put("start_level", reading.level); put("end_level", reading.level)
                putNullable("start_counter_uah", reading.chargeCounterMicroAh); putNullable("end_counter_uah", reading.chargeCounterMicroAh)
                put("delta_percent", 0); put("reason", "Session in progress"); put("verified", 0)
                putNullable("start_temp_tenths", reading.temperatureTenths); putNullable("end_temp_tenths", reading.temperatureTenths)
                putNullable("start_voltage_mv", reading.voltageMv); putNullable("end_voltage_mv", reading.voltageMv)
                put("source", reading.source); put("end_source", reading.source); put("session_status", "ACTIVE"); putNullable("cycle_count", reading.cycleCount)
                put("accumulated_counter_delta_uah", 0L); put("counter_valid_segments", 0); put("segment_count", 0)
            }
            db.insertOrThrow("sessions", null, values)
        } finally { helper.close() }
        val p = Pending(kind, reading.sampledAt, reading.level, reading.chargeCounterMicroAh, reading.temperatureTenths, reading.voltageMv, id)
        writePending(prefs, p)
        return p
    }

    private fun ensureSessionRow(c: Context, pending: Pending): Long {
        pending.sessionId?.takeIf { it > 0L }?.let { return it }
        val helper = Db(c)
        return try {
            val values = ContentValues().apply {
                put("kind", pending.kind); put("started_at", pending.startedAt); put("ended_at", pending.startedAt)
                put("start_level", pending.startLevel); put("end_level", pending.startLevel)
                putNullable("start_counter_uah", pending.startCounterUah); putNullable("end_counter_uah", pending.startCounterUah)
                put("delta_percent", 0); put("reason", "Session in progress · resumed from saved baseline")
                putNullable("start_temp_tenths", pending.startTemperatureTenths); putNullable("end_temp_tenths", pending.startTemperatureTenths)
                putNullable("start_voltage_mv", pending.startVoltageMv); putNullable("end_voltage_mv", pending.startVoltageMv)
                put("session_status", "ACTIVE")
            }
            helper.writableDatabase.insertOrThrow("sessions", null, values)
        } finally { helper.close() }
    }

    private fun writePending(prefs: android.content.SharedPreferences, p: Pending) {
        val encoded = listOf(
            p.kind, p.startedAt.toString(), p.startLevel.toString(), (p.startCounterUah ?: -1L).toString(),
            (p.startTemperatureTenths ?: -1).toString(), (p.startVoltageMv ?: -1).toString(),
            (p.sessionId ?: -1L).toString()
        ).joinToString("|")
        check(prefs.edit().putString(KEY_PENDING, encoded).commit()) { "Could not save active battery session state" }
    }

    private fun parsePending(encoded: String?): Pending? {
        if (encoded.isNullOrBlank()) return null
        val p = encoded.split('|')
        if (p.size < 4) return null
        val kind = p[0].takeIf { it == "CHARGE" || it == "DISCHARGE" } ?: return null
        val started = p[1].toLongOrNull() ?: return null
        val level = p[2].toIntOrNull()?.coerceIn(0, 100) ?: return null
        return Pending(
            kind, started, level, p[3].toLongOrNull()?.takeIf { it >= 0L },
            p.getOrNull(4)?.toIntOrNull()?.takeIf { it >= 0 },
            p.getOrNull(5)?.toIntOrNull()?.takeIf { it > 0 },
            p.getOrNull(6)?.toLongOrNull()?.takeIf { it > 0L }
        )
    }

    private fun appendSample(c: Context, sessionId: Long, pending: Pending, r: BatteryTelemetry) {
        val kind = pending.kind
        val helper = Db(c)
        try {
            val db = helper.writableDatabase
            var prevElapsed = 0L
            var prevCurrent: Double? = null
            var prevVoltageMv: Int? = null
            var prevCounter: Long? = null
            var prevPower: Double? = null
            var prevScreenOn: Boolean? = null
            db.rawQuery(
                "SELECT elapsed_realtime_ms,current_ma,voltage_mv,charge_counter_uah,power_w,screen_on FROM battery_session_samples WHERE session_id=? ORDER BY elapsed_realtime_ms DESC LIMIT 1",
                arrayOf(sessionId.toString())
            ).use { cur ->
                if (cur.moveToFirst()) {
                    prevElapsed = cur.getLong(0)
                    prevCurrent = if (cur.isNull(1)) null else cur.getDouble(1)
                    prevVoltageMv = if (cur.isNull(2)) null else cur.getInt(2)
                    prevCounter = if (cur.isNull(3)) null else cur.getLong(3)
                    prevPower = if (cur.isNull(4)) null else cur.getDouble(4)
                    prevScreenOn = cur.getInt(5) == 1
                }
            }
            if (prevElapsed == r.elapsedRealtimeMs) return
            val interval = if (prevElapsed > 0L) r.elapsedRealtimeMs - prevElapsed else 0L
            val gap = interval > MAX_INTEGRATION_GAP_MS || interval <= 0L
            // Current polarity is not consistent across all device fuel gauges. The session
            // kind is established from the external-power connection state, so accept either
            // non-zero sensor sign and integrate its magnitude.
            fun validCurrent(value: Double?): Double? = value?.takeIf {
                it.isFinite() && abs(it) > 0.0
            }
            val prevValid = validCurrent(prevCurrent)
            val currentValid = validCurrent(r.currentMa)
            var currentMah = 0.0
            var fallbackMah = 0.0
            var intervalEnergyWh = 0.0
            var intervalPower: Double? = null
            var integrateCurrent = false
            var currentObservedInterval = 0L
            var powerObservedInterval = 0L
            if (!gap && interval > 0L) {
                if (kind == "CHARGE" && prevValid != null && currentValid != null) {
                    val meanMa = (abs(prevValid) + abs(currentValid)) / 2.0
                    currentMah = meanMa * interval.toDouble() / 3_600_000.0
                    val p0 = prevVoltageMv?.let { abs(prevValid) * it / 1_000_000.0 }
                    val p1 = r.voltageMv?.let { abs(currentValid) * it / 1_000_000.0 }
                    if (p0 != null && p1 != null) {
                        intervalPower = (p0 + p1) / 2.0
                        intervalEnergyWh = intervalPower!! * interval.toDouble() / 3_600_000.0
                    }
                    integrateCurrent = currentMah > 0.0
                    if (integrateCurrent) currentObservedInterval = interval
                    if (intervalPower != null) powerObservedInterval = interval
                }
            }
            // Discharge mAh is always measured from the Android remaining-charge counter,
            // including long screen-off intervals between boundary samples. A 48-hour bound
            // rejects stale/reboot-spanning baselines while allowing overnight measurements.
            // Current integration and charging fallback behavior remain unchanged.
            val previousCounter = prevCounter
            val currentCounter = r.chargeCounterMicroAh
            if (kind == "DISCHARGE" && interval > 0L && interval <= MAX_COUNTER_INTERVAL_MS &&
                previousCounter != null && currentCounter != null) {
                val deltaMah = (previousCounter - currentCounter).toDouble() / 1000.0
                if (deltaMah > 0.0 && deltaMah <= 15000.0) fallbackMah = deltaMah
            } else if (kind == "CHARGE" && !gap && !integrateCurrent && interval > 0L &&
                previousCounter != null && currentCounter != null) {
                val deltaMah = (currentCounter - previousCounter).toDouble() / 1000.0
                if (deltaMah > 0.0 && deltaMah <= 250.0) fallbackMah = deltaMah
            }
            val currentPower = validCurrent(r.currentMa)?.let { valid ->
                r.voltageV?.let { (abs(valid) * it / 1000.0).takeIf { w -> w.isFinite() && w > 0.0 } }
            }
            val previousPower = prevPower
            val oneSecondAverage = if (!gap && interval in 500L..1500L && previousPower != null && currentPower != null) {
                (previousPower + currentPower) / 2.0
            } else null
            // Mode 4 needs whole-device discharge power for this exact physical session.
            // Integrate only consecutive current×voltage samples with no gap; do not write
            // these values into the existing energy_wh field, which retains its old semantics.
            val dischargeIntervalAveragePowerW = if (kind == "DISCHARGE" && !gap &&
                interval in 1L..MAX_INTEGRATION_GAP_MS &&
                previousPower?.let { it.isFinite() && it > 0.0 } == true &&
                currentPower?.let { it.isFinite() && it > 0.0 } == true) {
                ((previousPower!! + currentPower!!) / 2.0).takeIf { it.isFinite() && it > 0.0 }
            } else null
            val dischargeIntervalEnergyWh = dischargeIntervalAveragePowerW?.let {
                (it * interval.toDouble() / 3_600_000.0).takeIf { energy -> energy.isFinite() && energy > 0.0 }
            } ?: 0.0
            val screenOn = try { (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive } catch (_: Exception) { true }
            val values = ContentValues().apply {
                put("session_id", sessionId); put("sampled_at", r.sampledAt); put("elapsed_realtime_ms", r.elapsedRealtimeMs)
                put("interval_ms", interval.coerceAtLeast(0L)); put("gap_before", if (gap && prevElapsed > 0L) 1 else 0)
                put("level", r.level); putNullable("current_ma", r.currentMa); putNullable("voltage_mv", r.voltageMv)
                putNullable("temp_tenths", r.temperatureTenths); putNullable("charge_counter_uah", r.chargeCounterMicroAh)
                putNullable("power_w", currentPower); putNullable("power_1s_avg_w", oneSecondAverage); put("source", r.source)
                put("screen_on", if (screenOn) 1 else 0)
            }
            db.insertOrThrow("battery_session_samples", null, values)
            db.execSQL(
                "UPDATE sessions SET total_mah=total_mah+?, current_integrated_mah=current_integrated_mah+?, counter_fallback_mah=counter_fallback_mah+?, energy_wh=energy_wh+?, observed_ms=observed_ms+?, current_observed_ms=current_observed_ms+?, power_observed_ms=power_observed_ms+?, max_1s_avg_power_w=CASE WHEN ? IS NULL THEN max_1s_avg_power_w WHEN max_1s_avg_power_w IS NULL OR ?>max_1s_avg_power_w THEN ? ELSE max_1s_avg_power_w END, sample_count=sample_count+1, gap_count=gap_count+?, integration_source=CASE WHEN ?>0 AND ?>0 THEN 'MIXED' WHEN ?>0 THEN 'CURRENT_INTEGRATION' WHEN ?>0 THEN 'CHARGE_COUNTER_FALLBACK' ELSE integration_source END WHERE id=?",
                arrayOf(
                    currentMah + fallbackMah, currentMah, fallbackMah, intervalEnergyWh,
                    if (!gap && (currentMah > 0.0 || fallbackMah > 0.0)) interval else 0L, currentObservedInterval, powerObservedInterval,
                    oneSecondAverage, oneSecondAverage, oneSecondAverage,
                    if (gap && prevElapsed > 0L) 1 else 0,
                    currentMah, fallbackMah, currentMah, fallbackMah, sessionId
                )
            )
            if (kind == "DISCHARGE" && dischargeIntervalEnergyWh > 0.0) {
                db.execSQL(
                    "UPDATE sessions SET discharge_energy_wh=discharge_energy_wh+?, discharge_power_observed_ms=discharge_power_observed_ms+?, discharge_power_interval_count=discharge_power_interval_count+1 WHERE id=?",
                    arrayOf(dischargeIntervalEnergyWh, interval, sessionId)
                )
            }
            if (kind == "DISCHARGE" && fallbackMah > 0.0 && fallbackMah.isFinite()) {
                // A sample captured at screen-off closes the preceding on-screen interval;
                // the first sample after wake closes the preceding off-screen interval.
                val intervalScreenOn = when {
                    prevScreenOn == true && !screenOn -> true
                    prevScreenOn == false && screenOn -> false
                    else -> screenOn
                }
                val column = if (intervalScreenOn) "screen_on_discharge_mah" else "screen_off_discharge_mah"
                db.execSQL("UPDATE sessions SET $column=$column+? WHERE id=?", arrayOf(fallbackMah, sessionId))
            }
            db.execSQL("UPDATE sessions SET end_level=?,end_counter_uah=?,end_temp_tenths=?,end_voltage_mv=?,end_source=?,ended_at=?,cycle_count=COALESCE(?,cycle_count) WHERE id=?",
                arrayOf(r.level, r.chargeCounterMicroAh, r.temperatureTenths, r.voltageMv, r.source, r.sampledAt, r.cycleCount, sessionId))

            // Charging power extrema are separated by the screen state at the sample boundary.
            if (!gap && interval > 0L) {
                // Power derived from two samples represents the interval between them;
                // assign it to the screen state before the transition when a boundary
                // sample closes that interval. If no interval average exists at a
                // transition, omit the point rather than misclassifying the instant sample.
                val crossedScreenBoundary = prevScreenOn != null && prevScreenOn != screenOn
                val power = if (kind == "CHARGE") intervalPower ?: currentPower.takeIf { !crossedScreenBoundary } else null
                val intervalScreenOn = when {
                    prevScreenOn == true && !screenOn -> true
                    prevScreenOn == false && screenOn -> false
                    else -> screenOn
                }
                val on = intervalScreenOn
                if (power != null && power.isFinite() && power > 0.0) {
                    val minColumn = if (on) "screen_on_power_min_w" else "screen_off_power_min_w"
                    val maxColumn = if (on) "screen_on_power_max_w" else "screen_off_power_max_w"
                    val sumColumn = if (on) "screen_on_power_sum_w" else "screen_off_power_sum_w"
                    val countColumn = if (on) "screen_on_power_count" else "screen_off_power_count"
                    db.execSQL("UPDATE sessions SET $minColumn=CASE WHEN $minColumn IS NULL OR ?<$minColumn THEN ? ELSE $minColumn END, $maxColumn=CASE WHEN $maxColumn IS NULL OR ?>$maxColumn THEN ? ELSE $maxColumn END, $sumColumn=$sumColumn+?, $countColumn=$countColumn+1 WHERE id=?", arrayOf(power,power,power,power,power,sessionId))
                }
            }

            // Capture only the first sample observed at each new cumulative percentage-point
            // threshold. If that first threshold sample has no valid mAh interval, store a NULL
            // marker so later 25%-same-level readings (e.g. 708/720 mAh) cannot replace it.
            val sessionTotals = db.rawQuery("SELECT delta_percent,total_mah FROM sessions WHERE id=?", arrayOf(sessionId.toString())).use {
                if (it.moveToFirst()) it.getInt(0) to it.getDouble(1) else 0 to 0.0
            }
            val segmentProgress = if (kind == "CHARGE")
                (r.level - pending.startLevel).coerceAtLeast(0)
            else (pending.startLevel - r.level).coerceAtLeast(0)
            val cumulativeProgress = sessionTotals.first + segmentProgress
            if (kind == "CHARGE") {
                recordFirstThresholdCapture(
                    db = db,
                    sessionId = sessionId,
                    progressPercent = cumulativeProgress,
                    absoluteLevel = r.level,
                    totalMah = sessionTotals.second,
                    sampledAt = r.sampledAt,
                    hasValidMahForThisSample = (currentMah + fallbackMah) > 0.00001
                )
            }
        } finally { helper.close() }
    }

    private fun recordFirstThresholdCapture(
        db: SQLiteDatabase,
        sessionId: Long,
        progressPercent: Int,
        absoluteLevel: Int,
        totalMah: Double,
        sampledAt: Long,
        hasValidMahForThisSample: Boolean
    ) {
        val lastSeenProgress = db.rawQuery(
            "SELECT MAX(progress_percent) FROM battery_session_thresholds WHERE session_id=?",
            arrayOf(sessionId.toString())
        ).use { cur -> if (cur.moveToFirst() && !cur.isNull(0)) cur.getInt(0) else null }
        if (lastSeenProgress != null && progressPercent <= lastSeenProgress) return

        // On an upgrade/resume, the first observation may already be part-way through a
        // session. Mark that current progress as the baseline rather than pretending it is
        // the first measurement at that threshold. Fresh sessions begin at progress zero.
        val isFirstObservationForSession = lastSeenProgress == null
        val capturedMah = if (!isFirstObservationForSession && hasValidMahForThisSample && totalMah.isFinite() && totalMah > 0.0)
            totalMah else null
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("progress_percent", progressPercent)
            put("absolute_level", absoluteLevel)
            putNullable("captured_total_mah", capturedMah)
            put("sampled_at", sampledAt)
            put("measurement_valid", if (capturedMah != null) 1 else 0)
        }
        db.insertOrThrow("battery_session_thresholds", null, values)
    }

    private data class ThresholdCapture(val progressPercent: Int, val totalMah: Double?)

    /** Returns the highest-progress threshold row, including its immutable NULL marker. */
    private fun latestThresholdCapture(db: SQLiteDatabase, sessionId: Long): ThresholdCapture? =
        db.rawQuery(
            "SELECT progress_percent,captured_total_mah FROM battery_session_thresholds WHERE session_id=? ORDER BY progress_percent DESC LIMIT 1",
            arrayOf(sessionId.toString())
        ).use { cur ->
            if (!cur.moveToFirst()) null else {
                val progress = cur.getInt(0)
                val capturedMah = if (cur.isNull(1)) null else cur.getDouble(1)
                ThresholdCapture(progress, capturedMah)
            }
        }

    private fun latestLiveThresholdCapture(c: Context, sessionId: Long, progressPercent: Int): ThresholdCapture? {
        if (progressPercent <= 0) return null
        val helper = Db(c)
        return try {
            helper.readableDatabase.rawQuery(
                "SELECT progress_percent,captured_total_mah FROM battery_session_thresholds WHERE session_id=? AND progress_percent<=? AND measurement_valid=1 AND captured_total_mah IS NOT NULL ORDER BY progress_percent DESC LIMIT 1",
                arrayOf(sessionId.toString(), progressPercent.toString())
            ).use { cur -> if (cur.moveToFirst()) ThresholdCapture(cur.getInt(0), cur.getDouble(1)) else null }
        } finally { helper.close() }
    }

    private fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return null
        return if (sorted.size % 2 == 1) sorted[sorted.size / 2]
        else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
    }

    /**
     * Estimate FCC from Android-reported remaining-charge readings grouped by whole SOC level.
     * Pairwise slopes with a median (Theil-Sen) reduce the influence of isolated fuel-gauge
     * outliers. At least five distinct levels and 20 percentage points are required.
     */
    fun estimateMultiPointCapacity(points: List<Pair<Int, Long>>): MultiPointCapacityEstimate {
        val grouped = points.asSequence()
            .filter { it.first in 1..100 && it.second > 0L }
            .groupBy({ it.first }, { it.second / 1000.0 })
            .mapNotNull { (level, readings) -> median(readings)?.let { level to it } }
            .sortedBy { it.first }
        val pointCount = grouped.size
        val span = if (pointCount >= 2) grouped.last().first - grouped.first().first else 0
        if (pointCount < 5 || span < 20) {
            return MultiPointCapacityEstimate(null, pointCount, span, null, false)
        }

        val slopes = mutableListOf<Double>()
        for (i in 0 until grouped.size - 1) {
            for (j in i + 1 until grouped.size) {
                val deltaSoc = (grouped[j].first - grouped[i].first) / 100.0
                val slope = (grouped[j].second - grouped[i].second) / deltaSoc
                if (slope.isFinite() && slope in 500.0..15000.0) slopes += slope
            }
        }
        val capacity = median(slopes)
            ?: return MultiPointCapacityEstimate(null, pointCount, span, null, false)
        val intercept = median(grouped.map { (level, remaining) -> remaining - capacity * (level / 100.0) })
            ?: return MultiPointCapacityEstimate(null, pointCount, span, null, false)
        val residualMad = median(grouped.map { (level, remaining) ->
            kotlin.math.abs(remaining - (intercept + capacity * (level / 100.0)))
        })
        val quality = residualMad != null && residualMad <= maxOf(75.0, capacity * 0.05)
        return MultiPointCapacityEstimate(capacity.takeIf { it.isFinite() && it in 500.0..15000.0 },
            pointCount, span, residualMad, quality)
    }

    private fun estimateSessionMultiPointCapacity(
        db: SQLiteDatabase,
        sessionId: Long,
        finalLevel: Int? = null,
        finalChargeCounterMicroAh: Long? = null
    ): MultiPointCapacityEstimate {
        val points = mutableListOf<Pair<Int, Long>>()
        db.rawQuery(
            "SELECT level,charge_counter_uah FROM battery_session_samples WHERE session_id=? AND charge_counter_uah IS NOT NULL AND level BETWEEN 1 AND 100 ORDER BY elapsed_realtime_ms",
            arrayOf(sessionId.toString())
        ).use { cur -> while (cur.moveToNext()) points += cur.getInt(0) to cur.getLong(1) }
        // The reading that ends a session is also the first reading for the next direction,
        // so it is not appended to the old session's sample table. Include it for both charge
        // and discharge sessions so the final SOC/counter point participates in regression.
        finalChargeCounterMicroAh?.takeIf { it > 0L }?.let {
            if (finalLevel != null && finalLevel in 1..100) points += finalLevel to it
        }
        return estimateMultiPointCapacity(points)
    }

    private fun finalizeSession(c: Context, id: Long, start: Pending, end: BatteryTelemetry) {
        val segmentPercent = if (start.kind == "CHARGE")
            (end.level - start.startLevel).coerceAtLeast(0)
        else (start.startLevel - end.level).coerceAtLeast(0)
        val segmentCounterDeltaUah = if (start.startCounterUah != null && end.chargeCounterMicroAh != null) {
            if (start.kind == "CHARGE") end.chargeCounterMicroAh - start.startCounterUah
            else start.startCounterUah - end.chargeCounterMicroAh
        } else null
        val contributesToEstimate = segmentPercent > 0
        val segmentCounterValid = contributesToEstimate && segmentCounterDeltaUah != null && segmentCounterDeltaUah > 0L
        val segmentDuration = (end.sampledAt - start.startedAt).coerceAtLeast(0L)
        val helper = Db(c)
        try {
            val db = helper.writableDatabase
            val screenPrefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val activeScreenOn = screenPrefs.getBoolean("health_screen_state_on", true)
            val screenStateAt = screenPrefs.getLong("health_screen_state_at", start.startedAt)
            val activeScreenDuration = (end.sampledAt - maxOf(screenStateAt, start.startedAt)).coerceAtLeast(0L)
            if (activeScreenDuration > 0L) {
                val durationColumn = if (activeScreenOn) "screen_on_ms" else "screen_off_ms"
                db.execSQL("UPDATE sessions SET $durationColumn=$durationColumn+? WHERE id=?", arrayOf(activeScreenDuration, id))
            }
            // The next direction session begins at this same transition timestamp.
            screenPrefs.edit().putLong("health_screen_state_at", end.sampledAt).apply()
            var oldPercent = 0
            var oldCounterUah = 0L
            var oldCounterValidSegments = 0
            var oldSegmentCount = 0
            var oldDuration = 0L
            db.rawQuery("SELECT delta_percent,accumulated_counter_delta_uah,counter_valid_segments,segment_count,duration_ms FROM sessions WHERE id=?", arrayOf(id.toString())).use { cur ->
                if (cur.moveToFirst()) {
                    oldPercent = cur.getInt(0); oldCounterUah = cur.getLong(1)
                    oldCounterValidSegments = cur.getInt(2); oldSegmentCount = cur.getInt(3); oldDuration = cur.getLong(4)
                }
            }
            val totalPercent = oldPercent + segmentPercent
            val totalCounterUah = oldCounterUah + (segmentCounterDeltaUah?.takeIf { segmentCounterValid } ?: 0L)
            val segmentCount = oldSegmentCount + if (contributesToEstimate) 1 else 0
            val counterValidSegments = oldCounterValidSegments + if (segmentCounterValid) 1 else 0
            // Preserve V84.1's measurement-quality gate: every percentage-changing
            // segment in a merged session must have a direction-consistent counter delta.
            val allCounterSegmentsValid = segmentCount > 0 && counterValidSegments == segmentCount
            val counterDeltaMah = totalCounterUah.takeIf { it > 0L }?.div(1000.0)
            // The selected primary capture is the LAST/highest progress threshold row,
            // including an immutable NULL row when that first reading had no valid mAh.
            // V85 must not silently fall back to an earlier threshold capture.
            val thresholdCapture = latestThresholdCapture(db, id)
            val capturedProgress = thresholdCapture?.progressPercent ?: 0
            val capturedMah = thresholdCapture?.totalMah

            var avgVoltage: Double? = null
            var avgTemp: Int? = null
            var maxTemp: Int? = null
            db.rawQuery("SELECT AVG(voltage_mv),AVG(temp_tenths),MAX(temp_tenths) FROM battery_session_samples WHERE session_id=?", arrayOf(id.toString())).use { cur ->
                if (cur.moveToFirst()) {
                    if (!cur.isNull(0)) avgVoltage = cur.getDouble(0)
                    if (!cur.isNull(1)) avgTemp = cur.getDouble(1).toInt()
                    if (!cur.isNull(2)) maxTemp = cur.getInt(2)
                }
            }
            val accrued = db.rawQuery("SELECT current_integrated_mah,counter_fallback_mah,energy_wh,current_observed_ms,power_observed_ms,observed_ms FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) listOf(it.getDouble(0), it.getDouble(1), it.getDouble(2), it.getLong(3).toDouble(), it.getLong(4).toDouble(), it.getLong(5).toDouble())
                else listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
            }
            val currentMah = accrued[0]
            val intervalFallbackMah = accrued[1]
            val measuredIntervalsMah = currentMah + intervalFallbackMah
            val sessionCounters = db.rawQuery(
                "SELECT total_mah,start_counter_uah FROM sessions WHERE id=?",
                arrayOf(id.toString())
            ).use { cur ->
                if (cur.moveToFirst()) cur.getDouble(0) to (if (cur.isNull(1)) null else cur.getLong(1))
                else 0.0 to null
            }
            val persistedTotalMah = sessionCounters.first
            // For discharge, the session headline is the direct difference between the
            // session's original Android counter and its final Android counter. Interval
            // sums remain the source for on/off-screen attribution and cover partial gaps.
            val endpointDischargeMah = if (start.kind == "DISCHARGE" &&
                sessionCounters.second != null && end.chargeCounterMicroAh != null) {
                ((sessionCounters.second!! - end.chargeCounterMicroAh).toDouble() / 1000.0)
                    .takeIf { it.isFinite() && it > 0.0 && it <= 15000.0 }
            } else null
            val recordedCounterDeltaMah = if (start.kind == "DISCHARGE") endpointDischargeMah else counterDeltaMah
            // appendSample already adds measured interval mAh to total_mah. Keep any
            // endpoint-counter fallback accumulated by an earlier segment instead of
            // replacing it when a later merged segment has interval measurements.
            val chosenMah = when {
                start.kind == "DISCHARGE" && endpointDischargeMah != null -> endpointDischargeMah
                measuredIntervalsMah > 0.00001 -> maxOf(persistedTotalMah, measuredIntervalsMah)
                recordedCounterDeltaMah != null && recordedCounterDeltaMah > 0.0 -> maxOf(persistedTotalMah, recordedCounterDeltaMah)
                else -> persistedTotalMah
            }
            val integrationSource = when {
                currentMah > 0.00001 && intervalFallbackMah > 0.00001 -> "MIXED"
                currentMah > 0.00001 -> "CURRENT_INTEGRATION"
                intervalFallbackMah > 0.00001 -> "INTERVAL_COUNTER_FALLBACK"
                start.kind == "DISCHARGE" && endpointDischargeMah != null -> "REMAINING_CHARGE_ENDPOINTS"
                counterDeltaMah != null && counterDeltaMah > 0.0 -> "CHARGE_COUNTER_FALLBACK"
                else -> "UNAVAILABLE"
            }
            val selectedThreshold = threshold(c)
            val hasPrimaryMah = capturedMah != null && capturedMah.isFinite() && capturedMah > 0.0
            // This separate shared estimate uses the same direct Android remaining-charge
            // multi-point regression for both session directions. It is additive: it does not
            // replace Charging Health's first-threshold/session-total calculation below.
            val remainingHealthFit = estimateSessionMultiPointCapacity(
                db, id, end.level, end.chargeCounterMicroAh
            )
            val dischargeFit = remainingHealthFit.takeIf { start.kind == "DISCHARGE" }
            // Charging keeps its established first-threshold/session-total algorithm.
            // Discharging continues to use only the multi-point regression for its directional metric.
            val estimateMethod = if (start.kind == "DISCHARGE") {
                if (dischargeFit?.capacityMah != null && dischargeFit.qualityAccepted)
                    "DISCHARGE_MULTI_POINT_THEIL_SEN" else null
            } else when {
                hasPrimaryMah && capturedProgress >= selectedThreshold && allCounterSegmentsValid -> "FIRST_THRESHOLD_SAMPLE"
                hasPrimaryMah -> null
                totalPercent >= selectedThreshold && allCounterSegmentsValid && chosenMah.isFinite() && chosenMah > 0.0 &&
                    !integrationSource.equals("UNAVAILABLE", ignoreCase = true) -> "TOTAL_SESSION_FALLBACK"
                else -> null
            }
            val estimate = if (start.kind == "DISCHARGE") dischargeFit?.takeIf { it.qualityAccepted }?.capacityMah else when (estimateMethod) {
                "FIRST_THRESHOLD_SAMPLE" -> capturedMah!! * 100.0 / capturedProgress
                "TOTAL_SESSION_FALLBACK" -> chosenMah * 100.0 / totalPercent
                else -> null
            }
            val plausibleEstimate = estimate?.takeIf { it.isFinite() && it in 500.0..15000.0 }
            val verified = plausibleEstimate != null && (start.kind != "DISCHARGE" ||
                (dischargeFit != null && dischargeFit.qualityAccepted && dischargeFit.socSpanPercent >= selectedThreshold))
            val acceptedEstimate = plausibleEstimate
            val remainingHealthCapacity = remainingHealthFit.capacityMah?.takeIf {
                it.isFinite() && it in 500.0..15000.0 && remainingHealthFit.qualityAccepted
            }
            val duration = oldDuration + segmentDuration
            val currentHours = accrued[3] / 3_600_000.0
            val powerHours = accrued[4] / 3_600_000.0
            val measuredHours = accrued[5] / 3_600_000.0
            val rate = chosenMah.takeIf { duration > 0L }?.div(duration / 3_600_000.0)
            val avgCurrent = when {
                measuredIntervalsMah > 0.00001 && measuredHours > 0.0 -> measuredIntervalsMah / measuredHours
                recordedCounterDeltaMah != null && recordedCounterDeltaMah > 0.0 && duration > 0L -> recordedCounterDeltaMah / (duration / 3_600_000.0)
                else -> null
            }
            val avgPower = accrued[2].takeIf { powerHours > 0.0 && it > 0.0 }?.div(powerHours)
            val reason = if (start.kind == "DISCHARGE") {
                when {
                    dischargeFit == null || dischargeFit.pointCount < 5 -> "Collecting multi-point capacity data · at least 5 distinct battery levels required"
                    dischargeFit.socSpanPercent < 20 -> "Collecting multi-point capacity data · at least 20 percentage points required"
                    !dischargeFit.qualityAccepted || acceptedEstimate == null -> "Remaining-charge readings are inconsistent; capacity estimate withheld"
                    verified -> "Verified · multi-point Theil-Sen estimate · ${dischargeFit.pointCount} levels across ${dischargeFit.socSpanPercent} pp"
                    else -> "Provisional multi-point estimate · ${dischargeFit.pointCount} levels across ${dischargeFit.socSpanPercent} pp · verification requires $selectedThreshold pp"
                }
            } else when {
                totalPercent < selectedThreshold -> "Below verification threshold ($selectedThreshold pp)"
                !allCounterSegmentsValid -> "Charge-counter direction inconsistent or unavailable in one or more session segments"
                hasPrimaryMah && capturedProgress < selectedThreshold -> "Last first-threshold capture is below the selected threshold"
                acceptedEstimate == null && estimateMethod == null -> "No usable last-threshold mAh or completed-session total mAh"
                !verified -> "${if (estimateMethod == "TOTAL_SESSION_FALLBACK") "Total-session fallback" else "First-threshold"} capacity estimate outside plausibility range"
                estimateMethod == "FIRST_THRESHOLD_SAMPLE" -> "Verified · last first-threshold capture at +$capturedProgress pp (${String.format(Locale.US, "%.1f", capturedMah)} mAh) · $segmentCount merged segment(s)"
                else -> "Verified · total-session fallback (${String.format(Locale.US, "%.1f", chosenMah)} mAh across $totalPercent pp) · $segmentCount merged segment(s)"
            }
            val values = ContentValues().apply {
                put("ended_at", end.sampledAt); put("end_level", end.level); put("delta_percent", totalPercent)
                put("total_mah", chosenMah); putNullable("counter_delta_mah", recordedCounterDeltaMah)
                put("accumulated_counter_delta_uah", totalCounterUah)
                put("counter_valid_segments", counterValidSegments); put("segment_count", segmentCount)
                put("integration_source", integrationSource)
                putNullable("end_counter_uah", end.chargeCounterMicroAh); putNullable("end_temp_tenths", end.temperatureTenths)
                putNullable("end_voltage_mv", end.voltageMv); putNullable("estimated_capacity_mah", acceptedEstimate)
                putNullable("remaining_estimated_capacity_mah", remainingHealthCapacity)
                put("remaining_estimated_processed", 1)
                put("verified", if (verified) 1 else 0); put("reason", reason); put("duration_ms", duration)
                putNullable("estimation_method", estimateMethod)
                put("capacity_point_count", remainingHealthFit.pointCount)
                put("capacity_soc_span", remainingHealthFit.socSpanPercent)
                putNullable("capacity_fit_mad", remainingHealthFit.medianAbsoluteResidualMah)
                putNullable("rate_mah_per_hour", rate); putNullable("avg_current_ma", avgCurrent)
                putNullable("avg_power_w", avgPower); putNullable("avg_voltage_mv", avgVoltage)
                putNullable("avg_temp_tenths", avgTemp); putNullable("max_temp_tenths", maxTemp)
                put("end_source", end.source); put("session_status", "COMPLETE")
            }
            db.update("sessions", values, "id=?", arrayOf(id.toString()))
        } finally { helper.close() }
    }

    private fun ContentValues.putNullable(key: String, value: Long?) { if (value == null) putNull(key) else put(key, value) }
    private fun ContentValues.putNullable(key: String, value: Int?) { if (value == null) putNull(key) else put(key, value) }
    private fun ContentValues.putNullable(key: String, value: Double?) { if (value == null || !value.isFinite()) putNull(key) else put(key, value) }
    private fun ContentValues.putNullable(key: String, value: String?) { if (value == null) putNull(key) else put(key, value) }

    fun liveState(c: Context, now: Long = System.currentTimeMillis()): LiveState? {
        val r = BatteryTelemetryEngine.latest() ?: return null
        val pending = parsePending(c.getSharedPreferences(PREFS, 0).getString(KEY_PENDING, null))
        val session = pending?.takeIf { (it.kind == "CHARGE") == r.plugged }
        val status = when (r.status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> if (r.plugged) "Connected · not charging" else "Not charging"
            else -> if (r.plugged) "Connected" else "On battery"
        }
        val activeSessionId = session?.sessionId ?: -1L
        val startCounterUah = activeSessionId.takeIf { it > 0L }?.let { activeStartCounterUah(c, it) }
        val liveEndpointDischargeMah = if (session?.kind == "DISCHARGE" &&
            startCounterUah != null && r.chargeCounterMicroAh != null) {
            ((startCounterUah - r.chargeCounterMicroAh).toDouble() / 1000.0)
                .takeIf { it.isFinite() && it > 0.0 && it <= 15000.0 }
        } else null
        val sessionMah = when {
            session != null && session.kind == "DISCHARGE" -> liveEndpointDischargeMah ?: session.sessionId?.let { activeTotalMah(c, it) }
            else -> session?.sessionId?.let { activeTotalMah(c, it) }
        }
        val priorPercent = session?.sessionId?.let { activeTotalPercent(c, it) } ?: 0
        val displayStartLevel = session?.sessionId?.let { activeStartLevel(c, it) } ?: session?.startLevel
        val change = session?.let {
            val magnitude = (priorPercent + if (it.kind == "CHARGE")
                r.level - it.startLevel else it.startLevel - r.level).coerceAtLeast(0)
            // Persisted percentage deltas remain positive magnitudes for qualification;
            // the live-facing value carries the signed direction.
            if (it.kind == "DISCHARGE") -magnitude else magnitude
        }
        val currentProgress = abs(change ?: 0)
        val liveThresholdCapture = if (session?.kind == "CHARGE")
            session.sessionId?.let { latestLiveThresholdCapture(c, it, currentProgress) } else null
        var screenOnMillis = 0L
        var screenOffMillis = 0L
        var screenOnMah: Double? = null
        var screenOffMah: Double? = null
        var onPowerMin: Double? = null
        var onPowerAvg: Double? = null
        var onPowerMax: Double? = null
        var offPowerMin: Double? = null
        var offPowerAvg: Double? = null
        var offPowerMax: Double? = null
        var sessionEnergyWh = 0.0
        var sessionPowerObservedMs = 0L
        var sessionDischargeEnergyWh = 0.0
        var sessionDischargePowerObservedMs = 0L
        var sessionDischargePowerSampleCount = 0
        var capacityFit = MultiPointCapacityEstimate(null, 0, 0, null, false)
        val activeId = session?.sessionId ?: -1L
        if (activeId > 0L) {
            val helper = Db(c)
            try {
                helper.readableDatabase.rawQuery(
                    "SELECT screen_on_ms,screen_off_ms,screen_on_discharge_mah,screen_off_discharge_mah,screen_on_power_min_w,CASE WHEN screen_on_power_count>0 THEN screen_on_power_sum_w/screen_on_power_count ELSE NULL END,screen_on_power_max_w,screen_off_power_min_w,CASE WHEN screen_off_power_count>0 THEN screen_off_power_sum_w/screen_off_power_count ELSE NULL END,screen_off_power_max_w,energy_wh,power_observed_ms,discharge_energy_wh,discharge_power_observed_ms,discharge_power_interval_count FROM sessions WHERE id=?",
                    arrayOf(activeId.toString())
                ).use { cur ->
                    if (cur.moveToFirst()) {
                        screenOnMillis = cur.getLong(0)
                        screenOffMillis = cur.getLong(1)
                        screenOnMah = cur.getDouble(2)
                        screenOffMah = cur.getDouble(3)
                        onPowerMin = cur.nullDouble(4); onPowerAvg = cur.nullDouble(5); onPowerMax = cur.nullDouble(6)
                        offPowerMin = cur.nullDouble(7); offPowerAvg = cur.nullDouble(8); offPowerMax = cur.nullDouble(9)
                        sessionEnergyWh = cur.getDouble(10).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                        sessionPowerObservedMs = cur.getLong(11).coerceAtLeast(0L)
                        sessionDischargeEnergyWh = cur.getDouble(12).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                        sessionDischargePowerObservedMs = cur.getLong(13).coerceAtLeast(0L)
                        sessionDischargePowerSampleCount = cur.getInt(14).coerceAtLeast(0)
                    }
                }
                if (session != null && session.kind == "DISCHARGE") {
                    capacityFit = estimateSessionMultiPointCapacity(helper.readableDatabase, activeId)
                }
            } finally { helper.close() }
            val screenPrefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val currentScreenOn = screenPrefs.getBoolean("health_screen_state_on", true)
            val stateAt = screenPrefs.getLong("health_screen_state_at", session?.startedAt ?: now)
            val activeDuration = (now - maxOf(stateAt, session?.startedAt ?: now)).coerceAtLeast(0L)
            if (currentScreenOn) screenOnMillis += activeDuration else screenOffMillis += activeDuration
        }
        val elapsedMillis = session?.let {
            activeTotalDuration(c, it.sessionId ?: -1L) + (now - it.startedAt).coerceAtLeast(0L)
        }
        val averageSessionRate = if (sessionMah != null && elapsedMillis != null && elapsedMillis > 0L) {
            (sessionMah / (elapsedMillis / 3_600_000.0)).takeIf { it.isFinite() && it >= 0.0 }
        } else null
        val averageSessionPower = if (sessionPowerObservedMs > 0L && sessionEnergyWh > 0.0) {
            (sessionEnergyWh / (sessionPowerObservedMs / 3_600_000.0)).takeIf { it.isFinite() && it >= 0.0 }
        } else null
        val averageDischargeSessionPower = if (sessionDischargePowerObservedMs > 0L && sessionDischargeEnergyWh > 0.0) {
            (sessionDischargeEnergyWh / (sessionDischargePowerObservedMs / 3_600_000.0))
                .takeIf { it.isFinite() && it > 0.0 }
        } else null
        return LiveState(
            level = r.level,
            status = status,
            plugged = r.plugged,
            source = r.source,
            currentMa = r.currentMa,
            currentSource = r.currentSource,
            chargeCounterMah = r.chargeCounterMah,
            temperatureC = r.temperatureC,
            voltageV = r.voltageV,
            sessionKind = session?.kind,
            sessionStartedAt = session?.startedAt,
            sessionStartLevel = displayStartLevel,
            sessionChangePercent = change,
            sessionElapsedMillis = elapsedMillis,
            sessionMah = sessionMah,
            sessionThresholdPercent = liveThresholdCapture?.progressPercent,
            sessionThresholdMah = liveThresholdCapture?.totalMah,
            cycleCount = r.cycleCount,
            sessionStartRemainingMah = startCounterUah?.div(1000.0) ?: session?.startCounterUah?.div(1000.0),
            sessionScreenOnMillis = screenOnMillis,
            sessionScreenOffMillis = screenOffMillis,
            sessionScreenOnDischargeMah = screenOnMah,
            sessionScreenOffDischargeMah = screenOffMah,
            sessionScreenOnPowerMinW = onPowerMin,
            sessionScreenOnPowerAvgW = onPowerAvg,
            sessionScreenOnPowerMaxW = onPowerMax,
            sessionScreenOffPowerMinW = offPowerMin,
            sessionScreenOffPowerAvgW = offPowerAvg,
            sessionScreenOffPowerMaxW = offPowerMax,
            liveCapacityMah = capacityFit.capacityMah,
            liveCapacityPointCount = capacityFit.pointCount,
            liveCapacitySocSpan = capacityFit.socSpanPercent,
            liveCapacityFitMadMah = capacityFit.medianAbsoluteResidualMah,
            liveCapacityQualityAccepted = capacityFit.qualityAccepted,
            sessionAverageRateMahPerHour = averageSessionRate,
            sessionAveragePowerW = averageSessionPower,
            sessionDischargeAveragePowerW = averageDischargeSessionPower,
            sessionDischargePowerObservedMillis = sessionDischargePowerObservedMs,
            sessionDischargePowerSampleCount = sessionDischargePowerSampleCount
        )
    }

    private fun activeTotalMah(c: Context, id: Long): Double? {
        val helper = Db(c)
        return try {
            helper.readableDatabase.rawQuery("SELECT total_mah FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) it.getDouble(0) else null
            }
        } finally { helper.close() }
    }

    private fun activeTotalPercent(c: Context, id: Long): Int {
        val helper = Db(c)
        return try {
            helper.readableDatabase.rawQuery("SELECT delta_percent FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }
        } finally { helper.close() }
    }

    private fun activeStartLevel(c: Context, id: Long): Int? {
        val helper = Db(c)
        return try {
            helper.readableDatabase.rawQuery("SELECT start_level FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) it.getInt(0) else null
            }
        } finally { helper.close() }
    }

    private fun activeStartCounterUah(c: Context, id: Long): Long? {
        val helper = Db(c)
        return try {
            helper.readableDatabase.rawQuery("SELECT start_counter_uah FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
        } finally { helper.close() }
    }

    private fun activeTotalDuration(c: Context, id: Long): Long {
        if (id <= 0L) return 0L
        val helper = Db(c)
        return try {
            helper.readableDatabase.rawQuery("SELECT duration_ms FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) it.getLong(0) else 0L
            }
        } finally { helper.close() }
    }

    /**
     * Recalculates every completed session in the rolling 60-day window against the
     * currently saved threshold, then returns both directional health medians and the pooled
     * remaining Estimated health median using every eligible sample. There is no 60-session cap.
     */
    @Synchronized
    fun summary(c: Context, now: Long = System.currentTimeMillis()): Summary {
        val helper = Db(c)
        try {
            val db = helper.writableDatabase
            val selectedThreshold = threshold(c)
            val cutoff = (now - ROLLING_WINDOW_MS).coerceAtLeast(0L)
            val valuesByKind = mutableMapOf(
                "CHARGE" to mutableListOf<Double>(),
                "DISCHARGE" to mutableListOf<Double>()
            )
            val remainingEstimatedSamples = mutableListOf<Double>()
            var remainingEstimatedChargeSampleCount = 0
            var remainingEstimatedDischargeSampleCount = 0
            val primaryCounts = mutableMapOf("CHARGE" to 0, "DISCHARGE" to 0)
            val fallbackCounts = mutableMapOf("CHARGE" to 0, "DISCHARGE" to 0)

            db.beginTransaction()
            try {
                db.rawQuery(
                    """SELECT s.id,s.kind,s.delta_percent,s.total_mah,s.integration_source,
                              s.counter_valid_segments,s.segment_count,
                              (SELECT t.progress_percent FROM battery_session_thresholds t
                               WHERE t.session_id=s.id ORDER BY t.progress_percent DESC LIMIT 1) AS last_progress,
                              (SELECT t.captured_total_mah FROM battery_session_thresholds t
                               WHERE t.session_id=s.id ORDER BY t.progress_percent DESC LIMIT 1) AS last_threshold_mah,
                              s.estimated_capacity_mah,s.estimation_method,s.capacity_point_count,
                              s.capacity_soc_span,s.capacity_fit_mad,s.remaining_estimated_capacity_mah,
                              s.remaining_estimated_processed,s.end_level,s.end_counter_uah
                       FROM sessions s
                       WHERE s.session_status='COMPLETE' AND s.ended_at>=? AND s.ended_at<=?
                         AND s.kind IN ('CHARGE','DISCHARGE')
                       ORDER BY s.ended_at DESC,s.id DESC""".trimIndent(),
                    arrayOf(cutoff.toString(), now.toString())
                ).use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getLong(0)
                        val kind = cur.getString(1)
                        val deltaPercent = cur.getInt(2).coerceAtLeast(0)
                        val totalMah = cur.getDouble(3)
                        val integrationSource = cur.getString(4)
                        val counterValidSegments = cur.getInt(5)
                        val segmentCount = cur.getInt(6)
                        val allCounterSegmentsValid = segmentCount > 0 && counterValidSegments == segmentCount
                        val lastProgress = if (cur.isNull(7)) null else cur.getInt(7)
                        val lastThresholdMah = if (cur.isNull(8)) null else cur.getDouble(8)
                        val storedCapacity = if (cur.isNull(9)) null else cur.getDouble(9)
                        val storedMethod = cur.nullString(10)
                        var pointCount = cur.getInt(11)
                        var socSpan = cur.getInt(12)
                        var fitMad = cur.nullDouble(13)
                        var sharedCapacity = cur.nullDouble(14)
                        val sharedEstimateProcessed = cur.getInt(15) != 0
                        val endLevel = cur.getInt(16)
                        val endCounterUah = if (cur.isNull(17)) null else cur.getLong(17)

                        // Backfill the separate shared estimator once for pre-upgrade sessions.
                        // In particular, charging-session multi-point results are stored here,
                        // not in estimated_capacity_mah, which remains the Charging Health ledger.
                        if (!sharedEstimateProcessed) {
                            val sharedFit = if (kind == "DISCHARGE" && storedMethod == "DISCHARGE_MULTI_POINT_THEIL_SEN") {
                                MultiPointCapacityEstimate(
                                    storedCapacity, pointCount, socSpan, fitMad,
                                    fitMad != null && fitMad.isFinite() && storedCapacity != null &&
                                        fitMad <= maxOf(75.0, storedCapacity * 0.05)
                                )
                            } else {
                                estimateSessionMultiPointCapacity(db, id, endLevel, endCounterUah)
                            }
                            pointCount = sharedFit.pointCount
                            socSpan = sharedFit.socSpanPercent
                            fitMad = sharedFit.medianAbsoluteResidualMah
                            sharedCapacity = sharedFit.capacityMah?.takeIf {
                                it.isFinite() && it in 500.0..15000.0 && sharedFit.qualityAccepted
                            }
                            val backfill = ContentValues().apply {
                                putNullable("remaining_estimated_capacity_mah", sharedCapacity)
                                put("remaining_estimated_processed", 1)
                                put("capacity_point_count", pointCount)
                                put("capacity_soc_span", socSpan)
                                putNullable("capacity_fit_mad", fitMad)
                            }
                            db.update("sessions", backfill, "id=?", arrayOf(id.toString()))
                        }
                        val fitGood = fitMad != null && fitMad.isFinite() && sharedCapacity != null &&
                            fitMad <= maxOf(75.0, sharedCapacity * 0.05)
                        val enoughData = pointCount >= 5 && socSpan >= 20
                        val sharedVerified = sharedCapacity != null && fitGood && enoughData &&
                            socSpan >= selectedThreshold
                        if (sharedVerified) {
                            remainingEstimatedSamples += sharedCapacity!!
                            if (kind == "CHARGE") remainingEstimatedChargeSampleCount++
                            else remainingEstimatedDischargeSampleCount++
                        }

                        if (kind == "DISCHARGE") {
                            // New rolling discharge health accepts only robust estimates derived
                            // from multiple direct remaining-charge readings. Historical V86/V100
                            // estimates remain stored/displayable but are not mixed into this series.
                            if (storedMethod == "DISCHARGE_MULTI_POINT_THEIL_SEN") {
                                val accepted = storedCapacity?.takeIf { it.isFinite() && it in 500.0..15000.0 }
                                val fitGood = fitMad != null && fitMad.isFinite() && accepted != null &&
                                    fitMad <= maxOf(75.0, accepted * 0.05)
                                val enoughData = pointCount >= 5 && socSpan >= 20
                                val verified = accepted != null && fitGood && enoughData && socSpan >= selectedThreshold
                                val reason = when {
                                    !enoughData -> "Collecting multi-point capacity data · $pointCount levels across $socSpan pp"
                                    !fitGood -> "Remaining-charge readings failed the fit-quality check"
                                    verified -> "Verified · multi-point Theil-Sen estimate · $pointCount levels across $socSpan pp"
                                    else -> "Provisional multi-point estimate · $pointCount levels across $socSpan pp · verification requires $selectedThreshold pp"
                                }
                                val update = ContentValues().apply {
                                    putNullable("estimated_capacity_mah", accepted)
                                    put("verified", if (verified) 1 else 0)
                                    put("reason", reason)
                                }
                                db.update("sessions", update, "id=?", arrayOf(id.toString()))
                                if (verified && accepted != null) {
                                    valuesByKind[kind]?.add(accepted)
                                    primaryCounts[kind] = (primaryCounts[kind] ?: 0) + 1
                                }
                            }
                            // Do not rewrite historical single-threshold discharge estimates.
                        } else {
                        // Charging health retains its existing first-threshold/session-total method.
                        var method: String? = null
                        var rawEstimate: Double? = null
                        var rejectionReason = "Below verification threshold ($selectedThreshold pp)"
                        when {
                            lastThresholdMah != null && lastThresholdMah.isFinite() && lastThresholdMah > 0.0 -> {
                                if (lastProgress != null && lastProgress >= selectedThreshold && allCounterSegmentsValid) {
                                    method = "FIRST_THRESHOLD_SAMPLE"
                                    rawEstimate = lastThresholdMah * 100.0 / lastProgress
                                    rejectionReason = "Last first-threshold capture produced an implausible capacity"
                                } else if (!allCounterSegmentsValid) {
                                    rejectionReason = "Charge-counter direction inconsistent or unavailable in one or more session segments"
                                } else {
                                    rejectionReason = "Last first-threshold capture is below the selected threshold"
                                }
                            }
                            deltaPercent >= selectedThreshold && allCounterSegmentsValid && totalMah.isFinite() && totalMah > 0.0 &&
                                !integrationSource.equals("UNAVAILABLE", ignoreCase = true) -> {
                                method = "TOTAL_SESSION_FALLBACK"
                                rawEstimate = totalMah * 100.0 / deltaPercent
                                rejectionReason = "Total-session fallback produced an implausible capacity"
                            }
                            deltaPercent >= selectedThreshold && !allCounterSegmentsValid -> {
                                rejectionReason = "Charge-counter direction inconsistent or unavailable in one or more session segments"
                            }
                            deltaPercent >= selectedThreshold -> {
                                rejectionReason = "No usable last-threshold mAh or completed-session total mAh"
                            }
                        }
                        val accepted = rawEstimate?.takeIf { it.isFinite() && it in 500.0..15000.0 }
                        val verified = accepted != null
                        val reason = when {
                            verified && method == "FIRST_THRESHOLD_SAMPLE" ->
                                "Verified · V85 last first-threshold capture at +${lastProgress ?: 0} pp"
                            verified -> "Verified · V85 total-session fallback across $deltaPercent pp"
                            else -> rejectionReason
                        }
                        val update = ContentValues().apply {
                            putNullable("estimated_capacity_mah", accepted)
                            putNullable("estimation_method", method)
                            put("verified", if (verified) 1 else 0)
                            put("reason", reason)
                        }
                        db.update("sessions", update, "id=?", arrayOf(id.toString()))
                        if (verified && accepted != null) {
                            valuesByKind[kind]?.add(accepted)
                            if (method == "FIRST_THRESHOLD_SAMPLE") primaryCounts[kind] = (primaryCounts[kind] ?: 0) + 1
                            if (method == "TOTAL_SESSION_FALLBACK") fallbackCounts[kind] = (fallbackCounts[kind] ?: 0) + 1
                        }
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            fun directionEstimate(kind: String): DirectionEstimate {
                val samples = valuesByKind[kind].orEmpty()
                val sorted = samples.sorted()
                val median = when {
                    sorted.isEmpty() -> null
                    sorted.size % 2 == 1 -> sorted[sorted.size / 2]
                    else -> (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
                }
                val count = samples.size
                return DirectionEstimate(
                    median, count, count,
                    primaryCounts[kind] ?: 0,
                    fallbackCounts[kind] ?: 0
                )
            }

            val charging = directionEstimate("CHARGE")
            val discharging = directionEstimate("DISCHARGE")
            val remainingEstimatedHealth = DirectionEstimate(
                estimateMah = median(remainingEstimatedSamples),
                verifiedCount = remainingEstimatedSamples.size,
                estimateSampleCount = remainingEstimatedSamples.size
            )
            // Combined Health remains the existing mean of the independent directional medians.
            val combined = if (charging.estimateMah != null && discharging.estimateMah != null)
                (charging.estimateMah + discharging.estimateMah) / 2.0 else null
            val recordedCount = db.rawQuery(
                "SELECT COUNT(*) FROM sessions WHERE session_status<>'ACTIVE'", null
            ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            return Summary(
                charging = charging,
                discharging = discharging,
                remainingEstimatedHealth = remainingEstimatedHealth,
                remainingEstimatedChargeSampleCount = remainingEstimatedChargeSampleCount,
                remainingEstimatedDischargeSampleCount = remainingEstimatedDischargeSampleCount,
                combinedEstimateMah = combined,
                recordedCount = recordedCount,
                threshold = selectedThreshold
            )
        } finally {
            helper.close()
        }
    }

    @Synchronized
    fun querySessions(c: Context, kindFilter: String = "ALL", fromInclusive: Long? = null, toExclusive: Long? = null, limit: Int = 100, offset: Int = 0): List<SessionRecord> {
        val clauses = mutableListOf("session_status<>'ACTIVE'")
        val args = mutableListOf<String>()
        if (kindFilter == "CHARGE" || kindFilter == "DISCHARGE") { clauses += "kind=?"; args += kindFilter }
        if (fromInclusive != null) { clauses += "ended_at>=?"; args += fromInclusive.toString() }
        if (toExclusive != null) { clauses += "ended_at<?"; args += toExclusive.toString() }
        val helper = Db(c)
        try {
            val result = mutableListOf<SessionRecord>()
            helper.readableDatabase.rawQuery(
                "SELECT id,kind,started_at,ended_at,start_level,end_level,delta_percent,total_mah,duration_ms,rate_mah_per_hour,avg_current_ma,avg_power_w,max_1s_avg_power_w,energy_wh,counter_delta_mah,avg_voltage_mv,avg_temp_tenths,max_temp_tenths,source,integration_source,verified,reason,session_status,sample_count,gap_count,screen_on_ms,screen_off_ms,screen_on_power_min_w,CASE WHEN screen_on_power_count>0 THEN screen_on_power_sum_w/screen_on_power_count ELSE NULL END,screen_on_power_max_w,screen_off_power_min_w,CASE WHEN screen_off_power_count>0 THEN screen_off_power_sum_w/screen_off_power_count ELSE NULL END,screen_off_power_max_w,cycle_count,estimated_capacity_mah,screen_on_discharge_mah,screen_off_discharge_mah,capacity_point_count,capacity_soc_span,capacity_fit_mad,start_counter_uah,end_counter_uah FROM sessions WHERE ${clauses.joinToString(" AND ")} ORDER BY ended_at DESC,id DESC LIMIT ? OFFSET ?",
                (args + listOf(limit.coerceIn(1, 500).toString(), offset.coerceAtLeast(0).toString())).toTypedArray()
            ).use { cur ->
                while (cur.moveToNext()) {
                    result += SessionRecord(
                        cur.getLong(0), cur.getString(1), cur.getLong(2), cur.getLong(3), cur.getInt(4), cur.getInt(5), cur.getInt(6),
                        cur.getDouble(7), cur.getLong(8), cur.nullDouble(9), cur.nullDouble(10), cur.nullDouble(11), cur.nullDouble(12),
                        cur.getDouble(13), cur.nullDouble(14), cur.nullDouble(15), cur.nullInt(16), cur.nullInt(17), cur.nullString(18), cur.getString(19),
                        cur.getInt(20) == 1, cur.getString(21), cur.getString(22), cur.getInt(23), cur.getInt(24),
                        cur.getLong(25), cur.getLong(26), cur.nullDouble(27), cur.nullDouble(28), cur.nullDouble(29),
                        cur.nullDouble(30), cur.nullDouble(31), cur.nullDouble(32), cur.nullInt(33),
                        cur.nullDouble(34), cur.getDouble(35), cur.getDouble(36), cur.getInt(37), cur.getInt(38), cur.nullDouble(39),
                        if (cur.isNull(40)) null else cur.getLong(40) / 1000.0,
                        if (cur.isNull(41)) null else cur.getLong(41) / 1000.0
                    )
                }
            }
            return result
        } finally { helper.close() }
    }

    @Synchronized
    fun session(c: Context, id: Long): SessionRecord? {
        val helper = Db(c)
        try {
            return helper.readableDatabase.rawQuery("SELECT id,kind,started_at,ended_at,start_level,end_level,delta_percent,total_mah,duration_ms,rate_mah_per_hour,avg_current_ma,avg_power_w,max_1s_avg_power_w,energy_wh,counter_delta_mah,avg_voltage_mv,avg_temp_tenths,max_temp_tenths,source,integration_source,verified,reason,session_status,sample_count,gap_count,screen_on_ms,screen_off_ms,screen_on_power_min_w,CASE WHEN screen_on_power_count>0 THEN screen_on_power_sum_w/screen_on_power_count ELSE NULL END,screen_on_power_max_w,screen_off_power_min_w,CASE WHEN screen_off_power_count>0 THEN screen_off_power_sum_w/screen_off_power_count ELSE NULL END,screen_off_power_max_w,cycle_count,estimated_capacity_mah,screen_on_discharge_mah,screen_off_discharge_mah,capacity_point_count,capacity_soc_span,capacity_fit_mad,start_counter_uah,end_counter_uah FROM sessions WHERE id=?", arrayOf(id.toString())).use { cur ->
                if (!cur.moveToFirst()) null else SessionRecord(
                    cur.getLong(0), cur.getString(1), cur.getLong(2), cur.getLong(3), cur.getInt(4), cur.getInt(5), cur.getInt(6), cur.getDouble(7), cur.getLong(8),
                    cur.nullDouble(9), cur.nullDouble(10), cur.nullDouble(11), cur.nullDouble(12), cur.getDouble(13), cur.nullDouble(14), cur.nullDouble(15), cur.nullInt(16), cur.nullInt(17),
                    cur.nullString(18), cur.getString(19), cur.getInt(20) == 1, cur.getString(21), cur.getString(22), cur.getInt(23), cur.getInt(24),
                    cur.getLong(25), cur.getLong(26), cur.nullDouble(27), cur.nullDouble(28), cur.nullDouble(29),
                    cur.nullDouble(30), cur.nullDouble(31), cur.nullDouble(32), cur.nullInt(33),
                    cur.nullDouble(34), cur.getDouble(35), cur.getDouble(36), cur.getInt(37), cur.getInt(38), cur.nullDouble(39),
                    if (cur.isNull(40)) null else cur.getLong(40) / 1000.0,
                    if (cur.isNull(41)) null else cur.getLong(41) / 1000.0
                )
            }
        } finally { helper.close() }
    }

    /** Number of persisted raw sample rows for the session; used by the paged detail table. */
    @Synchronized
    fun sampleRecordCount(c: Context, sessionId: Long): Int {
        val helper = Db(c)
        try {
            return helper.readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM battery_session_samples WHERE session_id=?",
                arrayOf(sessionId.toString())
            ).use { cur -> if (cur.moveToFirst()) cur.getInt(0) else 0 }
        } finally { helper.close() }
    }

    /**
     * Returns one page of raw sample points, newest page first. Rows within a page are
     * chronological. The page query keeps every persisted row reachable without building
     * a huge view hierarchy or imposing the graph's in-memory sample limit on the data table.
     */
    @Synchronized
    fun samplesPage(c: Context, sessionId: Long, limit: Int = 300, pageIndex: Int = 0): List<SamplePoint> {
        val safeLimit = limit.coerceIn(1, 1000)
        val safePage = pageIndex.coerceAtLeast(0)
        val helper = Db(c)
        try {
            val sessionKind = helper.readableDatabase.rawQuery(
                "SELECT kind FROM sessions WHERE id=?", arrayOf(sessionId.toString())
            ).use { cur -> if (cur.moveToFirst()) cur.getString(0) else null }
            val offset = safePage.toLong() * safeLimit.toLong()
            val rows = mutableListOf<SamplePoint>()
            helper.readableDatabase.rawQuery(
                "SELECT sampled_at,current_ma,voltage_mv,temp_tenths,power_w,power_1s_avg_w,level,gap_before " +
                    "FROM battery_session_samples WHERE id IN (" +
                    "SELECT id FROM battery_session_samples WHERE session_id=? ORDER BY elapsed_realtime_ms DESC LIMIT ? OFFSET ?) " +
                    "ORDER BY elapsed_realtime_ms",
                arrayOf(sessionId.toString(), safeLimit.toString(), offset.toString())
            ).use { cur ->
                while (cur.moveToNext()) {
                    val rawCurrent = cur.nullDouble(1)
                    val displayCurrent = when (sessionKind) {
                        "CHARGE" -> rawCurrent?.let { abs(it) }
                        "DISCHARGE" -> rawCurrent?.let { -abs(it) }
                        else -> rawCurrent
                    }
                    rows += SamplePoint(
                        cur.getLong(0), displayCurrent, cur.nullInt(2)?.div(1000.0), cur.nullInt(3)?.div(10.0),
                        cur.nullDouble(4), cur.nullDouble(5), cur.getInt(6), cur.getInt(7) == 1
                    )
                }
            }
            return rows
        } finally { helper.close() }
    }

    @Synchronized
    fun samples(c: Context, sessionId: Long, limit: Int = 20000): List<SamplePoint> {
        val helper = Db(c)
        try {
            val rows = mutableListOf<SamplePoint>()
            val sessionKind = helper.readableDatabase.rawQuery(
                "SELECT kind FROM sessions WHERE id=?", arrayOf(sessionId.toString())
            ).use { cur -> if (cur.moveToFirst()) cur.getString(0) else null }
            helper.readableDatabase.rawQuery("SELECT sampled_at,current_ma,voltage_mv,temp_tenths,power_w,power_1s_avg_w,level,gap_before FROM battery_session_samples WHERE id IN (SELECT id FROM battery_session_samples WHERE session_id=? ORDER BY elapsed_realtime_ms DESC LIMIT ?) ORDER BY elapsed_realtime_ms", arrayOf(sessionId.toString(), limit.coerceIn(1, 50000).toString())).use { cur ->
                while (cur.moveToNext()) {
                    val rawCurrent = cur.nullDouble(1)
                    val displayCurrent = when (sessionKind) {
                        "CHARGE" -> rawCurrent?.let { abs(it) }
                        "DISCHARGE" -> rawCurrent?.let { -abs(it) }
                        else -> rawCurrent
                    }
                    rows += SamplePoint(
                        cur.getLong(0), displayCurrent, cur.nullInt(2)?.div(1000.0), cur.nullInt(3)?.div(10.0), cur.nullDouble(4), cur.nullDouble(5), cur.getInt(6), cur.getInt(7) == 1
                    )
                }
            }
            return rows
        } finally { helper.close() }
    }

    private fun android.database.Cursor.nullDouble(index: Int): Double? = if (isNull(index)) null else getDouble(index)
    private fun android.database.Cursor.nullInt(index: Int): Int? = if (isNull(index)) null else getInt(index)
    private fun android.database.Cursor.nullString(index: Int): String? = if (isNull(index)) null else getString(index)

    /** Mark open records as interrupted at their last persisted sample after the collector process dies. */
    @Synchronized
    internal fun markActiveSessionsInterrupted(c: Context) {
        val helper = Db(c)
        try {
            val db = helper.writableDatabase
            val active = mutableListOf<Long>()
            val savedPending = parsePending(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PENDING, null))
            db.rawQuery("SELECT id FROM sessions WHERE session_status='ACTIVE'", null).use { cur ->
                while (cur.moveToNext()) active += cur.getLong(0)
            }
            active.forEach { id ->
                var at = 0L
                var level = 0
                var counter: Long? = null
                var temp: Int? = null
                var voltage: Int? = null
                var source: String? = null
                db.rawQuery("SELECT sampled_at,level,charge_counter_uah,temp_tenths,voltage_mv,source FROM battery_session_samples WHERE session_id=? ORDER BY elapsed_realtime_ms DESC LIMIT 1", arrayOf(id.toString())).use { cur ->
                    if (cur.moveToFirst()) {
                        at = cur.getLong(0); level = cur.getInt(1)
                        counter = if (cur.isNull(2)) null else cur.getLong(2)
                        temp = if (cur.isNull(3)) null else cur.getInt(3)
                        voltage = if (cur.isNull(4)) null else cur.getInt(4)
                        source = if (cur.isNull(5)) null else cur.getString(5)
                    }
                }
                if (at <= 0L) return@forEach
                var started = 0L
                var startLevel = level
                var startCounter: Long? = null
                var kind = "DISCHARGE"
                var currentMah = 0.0
                var fallbackMah = 0.0
                var energyWh = 0.0
                var currentObservedMs = 0L
                var powerObservedMs = 0L
                var observedMs = 0L
                var previousPercent = 0
                var previousCounterDeltaUah = 0L
                var previousCounterValidSegments = 0
                var previousSegmentCount = 0
                var previousDurationMs = 0L
                db.rawQuery("SELECT kind,started_at,start_level,start_counter_uah,current_integrated_mah,counter_fallback_mah,energy_wh,current_observed_ms,power_observed_ms,observed_ms,delta_percent,accumulated_counter_delta_uah,counter_valid_segments,segment_count,duration_ms FROM sessions WHERE id=?", arrayOf(id.toString())).use { cur ->
                    if (cur.moveToFirst()) {
                        kind = cur.getString(0); started = cur.getLong(1); startLevel = cur.getInt(2)
                        startCounter = if (cur.isNull(3)) null else cur.getLong(3)
                        currentMah = cur.getDouble(4); fallbackMah = cur.getDouble(5); energyWh = cur.getDouble(6)
                        currentObservedMs = cur.getLong(7); powerObservedMs = cur.getLong(8); observedMs = cur.getLong(9)
                        previousPercent = cur.getInt(10); previousCounterDeltaUah = cur.getLong(11)
                        previousCounterValidSegments = cur.getInt(12); previousSegmentCount = cur.getInt(13); previousDurationMs = cur.getLong(14)
                    }
                }
                if (savedPending?.sessionId != id) {
                    // Without the segment-specific saved baseline, do not infer percentage or
                    // charge-counter progress from the original merged-session baseline.
                    val interrupted = ContentValues().apply {
                        put("ended_at", at); put("end_level", level); putNullable("end_counter_uah", counter)
                        putNullable("end_temp_tenths", temp); putNullable("end_voltage_mv", voltage)
                        putNullable("end_source", source); put("session_status", "INTERRUPTED")
                        put("verified", 0); putNull("estimated_capacity_mah")
                        put("reason", "Interrupted without a recoverable segment baseline; excluded from verification")
                    }
                    db.update("sessions", interrupted, "id=?", arrayOf(id.toString()))
                    return@forEach
                }
                started = savedPending.startedAt
                startLevel = savedPending.startLevel
                startCounter = savedPending.startCounterUah
                val segmentPercent = if (kind == "CHARGE")
                    (level - startLevel).coerceAtLeast(0)
                else (startLevel - level).coerceAtLeast(0)
                val counterDeltaUah = if (startCounter != null && counter != null) {
                    if (kind == "CHARGE") counter!! - startCounter!! else startCounter!! - counter!!
                } else null
                val contributesToEstimate = segmentPercent > 0
                val segmentCounterValid = contributesToEstimate && counterDeltaUah != null && counterDeltaUah > 0L
                val totalCounterDeltaUah = previousCounterDeltaUah + (counterDeltaUah?.takeIf { segmentCounterValid } ?: 0L)
                val totalSegmentCount = previousSegmentCount + if (contributesToEstimate) 1 else 0
                val totalCounterValidSegments = previousCounterValidSegments + if (segmentCounterValid) 1 else 0
                val counterMah = totalCounterDeltaUah.takeIf { it > 0L }?.div(1000.0)
                val endpointDischargeMah = if (kind == "DISCHARGE" && startCounter != null && counter != null) {
                    ((startCounter!! - counter!!).toDouble() / 1000.0).takeIf { it.isFinite() && it > 0.0 && it <= 15000.0 }
                } else null
                val sessionCounterMah = if (kind == "DISCHARGE") endpointDischargeMah else counterMah
                val measuredIntervalsMah = currentMah + fallbackMah
                val persistedTotalMah = db.rawQuery("SELECT total_mah FROM sessions WHERE id=?", arrayOf(id.toString())).use {
                    if (it.moveToFirst()) it.getDouble(0) else 0.0
                }
                val totalMah = when {
                    kind == "DISCHARGE" && endpointDischargeMah != null -> endpointDischargeMah
                    measuredIntervalsMah > 0.00001 -> maxOf(persistedTotalMah, measuredIntervalsMah)
                    sessionCounterMah != null && sessionCounterMah > 0.0 -> maxOf(persistedTotalMah, sessionCounterMah)
                    else -> persistedTotalMah
                }
                val screenPrefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val activeScreenOn = screenPrefs.getBoolean("health_screen_state_on", true)
                val activeScreenAt = screenPrefs.getLong("health_screen_state_at", started)
                val activeScreenDuration = (at - maxOf(activeScreenAt, started)).coerceAtLeast(0L)
                if (activeScreenDuration > 0L) {
                    val durationColumn = if (activeScreenOn) "screen_on_ms" else "screen_off_ms"
                    db.execSQL("UPDATE sessions SET $durationColumn=$durationColumn+? WHERE id=?", arrayOf(activeScreenDuration, id))
                }
                val duration = (at - started).coerceAtLeast(0L)
                val totalDuration = previousDurationMs + duration
                val hours = totalDuration / 3_600_000.0
                val currentHours = currentObservedMs / 3_600_000.0
                val powerHours = powerObservedMs / 3_600_000.0
                val measuredHours = observedMs / 3_600_000.0
                val avgCurrent = when {
                    measuredIntervalsMah > 0.00001 && measuredHours > 0.0 -> measuredIntervalsMah / measuredHours
                    sessionCounterMah != null && hours > 0.0 -> sessionCounterMah / hours
                    else -> null
                }
                val avgPower = energyWh.takeIf { powerHours > 0.0 && it > 0.0 }?.div(powerHours)
                var avgVoltage: Double? = null
                var avgTemp: Int? = null
                var maxTemp: Int? = null
                db.rawQuery("SELECT AVG(voltage_mv),AVG(temp_tenths),MAX(temp_tenths) FROM battery_session_samples WHERE session_id=?", arrayOf(id.toString())).use { cur ->
                    if (cur.moveToFirst()) {
                        if (!cur.isNull(0)) avgVoltage = cur.getDouble(0)
                        if (!cur.isNull(1)) avgTemp = cur.getDouble(1).toInt()
                        if (!cur.isNull(2)) maxTemp = cur.getInt(2)
                    }
                }
                val values = ContentValues().apply {
                    put("ended_at", at); put("end_level", level); put("delta_percent", previousPercent + segmentPercent)
                    put("accumulated_counter_delta_uah", totalCounterDeltaUah)
                    put("counter_valid_segments", totalCounterValidSegments); put("segment_count", totalSegmentCount)
                    putNullable("end_counter_uah", counter); putNullable("end_temp_tenths", temp); putNullable("end_voltage_mv", voltage)
                    putNullable("end_source", source); put("total_mah", totalMah); putNullable("counter_delta_mah", sessionCounterMah)
                    put("duration_ms", totalDuration); putNullable("rate_mah_per_hour", totalMah.takeIf { hours > 0.0 }?.div(hours))
                    putNullable("avg_current_ma", avgCurrent); putNullable("avg_power_w", avgPower)
                    putNullable("avg_voltage_mv", avgVoltage); putNullable("avg_temp_tenths", avgTemp); putNullable("max_temp_tenths", maxTemp)
                    put("session_status", "INTERRUPTED"); put("verified", 0); putNull("estimated_capacity_mah")
                    put("reason", "Interrupted by collector process restart; unobserved interval excluded")
                    put("integration_source", when {
                        currentMah > 0.00001 && fallbackMah > 0.00001 -> "MIXED"
                        currentMah > 0.00001 -> "CURRENT_INTEGRATION"
                        fallbackMah > 0.00001 -> "INTERVAL_COUNTER_FALLBACK"
                        kind == "DISCHARGE" && endpointDischargeMah != null -> "REMAINING_CHARGE_ENDPOINTS"
                        sessionCounterMah != null -> "CHARGE_COUNTER_FALLBACK"
                        else -> "UNAVAILABLE"
                    })
                }
                db.update("sessions", values, "id=?", arrayOf(id.toString()))
            }
        } finally { helper.close() }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PENDING).commit()
    }

    /**
     * Removes only raw telemetry samples for finalized charge/discharge sessions once the
     * session has been complete for 24 hours. Finalized rows in sessions and threshold captures
     * remain permanent because rolling capacity estimates depend on threshold evidence.
     */
    @Synchronized
    fun pruneRawSamples(c: Context, now: Long = System.currentTimeMillis()): Int {
        val cutoff = (now - 24L * 60L * 60L * 1000L).coerceAtLeast(0L)
        val helper = Db(c)
        try {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                val deleted = db.delete(
                    "battery_session_samples",
                    "session_id IN (SELECT id FROM sessions " +
                        "WHERE session_status IN ('COMPLETE','INTERRUPTED') AND ended_at<=?)",
                    arrayOf(cutoff.toString())
                )
                db.setTransactionSuccessful()
                return deleted
            } finally {
                db.endTransaction()
            }
        } finally {
            helper.close()
        }
    }

    data class HistoryClearPreview(
        val sessions: Int,
        val boundarySessions: Int,
        val samples: Int,
        val thresholdRecords: Int
    )

    @Synchronized
    fun previewHistoryClearBetween(
        c: Context,
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): HistoryClearPreview {
        require(startInclusive > 0L && endExclusive > startInclusive)
        val helper = Db(c)
        try {
            val db = helper.readableDatabase
            val overlap = "started_at<? AND (CASE WHEN session_status='ACTIVE' THEN ? ELSE ended_at END)>?"
            val args = arrayOf(endExclusive.toString(), now.toString(), startInclusive.toString())
            val sessionIds = "SELECT id FROM sessions WHERE $overlap"
            fun count(table: String, where: String, queryArgs: Array<String>): Int =
                db.rawQuery("SELECT COUNT(*) FROM $table WHERE $where", queryArgs).use { cur ->
                    if (cur.moveToFirst()) cur.getLong(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0
                }
            return HistoryClearPreview(
                sessions = count("sessions", overlap, args),
                boundarySessions = count(
                    "sessions",
                    "$overlap AND (started_at<? OR (CASE WHEN session_status='ACTIVE' THEN ? ELSE ended_at END)>?)",
                    args + arrayOf(startInclusive.toString(), now.toString(), endExclusive.toString())
                ),
                samples = count("battery_session_samples", "session_id IN ($sessionIds)", args),
                thresholdRecords = count("battery_session_thresholds", "session_id IN ($sessionIds)", args)
            )
        } finally { helper.close() }
    }

    /** Deletes complete battery-health sessions that overlap the selected local-date range. */
    @Synchronized
    fun clearHistoryBetween(
        c: Context,
        startInclusive: Long,
        endExclusive: Long,
        now: Long = System.currentTimeMillis()
    ): HistoryClearPreview {
        require(startInclusive > 0L && endExclusive > startInclusive)
        val helper = Db(c)
        var removedPending = false
        val preview: HistoryClearPreview
        try {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                val overlap = "started_at<? AND (CASE WHEN session_status='ACTIVE' THEN ? ELSE ended_at END)>?"
                val args = arrayOf(endExclusive.toString(), now.toString(), startInclusive.toString())
                val sessionIds = "SELECT id FROM sessions WHERE $overlap"
                val savedPending = parsePending(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PENDING, null))
                val pendingMatches = savedPending != null && (
                    (savedPending.sessionId != null && db.rawQuery("SELECT 1 FROM sessions WHERE id IN ($sessionIds) AND id=? LIMIT 1",
                        args + savedPending.sessionId.toString()).use { it.moveToFirst() }) ||
                    (savedPending.sessionId == null && savedPending.startedAt < endExclusive && now > startInclusive)
                )
                fun count(table: String, where: String, queryArgs: Array<String>): Int =
                    db.rawQuery("SELECT COUNT(*) FROM $table WHERE $where", queryArgs).use { cur ->
                        if (cur.moveToFirst()) cur.getLong(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0
                    }
                preview = HistoryClearPreview(
                    sessions = count("sessions", overlap, args),
                    boundarySessions = count(
                        "sessions",
                        "$overlap AND (started_at<? OR (CASE WHEN session_status='ACTIVE' THEN ? ELSE ended_at END)>?)",
                        args + arrayOf(startInclusive.toString(), now.toString(), endExclusive.toString())
                    ),
                    samples = count("battery_session_samples", "session_id IN ($sessionIds)", args),
                    thresholdRecords = count("battery_session_thresholds", "session_id IN ($sessionIds)", args)
                )
                db.delete("battery_session_samples", "session_id IN ($sessionIds)", args)
                db.delete("battery_session_thresholds", "session_id IN ($sessionIds)", args)
                db.delete("sessions", overlap, args)
                db.setTransactionSuccessful()
                removedPending = pendingMatches
            } finally { db.endTransaction() }
        } finally { helper.close() }
        if (removedPending) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PENDING).commit()
            BatteryTelemetryEngine.forgetCachedValue()
        }
        return preview
    }

    @Synchronized
    fun clearHistory(c: Context) {
        val helper = Db(c)
        try {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                db.delete("battery_session_thresholds", null, null)
                db.delete("battery_session_samples", null, null)
                db.delete("sessions", null, null)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        } finally { helper.close() }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PENDING).commit()
        BatteryTelemetryEngine.forgetCachedValue()
    }

    @Synchronized
    fun historyText(c: Context): String {
        val records = querySessions(c, limit = 5)
        if (records.isEmpty()) return "No completed charging or discharging sessions recorded yet. The active session will be saved when the power state changes."
        val format = SimpleDateFormat("dd MMM · HH:mm", Locale.getDefault())
        return records.joinToString("\n") { record ->
            val charging = record.kind == "CHARGE"
            val kind = if (charging) "Charging" else "Discharging"
            val directionSign = if (charging) "+" else "−"
            val signedPercent = if (record.deltaPercent == 0) "0" else "$directionSign${record.deltaPercent}"
            val rate = record.rateMahPerHour?.let { " · Rate $directionSign${String.format(Locale.getDefault(), "%.1f", it)} mAh/h" } ?: ""
            val power = record.avgPowerW?.let { " · Avg ${String.format(Locale.getDefault(), "%.2f", it)} W" } ?: ""
            val peak = record.maxOneSecondPowerW?.let { " · Peak ${String.format(Locale.getDefault(), "%.2f", it)} W" } ?: ""
            val screenTime = " · Screen ON ${formatSessionDuration(record.screenOnMillis)} / OFF ${formatSessionDuration(record.screenOffMillis)}"
            val dischargeSplit = if (!charging) " · ON −${formatBatteryMah(record.screenOnDischargeMah)} mAh / OFF −${formatBatteryMah(record.screenOffDischargeMah)} mAh" else ""
            val capacity = if (!charging && record.estimatedCapacityMah != null)
                " · FCC ${formatBatteryMah(record.estimatedCapacityMah)} mAh (${record.capacityPointCount} levels / ${record.capacitySocSpan} pp)" else ""
            val chargePower = if (charging) " · ON ${powerRange(record.screenOnPowerMinW, record.screenOnPowerAvgW, record.screenOnPowerMaxW)} · OFF ${powerRange(record.screenOffPowerMinW, record.screenOffPowerAvgW, record.screenOffPowerMaxW)}" else ""
            val cycles = record.cycleCount?.let { " · Cycles $it" } ?: ""
            "${format.format(Date(record.endedAt))} · $kind · ${record.startLevel}%→${record.endLevel}% · $signedPercent pp · $directionSign${formatBatteryMah(record.totalMah)} mAh · ${formatSessionDuration(record.durationMs)}$rate$power$peak$screenTime$dischargeSplit$capacity$chargePower$cycles · ${if (record.verified) "Verified" else record.reason}"
        }
    }

    private fun powerRange(min: Double?, avg: Double?, max: Double?): String {
        if (min == null || avg == null || max == null) return "—"
        return "${String.format(Locale.getDefault(), "%.2f", min)} / ${String.format(Locale.getDefault(), "%.2f", avg)} / ${String.format(Locale.getDefault(), "%.2f", max)} W (min/avg/max)"
    }

    fun formatSessionDuration(ms: Long): String {
        val seconds = (ms.coerceAtLeast(0L) / 1000L)
        val hours = seconds / 3600L
        val minutes = (seconds % 3600L) / 60L
        val remainder = seconds % 60L
        return when {
            hours > 0L -> "${hours}h ${minutes}m ${remainder}s"
            minutes > 0L -> "${minutes}m ${remainder}s"
            else -> "${remainder}s"
        }
    }
}
