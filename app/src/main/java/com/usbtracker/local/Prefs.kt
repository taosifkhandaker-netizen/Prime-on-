package com.usbtracker.local

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

object Prefs {
    private const val FILE = "usb_counter_settings"
    private const val KEY_MONITORING = "monitoring_enabled"
    private const val KEY_SERVICE_ALIVE = "service_alive"
    private const val KEY_AUTO_RECOVERY = "auto_recovery_enabled"

    fun isMonitoringEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_MONITORING, false)

    fun setMonitoringEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MONITORING, enabled).apply()
    }

    fun isAutoRecoveryEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_RECOVERY, true)

    fun setAutoRecoveryEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_RECOVERY, enabled).apply()
    }

    fun isServiceAlive(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_SERVICE_ALIVE, false)

    fun setServiceAlive(context: Context, alive: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SERVICE_ALIVE, alive).apply()
    }
}

/** Settings for the optional floating foreground-app timer overlay. */
object FloatingTimerPrefs {
    private const val FILE = "floating_timer_settings"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SIZE_SP = "size_sp"
    private const val KEY_OPACITY = "opacity_percent"
    private const val KEY_TEXT_COLOR = "text_color_argb"
    private const val KEY_BACKGROUND_COLOR = "background_color_argb"
    private const val KEY_FILL_BACKGROUND = "fill_background"
    private const val KEY_X = "position_x"
    private const val KEY_Y = "position_y"
    private const val KEY_ALIVE = "service_alive"
    private const val KEY_HEARTBEAT_AT = "service_heartbeat_at"
    private const val KEY_OVERLAY_HEARTBEAT_AT = "overlay_heartbeat_at"
    private const val KEY_DISPLAY_MODE = "display_mode"
    private const val KEY_TAP_PREVIEW_ENABLED = "tap_preview_enabled"
    private const val KEY_TAP_PREVIEW_MODE = "tap_preview_mode"
    private const val KEY_TAP_PREVIEW_SECONDS = "tap_preview_seconds"
    private const val KEY_MODE1_ROW1 = "mode1_row1_info"
    private const val KEY_MODE1_ROW2 = "mode1_row2_info"
    private const val KEY_MODE1_ROW3 = "mode1_row3_info"
    private const val KEY_MODE1_ROW4 = "mode1_row4_info"
    private const val KEY_MODE2_ROW1 = "mode2_row1_info"
    private const val KEY_MODE2_ROW2 = "mode2_row2_info"
    private const val KEY_MODE2_ROW3 = "mode2_row3_info"
    private const val KEY_MODE2_ROW4 = "mode2_row4_info"
    private const val KEY_TIME_FORMAT = "time_format"
    private const val KEY_REDUCTION_ENABLED = "reduction_enabled"
    private const val KEY_REDUCTION_BASELINE_MAH = "reduction_baseline_mah"
    private const val KEY_REDUCTION_DATE = "reduction_date" // Legacy v2.6.21 compatibility.
    private const val KEY_MAH_METER_ENABLED = "mah_meter_enabled"
    private const val KEY_MAH_METER_ACTIVE = "mah_meter_active"
    private const val KEY_MAH_METER_BASELINE_SCREEN = "mah_meter_baseline_screen_ms"
    private const val KEY_MAH_METER_BASELINE_MAH = "mah_meter_baseline_mah"
    private const val KEY_MAH_METER_BASELINE_JOULES = "mah_meter_baseline_joules"
    private const val KEY_MAH_METER_BASELINE_ATTRIBUTION_MS = "mah_meter_baseline_attribution_ms"
    private const val KEY_MAH_METER_BASELINE_AT = "mah_meter_baseline_at_ms"
    private const val KEY_MAH_METER_DATE = "mah_meter_date"
    private const val KEY_MAH_METER_PREVIOUS_MODE = "mah_meter_previous_mode_second"
    private const val KEY_DISCHARGE_SESSION_METER_ENABLED = "discharge_session_meter_enabled"
    private const val KEY_LAST_BASE_MODE_SECOND = "last_base_mode_second"
    private val visiblePrimeOnActivities = java.util.WeakHashMap<Any, Unit>()

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply() }
    fun sizeSp(context: Context): Int = prefs(context).getInt(KEY_SIZE_SP, 14).coerceIn(5, 22)
    fun setSizeSp(context: Context, value: Int) { prefs(context).edit().putInt(KEY_SIZE_SP, value.coerceIn(5, 22)).apply() }
    // Process-local and identity-aware: any Prime ON Activity in the foreground makes the
    // timer pass touches through. Weak keys avoid retaining finished Activity instances.
    @Synchronized fun isMainUiVisible(context: Context): Boolean = visiblePrimeOnActivities.isNotEmpty()
    @Synchronized fun setMainUiVisible(activity: Any, visible: Boolean) {
        if (visible) visiblePrimeOnActivities[activity] = Unit else visiblePrimeOnActivities.remove(activity)
    }
    fun opacity(context: Context): Int = prefs(context).getInt(KEY_OPACITY, 82).coerceIn(15, 100)
    fun setOpacity(context: Context, value: Int) { prefs(context).edit().putInt(KEY_OPACITY, value.coerceIn(15, 100)).apply() }
    fun textColor(context: Context): Int = prefs(context).getInt(KEY_TEXT_COLOR, 0xFF_EF_F6_FF.toInt())
    fun setTextColor(context: Context, value: Int) { prefs(context).edit().putInt(KEY_TEXT_COLOR, value).apply() }
    fun backgroundColor(context: Context): Int = prefs(context).getInt(KEY_BACKGROUND_COLOR, 0xFF_0C_1A_26.toInt())
    fun setBackgroundColor(context: Context, value: Int) { prefs(context).edit().putInt(KEY_BACKGROUND_COLOR, value).apply() }
    fun isBackgroundFillEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_FILL_BACKGROUND, true)
    fun setBackgroundFillEnabled(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY_FILL_BACKGROUND, enabled).apply() }
    fun x(context: Context): Int = prefs(context).getInt(KEY_X, -1)
    fun y(context: Context): Int = prefs(context).getInt(KEY_Y, -1)
    fun setPosition(context: Context, x: Int, y: Int) { prefs(context).edit().putInt(KEY_X, x).putInt(KEY_Y, y).apply() }
    fun isServiceAlive(context: Context): Boolean = prefs(context).getBoolean(KEY_ALIVE, false)
    fun setServiceAlive(context: Context, alive: Boolean) {
        val edit = prefs(context).edit().putBoolean(KEY_ALIVE, alive)
        if (!alive) edit.putLong(KEY_HEARTBEAT_AT, 0L).putLong(KEY_OVERLAY_HEARTBEAT_AT, 0L)
        edit.apply()
    }
    /** Timestamp heartbeat used to detect stale saved state after process death. */
    fun updateServiceHeartbeat(context: Context, atMillis: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_HEARTBEAT_AT, atMillis).apply()
    }
    fun isServiceHeartbeatFresh(context: Context, maxAgeMillis: Long = 30_000L): Boolean {
        val heartbeat = prefs(context).getLong(KEY_HEARTBEAT_AT, 0L)
        val age = System.currentTimeMillis() - heartbeat
        return isServiceAlive(context) && heartbeat > 0L && age in 0..maxAgeMillis
    }
    /** Heartbeat written only while the WindowManager overlay is actually attached. */
    fun updateOverlayHeartbeat(context: Context, atMillis: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_OVERLAY_HEARTBEAT_AT, atMillis).apply()
    }
    fun clearOverlayHeartbeat(context: Context) {
        prefs(context).edit().putLong(KEY_OVERLAY_HEARTBEAT_AT, 0L).apply()
    }
    fun isOverlayHeartbeatFresh(context: Context, maxAgeMillis: Long = 45_000L): Boolean {
        val heartbeat = prefs(context).getLong(KEY_OVERLAY_HEARTBEAT_AT, 0L)
        val age = System.currentTimeMillis() - heartbeat
        return isEnabled(context) && isServiceAlive(context) && heartbeat > 0L && age in 0..maxAgeMillis
    }
    /** First floating-timer mode: shown by default after the service starts. */
    fun displayMode(context: Context): String {
        return when (prefs(context).getString(KEY_DISPLAY_MODE, MODE_APP_DAY)) {
            "DAY", MODE_APP_DAY -> MODE_APP_DAY // DAY keeps settings from older versions compatible.
            MODE_SESSION -> MODE_SESSION
            MODE_TOTAL_DAY -> MODE_TOTAL_DAY
            else -> MODE_APP_DAY
        }
    }
    fun setDisplayMode(context: Context, mode: String) {
        val safe = if (mode in setOf(MODE_APP_DAY, MODE_SESSION, MODE_TOTAL_DAY)) mode else MODE_APP_DAY
        prefs(context).edit().putString(KEY_DISPLAY_MODE, safe).apply()
    }
    // Legacy preference readers retained so backups created by older versions remain compatible.
    fun isTapPreviewEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_TAP_PREVIEW_ENABLED, true)
    fun setTapPreviewEnabled(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY_TAP_PREVIEW_ENABLED, enabled).apply() }
    /** Stored in the legacy preview-mode key so existing backups retain the second selected mode. */
    fun tapPreviewMode(context: Context): String {
        val storedMode = when (prefs(context).getString(KEY_TAP_PREVIEW_MODE, MODE_TOTAL_DAY)) {
            MODE_APP_DAY -> MODE_APP_DAY
            MODE_SESSION -> MODE_SESSION
            else -> MODE_TOTAL_DAY
        }
        // Older releases allowed both selectors to point at the same mode. Normalize such pairs
        // so a tap always changes the metric instead of appearing to do nothing.
        if (storedMode == displayMode(context)) {
            val replacement = when (storedMode) {
                MODE_APP_DAY -> MODE_TOTAL_DAY
                MODE_SESSION, MODE_TOTAL_DAY -> MODE_APP_DAY
                else -> MODE_APP_DAY
            }
            setTapPreviewMode(context, replacement)
            return replacement
        }
        return storedMode
    }
    fun setTapPreviewMode(context: Context, mode: String) {
        val safe = if (mode in setOf(MODE_APP_DAY, MODE_SESSION, MODE_TOTAL_DAY)) mode else MODE_TOTAL_DAY
        prefs(context).edit().putString(KEY_TAP_PREVIEW_MODE, safe).apply()
    }
    fun tapPreviewSeconds(context: Context): Int = prefs(context).getInt(KEY_TAP_PREVIEW_SECONDS, 5).coerceIn(1, 60)
    fun setTapPreviewSeconds(context: Context, seconds: Int) { prefs(context).edit().putInt(KEY_TAP_PREVIEW_SECONDS, seconds.coerceIn(1, 60)).apply() }

    /** Each display mode has four independently optional information rows. Existing mode choices
     * are migrated lazily into row 1; the added third and fourth rows default to empty. */
    fun mode1Row1(context: Context): String = readInfo(
        context, KEY_MODE1_ROW1, legacyModeToInfo(displayMode(context))
    )
    fun mode1Row2(context: Context): String = readInfo(context, KEY_MODE1_ROW2, INFO_NONE)
    fun mode2Row1(context: Context): String = readInfo(
        context, KEY_MODE2_ROW1, legacyModeToInfo(tapPreviewMode(context))
    )
    fun mode1Row3(context: Context): String = readInfo(context, KEY_MODE1_ROW3, INFO_NONE)
    fun mode1Row4(context: Context): String = readInfo(context, KEY_MODE1_ROW4, INFO_NONE)
    fun mode2Row2(context: Context): String = readInfo(context, KEY_MODE2_ROW2, INFO_NONE)
    fun mode2Row3(context: Context): String = readInfo(context, KEY_MODE2_ROW3, INFO_NONE)
    fun mode2Row4(context: Context): String = readInfo(context, KEY_MODE2_ROW4, INFO_NONE)

    fun setMode1Row1(context: Context, value: String) = saveInfo(context, KEY_MODE1_ROW1, value)
    fun setMode1Row2(context: Context, value: String) = saveInfo(context, KEY_MODE1_ROW2, value)
    fun setMode1Row3(context: Context, value: String) = saveInfo(context, KEY_MODE1_ROW3, value)
    fun setMode1Row4(context: Context, value: String) = saveInfo(context, KEY_MODE1_ROW4, value)
    fun setMode2Row1(context: Context, value: String) = saveInfo(context, KEY_MODE2_ROW1, value)
    fun setMode2Row2(context: Context, value: String) = saveInfo(context, KEY_MODE2_ROW2, value)
    fun setMode2Row3(context: Context, value: String) = saveInfo(context, KEY_MODE2_ROW3, value)
    fun setMode2Row4(context: Context, value: String) = saveInfo(context, KEY_MODE2_ROW4, value)

    /** Floating timer duration format. Defaults to the explicit hours:minutes:seconds format. */
    fun timeFormat(context: Context): String = when (prefs(context).getString(KEY_TIME_FORMAT, TIME_FORMAT_HMS)) {
        TIME_FORMAT_HYBRID -> TIME_FORMAT_HYBRID
        else -> TIME_FORMAT_HMS
    }

    fun setTimeFormat(context: Context, format: String) {
        val safe = if (format == TIME_FORMAT_HYBRID) TIME_FORMAT_HYBRID else TIME_FORMAT_HMS
        prefs(context).edit().putString(KEY_TIME_FORMAT, safe).apply()
    }

    fun isReductionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REDUCTION_ENABLED, false)

    /** Saves a fresh per-day baseline before enabling the display-only reduction. */
    fun enableReduction(context: Context, baselineMah: Double, dateKey: String): Boolean {
        if (!baselineMah.isFinite() || baselineMah < 0.0 || dateKey.isBlank()) return false
        return prefs(context).edit()
            .putBoolean(KEY_REDUCTION_ENABLED, true)
            .putString(KEY_REDUCTION_BASELINE_MAH, baselineMah.toString())
            .putString(KEY_REDUCTION_DATE, dateKey)
            .commit()
    }

    fun disableReduction(context: Context) {
        prefs(context).edit().putBoolean(KEY_REDUCTION_ENABLED, false).commit()
    }

    /**
     * Returns the display-only value. On a new local calendar day the baseline becomes zero,
     * while Reduction remains enabled. Actual database measurements are never modified.
     */
    fun reductionAdjustedMah(context: Context, actualMah: Double, dateKey: String): Double {
        val actual = actualMah.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        if (!isReductionEnabled(context)) return actual
        val current = prefs(context)
        val storedDate = current.getString(KEY_REDUCTION_DATE, null)
        if (storedDate != dateKey) {
            current.edit()
                .putString(KEY_REDUCTION_BASELINE_MAH, "0.0")
                .putString(KEY_REDUCTION_DATE, dateKey)
                .apply()
            return actual
        }
        val baseline = current.getString(KEY_REDUCTION_BASELINE_MAH, "0.0")
            ?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        return (actual - baseline).coerceAtLeast(0.0)
    }

    /** mAh Meter is a separate third overlay mode; its baselines never alter usage records. */
    fun isMahMeterEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_MAH_METER_ENABLED, false)

    /** Optional fourth floating-timer mode showing metrics from the active discharge session. */
    fun isDischargeSessionMeterEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DISCHARGE_SESSION_METER_ENABLED, false)

    fun setDischargeSessionMeterEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DISCHARGE_SESSION_METER_ENABLED, enabled).commit()
    }
    /** Mode 3 is available only while the feature is enabled and the hold gesture has activated it. */
    fun isMahMeterActive(context: Context): Boolean =
        isMahMeterEnabled(context) && prefs(context).getBoolean(KEY_MAH_METER_ACTIVE, true)

    fun lastBaseModeSecond(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LAST_BASE_MODE_SECOND, false)

    fun setLastBaseModeSecond(context: Context, second: Boolean) {
        prefs(context).edit().putBoolean(KEY_LAST_BASE_MODE_SECOND, second).apply()
    }

    fun enableMahMeter(
        context: Context,
        screenOnMillis: Long,
        totalMah: Double,
        dateKey: String,
        previousSecondMode: Boolean,
        totalJoules: Double = 0.0,
        attributionMillis: Long = 0L
    ): Boolean {
        if (screenOnMillis < 0L || !totalMah.isFinite() || totalMah < 0.0 ||
            !totalJoules.isFinite() || totalJoules < 0.0 || attributionMillis < 0L || dateKey.isBlank()) return false
        return prefs(context).edit()
            .putBoolean(KEY_MAH_METER_ENABLED, true)
            // Enabling the setting makes Mode 3 available; a three-second hold activates it.
            .putBoolean(KEY_MAH_METER_ACTIVE, false)
            .putLong(KEY_MAH_METER_BASELINE_SCREEN, screenOnMillis)
            .putString(KEY_MAH_METER_BASELINE_MAH, totalMah.toString())
            .putString(KEY_MAH_METER_BASELINE_JOULES, totalJoules.toString())
            .putLong(KEY_MAH_METER_BASELINE_ATTRIBUTION_MS, attributionMillis)
            .putLong(KEY_MAH_METER_BASELINE_AT, System.currentTimeMillis())
            .putString(KEY_MAH_METER_DATE, dateKey)
            .putBoolean(KEY_MAH_METER_PREVIOUS_MODE, previousSecondMode)
            .commit()
    }

    fun startMahMeter(
        context: Context,
        screenOnMillis: Long,
        totalMah: Double,
        dateKey: String,
        previousSecondMode: Boolean,
        totalJoules: Double = 0.0,
        attributionMillis: Long = 0L,
        measurementStartMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isMahMeterEnabled(context)) return false
        if (screenOnMillis < 0L || !totalMah.isFinite() || totalMah < 0.0 ||
            !totalJoules.isFinite() || totalJoules < 0.0 || attributionMillis < 0L ||
            measurementStartMillis <= 0L || dateKey.isBlank()) return false
        return prefs(context).edit()
            .putBoolean(KEY_MAH_METER_ACTIVE, true)
            .putLong(KEY_MAH_METER_BASELINE_SCREEN, screenOnMillis)
            .putString(KEY_MAH_METER_BASELINE_MAH, totalMah.toString())
            .putString(KEY_MAH_METER_BASELINE_JOULES, totalJoules.toString())
            .putLong(KEY_MAH_METER_BASELINE_ATTRIBUTION_MS, attributionMillis)
            .putLong(KEY_MAH_METER_BASELINE_AT, measurementStartMillis)
            .putString(KEY_MAH_METER_DATE, dateKey)
            .putBoolean(KEY_MAH_METER_PREVIOUS_MODE, previousSecondMode)
            .commit()
    }

    /** Resets only the mAh Meter display baselines; it never changes the ON/OFF setting. */
    fun resetMahMeterBaselines(
        context: Context,
        screenOnMillis: Long,
        totalMah: Double,
        dateKey: String,
        previousSecondMode: Boolean,
        totalJoules: Double = 0.0,
        attributionMillis: Long = 0L,
        measurementStartMillis: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isMahMeterEnabled(context) || screenOnMillis < 0L || !totalMah.isFinite() || totalMah < 0.0 ||
            !totalJoules.isFinite() || totalJoules < 0.0 || attributionMillis < 0L ||
            measurementStartMillis <= 0L || dateKey.isBlank()) {
            return false
        }
        return prefs(context).edit()
            .putLong(KEY_MAH_METER_BASELINE_SCREEN, screenOnMillis)
            .putString(KEY_MAH_METER_BASELINE_MAH, totalMah.toString())
            .putString(KEY_MAH_METER_BASELINE_JOULES, totalJoules.toString())
            .putLong(KEY_MAH_METER_BASELINE_ATTRIBUTION_MS, attributionMillis)
            .putLong(KEY_MAH_METER_BASELINE_AT, measurementStartMillis)
            .putString(KEY_MAH_METER_DATE, dateKey)
            .putBoolean(KEY_MAH_METER_PREVIOUS_MODE, previousSecondMode)
            .commit()
    }

    fun stopMahMeter(context: Context) {
        prefs(context).edit().putBoolean(KEY_MAH_METER_ACTIVE, false).commit()
    }

    fun disableMahMeter(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_MAH_METER_ENABLED, false)
            .putBoolean(KEY_MAH_METER_ACTIVE, false)
            .commit()
    }

    fun mahMeterPreviousModeSecond(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MAH_METER_PREVIOUS_MODE, false)

    /** On local midnight, normalized Mode 3 baselines roll to the new local day. */
    private fun rollMahMeterDay(context: Context, dateKey: String) {
        val current = prefs(context)
        if (current.getString(KEY_MAH_METER_DATE, null) != dateKey) {
            val dayStartMillis = try {
                java.time.LocalDate.parse(dateKey)
                    .atStartOfDay(java.time.ZoneId.systemDefault())
                    .toInstant().toEpochMilli()
            } catch (_: Exception) {
                System.currentTimeMillis()
            }
            current.edit()
                .putLong(KEY_MAH_METER_BASELINE_SCREEN, 0L)
                .putString(KEY_MAH_METER_BASELINE_MAH, "0.0")
                .putString(KEY_MAH_METER_BASELINE_JOULES, "0.0")
                .putLong(KEY_MAH_METER_BASELINE_ATTRIBUTION_MS, 0L)
                .putLong(KEY_MAH_METER_BASELINE_AT, dayStartMillis)
                .putString(KEY_MAH_METER_DATE, dateKey)
                .commit()
        }
    }

    /**
     * Start timestamp for the Mode 3 whole-device screen-on energy window. Before midnight it
     * is the exact activation time; after local midnight the shared day roll moves it to 00:00.
     */
    fun mahMeterEnergyWindowStart(context: Context, nowMillis: Long): Long {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val dateKey = today.toString()
        rollMahMeterDay(context, dateKey)
        val dayStartMillis = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val current = prefs(context)
        // A V104.6.7 installation that upgrades while Mode 3 is already marked active has no
        // energy-window timestamp. Start a clean window now instead of counting energy from
        // before Mode 3 was activated in that older build.
        if (!current.contains(KEY_MAH_METER_BASELINE_AT)) {
            current.edit().putLong(KEY_MAH_METER_BASELINE_AT, nowMillis).commit()
        }
        val stored = current.getLong(KEY_MAH_METER_BASELINE_AT, nowMillis)
        return stored.coerceIn(dayStartMillis, nowMillis.coerceAtLeast(dayStartMillis))
    }

    fun mahMeterScreenOnDelta(context: Context, actualScreenOnMillis: Long, dateKey: String): Long {
        rollMahMeterDay(context, dateKey)
        val baseline = prefs(context).getLong(KEY_MAH_METER_BASELINE_SCREEN, 0L).coerceAtLeast(0L)
        return (actualScreenOnMillis.coerceAtLeast(0L) - baseline).coerceAtLeast(0L)
    }

    fun mahMeterMahDelta(context: Context, actualMah: Double, dateKey: String): Double {
        rollMahMeterDay(context, dateKey)
        val actual = actualMah.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        val baseline = prefs(context).getString(KEY_MAH_METER_BASELINE_MAH, "0.0")
            ?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        return (actual - baseline).coerceAtLeast(0.0)
    }

    /** Average power for only the energy and on-battery attribution accumulated after Mode 3 starts. */
    fun mahMeterAveragePowerDelta(
        context: Context,
        actualJoules: Double,
        actualAttributionMillis: Long,
        dateKey: String
    ): Double? {
        rollMahMeterDay(context, dateKey)
        if (!actualJoules.isFinite() || actualAttributionMillis < 0L) return null
        val current = prefs(context)
        val baselineJoules = current.getString(KEY_MAH_METER_BASELINE_JOULES, "0.0")
            ?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val baselineMillis = current.getLong(KEY_MAH_METER_BASELINE_ATTRIBUTION_MS, 0L).coerceAtLeast(0L)
        val joulesDelta = (actualJoules.coerceAtLeast(0.0) - baselineJoules).coerceAtLeast(0.0)
        val millisDelta = (actualAttributionMillis - baselineMillis).coerceAtLeast(0L)
        if (joulesDelta <= 0.000001 || millisDelta <= 0L) return null
        return (joulesDelta / (millisDelta / 1_000.0)).takeIf { it.isFinite() && it > 0.0 }
    }

    private fun readInfo(context: Context, key: String, fallback: String): String {
        val stored = prefs(context).getString(key, null) ?: return fallback
        return stored.takeIf { it in INFO_CHOICES } ?: fallback
    }

    private fun saveInfo(context: Context, key: String, value: String) {
        val safe = value.takeIf { it in INFO_CHOICES } ?: INFO_NONE
        prefs(context).edit().putString(key, safe).apply()
    }

    private fun legacyModeToInfo(mode: String): String = when (mode) {
        MODE_SESSION -> INFO_CURRENT_APP_SESSION
        MODE_TOTAL_DAY -> INFO_SCREEN_TIME_TODAY
        else -> INFO_CURRENT_APP_USAGE_TODAY
    }

    const val INFO_NONE = "NONE"
    const val INFO_SCREEN_TIME_TODAY = "SCREEN_TIME_TODAY"
    const val INFO_CURRENT_APP_USAGE_TODAY = "CURRENT_APP_USAGE_TODAY"
    const val INFO_CURRENT_APP_SESSION = "CURRENT_APP_SESSION"
    const val INFO_CURRENT_APP_NAME = "CURRENT_APP_NAME"
    const val INFO_TOTAL_APP_ATTRIBUTED_MAH_TODAY = "TOTAL_APP_ATTRIBUTED_MAH_TODAY"
    const val INFO_WHOLE_DEVICE_DISCHARGE_TODAY = "WHOLE_DEVICE_DISCHARGE_TODAY"
    const val INFO_CURRENT_APP_MAH_TODAY = "CURRENT_APP_MAH_TODAY"
    const val INFO_AVERAGE_TOTAL_POWER_TODAY = "AVERAGE_TOTAL_POWER_TODAY_W"
    const val INFO_CURRENT_APP_AVERAGE_POWER_TODAY = "CURRENT_APP_AVERAGE_POWER_TODAY_W"
    const val INFO_CURRENT_APP_AVERAGE_POWER_1M = "CURRENT_APP_AVERAGE_POWER_1M_W"
    const val INFO_CURRENT_APP_AVERAGE_POWER_5M = "CURRENT_APP_AVERAGE_POWER_5M_W"
    const val INFO_DEVICE_AVERAGE_POWER_1M = "DEVICE_AVERAGE_POWER_1M_W"
    const val INFO_DEVICE_AVERAGE_POWER_5M = "DEVICE_AVERAGE_POWER_5M_W"
    const val INFO_SCREEN_ON_REMAINING_TIME = "SCREEN_ON_REMAINING_TIME"
    const val INFO_CURRENT_APP_REMAINING_TIME = "CURRENT_APP_REMAINING_TIME"
    const val INFO_BATTERY_LEVEL = "BATTERY_LEVEL"
    const val INFO_BATTERY_TEMPERATURE = "BATTERY_TEMPERATURE"
    const val INFO_CHARGING_STATUS = "CHARGING_STATUS"
    private val INFO_CHOICES = setOf(
        INFO_NONE, INFO_SCREEN_TIME_TODAY, INFO_CURRENT_APP_USAGE_TODAY,
        INFO_CURRENT_APP_SESSION, INFO_CURRENT_APP_NAME,
        INFO_TOTAL_APP_ATTRIBUTED_MAH_TODAY, INFO_WHOLE_DEVICE_DISCHARGE_TODAY, INFO_CURRENT_APP_MAH_TODAY,
        INFO_AVERAGE_TOTAL_POWER_TODAY, INFO_CURRENT_APP_AVERAGE_POWER_TODAY,
        INFO_CURRENT_APP_AVERAGE_POWER_1M, INFO_CURRENT_APP_AVERAGE_POWER_5M,
        INFO_DEVICE_AVERAGE_POWER_1M, INFO_DEVICE_AVERAGE_POWER_5M,
        INFO_SCREEN_ON_REMAINING_TIME, INFO_CURRENT_APP_REMAINING_TIME,
        INFO_BATTERY_LEVEL, INFO_BATTERY_TEMPERATURE, INFO_CHARGING_STATUS
    )

    const val TIME_FORMAT_HMS = "HMS"
    const val TIME_FORMAT_HYBRID = "HYBRID"

    const val MODE_DAY = "DAY" // Legacy alias retained for callers from older app versions.
    const val MODE_APP_DAY = "APP_DAY"
    const val MODE_SESSION = "SESSION"
    const val MODE_TOTAL_DAY = "TOTAL_DAY"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

/** Preferences for the separate, non-touchable live battery information overlay. */
object FloatingInfoWindowPrefs {
    private const val FILE = "floating_info_window_settings"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_X_PERCENT = "x_percent"
    private const val KEY_Y_PERCENT = "y_percent"
    private const val KEY_WIDTH_DP = "width_dp"
    private const val KEY_HEIGHT_DP = "height_dp"
    private const val KEY_TEXT_SP = "text_sp"
    private const val KEY_OPACITY = "opacity_percent"
    private const val KEY_TEXT_COLOR = "text_color_argb"
    private const val KEY_BACKGROUND_COLOR = "background_color_argb"
    private const val KEY_FILL_BACKGROUND = "fill_background"
    private const val KEY_FIELDS = "selected_fields"
    private const val KEY_DISPLAY_STYLE = "display_style"
    private const val KEY_OVERLAY_HEARTBEAT_AT = "overlay_heartbeat_at"
    private const val KEY_AUTO_CORNER_SHIFT_ENABLED = "auto_corner_shift_enabled"
    private const val KEY_AUTO_CORNER_SHIFT_INTERVAL_MINUTES = "auto_corner_shift_interval_minutes"
    private const val KEY_AUTO_CORNER_SHIFT_INDEX = "auto_corner_shift_index"
    private const val KEY_AUTO_CORNER_SHIFT_BOOT_COUNT = "auto_corner_shift_boot_count"
    private const val KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED = "auto_corner_shift_deadline_elapsed"

    data class AutoCornerPosition(val index: Int, val xPercent: Int, val yPercent: Int)
    @Volatile private var cachedBootCount: Int? = null

    const val STYLE_WORDS = "WORDS"
    const val STYLE_VALUES = "VALUES"
    const val STYLE_ICONS = "ICONS"

    const val FIELD_BATTERY_PERCENT = "BATTERY_PERCENT"
    const val FIELD_CURRENT = "CURRENT_MA"
    const val FIELD_VOLTAGE = "VOLTAGE_V"
    const val FIELD_POWER = "POWER_W"
    const val FIELD_TEMPERATURE = "TEMPERATURE_C"
    const val FIELD_ON_BATTERY_TIME = "ON_BATTERY_TIME"
    const val FIELD_ATTRIBUTED_MAH = "ATTRIBUTED_MAH"
    const val FIELD_DEVICE_DISCHARGE = "DEVICE_DISCHARGE_MAH"
    const val FIELD_ENERGY = "ENERGY_J"
    const val FIELD_SCREEN_STATE = "SCREEN_STATE"
    const val FIELD_AVERAGE_CURRENT = "AVERAGE_CURRENT_MA"
    const val FIELD_REMAINING_MAH = "REMAINING_MAH"
    const val FIELD_SCREEN_ON_REMAINING_TIME = "SCREEN_ON_REMAINING_TIME"
    const val FIELD_CURRENT_APP_REMAINING_TIME = "CURRENT_APP_REMAINING_TIME"
    const val FIELD_SESSION_MAH = "SESSION_MAH"
    const val FIELD_SESSION_AVERAGE_RATE = "SESSION_AVERAGE_RATE_MAH_H"
    const val FIELD_SESSION_AVERAGE_POWER = "SESSION_AVERAGE_POWER_W"
    const val FIELD_SESSION_SCREEN_ON_AVERAGE_POWER = "SESSION_SCREEN_ON_AVERAGE_POWER_W"
    const val FIELD_CURRENT_APP_AVERAGE_POWER_TODAY = "CURRENT_APP_AVERAGE_POWER_TODAY_W"
    const val FIELD_CURRENT_APP_AVERAGE_POWER_ALL_TIME = "CURRENT_APP_AVERAGE_POWER_ALL_TIME_W"
    const val FIELD_AVERAGE_TOTAL_POWER_TODAY = "AVERAGE_TOTAL_POWER_TODAY_W"
    const val FIELD_CURRENT_APP_AVERAGE_POWER_1M = "CURRENT_APP_AVERAGE_POWER_1M_W"
    const val FIELD_CURRENT_APP_AVERAGE_POWER_5M = "CURRENT_APP_AVERAGE_POWER_5M_W"
    const val FIELD_DEVICE_AVERAGE_POWER_1M = "DEVICE_AVERAGE_POWER_1M_W"
    const val FIELD_DEVICE_AVERAGE_POWER_5M = "DEVICE_AVERAGE_POWER_5M_W"
    const val FIELD_SCREEN_TIME_TODAY = "SCREEN_TIME_TODAY"
    const val FIELD_CURRENT_APP_USAGE_TODAY = "CURRENT_APP_USAGE_TODAY"
    const val FIELD_CURRENT_APP_SESSION = "CURRENT_APP_SESSION"
    const val FIELD_CURRENT_APP_NAME = "CURRENT_APP_NAME"
    const val FIELD_CURRENT_APP_MAH_TODAY = "CURRENT_APP_MAH_TODAY"
    const val FIELD_CHARGING_STATUS = "CHARGING_STATUS"
    const val FIELD_MAH_METER_SCREEN_DELTA = "MAH_METER_SCREEN_ON_DELTA"
    const val FIELD_MAH_METER_APP_MAH_DELTA = "MAH_METER_APP_MAH_DELTA"

    data class FieldChoice(val key: String, val label: String)

    val choices = listOf(
        FieldChoice(FIELD_BATTERY_PERCENT, "Battery percentage"),
        FieldChoice(FIELD_REMAINING_MAH, "Remaining charge (mAh)"),
        FieldChoice(FIELD_SCREEN_ON_REMAINING_TIME, "Estimated screen-on time remaining"),
        FieldChoice(FIELD_CURRENT_APP_REMAINING_TIME, "Estimated current-app time remaining"),
        FieldChoice(FIELD_CURRENT, "Current (mA)"),
        FieldChoice(FIELD_VOLTAGE, "Voltage (V)"),
        FieldChoice(FIELD_POWER, "Current power (W)"),
        FieldChoice(FIELD_TEMPERATURE, "Battery temperature"),
        FieldChoice(FIELD_CHARGING_STATUS, "Charging status"),
        FieldChoice(FIELD_ON_BATTERY_TIME, "On-battery time"),
        FieldChoice(FIELD_ATTRIBUTED_MAH, "Attributed battery today (mAh)"),
        FieldChoice(FIELD_DEVICE_DISCHARGE, "Device discharge today (mAh)"),
        FieldChoice(FIELD_ENERGY, "Energy consumption today (J)"),
        FieldChoice(FIELD_SCREEN_STATE, "Screen state"),
        FieldChoice(FIELD_AVERAGE_CURRENT, "Average current today (mA)"),
        FieldChoice(FIELD_SESSION_MAH, "Session charge / discharge (mAh)"),
        FieldChoice(FIELD_SESSION_AVERAGE_RATE, "Average session rate (mAh/h)"),
        FieldChoice(FIELD_SESSION_AVERAGE_POWER, "Average session power (W)"),
        FieldChoice(FIELD_SESSION_SCREEN_ON_AVERAGE_POWER, "Average session on-screen power (W)"),
        FieldChoice(FIELD_SCREEN_TIME_TODAY, "Screen time today"),
        FieldChoice(FIELD_CURRENT_APP_USAGE_TODAY, "Current app usage today"),
        FieldChoice(FIELD_CURRENT_APP_SESSION, "Current app session"),
        FieldChoice(FIELD_CURRENT_APP_NAME, "Current app name"),
        FieldChoice(FIELD_CURRENT_APP_MAH_TODAY, "Current app battery today (mAh)"),
        FieldChoice(FIELD_CURRENT_APP_AVERAGE_POWER_TODAY, "Average power use · current app today (W)"),
        FieldChoice(FIELD_CURRENT_APP_AVERAGE_POWER_ALL_TIME, "Average power use · current app all time (W)"),
        FieldChoice(FIELD_AVERAGE_TOTAL_POWER_TODAY, "Average total power today · screen-on (W)"),
        FieldChoice(FIELD_CURRENT_APP_AVERAGE_POWER_1M, "Current app average power · last 1 minute (W)"),
        FieldChoice(FIELD_CURRENT_APP_AVERAGE_POWER_5M, "Current app average power · last 5 minutes (W)"),
        FieldChoice(FIELD_DEVICE_AVERAGE_POWER_1M, "Whole-device average power · last 1 minute (W)"),
        FieldChoice(FIELD_DEVICE_AVERAGE_POWER_5M, "Whole-device average power · last 5 minutes (W)"),
        FieldChoice(FIELD_MAH_METER_SCREEN_DELTA, "mAh Meter · normalized screen-on time"),
        FieldChoice(FIELD_MAH_METER_APP_MAH_DELTA, "mAh Meter · normalized app-attributed battery")
    )

    private val defaultFields = setOf(
        FIELD_BATTERY_PERCENT, FIELD_CURRENT, FIELD_VOLTAGE, FIELD_POWER, FIELD_TEMPERATURE
    )

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply() }
    fun xPercent(context: Context): Int = prefs(context).getInt(KEY_X_PERCENT, 48).coerceIn(0, 100)
    fun yPercent(context: Context): Int = prefs(context).getInt(KEY_Y_PERCENT, 34).coerceIn(0, 100)
    fun setXPercent(context: Context, value: Int) { prefs(context).edit().putInt(KEY_X_PERCENT, value.coerceIn(0, 100)).apply() }
    fun setYPercent(context: Context, value: Int) { prefs(context).edit().putInt(KEY_Y_PERCENT, value.coerceIn(0, 100)).apply() }

    fun isAutoCornerShiftEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CORNER_SHIFT_ENABLED, false)

    /** Turning this on starts from bottom-right; turning it off leaves manual X/Y untouched. */
    fun setAutoCornerShiftEnabled(context: Context, enabled: Boolean) {
        val current = prefs(context)
        val edit = current.edit().putBoolean(KEY_AUTO_CORNER_SHIFT_ENABLED, enabled)
        if (enabled) {
            edit.putInt(KEY_AUTO_CORNER_SHIFT_INDEX, 0)
                .putInt(KEY_AUTO_CORNER_SHIFT_BOOT_COUNT, readBootCount(context))
                .putLong(KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED, 0L)
        } else {
            edit.putLong(KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED, 0L)
        }
        edit.apply()
    }

    fun autoCornerShiftIntervalMinutes(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_CORNER_SHIFT_INTERVAL_MINUTES, 10).coerceIn(1, 60)

    /** Changing the interval restarts the dwell timer at the currently active corner. */
    fun setAutoCornerShiftIntervalMinutes(context: Context, value: Int) {
        val safe = value.coerceIn(1, 60)
        val shifting = isAutoCornerShiftEnabled(context)
        // First account for an already-expired old interval, then restart the dwell timer
        // for the newly selected duration without jumping back to the first corner.
        val activeIndex = if (shifting) autoCornerPosition(context)?.index ?: 0 else 0
        val current = prefs(context)
        val edit = current.edit().putInt(KEY_AUTO_CORNER_SHIFT_INTERVAL_MINUTES, safe)
        if (shifting) {
            edit.putInt(KEY_AUTO_CORNER_SHIFT_BOOT_COUNT, readBootCount(context))
                .putLong(KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED,
                    SystemClock.elapsedRealtime() + safe * 60_000L)
                .putInt(KEY_AUTO_CORNER_SHIFT_INDEX, activeIndex)
        }
        edit.apply()
    }

    /**
     * Returns the active display corner and advances the saved schedule using monotonic time.
     * The persisted boot count lets the interval restart safely after reboot, while elapsed
     * realtime keeps ordinary wall-clock changes from disturbing a running schedule.
     */
    fun autoCornerPosition(context: Context): AutoCornerPosition? {
        val current = prefs(context)
        if (!current.getBoolean(KEY_AUTO_CORNER_SHIFT_ENABLED, false)) return null

        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = readBootCount(context)
        val intervalMillis = autoCornerShiftIntervalMinutes(context) * 60_000L
        var index = current.getInt(KEY_AUTO_CORNER_SHIFT_INDEX, 0).coerceIn(0, 3)
        val savedBootCount = current.getInt(KEY_AUTO_CORNER_SHIFT_BOOT_COUNT, Int.MIN_VALUE)
        var deadline = current.getLong(KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED, 0L)
        val edit = current.edit()
        var scheduleChanged = false

        if (savedBootCount != bootCount || deadline <= 0L) {
            // New enable/reboot: preserve the saved corner (0 on first enable) and begin a
            // full dwell interval from now. Service/process recovery in the same boot does
            // not enter this branch, so the original deadline is retained.
            deadline = nowElapsed + intervalMillis
            edit.putInt(KEY_AUTO_CORNER_SHIFT_BOOT_COUNT, bootCount)
                .putLong(KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED, deadline)
                .putInt(KEY_AUTO_CORNER_SHIFT_INDEX, index)
            scheduleChanged = true
        } else if (nowElapsed >= deadline) {
            val intervalsElapsed = 1L + (nowElapsed - deadline) / intervalMillis
            index = ((index + (intervalsElapsed % 4L).toInt()) % 4)
            deadline += intervalsElapsed * intervalMillis
            edit.putInt(KEY_AUTO_CORNER_SHIFT_INDEX, index)
                .putLong(KEY_AUTO_CORNER_SHIFT_DEADLINE_ELAPSED, deadline)
            scheduleChanged = true
        }
        if (scheduleChanged) edit.apply()

        return when (index) {
            0 -> AutoCornerPosition(0, 100, 100) // Bottom-right
            1 -> AutoCornerPosition(1, 100, 0)   // Top-right
            2 -> AutoCornerPosition(2, 0, 0)     // Top-left
            else -> AutoCornerPosition(3, 0, 100) // Bottom-left
        }
    }

    private fun readBootCount(context: Context): Int {
        cachedBootCount?.let { return it }
        val value = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
        cachedBootCount = value
        return value
    }

    fun widthDp(context: Context): Int = prefs(context).getInt(KEY_WIDTH_DP, 190).coerceIn(35, 360)
    fun heightDp(context: Context): Int = prefs(context).getInt(KEY_HEIGHT_DP, 120).coerceIn(35, 360)
    fun textSp(context: Context): Int = prefs(context).getInt(KEY_TEXT_SP, 12).coerceIn(5, 22)
    fun setWidthDp(context: Context, value: Int) { prefs(context).edit().putInt(KEY_WIDTH_DP, value.coerceIn(35, 360)).apply() }
    fun setHeightDp(context: Context, value: Int) { prefs(context).edit().putInt(KEY_HEIGHT_DP, value.coerceIn(35, 360)).apply() }
    fun setTextSp(context: Context, value: Int) { prefs(context).edit().putInt(KEY_TEXT_SP, value.coerceIn(5, 22)).apply() }
    fun opacity(context: Context): Int = prefs(context).getInt(KEY_OPACITY, 55).coerceIn(15, 80)
    fun setOpacity(context: Context, value: Int) { prefs(context).edit().putInt(KEY_OPACITY, value.coerceIn(15, 80)).apply() }
    fun textColor(context: Context): Int = prefs(context).getInt(KEY_TEXT_COLOR, 0xFF_EF_F6_FF.toInt())
    fun setTextColor(context: Context, value: Int) { prefs(context).edit().putInt(KEY_TEXT_COLOR, value).apply() }
    fun backgroundColor(context: Context): Int = prefs(context).getInt(KEY_BACKGROUND_COLOR, 0xFF_0C_1A_26.toInt())
    fun setBackgroundColor(context: Context, value: Int) { prefs(context).edit().putInt(KEY_BACKGROUND_COLOR, value).apply() }
    fun isBackgroundFillEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_FILL_BACKGROUND, true)
    fun setBackgroundFillEnabled(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY_FILL_BACKGROUND, enabled).apply() }
    fun displayStyle(context: Context): String = when (prefs(context).getString(KEY_DISPLAY_STYLE, STYLE_WORDS)) {
        STYLE_VALUES -> STYLE_VALUES
        STYLE_ICONS -> STYLE_ICONS
        else -> STYLE_WORDS
    }
    fun setDisplayStyle(context: Context, style: String) {
        val safe = style.takeIf { it in setOf(STYLE_WORDS, STYLE_VALUES, STYLE_ICONS) } ?: STYLE_WORDS
        prefs(context).edit().putString(KEY_DISPLAY_STYLE, safe).apply()
    }

    fun selectedFields(context: Context): Set<String> {
        val stored = prefs(context).getStringSet(KEY_FIELDS, null) ?: return defaultFields
        return stored.filterTo(linkedSetOf()) { key -> choices.any { it.key == key } }
    }

    fun setFieldEnabled(context: Context, key: String, enabled: Boolean) {
        if (choices.none { it.key == key }) return
        val fields = selectedFields(context).toMutableSet()
        if (enabled) fields.add(key) else fields.remove(key)
        prefs(context).edit().putStringSet(KEY_FIELDS, fields).apply()
    }

    fun setSelectedFields(context: Context, fields: Set<String>) {
        val safe = fields.filterTo(linkedSetOf()) { key -> choices.any { it.key == key } }
        prefs(context).edit().putStringSet(KEY_FIELDS, safe).apply()
    }

    fun updateOverlayHeartbeat(context: Context, atMillis: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_OVERLAY_HEARTBEAT_AT, atMillis).apply()
    }

    fun clearOverlayHeartbeat(context: Context) {
        prefs(context).edit().putLong(KEY_OVERLAY_HEARTBEAT_AT, 0L).apply()
    }

    fun isOverlayHeartbeatFresh(context: Context, maxAgeMillis: Long = 45_000L): Boolean {
        val heartbeat = prefs(context).getLong(KEY_OVERLAY_HEARTBEAT_AT, 0L)
        val age = System.currentTimeMillis() - heartbeat
        return isEnabled(context) && heartbeat > 0L && age in 0..maxAgeMillis
    }

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}


/** Controls dashboard rendering only; it never disables background data collection. */
object UiAutoRefreshPrefs {
    private const val FILE = "usb_counter_settings"
    private const val KEY_AUTO_REFRESH_ENABLED = "ui_auto_refresh_enabled"

    /** Manual refresh is the default; users can opt into periodic UI updates in Settings. */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_REFRESH_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_REFRESH_ENABLED, enabled).apply()
    }
}
