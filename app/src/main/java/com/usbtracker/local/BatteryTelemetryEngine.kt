package com.usbtracker.local

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.os.Process
import kotlin.math.abs

/**
 * The single battery-sensor read path used by the live monitor, session recorder and
 * app-attribution collector. BatteryManager properties are polled; this class cannot make
 * hardware expose fresher values than the fuel-gauge itself provides.
 */
data class BatteryTelemetry(
    val sampledAt: Long,
    val elapsedRealtimeMs: Long,
    val level: Int,
    val status: Int,
    val plugged: Boolean,
    val source: String,
    val currentMicroAmps: Long?,
    val currentSource: String?,
    val chargeCounterMicroAh: Long?,
    val temperatureTenths: Int?,
    val voltageMv: Int?,
    val cycleCount: Int? = null
) {
    val currentMa: Double? get() = currentMicroAmps?.div(1000.0)
    val voltageV: Double? get() = voltageMv?.div(1000.0)
    val temperatureC: Double? get() = temperatureTenths?.div(10.0)
    val chargeCounterMah: Double? get() = chargeCounterMicroAh?.div(1000.0)
    val powerW: Double? get() {
        val amps = currentMa ?: return null
        val volts = voltageV ?: return null
        return (abs(amps) * volts / 1000.0).takeIf { it.isFinite() && it > 0.0 }
    }
}

object BatteryTelemetryEngine {
    private const val INVALID = Long.MIN_VALUE
    private const val MAX_CURRENT_UA = 10_000_000L
    private const val MIN_READ_SPACING_MS = 250L

    @Volatile private var latestReading: BatteryTelemetry? = null
    private var checkedProcess = false

    /** Reads once, caches the result and sends that exact object to the permanent session recorder. */
    @Synchronized
    fun sample(
        context: Context,
        now: Long = System.currentTimeMillis(),
        pluggedOverride: Boolean? = null,
        forceRead: Boolean = false
    ): BatteryTelemetry? {
        val app = context.applicationContext
        checkCollectorProcess(app)
        val cached = latestReading
        if (!forceRead && cached != null && now >= cached.sampledAt && now - cached.sampledAt < MIN_READ_SPACING_MS &&
            (pluggedOverride == null || cached.plugged == pluggedOverride)) {
            return cached
        }
        // An explicit plug/unplug event bypasses the short cache so status, source and the
        // transition baseline come from a fresh sticky battery snapshot as well.
        val batteryIntent = try {
            app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) { null } ?: return null
        val rawLevel = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (rawLevel < 0) return null

        val manager = app.getSystemService(BatteryManager::class.java)
        fun property(id: Int): Long? = try {
            manager?.getLongProperty(id)?.takeIf { it != INVALID }
        } catch (_: Exception) { null }
        fun usableCurrent(value: Long?): Long? = value?.takeIf { it != 0L && abs(it) <= MAX_CURRENT_UA }

        val average = usableCurrent(property(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE))
        val instant = if (average == null) usableCurrent(property(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)) else null
        val current = average ?: instant
        val counter = property(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0L }
        val pluggedValue = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val source = when {
            (pluggedValue and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> "USB"
            (pluggedValue and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> "AC"
            (pluggedValue and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> "Wireless"
            pluggedValue != 0 -> "External power"
            else -> "Battery"
        }
        val reading = BatteryTelemetry(
            sampledAt = now,
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            level = (rawLevel * 100f / scale).toInt().coerceIn(0, 100),
            status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
            plugged = pluggedOverride ?: (pluggedValue != 0),
            source = if (pluggedOverride == false) "Battery" else if (pluggedOverride == true && source == "Battery") "External power" else source,
            currentMicroAmps = current,
            currentSource = when {
                average != null -> "Average-current sensor"
                instant != null -> "Instant-current sensor"
                else -> null
            },
            chargeCounterMicroAh = counter,
            temperatureTenths = batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1).takeIf { it >= 0 },
            voltageMv = batteryIntent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1).takeIf { it > 0 },
            cycleCount = if (Build.VERSION.SDK_INT >= 34) batteryIntent.getIntExtra("android.os.extra.CYCLE_COUNT", -1).takeIf { it >= 0 } else null
        )
        latestReading = reading
        BatteryHealth.acceptTelemetry(app, reading)
        return reading
    }

    private fun checkCollectorProcess(context: Context) {
        if (checkedProcess) return
        val prefs = context.getSharedPreferences("battery_health_settings", Context.MODE_PRIVATE)
        val currentPid = Process.myPid()
        val oldPid = prefs.getInt("battery_telemetry_pid", -1)
        if (oldPid > 0 && oldPid != currentPid) {
            // The prior collector process vanished. Close any open session at its last trusted
            // sample; do not extend it across an unobserved process/reboot interval.
            BatteryHealth.markActiveSessionsInterrupted(context)
        }
        prefs.edit().putInt("battery_telemetry_pid", currentPid).commit()
        checkedProcess = true
    }

    /** Cached only: UI refreshes never trigger another hardware read. */
    fun latest(): BatteryTelemetry? = latestReading

    fun forgetCachedValue() { latestReading = null }
}

/** Session-history sampling continues even when per-app attribution has been switched off. */
object BatterySessionCapturePrefs {
    private const val KEY_ENABLED = "battery_session_capture_enabled"
    fun isEnabled(context: Context): Boolean = context
        .getSharedPreferences("battery_health_settings", Context.MODE_PRIVATE)
        .getBoolean(KEY_ENABLED, true)
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("battery_health_settings", Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}
