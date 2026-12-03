package com.usbtracker.local

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Estimates per-app battery use by allocating public Android fuel-gauge discharge readings
 * within each local-hour segment while apps have recorded foreground sessions. The device-wide
 * interval is the allocation ceiling. This does not require BATTERY_STATS, DUMP,
 * root, ADB, or an external computer.
 *
 * The reading is whole-device battery current. The collector assigns only the measured share of
 * each hour-segment's discharge to foreground apps; any unassigned portion remains device-only.
 * Display, network and OS overhead during foreground time are included in the estimate.
 */
object BatteryStatsCollector {
    private const val DEFAULT_MAX_INTEGRATION_GAP_MS = 60_000L
    private const val MAX_REASONABLE_DISCHARGE_UA = 10_000_000L
    private const val INVALID_READING = Long.MIN_VALUE

    internal const val KEY_PREVIOUS_SAMPLE_AT = "current_previous_sample_at"
    private const val KEY_PREVIOUS_CURRENT_UA = "current_previous_ua"
    private const val KEY_PREVIOUS_CHARGE_COUNTER_UAH = "current_previous_charge_counter_uah"
    private const val KEY_PREVIOUS_VOLTAGE_MV = "current_previous_voltage_mv"
    private const val KEY_PREVIOUS_PLUGGED = "current_previous_plugged"
    private const val KEY_LAST_ATTEMPT = "current_last_attempt"

    private val worker = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)

    private data class BatteryReading(
        val currentMicroAmps: Long?,
        val chargeCounterMicroAh: Long?,
        val voltageMillivolts: Int?,
        val plugged: Boolean
    )

    /** No special or development permissions are required for these public BatteryManager APIs. */
    @Suppress("UNUSED_PARAMETER")
    fun hasRequiredPermissions(context: Context): Boolean = true

    fun permissionStatus(context: Context): String = BatteryTrackingPrefs.lastStatus(context)
        .ifBlank { "No ADB permissions required. Battery-current sampling is ready." }

    /** Safe to call from service/activity callbacks. Sampling and database writes run off-main. */
    fun sampleAsync(context: Context, force: Boolean = false) {
        if (!BatteryTrackingPrefs.isEnabled(context) || !running.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        worker.execute {
            try {
                sampleInternal(appContext, force)
            } catch (e: Exception) {
                BatteryTrackingPrefs.setLastStatus(
                    appContext,
                    "Battery-current sampling error: ${e.message ?: e.javaClass.simpleName}"
                )
                notifyUsageUi(appContext)
            } finally {
                running.set(false)
            }
        }
    }

    private fun sampleInternal(context: Context, force: Boolean) {
        if (!ForegroundAttributionCoordinator.synchronizeBeforeBatterySample(context)) {
            BatteryTrackingPrefs.setLastStatus(
                context,
                "Waiting for a confirmed foreground-session update. The previous battery baseline was preserved; sampling will retry."
            )
            notifyUsageUi(context)
            return
        }
        ForegroundAttributionCoordinator.runBatteryAttribution {
            sampleInternalAfterForegroundSync(context, force)
        }
    }

    /** The foreground timeline is already reconciled and held stable for this full sample. */
    private fun sampleInternalAfterForegroundSync(context: Context, force: Boolean) {
        val prefs = context.getSharedPreferences(BatteryTrackingPrefs.FILE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastAttempt = prefs.getLong(KEY_LAST_ATTEMPT, 0L)
        val minimumSampleSpacingMs = (BatterySamplingPrefs.intervalMillis(context) - 250L).coerceAtLeast(0L)
        if (!force && now - lastAttempt < minimumSampleSpacingMs) return
        prefs.edit().putLong(KEY_LAST_ATTEMPT, now).apply()

        val telemetry = BatteryTelemetryEngine.sample(context, now) ?: run {
            BatteryTrackingPrefs.setLastStatus(context, "Android did not provide a battery telemetry snapshot.")
            notifyUsageUi(context)
            return
        }
        val reading = BatteryReading(
            telemetry.currentMicroAmps, telemetry.chargeCounterMicroAh, telemetry.voltageMv, telemetry.plugged
        )
        val baselineDb = UsageAnalyticsDb(context)
        val persistedBaseline = try {
            UsageAnalyticsRecovery.reconcile(context, baselineDb)
            baselineDb.loadOrMigrateBatterySamplingBaseline(
                legacySampledAt = prefs.getLong(KEY_PREVIOUS_SAMPLE_AT, 0L),
                legacyCurrentMicroAmps = prefs.getLong(KEY_PREVIOUS_CURRENT_UA, INVALID_READING)
                    .takeIf { it != INVALID_READING },
                legacyChargeCounterMicroAh = prefs.getLong(KEY_PREVIOUS_CHARGE_COUNTER_UAH, INVALID_READING)
                    .takeIf { it != INVALID_READING },
                legacyVoltageMillivolts = prefs.getInt(KEY_PREVIOUS_VOLTAGE_MV, -1).takeIf { it > 0 }
            )
        } finally {
            baselineDb.close()
        }
        val previousAt = persistedBaseline?.sampledAt ?: 0L
        val previousCurrent = persistedBaseline?.currentMicroAmps
        val previousCharge = persistedBaseline?.chargeCounterMicroAh
        val previousVoltage = persistedBaseline?.voltageMillivolts
        val previousPlugged = prefs.getBoolean(KEY_PREVIOUS_PLUGGED, false)

        // A fresh baseline starts a new attribution period. Re-arm only sessions that are still
        // open (never completed history), including when the first reading happens while charging.
        if (previousAt <= 0L) prepareOpenSessionsForSampling(context)

        // Connection state determines whether the phone is externally powered. Do not infer
        // charging from current polarity: some fuel gauges report positive while discharging
        // and negative while charging. Current magnitude is handled by integrateCurrent().
        // Always advance the baseline while externally powered; no charging interval is
        // allocated to foreground apps.
        if (reading.plugged) {
            persistBaselineAndCoverage(
                context, prefs, now, reading, now, now,
                "CHARGING"
            )
            resolveCompletedSessions(context, now)
            BatteryTrackingPrefs.setLastStatus(context, "Charging detected. App discharge estimates are paused until the phone is unplugged.")
            notifyUsageUi(context)
            return
        }

        // Do not allocate the final charging-to-unplugged interval as battery drain. The first
        // unplugged reading establishes a clean discharge baseline; estimation resumes next sample.
        if (previousPlugged) {
            persistBaselineAndCoverage(context, prefs, now, reading, now, now, "UNPLUGGED_BASELINE")
            resolveCompletedSessions(context, now)
            BatteryTrackingPrefs.setLastStatus(context, "Phone unplugged. A fresh discharge baseline was saved; estimates will resume with the next sample.")
            notifyUsageUi(context)
            return
        }

        if (previousAt <= 0L) {
            persistBaselineAndCoverage(
                context, prefs, now, reading, now, now,
                if (reading.currentMicroAmps != null || reading.chargeCounterMicroAh != null) "AVAILABLE" else "UNAVAILABLE"
            )
            // The first sample establishes a baseline; it cannot estimate an earlier interval.
            resolveCompletedSessions(context, now)
            val status = when {
                reading.currentMicroAmps != null -> "Battery-current baseline saved. Per-app estimates will appear as foreground sessions are sampled."
                reading.chargeCounterMicroAh != null -> "Current sensor unavailable; using battery charge-counter changes where supported."
                else -> "This device does not expose a usable battery-current or charge-counter reading to Android. Per-app mAh estimates are unavailable."
            }
            BatteryTrackingPrefs.setLastStatus(context, status)
            notifyUsageUi(context)
            return
        }

        val elapsed = now - previousAt
        val maxIntegrationGapMs = maxOf(
            DEFAULT_MAX_INTEGRATION_GAP_MS,
            BatterySamplingPrefs.intervalMillis(context) * 2L
        )
        if (elapsed <= 0L || elapsed > maxIntegrationGapMs) {
            // Do not smear a long sleep/Doze interval over whichever app happens to be open now.
            // The gap diagnostic and replacement baseline commit together, so retries cannot
            // repeatedly increment the same interruption while leaving an old baseline behind.
            persistBaselineAndCoverage(context, prefs, now, reading, previousAt, now, "GAP")
            // The unobserved interval must not be presented as a zero-mAh estimate.
            resolveCompletedSessions(context, now)
            BatteryTrackingPrefs.setLastStatus(context, "Sampling baseline refreshed after a long gap. New estimates will resume with the next sample.")
            notifyUsageUi(context)
            return
        }

        val currentEstimateMah = integrateCurrent(previousCurrent, reading.currentMicroAmps, elapsed)
            ?.takeIf { it > 0.00001 }
        val chargeCounterEstimateMah = integrateChargeCounter(previousCharge, reading.chargeCounterMicroAh)
        val usedCurrentSensor = currentEstimateMah != null
        val consumedMah = currentEstimateMah ?: chargeCounterEstimateMah
        // Joules must use the same measurement method selected for mAh in this interval.
        // If current integration supplied mAh, integrate current × voltage. Otherwise use the
        // charge-counter delta and the two endpoint voltages, when that supplied mAh.
        val currentEstimateJoules = if (currentEstimateMah != null) {
            integrateCurrentEnergy(
                previousCurrent, reading.currentMicroAmps, previousVoltage, reading.voltageMillivolts, elapsed
            )
        } else null
        val counterEstimateJoules = if (currentEstimateMah == null && chargeCounterEstimateMah != null) {
            integrateChargeCounterEnergy(chargeCounterEstimateMah, previousVoltage, reading.voltageMillivolts)
        } else null
        val consumedJoules = currentEstimateJoules ?: counterEstimateJoules

        // Reuse one database helper/connection for both health coverage and any hourly mAh write.
        var shouldScheduleCompaction = false
        UsageCompactionMutex.lock.lock()
        try {
            val db = UsageAnalyticsDb(context)
            try {
                val batteryReadingAvailable = reading.currentMicroAmps != null || reading.chargeCounterMicroAh != null
                // The database transaction allocates each local-hour slice against that same
                // slice's device discharge, normalizing overlapping app sessions before writes.
                val foregroundPackages = if (consumedMah != null && consumedMah > 0.00001) {
                    db.appForegroundOverlapsBetween(previousAt, now, now).keys
                } else emptySet()
                // Commit the interval ledger, per-hour mAh and session-resolution state together.
                // An empty candidate-package set is still a completed interval when the hardware reading was
                // valid but no foreground app could receive a positive discharge allocation.
                shouldScheduleCompaction = db.storeForegroundBatteryDeltas(
                    foregroundPackages,
                    now,
                    if (usedCurrentSensor) "BATTERY_CURRENT_AVERAGE_OR_NOW" else "CHARGE_COUNTER_DELTA_FALLBACK",
                    if (usedCurrentSensor) 2 else 1,
                    intervalStartAt = previousAt,
                    // Resolve app-session retention only when this interval produced a positive
                    // per-app allocation. A readable device sensor without an attributable app
                    // estimate is still unavailable at the per-app level.
                    resolution = if (foregroundPackages.isNotEmpty()) "ATTRIBUTED" else "UNAVAILABLE",
                    batteryCoverageAvailable = batteryReadingAvailable,
                    batteryCoverageStatus = if (batteryReadingAvailable) "AVAILABLE" else "UNAVAILABLE",
                    totalDeviceDischargeMah = consumedMah,
                    totalDeviceDischargeJoules = consumedJoules,
                    nextBaselineCurrentMicroAmps = reading.currentMicroAmps,
                    nextBaselineChargeCounterMicroAh = reading.chargeCounterMicroAh,
                    nextBaselineVoltageMillivolts = reading.voltageMillivolts
                )
            } finally {
                db.close()
            }
        } finally {
            UsageCompactionMutex.lock.unlock()
        }

        // Sampling can happen every few seconds; enqueue only when this sample actually
        // resolved completed app sessions, not for every empty battery interval.
        if (shouldScheduleCompaction) {
            try { UsageCompactionScheduler.enqueueAfterSessionCompletion(context) } catch (_: Exception) { }
        }

        mirrorBaselineToPreferences(prefs, now, reading)
        val status = when {
            usedCurrentSensor -> "Recording foreground-attributed estimates from Android battery-current readings. Values include device overhead while each app is foreground."
            chargeCounterEstimateMah != null -> "Recording approximate estimates from battery charge-counter changes. Hardware resolution may limit accuracy."
            else -> "No usable battery-current or charge-counter reading is available from this device."
        }
        BatteryTrackingPrefs.setLastStatus(context, status)
        notifyUsageUi(context)
    }

    private fun resolveCompletedSessions(context: Context, throughAt: Long) {
        var changed = false
        UsageCompactionMutex.lock.lock()
        try {
            val db = UsageAnalyticsDb(context)
            try {
                changed = db.resolveCompletedAppSessions(throughAt, "UNAVAILABLE") > 0
            } finally {
                db.close()
            }
        } finally {
            UsageCompactionMutex.lock.unlock()
        }
        if (changed) {
            try { UsageCompactionScheduler.enqueueAfterSessionCompletion(context) } catch (_: Exception) { }
        }
    }

    private fun isUsableCurrent(value: Long): Boolean =
        value != INVALID_READING && value != 0L && abs(value) <= MAX_REASONABLE_DISCHARGE_UA

    /** Trapezoidal integration: |µA| × ms / 3,600,000,000 = mAh.
     * Fuel-gauge current polarity is manufacturer-dependent, so the session state decides
     * charge direction and the magnitude is used for the amount of battery movement.
     */
    private fun integrateCurrent(previousUa: Long?, currentUa: Long?, elapsedMs: Long): Double? {
        if (previousUa == null || currentUa == null || elapsedMs <= 0L) return null
        if (!isUsableCurrent(previousUa) || !isUsableCurrent(currentUa)) return null
        val meanCurrentMagnitudeUa = (abs(previousUa).toDouble() + abs(currentUa).toDouble()) / 2.0
        if (!meanCurrentMagnitudeUa.isFinite() || meanCurrentMagnitudeUa <= 0.0) return null
        return (meanCurrentMagnitudeUa * elapsedMs.toDouble() / 3_600_000_000.0)
            .takeIf { it.isFinite() && it > 0.0 }
    }

    /** Trapezoidal integration of whole-device electrical power over this exact discharge interval. */
    private fun integrateCurrentEnergy(
        previousUa: Long?, currentUa: Long?, previousMv: Int?, currentMv: Int?, elapsedMs: Long
    ): Double? {
        if (previousUa == null || currentUa == null || previousMv == null || currentMv == null || elapsedMs <= 0L) return null
        if (!isUsableCurrent(previousUa) || !isUsableCurrent(currentUa)) return null
        if (previousMv !in 2500..5000 || currentMv !in 2500..5000) return null
        val p0 = abs(previousUa).toDouble() / 1_000_000.0 * previousMv.toDouble() / 1000.0
        val p1 = abs(currentUa).toDouble() / 1_000_000.0 * currentMv.toDouble() / 1000.0
        val energy = ((p0 + p1) / 2.0) * (elapsedMs.toDouble() / 1000.0)
        return energy.takeIf { it.isFinite() && it > 0.0 && it <= 250_000.0 }
    }

    /** Charge-counter fallback: convert the interval charge using endpoint-average battery voltage. */
    private fun integrateChargeCounterEnergy(mah: Double, previousMv: Int?, currentMv: Int?): Double? {
        if (previousMv == null || currentMv == null || previousMv !in 2500..5000 || currentMv !in 2500..5000) return null
        val averageVolts = (previousMv.toDouble() + currentMv.toDouble()) / 2000.0
        val joules = 3.6 * mah * averageVolts
        return joules.takeIf { it.isFinite() && it > 0.0 && it <= 250_000.0 }
    }

    /** Charge counter is a device-wide fallback; it commonly has coarser resolution than current. */
    private fun integrateChargeCounter(previousUah: Long?, currentUah: Long?): Double? {
        if (previousUah == null || currentUah == null || previousUah <= currentUah) return null
        val delta = (previousUah - currentUah).toDouble() / 1000.0
        return delta.takeIf { it.isFinite() && it > 0.0 && it <= 200.0 }
    }

    /**
     * Stores a non-integrated sample outcome and its new baseline atomically in SQLite. The
     * preference values are updated only as a compatibility mirror after the DB commit.
     */
    private fun persistBaselineAndCoverage(
        context: Context,
        prefs: android.content.SharedPreferences,
        sampledAt: Long,
        reading: BatteryReading,
        coverageStartAt: Long,
        coverageEndAt: Long,
        coverageStatus: String
    ) {
        UsageCompactionMutex.lock.lock()
        try {
            val db = UsageAnalyticsDb(context)
            try {
                db.saveBatterySamplingBaselineAndCoverage(
                    sampledAt = sampledAt,
                    currentMicroAmps = reading.currentMicroAmps,
                    chargeCounterMicroAh = reading.chargeCounterMicroAh,
                    coverageStartAt = coverageStartAt,
                    coverageEndAt = coverageEndAt,
                    coverageAvailable = reading.currentMicroAmps != null || reading.chargeCounterMicroAh != null,
                    coverageStatus = coverageStatus,
                    voltageMillivolts = reading.voltageMillivolts
                )
            } finally {
                db.close()
            }
        } finally {
            UsageCompactionMutex.lock.unlock()
        }
        mirrorBaselineToPreferences(prefs, sampledAt, reading)
    }

    private fun mirrorBaselineToPreferences(
        prefs: android.content.SharedPreferences,
        sampledAt: Long,
        reading: BatteryReading
    ) {
        // SQLite is authoritative. This mirror supports rollback to the previous app version;
        // a missed mirror write cannot move the collector's baseline backwards.
        check(prefs.edit()
            .putLong(KEY_PREVIOUS_SAMPLE_AT, sampledAt)
            .putLong(KEY_PREVIOUS_CURRENT_UA, reading.currentMicroAmps ?: INVALID_READING)
            .putLong(KEY_PREVIOUS_CHARGE_COUNTER_UAH, reading.chargeCounterMicroAh ?: INVALID_READING)
            .putInt(KEY_PREVIOUS_VOLTAGE_MV, reading.voltageMillivolts ?: -1)
            .putBoolean(KEY_PREVIOUS_PLUGGED, reading.plugged)
            .putLong(BatteryTrackingPrefs.KEY_LAST_SAMPLE, sampledAt)
            .commit()) { "Could not mirror battery sampling baseline" }
    }

    internal fun legacyBaselineTime(context: Context): Long = context
        .getSharedPreferences(BatteryTrackingPrefs.FILE, Context.MODE_PRIVATE)
        .getLong(KEY_PREVIOUS_SAMPLE_AT, 0L)

    internal fun clearLegacyBaselinePreferences(context: Context) {
        check(context.getSharedPreferences(BatteryTrackingPrefs.FILE, Context.MODE_PRIVATE).edit()
            .remove(KEY_PREVIOUS_SAMPLE_AT)
            .remove(KEY_PREVIOUS_CURRENT_UA)
            .remove(KEY_PREVIOUS_CHARGE_COUNTER_UAH)
            .remove(KEY_PREVIOUS_VOLTAGE_MV)
            .remove(KEY_PREVIOUS_PLUGGED)
            .remove(KEY_LAST_ATTEMPT)
            .putLong(BatteryTrackingPrefs.KEY_LAST_SAMPLE, 0L)
            .commit()) { "Could not clear legacy battery baseline preferences" }
    }

    /** Starts a new measurement interval but preserves all previously collected per-app history. */
    fun resetTrackingBaseline(context: Context) {
        val appContext = context.applicationContext
        UsageCompactionMutex.lock.lock()
        try {
            val db = UsageAnalyticsDb(appContext)
            try { db.resetBatterySamplingState() } finally { db.close() }
        } finally {
            UsageCompactionMutex.lock.unlock()
        }
        clearLegacyBaselinePreferences(appContext)
        BatteryTrackingPrefs.setLastStatus(context, "No special permissions required. Waiting for the first battery-current sample.")
    }

    private fun prepareOpenSessionsForSampling(context: Context) {
        UsageCompactionMutex.lock.lock()
        try {
            val db = UsageAnalyticsDb(context)
            try { db.prepareOpenAppSessionsForBatterySampling() } finally { db.close() }
        } finally {
            UsageCompactionMutex.lock.unlock()
        }
    }

    private fun notifyUsageUi(context: Context) {
        context.sendBroadcast(Intent(UsageTrackingService.ACTION_USAGE_REFRESH).setPackage(context.packageName))
    }
}

object BatteryTrackingPrefs {
    internal const val FILE = "battery_tracking_settings"
    internal const val KEY_LAST_SAMPLE = "last_battery_stats_sample"
    private const val KEY_ENABLED = "battery_tracking_enabled"
    private const val KEY_STATUS = "battery_tracking_status"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun lastStatus(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_STATUS, "").orEmpty()

    fun setLastStatus(context: Context, status: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_STATUS, status).apply()
    }

    fun lastSampleTime(context: Context): Long =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong(KEY_LAST_SAMPLE, 0L)
}


/** User-configurable cadence for requesting BatteryManager current readings. */
object BatterySamplingPrefs {
    private const val KEY_INTERVAL_SECONDS = "battery_sample_interval_seconds"
    const val DEFAULT_SECONDS = 1
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 60

    fun seconds(context: Context): Int = context
        .getSharedPreferences(BatteryTrackingPrefs.FILE, Context.MODE_PRIVATE)
        .getInt(KEY_INTERVAL_SECONDS, DEFAULT_SECONDS)
        .coerceIn(MIN_SECONDS, MAX_SECONDS)

    fun intervalMillis(context: Context): Long = seconds(context) * 1_000L

    fun setSeconds(context: Context, seconds: Int) {
        context.getSharedPreferences(BatteryTrackingPrefs.FILE, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_INTERVAL_SECONDS, seconds.coerceIn(MIN_SECONDS, MAX_SECONDS))
            .apply()
    }
}

fun formatBatteryMah(value: Double): String =
    String.format(java.util.Locale.getDefault(), "%.1f", value.coerceAtLeast(0.0))

fun formatBatteryAverageMa(consumedMah: Double, batteryAttributionMillis: Long): String? {
    if (consumedMah <= 0.0 || batteryAttributionMillis <= 0L) return null
    val hours = batteryAttributionMillis.toDouble() / 3_600_000.0
    if (hours <= 0.0) return null
    return String.format(java.util.Locale.getDefault(), "%.0f", consumedMah / hours)
}

/** Compact permanent-energy display; source values remain stored as Joules. */
fun formatBatteryEnergy(joules: Double): String {
    val value = joules.coerceAtLeast(0.0)
    val locale = java.util.Locale.getDefault()
    return when {
        value >= 3_600_000.0 -> String.format(locale, "%.2f kWh", value / 3_600_000.0)
        value >= 3_600.0 -> String.format(locale, "%.2f Wh", value / 3_600.0)
        value >= 1_000.0 -> String.format(locale, "%.2f kJ", value / 1_000.0)
        else -> String.format(locale, "%.0f J", value)
    }
}

fun formatBatteryAveragePower(consumedJoules: Double, attributionMillis: Long): String? {
    if (consumedJoules <= 0.0 || attributionMillis <= 0L) return null
    val watts = consumedJoules / (attributionMillis.toDouble() / 1000.0)
    if (!watts.isFinite() || watts <= 0.0) return null
    return if (watts >= 1000.0) String.format(java.util.Locale.getDefault(), "%.2f kW", watts / 1000.0)
    else String.format(java.util.Locale.getDefault(), "%.2f W", watts)
}

@Suppress("UNUSED_PARAMETER")
fun batteryConfidenceLabel(averageConfidence: Double): String = "estimated device-drain attribution"
