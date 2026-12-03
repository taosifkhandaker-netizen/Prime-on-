package com.usbtracker.local

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import android.graphics.Typeface
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.pm.ServiceInfo
import java.util.Locale
import kotlin.math.roundToLong

/** Optional, user-enabled overlay showing the current foreground app's uninterrupted session time. */
class FloatingAppTimerService : Service() {
    private lateinit var windowManager: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var timerView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var infoWindowView: TextView? = null
    private var infoWindowParams: WindowManager.LayoutParams? = null
    private var lastInfoConfig: String? = null
    private var lastInfoTextSize = -1
    private var lastInfoStatsReadAt = 0L
    private var cachedInfoStats: InfoWindowStats? = null
    private var lastLiveSessionReadAt = 0L
    private var cachedLiveSessionState: BatteryHealth.LiveState? = null
    private var cachedRuntimePredictions: RuntimePredictions? = null
    private var lastRuntimePredictionsReadAt = 0L
    private var cachedMode3NormalizedRemaining: RuntimePredictionEngine.Prediction? = null
    private var lastMode3NormalizedRemainingReadAt = 0L
    private var cachedMode3EnergyWindowStart = 0L
    private var cachedRuntimePredictionPackage: String? = null
    private var cachedRuntimePredictionDayStart = 0L
    private var foregroundPackage: String? = null
    private var foregroundSinceMillis: Long = 0L
    private var lastQueryMillis: Long = 0L
    private var foregroundInteractive = true
    private var foregroundStarted = false
    private var lastSizeSp = -1
    private var lastTimerAppearanceConfig: String? = null
    private var nextOverlayRetryAt = 0L
    private var lastHeartbeatWriteAt = 0L
    private var lastOverlayHeartbeatWriteAt = 0L
    private var infoHeartbeatWrittenAt = 0L
    /** False shows mode 1; true shows mode 2. A tap alternates between them with no timeout. */
    private var showingSecondMode = false
    /** True only while the four-row mAh Meter mode is currently displayed. */
    private var showingMahMeterMode = false
    /** True only while optional Mode 4 (active discharge-session meter) is displayed. */
    private var showingDischargeSessionMode = false
    private var lastConfiguredMode1Rows: String? = null
    private var lastConfiguredMode2Rows: String? = null

    private val tick = object : Runnable {
        override fun run() {
            val timerEnabled = FloatingTimerPrefs.isEnabled(this@FloatingAppTimerService)
            val timerOperational = timerEnabled && hasUsageAccess()
            val infoEnabled = FloatingInfoWindowPrefs.isEnabled(this@FloatingAppTimerService)
            if (!timerEnabled && !infoEnabled) {
                removeTimerView()
                removeInfoWindow()
                FloatingTimerPrefs.setServiceAlive(this@FloatingAppTimerService, false)
                stopForegroundCompat()
                stopSelf()
                return
            }
            val now = System.currentTimeMillis()
            if (!Settings.canDrawOverlays(this@FloatingAppTimerService)) {
                removeTimerView()
                removeInfoWindow()
                FloatingTimerPrefs.setServiceAlive(this@FloatingAppTimerService, false)
                stopForegroundCompat()
                stopSelf()
                return
            }

            val selectedInfoFields = if (infoEnabled) FloatingInfoWindowPrefs.selectedFields(this@FloatingAppTimerService) else emptySet()
            val infoNeedsAppUsage = selectedInfoFields.any { it in APP_USAGE_INFO_FIELDS }
            val usageDataAvailable = (timerOperational || (infoEnabled && infoNeedsAppUsage)) && hasUsageAccess()
            if (usageDataAvailable && (now - lastQueryMillis >= SESSION_POLL_INTERVAL_MS || lastQueryMillis == 0L)) {
                // The timer and any selected app-usage fields in the information window share
                // the same recorded foreground-session source.
                pollRecordedForegroundSession(now)
            }

            if (timerOperational) {
                if (timerView?.isAttachedToWindow != true && now >= nextOverlayRetryAt) ensureTimerView()
                updateTimerView(now)
                if (timerView?.isAttachedToWindow == true) {
                    if (now - lastOverlayHeartbeatWriteAt >= HEARTBEAT_WRITE_INTERVAL_MS || lastOverlayHeartbeatWriteAt == 0L) {
                        FloatingTimerPrefs.updateOverlayHeartbeat(this@FloatingAppTimerService, now)
                        lastOverlayHeartbeatWriteAt = now
                    }
                } else {
                    FloatingTimerPrefs.clearOverlayHeartbeat(this@FloatingAppTimerService)
                    lastOverlayHeartbeatWriteAt = 0L
                }
                FloatingTimerPrefs.setServiceAlive(this@FloatingAppTimerService, true)
                if (now - lastHeartbeatWriteAt >= HEARTBEAT_WRITE_INTERVAL_MS || lastHeartbeatWriteAt == 0L) {
                    FloatingTimerPrefs.updateServiceHeartbeat(this@FloatingAppTimerService, now)
                    lastHeartbeatWriteAt = now
                }
            } else {
                // If Usage Access is revoked, keep an independently enabled battery window
                // alive but do not leave a blank foreground-app timer capsule on screen.
                if (!usageDataAvailable) {
                    foregroundPackage = null
                    foregroundSinceMillis = 0L
                }
                removeTimerView()
                FloatingTimerPrefs.setServiceAlive(this@FloatingAppTimerService, false)
                lastOverlayHeartbeatWriteAt = 0L
                lastHeartbeatWriteAt = 0L
            }

            if (infoEnabled) {
                if (infoWindowView?.isAttachedToWindow != true && now >= nextOverlayRetryAt) ensureInfoWindow()
                updateInfoWindow(now)
                if (infoWindowView?.isAttachedToWindow == true) {
                    val previousHeartbeat = infoHeartbeatWrittenAt
                    if (now - previousHeartbeat >= HEARTBEAT_WRITE_INTERVAL_MS || previousHeartbeat == 0L) {
                        FloatingInfoWindowPrefs.updateOverlayHeartbeat(this@FloatingAppTimerService, now)
                        infoHeartbeatWrittenAt = now
                    }
                } else {
                    FloatingInfoWindowPrefs.clearOverlayHeartbeat(this@FloatingAppTimerService)
                    infoHeartbeatWrittenAt = 0L
                }
            } else {
                removeInfoWindow()
                FloatingInfoWindowPrefs.clearOverlayHeartbeat(this@FloatingAppTimerService)
                infoHeartbeatWrittenAt = 0L
            }
            handler.postDelayed(this, UI_REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val timerEnabled = FloatingTimerPrefs.isEnabled(this)
        val infoEnabled = FloatingInfoWindowPrefs.isEnabled(this)
        if ((intent?.action == ACTION_STOP || !timerEnabled) && !infoEnabled) {
            handler.removeCallbacks(tick)
            removeTimerView()
            removeInfoWindow()
            FloatingTimerPrefs.setServiceAlive(this, false)
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this) || (timerEnabled && !hasUsageAccess() && !infoEnabled)) {
            FloatingTimerPrefs.setServiceAlive(this, false)
            removeTimerView()
            removeInfoWindow()
            stopSelf()
            return START_NOT_STICKY
        }
        // A repeated start is also the recovery/reconciliation signal from MainActivity.
        // Preserve the user's currently selected display mode when this instance is alive.
        val alreadyRunning = foregroundStarted
        if (!alreadyRunning) {
            showingSecondMode = if (FloatingTimerPrefs.isMahMeterActive(this))
                FloatingTimerPrefs.mahMeterPreviousModeSecond(this)
            else FloatingTimerPrefs.lastBaseModeSecond(this)
            // If the meter was active before service recovery, resume on its third mode.
            showingMahMeterMode = FloatingTimerPrefs.isMahMeterActive(this)
            showingDischargeSessionMode = false
            lastConfiguredMode1Rows = null
            lastConfiguredMode2Rows = null
        }
        try {
            startAsForeground()
        } catch (_: Exception) {
            FloatingTimerPrefs.setServiceAlive(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        val timerOperational = timerEnabled && hasUsageAccess()
        if (timerOperational) {
            FloatingTimerPrefs.setServiceAlive(this, true)
            FloatingTimerPrefs.updateServiceHeartbeat(this)
            lastHeartbeatWriteAt = System.currentTimeMillis()
        } else {
            FloatingTimerPrefs.setServiceAlive(this, false)
        }
        if (timerOperational) {
            ensureTimerView()
            updateTimerWindowTouchMode()
        } else removeTimerView()
        if (FloatingInfoWindowPrefs.isEnabled(this)) ensureInfoWindow() else removeInfoWindow()
        handler.removeCallbacks(tick)
        lastQueryMillis = 0L
        handler.post(tick)
        return START_STICKY
    }

    /**
     * Uses the same open app-session row as the Screen/App Usage analytics.
     * Do not independently interpret ACTIVITY_RESUMED here: in HyperOS floating-window
     * transitions, UsageEvents can temporarily report the launcher while analytics has
     * correctly attributed the active session to the floating application.
     */
    private fun pollRecordedForegroundSession(now: Long) {
        lastQueryMillis = now
        foregroundInteractive = try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        } catch (_: Exception) {
            false
        }

        if (!foregroundInteractive) {
            foregroundPackage = null
            foregroundSinceMillis = 0L
            return
        }

        try {
            val activeSession = UsageAnalyticsDb(this).currentOpenAppSession()
            if (activeSession == null || activeSession.packageName.isBlank() ||
                activeSession.startedAt <= 0L || activeSession.startedAt > now
            ) {
                foregroundPackage = null
                foregroundSinceMillis = 0L
            } else {
                foregroundPackage = activeSession.packageName
                foregroundSinceMillis = activeSession.startedAt
            }
        } catch (_: Exception) {
            // A transient database read failure must not attribute time to a stale package.
            foregroundPackage = null
            foregroundSinceMillis = 0L
        }
    }

    private fun ensureTimerView() {
        if (timerView?.isAttachedToWindow == true) {
            FloatingTimerPrefs.updateOverlayHeartbeat(this, System.currentTimeMillis())
            return
        }
        if (timerView != null) removeTimerView()
        val view = TextView(this).apply {
            text = "00:00"
            setTextColor(FloatingTimerPrefs.textColor(this@FloatingAppTimerService))
            textSize = FloatingTimerPrefs.sizeSp(this@FloatingAppTimerService).toFloat()
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setLineSpacing(0f, 1f)
            minimumWidth = 0
            minimumHeight = 0
            isClickable = true
            isFocusable = false
            contentDescription = "Floating usage timer. Tap to switch modes, hold for 3 seconds to activate or deactivate the mAh Meter, or drag to reposition."
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.TRANSPARENT)
            }
            // No fixed leading indicator: the capsule must shrink to the actual text width.
            setCompoundDrawablesRelative(null, null, null, null)
            compoundDrawablePadding = 0
            elevation = dp(8).toFloat()
        }
        val savedX = FloatingTimerPrefs.x(this)
        val savedY = FloatingTimerPrefs.y(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX >= 0) savedX else dp(12)
            y = if (savedY >= 0) savedY else dp(140)
        }
        attachDragHandling(view, params)
        timerView = view
        layoutParams = params
        lastSizeSp = -1
        lastTimerAppearanceConfig = null
        applyAppearance()
        try {
            windowManager.addView(view, params)
            view.visibility = View.GONE
            if (view.isAttachedToWindow) {
                FloatingTimerPrefs.updateOverlayHeartbeat(this, System.currentTimeMillis())
            } else {
                FloatingTimerPrefs.clearOverlayHeartbeat(this)
            }
        } catch (_: Exception) {
            timerView = null
            layoutParams = null
            FloatingTimerPrefs.clearOverlayHeartbeat(this)
            // Avoid hammering WindowManager if HyperOS temporarily rejects overlay attachment.
            nextOverlayRetryAt = System.currentTimeMillis() + OVERLAY_RETRY_INTERVAL_MS
        }
    }

    private fun attachDragHandling(view: TextView, params: WindowManager.LayoutParams) {
        var downRawX = 0f
        var downRawY = 0f
        var downX = 0
        var downY = 0
        var didMove = false
        var longPressTriggered = false
        var holdRunnable: Runnable? = null
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downX = params.x
                    downY = params.y
                    didMove = false
                    longPressTriggered = false
                    holdRunnable?.let(handler::removeCallbacks)
                    val pendingHold = Runnable {
                        if (!didMove) {
                            longPressTriggered = true
                            if (FloatingTimerPrefs.isMahMeterEnabled(this)) {
                                toggleMahMeterFromOverlay()
                                updateTimerView(System.currentTimeMillis())
                            }
                        }
                    }
                    holdRunnable = pendingHold
                    handler.postDelayed(pendingHold, MAH_METER_HOLD_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(event.rawX - downRawX) > touchSlop || kotlin.math.abs(event.rawY - downRawY) > touchSlop) {
                        didMove = true
                        holdRunnable?.let(handler::removeCallbacks)
                        holdRunnable = null
                    }
                    val display = resources.displayMetrics
                    val maxX = (display.widthPixels - (view.width.takeIf { it > 0 } ?: dp(24))).coerceAtLeast(0)
                    val maxY = (display.heightPixels - (view.height.takeIf { it > 0 } ?: dp(18))).coerceAtLeast(0)
                    params.x = (downX + (event.rawX - downRawX).toInt()).coerceIn(0, maxX)
                    params.y = (downY + (event.rawY - downRawY).toInt()).coerceIn(0, maxY)
                    try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    holdRunnable?.let(handler::removeCallbacks)
                    holdRunnable = null
                    FloatingTimerPrefs.setPosition(this, params.x, params.y)
                    if (!didMove && !longPressTriggered) {
                        cycleTimerDisplayMode()
                        updateTimerView(System.currentTimeMillis())
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    holdRunnable?.let(handler::removeCallbacks)
                    holdRunnable = null
                    FloatingTimerPrefs.setPosition(this, params.x, params.y)
                    true
                }
                else -> true
            }
        }
    }

    /** Cycles only through modes the user has enabled: 1 → 2 → optional 3 → optional 4. */
    private fun cycleTimerDisplayMode() {
        val availableModes = mutableListOf(1, 2)
        if (FloatingTimerPrefs.isMahMeterActive(this)) availableModes += 3
        if (FloatingTimerPrefs.isDischargeSessionMeterEnabled(this)) availableModes += 4
        val currentMode = when {
            showingDischargeSessionMode -> 4
            showingMahMeterMode -> 3
            showingSecondMode -> 2
            else -> 1
        }
        val currentIndex = availableModes.indexOf(currentMode).takeIf { it >= 0 } ?: 0
        val nextMode = availableModes[(currentIndex + 1) % availableModes.size]
        showingSecondMode = nextMode == 2
        showingMahMeterMode = nextMode == 3
        showingDischargeSessionMode = nextMode == 4
        if (nextMode == 1 || nextMode == 2) {
            FloatingTimerPrefs.setLastBaseModeSecond(this, nextMode == 2)
        }
    }

    /** A three-second hold activates Mode 3 with fresh baselines, or deactivates it and restores the last base mode. */
    private fun toggleMahMeterFromOverlay() {
        if (!FloatingTimerPrefs.isMahMeterEnabled(this)) return
        if (FloatingTimerPrefs.isMahMeterActive(this)) {
            val returnToSecondMode = FloatingTimerPrefs.mahMeterPreviousModeSecond(this)
            val keepMode4Visible = showingDischargeSessionMode
            FloatingTimerPrefs.stopMahMeter(this)
            showingMahMeterMode = false
            if (!keepMode4Visible) {
                showingSecondMode = returnToSecondMode
                showingDischargeSessionMode = false
                FloatingTimerPrefs.setLastBaseModeSecond(this, returnToSecondMode)
            }
            Toast.makeText(this, "mAh Meter deactivated", Toast.LENGTH_SHORT).show()
            return
        }

        val now = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault()
        val dateKey = java.time.LocalDate.now(zone).toString()
        val batteryTotals = todayBatteryReconciliation(now)
        if (batteryTotals == null) {
            Toast.makeText(this, "Could not read today's app-attributed battery totals", Toast.LENGTH_LONG).show()
            return
        }
        val screenOn = todayScreenOnTime(now)
        if (FloatingTimerPrefs.startMahMeter(
                this, screenOn, batteryTotals.appAttributedMah, dateKey, showingSecondMode,
                batteryTotals.appAttributedJoules, batteryTotals.appEnergyAttributionMillis, now
            )) {
            showingDischargeSessionMode = false
            showingMahMeterMode = true
            Toast.makeText(this, "mAh Meter activated", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Could not activate mAh Meter", Toast.LENGTH_LONG).show()
        }
    }

    /** Display-only rounding for all battery mAh rows in the floating timer. */
    private fun formatFloatingMah(value: Double): String {
        if (!value.isFinite()) return "—"
        return value.coerceAtLeast(0.0).roundToLong().toString()
    }

    private fun updateTimerView(now: Long) {
        val view = timerView ?: return
        val params = layoutParams
        if (params != null && view.width > 0 && view.height > 0) {
            val metrics = resources.displayMetrics
            val clampedX = params.x.coerceIn(0, (metrics.widthPixels - view.width).coerceAtLeast(0))
            val clampedY = params.y.coerceIn(0, (metrics.heightPixels - view.height).coerceAtLeast(0))
            if (clampedX != params.x || clampedY != params.y) {
                params.x = clampedX
                params.y = clampedY
                try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
                FloatingTimerPrefs.setPosition(this, params.x, params.y)
            }
        }
        val appPackage = foregroundPackage
        // Keep the overlay visible above USB Counter itself, other apps, and the launcher.
        // Hide it only while the display is off; unknown foreground packages do not hide it.
        if (!foregroundInteractive) {
            view.visibility = View.GONE
            return
        }
        updateTimerWindowTouchMode()
        applyAppearance()
        if (showingDischargeSessionMode && !FloatingTimerPrefs.isDischargeSessionMeterEnabled(this)) {
            showingDischargeSessionMode = false
            showingSecondMode = false
        }
        if (showingMahMeterMode && !FloatingTimerPrefs.isMahMeterActive(this)) {
            showingMahMeterMode = false
        }
        if (showingDischargeSessionMode) {
            val session = readLiveSessionState(now)
            val activeDischarge = session?.sessionKind == "DISCHARGE" && !session.plugged
            val telemetry = BatteryTelemetryEngine.latest()
            val prediction = RuntimePredictionEngine.predictCurrentDischargeSession(
                telemetry = telemetry,
                now = now,
                sessionKind = session?.sessionKind,
                sessionAveragePowerW = session?.sessionDischargeAveragePowerW,
                powerCoverageMillis = session?.sessionDischargePowerObservedMillis ?: 0L,
                powerSampleCount = session?.sessionDischargePowerSampleCount ?: 0
            )
            val sessionRows = if (activeDischarge && session != null) {
                listOf(
                    TimerInfo(session.sessionMah?.let { "${formatFloatingMah(it)} mAh" } ?: "Learning", "mAh Used · Current Discharge Session"),
                    TimerInfo(formatTimer(session.sessionScreenOnMillis), "Screen-On Time · Current Discharge Session"),
                    TimerInfo(session.sessionDischargeAveragePowerW?.takeIf { it.isFinite() && it > 0.0 }
                        ?.let { String.format(Locale.US, "%.2fW", it) } ?: "Learning", "Average Power · Current Discharge Session"),
                    TimerInfo(prediction.displayValue { formatTimer(it) }, "Remaining Time · Current Discharge Session")
                )
            } else {
                val waiting = if (telemetry?.plugged == true) "Charging" else "Waiting for discharge"
                listOf(
                    TimerInfo("—", "mAh Used · Current Discharge Session"),
                    TimerInfo("—", "Screen-On Time · Current Discharge Session"),
                    TimerInfo("—", "Average Power · Current Discharge Session"),
                    TimerInfo(waiting, "Remaining Time · Current Discharge Session")
                )
            }
            view.text = buildRowsText(sessionRows)
            updateTimerContentWidth(view)
            view.contentDescription = "Mode 4, Discharge Session Meter. ${sessionRows.joinToString("; ") { "${it.label}: ${it.value}" }}. Tap to switch enabled modes."
            view.visibility = View.VISIBLE
            return
        }
        if (FloatingTimerPrefs.isMahMeterActive(this) && showingMahMeterMode) {
            val dateKey = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString()
            val screenDelta = FloatingTimerPrefs.mahMeterScreenOnDelta(this, todayScreenOnTime(now), dateKey)
            val batteryTotals = todayBatteryReconciliation(now)
            val actualMah = batteryTotals?.appAttributedMah
            val normalizedPower = batteryTotals?.takeIf { it.appEnergySampleCount > 0 }?.let {
                FloatingTimerPrefs.mahMeterAveragePowerDelta(
                    this, it.appAttributedJoules, it.appEnergyAttributionMillis, dateKey
                )
            }
            val normalizedRemaining = readMode3NormalizedRemaining(now)
            val meterRows = listOf(
                TimerInfo(formatTimer(screenDelta), "Normalized Screen-On Time"),
                TimerInfo(
                    actualMah?.let { "M${formatFloatingMah(FloatingTimerPrefs.mahMeterMahDelta(this, it, dateKey))}" } ?: "M—",
                    "Normalized App-Attributed Battery"
                ),
                TimerInfo(
                    normalizedPower?.let { String.format(Locale.US, "%.2fW", it) } ?: "—",
                    "Normalized Average Power Use"
                ),
                TimerInfo(
                    normalizedRemaining.displayValue { formatTimer(it) },
                    "Normalized Remaining Time"
                )
            )
            view.text = buildRowsText(meterRows)
            updateTimerContentWidth(view)
            view.contentDescription = "Mode 3, mAh Meter. Normalized screen-on time ${meterRows[0].value}; normalized app-attributed battery ${meterRows[1].value}; normalized average power use ${meterRows[2].value}; normalized remaining time ${meterRows[3].value}. Tap to switch modes; hold for 3 seconds to deactivate the mAh Meter."
            view.visibility = View.VISIBLE
            return
        }
        val mode1Rows = listOf(
            FloatingTimerPrefs.mode1Row1(this), FloatingTimerPrefs.mode1Row2(this),
            FloatingTimerPrefs.mode1Row3(this), FloatingTimerPrefs.mode1Row4(this)
        ).filter { it != FloatingTimerPrefs.INFO_NONE }
        val mode2Rows = listOf(
            FloatingTimerPrefs.mode2Row1(this), FloatingTimerPrefs.mode2Row2(this),
            FloatingTimerPrefs.mode2Row3(this), FloatingTimerPrefs.mode2Row4(this)
        ).filter { it != FloatingTimerPrefs.INFO_NONE }
        val mode1Signature = mode1Rows.joinToString("|")
        val mode2Signature = mode2Rows.joinToString("|")
        if (mode1Signature != lastConfiguredMode1Rows || mode2Signature != lastConfiguredMode2Rows) {
            // A settings change begins with mode 1 so the updated row configuration is predictable.
            showingSecondMode = false
            lastConfiguredMode1Rows = mode1Signature
            lastConfiguredMode2Rows = mode2Signature
        }
        val activeRows = if (showingSecondMode) mode2Rows else mode1Rows
        val alternateRows = if (showingSecondMode) mode1Rows else mode2Rows
        // Read all selected power metrics through one SQLite helper per refresh. The timer may
        // display four rows, but it must not reopen the database separately for every wattage.
        val powerStats = readTimerPowerStats(activeRows, appPackage, now)
        val renderedRows = activeRows.map { infoValue(it, appPackage, now, powerStats) }
        if (renderedRows.isEmpty()) {
            view.visibility = View.GONE
            return
        }
        view.text = buildRowsText(renderedRows)
        updateTimerContentWidth(view)
        val activeDescription = renderedRows.joinToString("; ") { "${it.label}: ${it.value}" }
        val alternateDescription = alternateRows.joinToString("; ") { infoLabel(it) }.ifBlank { "empty mode" }
        val enabledModes = buildList {
            add("1")
            add("2")
            if (FloatingTimerPrefs.isMahMeterActive(this@FloatingAppTimerService)) add("3")
            if (FloatingTimerPrefs.isDischargeSessionMeterEnabled(this@FloatingAppTimerService)) add("4")
        }.joinToString(", ")
        view.contentDescription = "$activeDescription. Tap to cycle through enabled modes $enabledModes. Hold for 3 seconds to activate or deactivate Mode 3."
        view.visibility = View.VISIBLE
    }

    /**
     * Mode 3 row 4 uses whole-device screen-on energy from its exact activation timestamp.
     * The saved window rolls to local midnight and is cached for five seconds to avoid a DB
     * query on every overlay redraw. It never falls back to app-attributed power.
     */
    private fun readMode3NormalizedRemaining(now: Long): RuntimePredictionEngine.Prediction {
        val energyWindowStart = FloatingTimerPrefs.mahMeterEnergyWindowStart(this, now)
        cachedMode3NormalizedRemaining?.let { cached ->
            if (now >= lastMode3NormalizedRemainingReadAt &&
                now - lastMode3NormalizedRemainingReadAt < RUNTIME_PREDICTION_REFRESH_MS &&
                energyWindowStart == cachedMode3EnergyWindowStart) {
                return cached
            }
        }
        val screenOnPower = if (energyWindowStart < now) {
            withUsageDb { db -> db.screenOnPowerAverage(energyWindowStart, now + 1L) }
        } else null
        val prediction = RuntimePredictionEngine.predictMode3NormalizedScreenOn(
            BatteryTelemetryEngine.latest(), now, screenOnPower
        )
        cachedMode3NormalizedRemaining = prediction
        lastMode3NormalizedRemainingReadAt = now
        cachedMode3EnergyWindowStart = energyWindowStart
        return prediction
    }

    private data class TimerInfo(val value: String, val label: String)

    private data class RuntimePredictions(
        val screenOn: RuntimePredictionEngine.Prediction,
        val currentApp: RuntimePredictionEngine.Prediction
    )

    private data class TimerPowerStats(
        val currentAppBatteryUsageToday: UsageAnalyticsDb.AppBatteryUsage?,
        val screenOnAveragePowerTodayW: Double?,
        val currentAppAveragePowerTodayW: Double?,
        val currentAppLast1MinuteAveragePowerW: Double?,
        val currentAppLast5MinuteAveragePowerW: Double?,
        val deviceLast1MinuteAveragePowerW: Double?,
        val deviceLast5MinuteAveragePowerW: Double?,
        val runtimePredictions: RuntimePredictions? = null
    )

    /** Shared by both overlays; a five-second cache avoids repeat interval-ledger reads per UI tick. */
    private fun readRuntimePredictions(now: Long): RuntimePredictions {
        val appPackage = foregroundPackage
        val todayStart = todayStartMillis(now)
        cachedRuntimePredictions?.let { cached ->
            if (now >= lastRuntimePredictionsReadAt && now - lastRuntimePredictionsReadAt < RUNTIME_PREDICTION_REFRESH_MS &&
                appPackage == cachedRuntimePredictionPackage && todayStart == cachedRuntimePredictionDayStart) {
                return cached
            }
        }

        val telemetry = BatteryTelemetryEngine.latest()
        val calculated = withUsageDb { db ->
            // Screen-on estimation uses today's screen-on energy ledger only.
            val todayScreenPower = db.screenOnPowerAverage(todayStart, now + 1L)
            // Current-app estimation uses this package's complete reconciled use for today,
            // not a short rolling window or only the presently-open foreground session.
            val todayAppUsage = if (!appPackage.isNullOrBlank()) {
                db.appBatteryUsageBetween(appPackage, todayStart, now + 1L, now)
            } else null
            RuntimePredictions(
                screenOn = RuntimePredictionEngine.predictScreenOn(telemetry, now, todayScreenPower),
                currentApp = RuntimePredictionEngine.predictCurrentApp(telemetry, now, appPackage, todayAppUsage)
            )
        } ?: RuntimePredictions(
            screenOn = RuntimePredictionEngine.predictScreenOn(telemetry, now, null),
            currentApp = RuntimePredictionEngine.predictCurrentApp(telemetry, now, appPackage, null)
        )
        cachedRuntimePredictions = calculated
        lastRuntimePredictionsReadAt = now
        cachedRuntimePredictionPackage = appPackage
        cachedRuntimePredictionDayStart = todayStart
        return calculated
    }

    private fun readTimerPowerStats(rows: List<String>, appPackage: String?, now: Long): TimerPowerStats? {
        val selected = rows.toSet()
        val needsAppToday = appPackage != null && selected.any {
            it == FloatingTimerPrefs.INFO_CURRENT_APP_MAH_TODAY ||
                it == FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_TODAY
        }
        val needsScreenOnToday = FloatingTimerPrefs.INFO_AVERAGE_TOTAL_POWER_TODAY in selected
        val needsApp1m = appPackage != null && FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_1M in selected
        val needsApp5m = appPackage != null && FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_5M in selected
        val needsDevice1m = FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_1M in selected
        val needsDevice5m = FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_5M in selected
        val needsRuntimePrediction = FloatingTimerPrefs.INFO_SCREEN_ON_REMAINING_TIME in selected ||
            FloatingTimerPrefs.INFO_CURRENT_APP_REMAINING_TIME in selected
        if (!needsAppToday && !needsScreenOnToday && !needsApp1m && !needsApp5m &&
            !needsDevice1m && !needsDevice5m && !needsRuntimePrediction) return null
        val predictions = if (needsRuntimePrediction) readRuntimePredictions(now) else null
        val stats = withUsageDb { db ->
            val todayStart = todayStartMillis(now)
            val appUsage = if (needsAppToday && appPackage != null) {
                db.appBatteryUsageBetween(appPackage, todayStart, now + 1L, now)
            } else null
            val appTodayPower = appUsage?.takeIf {
                it.energySampleCount > 0 && it.energyAttributionMillis > 0L && it.consumedJoules > 0.000001
            }?.let { it.consumedJoules / (it.energyAttributionMillis / 1_000.0) }
                ?.takeIf { it.isFinite() && it > 0.0 }
            TimerPowerStats(
                currentAppBatteryUsageToday = appUsage,
                screenOnAveragePowerTodayW = if (needsScreenOnToday) db.screenOnAveragePowerW(todayStart, now + 1L) else null,
                currentAppAveragePowerTodayW = appTodayPower,
                currentAppLast1MinuteAveragePowerW = if (needsApp1m && appPackage != null)
                    db.appAveragePowerW(appPackage, now - 60_000L, now + 1L) else null,
                currentAppLast5MinuteAveragePowerW = if (needsApp5m && appPackage != null)
                    db.appAveragePowerW(appPackage, now - 300_000L, now + 1L) else null,
                deviceLast1MinuteAveragePowerW = if (needsDevice1m) db.deviceAveragePowerW(now - 60_000L, now + 1L) else null,
                deviceLast5MinuteAveragePowerW = if (needsDevice5m) db.deviceAveragePowerW(now - 300_000L, now + 1L) else null,
                runtimePredictions = predictions
            )
        }
        return stats ?: predictions?.let {
            TimerPowerStats(null, null, null, null, null, null, null, it)
        }
    }

    private fun infoValue(info: String, appPackage: String?, now: Long, powerStats: TimerPowerStats?): TimerInfo {
        val todayStart = todayStartMillis(now)
        return when (info) {
            FloatingTimerPrefs.INFO_SCREEN_TIME_TODAY -> TimerInfo(formatTimer(todayScreenOnTime(now)), "Screen Time Today")
            FloatingTimerPrefs.INFO_CURRENT_APP_USAGE_TODAY -> TimerInfo(
                appPackage?.let { formatTimer(todayTotalFor(it, now)) } ?: "—", "Current App Usage Today"
            )
            FloatingTimerPrefs.INFO_CURRENT_APP_SESSION -> TimerInfo(
                if (appPackage != null && foregroundSinceMillis > 0L) formatTimer(now - foregroundSinceMillis) else "—",
                "Current App Session"
            )
            FloatingTimerPrefs.INFO_CURRENT_APP_NAME -> TimerInfo(
                appPackage?.let { applicationLabel(it) } ?: "Unavailable", "Current App"
            )
            FloatingTimerPrefs.INFO_TOTAL_APP_ATTRIBUTED_MAH_TODAY -> {
                val usage = withUsageDb { db ->
                    val battery = db.batteryReconciliationBetween(todayStart, now + 1L, now)
                    battery.deviceSampleCount to battery.appAttributedMah
                }
                val sampleCount = usage?.first ?: 0
                val actualMah = usage?.second ?: 0.0
                TimerInfo(if (sampleCount > 0) formatFloatingMah(actualMah) else "—", "App-Attributed Battery Today")
            }
            FloatingTimerPrefs.INFO_WHOLE_DEVICE_DISCHARGE_TODAY -> {
                val usage = withUsageDb { db ->
                    val battery = db.batteryReconciliationBetween(todayStart, now + 1L, now)
                    battery.deviceSampleCount to battery.deviceDischargeMah
                }
                val sampleCount = usage?.first ?: 0
                val deviceMah = usage?.second ?: 0.0
                TimerInfo(
                    if (sampleCount > 0) formatFloatingMah(deviceMah) else "—",
                    "Whole-Device Discharge Today"
                )
            }
            FloatingTimerPrefs.INFO_CURRENT_APP_MAH_TODAY -> {
                val usage = powerStats?.currentAppBatteryUsageToday
                TimerInfo(
                    if (usage != null && usage.sampleCount > 0) formatFloatingMah(usage.consumedMah) else "—",
                    "Current App Battery Today"
                )
            }
            FloatingTimerPrefs.INFO_AVERAGE_TOTAL_POWER_TODAY -> {
                val power = powerStats?.screenOnAveragePowerTodayW
                TimerInfo(power?.let { String.format(Locale.US, "%.2fW", it) } ?: "—", "Average Total Power Today · Screen-On")
            }
            FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_TODAY -> {
                val power = powerStats?.currentAppAveragePowerTodayW
                TimerInfo(power?.let { String.format(Locale.US, "%.2fW", it) } ?: "—", "Current App Average Power Today")
            }
            FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_1M -> {
                val power = powerStats?.currentAppLast1MinuteAveragePowerW
                TimerInfo(power?.let { String.format(Locale.US, "%.2fW", it) } ?: "—", "Current App Average Power · Last 1 Minute")
            }
            FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_5M -> {
                val power = powerStats?.currentAppLast5MinuteAveragePowerW
                TimerInfo(power?.let { String.format(Locale.US, "%.2fW", it) } ?: "—", "Current App Average Power · Last 5 Minutes")
            }
            FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_1M -> {
                val power = powerStats?.deviceLast1MinuteAveragePowerW
                TimerInfo(power?.let { String.format(Locale.US, "%.2fW", it) } ?: "—", "Whole-Device Average Power · Last 1 Minute")
            }
            FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_5M -> {
                val power = powerStats?.deviceLast5MinuteAveragePowerW
                TimerInfo(power?.let { String.format(Locale.US, "%.2fW", it) } ?: "—", "Whole-Device Average Power · Last 5 Minutes")
            }
            FloatingTimerPrefs.INFO_SCREEN_ON_REMAINING_TIME -> TimerInfo(
                powerStats?.runtimePredictions?.screenOn?.displayValue { formatTimer(it) } ?: "—",
                "Estimated Screen-On Time Remaining"
            )
            FloatingTimerPrefs.INFO_CURRENT_APP_REMAINING_TIME -> TimerInfo(
                powerStats?.runtimePredictions?.currentApp?.displayValue { formatTimer(it) } ?: "—",
                "Estimated Current-App Time Remaining"
            )
            FloatingTimerPrefs.INFO_BATTERY_LEVEL -> {
                val sticky = batteryIntent()
                val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else -1
                TimerInfo(if (percent >= 0) "$percent%" else "—", "Battery Level")
            }
            FloatingTimerPrefs.INFO_BATTERY_TEMPERATURE -> {
                val tenthsC = batteryIntent()?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
                TimerInfo(if (tenthsC != Int.MIN_VALUE && tenthsC > -500) String.format(Locale.getDefault(), "%.1f°C", tenthsC / 10.0) else "—", "Battery Temperature")
            }
            FloatingTimerPrefs.INFO_CHARGING_STATUS -> {
                val sticky = batteryIntent()
                val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
                val label = when {
                    plugged || status == BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
                    status == BatteryManager.BATTERY_STATUS_FULL -> "Full"
                    status == BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
                    status == BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
                    else -> "Unknown"
                }
                TimerInfo(label, "Charging Status")
            }
            else -> TimerInfo("—", infoLabel(info))
        }
    }

    private fun infoLabel(info: String): String = when (info) {
        FloatingTimerPrefs.INFO_SCREEN_TIME_TODAY -> "Screen Time Today"
        FloatingTimerPrefs.INFO_CURRENT_APP_USAGE_TODAY -> "Current App Usage Today"
        FloatingTimerPrefs.INFO_CURRENT_APP_SESSION -> "Current App Session"
        FloatingTimerPrefs.INFO_CURRENT_APP_NAME -> "Current App"
        FloatingTimerPrefs.INFO_TOTAL_APP_ATTRIBUTED_MAH_TODAY -> "App-Attributed Battery Today"
        FloatingTimerPrefs.INFO_CURRENT_APP_MAH_TODAY -> "Current App Battery Today"
        FloatingTimerPrefs.INFO_AVERAGE_TOTAL_POWER_TODAY -> "Average Total Power Today · Screen-On"
        FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_TODAY -> "Current App Average Power Today"
        FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_1M -> "Current App Average Power · Last 1 Minute"
        FloatingTimerPrefs.INFO_CURRENT_APP_AVERAGE_POWER_5M -> "Current App Average Power · Last 5 Minutes"
        FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_1M -> "Whole-Device Average Power · Last 1 Minute"
        FloatingTimerPrefs.INFO_DEVICE_AVERAGE_POWER_5M -> "Whole-Device Average Power · Last 5 Minutes"
        FloatingTimerPrefs.INFO_SCREEN_ON_REMAINING_TIME -> "Estimated Screen-On Time Remaining"
        FloatingTimerPrefs.INFO_CURRENT_APP_REMAINING_TIME -> "Estimated Current-App Time Remaining"
        FloatingTimerPrefs.INFO_BATTERY_LEVEL -> "Battery Level"
        FloatingTimerPrefs.INFO_BATTERY_TEMPERATURE -> "Battery Temperature"
        FloatingTimerPrefs.INFO_CHARGING_STATUS -> "Charging Status"
        else -> ""
    }

    /** Displays values only; selected-item names remain available to accessibility services. */
    private fun buildRowsText(rows: List<TimerInfo>): SpannableStringBuilder {
        val builder = SpannableStringBuilder()
        rows.forEachIndexed { index, row ->
            if (index > 0) builder.append("\n")
            val valueStart = builder.length
            builder.append(row.value)
            builder.setSpan(StyleSpan(Typeface.BOLD), valueStart, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return builder
    }

    private data class CurrentAppInfoStats(
        val batteryUsage: UsageAnalyticsDb.AppBatteryUsage?,
        val allTimeAveragePowerW: Double?,
        val last1MinuteAveragePowerW: Double?,
        val last5MinuteAveragePowerW: Double?
    )

    private data class InfoWindowStats(
        val onBatteryMillis: Long,
        val attributedMah: Double,
        val attributedSamples: Int,
        val deviceMah: Double,
        val deviceSamples: Int,
        val energyJoules: Double,
        val energySamples: Int,
        val averageCurrentMa: Double?,
        val screenOnAveragePowerTodayW: Double?,
        val deviceLast1MinuteAveragePowerW: Double?,
        val deviceLast5MinuteAveragePowerW: Double?
    )

    private fun ensureInfoWindow() {
        if (infoWindowView?.isAttachedToWindow == true) return
        if (infoWindowView != null) removeInfoWindow()
        val view = TextView(this).apply {
            setTextColor(FloatingInfoWindowPrefs.textColor(this@FloatingAppTimerService))
            textSize = FloatingInfoWindowPrefs.textSp(this@FloatingAppTimerService).toFloat()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            includeFontPadding = false
            isClickable = false
            isFocusable = false
            isLongClickable = false
            setSingleLine(false)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(13).toFloat()
                setColor(if (FloatingInfoWindowPrefs.isBackgroundFillEnabled(this@FloatingAppTimerService))
                    FloatingInfoWindowPrefs.backgroundColor(this@FloatingAppTimerService) else Color.TRANSPARENT)
            }
            contentDescription = "Prime ON floating battery information. Touches pass through this window."
            elevation = dp(8).toFloat()
        }
        val params = WindowManager.LayoutParams(
            dp(FloatingInfoWindowPrefs.widthDp(this)),
            dp(FloatingInfoWindowPrefs.heightDp(this)),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = FloatingInfoWindowPrefs.opacity(this@FloatingAppTimerService) / 100f
            val metrics = resources.displayMetrics
            val maxX = (metrics.widthPixels - width).coerceAtLeast(0)
            val maxY = (metrics.heightPixels - height).coerceAtLeast(0)
            val corner = FloatingInfoWindowPrefs.autoCornerPosition(this@FloatingAppTimerService)
            val xPercent = corner?.xPercent ?: FloatingInfoWindowPrefs.xPercent(this@FloatingAppTimerService)
            val yPercent = corner?.yPercent ?: FloatingInfoWindowPrefs.yPercent(this@FloatingAppTimerService)
            x = (maxX * xPercent / 100f).toInt().coerceIn(0, maxX)
            y = (maxY * yPercent / 100f).toInt().coerceIn(0, maxY)
        }
        infoWindowView = view
        infoWindowParams = params
        try {
            windowManager.addView(view, params)
            lastInfoConfig = null
        } catch (_: Exception) {
            infoWindowView = null
            infoWindowParams = null
            nextOverlayRetryAt = System.currentTimeMillis() + OVERLAY_RETRY_INTERVAL_MS
        }
    }

    private fun updateInfoWindow(now: Long) {
        val view = infoWindowView ?: return
        val params = infoWindowParams ?: return
        if (!view.isAttachedToWindow) return
        val enabledFields = FloatingInfoWindowPrefs.selectedFields(this)
        val selected = FloatingInfoWindowPrefs.choices.map { it.key }.filter { it in enabledFields }
        if (selected.isEmpty()) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        val widthDp = FloatingInfoWindowPrefs.widthDp(this)
        val heightDp = FloatingInfoWindowPrefs.heightDp(this)
        val sizeSp = FloatingInfoWindowPrefs.textSp(this)
        val metrics = resources.displayMetrics
        val desiredWidth = dp(widthDp).coerceIn(dp(35), metrics.widthPixels.coerceAtLeast(dp(35)))
        val desiredHeight = dp(heightDp).coerceAtMost(metrics.heightPixels.coerceAtLeast(dp(35)))
        val maxX = (metrics.widthPixels - desiredWidth).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - desiredHeight).coerceAtLeast(0)
        val autoCorner = FloatingInfoWindowPrefs.autoCornerPosition(this)
        val desiredXPercent = autoCorner?.xPercent ?: FloatingInfoWindowPrefs.xPercent(this)
        val desiredYPercent = autoCorner?.yPercent ?: FloatingInfoWindowPrefs.yPercent(this)
        val desiredX = (maxX * desiredXPercent / 100f).toInt().coerceIn(0, maxX)
        val desiredY = (maxY * desiredYPercent / 100f).toInt().coerceIn(0, maxY)
        val opacity = FloatingInfoWindowPrefs.opacity(this)
        val textColor = FloatingInfoWindowPrefs.textColor(this)
        val backgroundColor = FloatingInfoWindowPrefs.backgroundColor(this)
        val fillBackground = FloatingInfoWindowPrefs.isBackgroundFillEnabled(this)
        val config = "$widthDp|$heightDp|$sizeSp|$opacity|$textColor|$backgroundColor|$fillBackground|${selected.joinToString(",")}|${autoCorner?.index ?: -1}|$desiredX|$desiredY"
        if (config != lastInfoConfig) {
            params.width = desiredWidth
            params.height = desiredHeight
            params.x = desiredX
            params.y = desiredY
            params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            // Android 12+ limits combined obscuring opacity for touch-through overlays.
            // The timer is separately budgeted when its rectangle overlaps this window.
            params.alpha = opacity / 100f
            view.setTextColor(textColor)
            view.background = createOverlayBackground(
                fillBackground, backgroundColor, textColor, dp(13), dp(1)
            )
            view.setTextSize(sizeSp.toFloat())
            val paddingH = dp((sizeSp * 0.55f).toInt().coerceAtLeast(3))
            val paddingV = dp((sizeSp * 0.30f).toInt().coerceAtLeast(2))
            view.setPadding(paddingH, paddingV, paddingH, paddingV)
            view.maxLines = selected.size
            try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
            lastInfoConfig = config
        }

        val telemetry = BatteryTelemetryEngine.latest()?.takeIf {
            now >= it.sampledAt && now - it.sampledAt <= MAX_TELEMETRY_AGE_MS
        }
        val batteryIntent = batteryIntent()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val percent = if (level >= 0) (level * 100 / scale).coerceIn(0, 100) else telemetry?.level
        val voltage = telemetry?.voltageV ?: batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            ?.takeIf { it > 0 }?.div(1000.0)
        val current = telemetry?.currentMa
        val temperature = telemetry?.temperatureC ?: batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            ?.takeIf { it >= 0 }?.div(10.0)
        val stats = readInfoWindowStats(now)
        val needsRuntimePrediction = selected.any {
            it == FloatingInfoWindowPrefs.FIELD_SCREEN_ON_REMAINING_TIME ||
                it == FloatingInfoWindowPrefs.FIELD_CURRENT_APP_REMAINING_TIME
        }
        val runtimePredictions = if (needsRuntimePrediction) readRuntimePredictions(now) else null
        val screenOn = try { (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive } catch (_: Exception) { false }
        val needsSessionState = selected.any {
            it == FloatingInfoWindowPrefs.FIELD_SESSION_MAH ||
                it == FloatingInfoWindowPrefs.FIELD_SESSION_AVERAGE_RATE ||
                it == FloatingInfoWindowPrefs.FIELD_SESSION_AVERAGE_POWER ||
                it == FloatingInfoWindowPrefs.FIELD_SESSION_SCREEN_ON_AVERAGE_POWER
        }
        val session = if (needsSessionState) readLiveSessionState(now) else null
        val chargingStatus = chargingStatusLabel(batteryIntent)
        val todayStart = todayStartMillis(now)
        val needCurrentAppTodayBattery = selected.any {
            it == FloatingInfoWindowPrefs.FIELD_CURRENT_APP_MAH_TODAY ||
                it == FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_TODAY
        }
        val needCurrentAppAllTimePower = FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_ALL_TIME in selected
        val needCurrentAppLast1MinutePower = FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_1M in selected
        val needCurrentAppLast5MinutePower = FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_5M in selected
        val currentAppStats = if (foregroundPackage != null && (needCurrentAppTodayBattery || needCurrentAppAllTimePower || needCurrentAppLast1MinutePower || needCurrentAppLast5MinutePower)) {
            val pkg = foregroundPackage!!
            withUsageDb { db ->
                CurrentAppInfoStats(
                    batteryUsage = if (needCurrentAppTodayBattery) db.appBatteryUsageBetween(pkg, todayStart, now + 1L, now) else null,
                    allTimeAveragePowerW = if (needCurrentAppAllTimePower)
                        db.currentAppPowerStreakAverageW(pkg, foregroundSinceMillis, now) else null,
                    last1MinuteAveragePowerW = if (needCurrentAppLast1MinutePower) db.appAveragePowerW(pkg, now - 60_000L, now + 1L) else null,
                    last5MinuteAveragePowerW = if (needCurrentAppLast5MinutePower) db.appAveragePowerW(pkg, now - 300_000L, now + 1L) else null
                )
            }
        } else null

        data class DisplayRow(val key: String, val label: String, val value: String, val symbol: String)
        val rows = selected.mapNotNull { key ->
            val row = when (key) {
                FloatingInfoWindowPrefs.FIELD_BATTERY_PERCENT -> DisplayRow(key, "Battery", percent?.let { "$it%" } ?: "—", "▰")
                FloatingInfoWindowPrefs.FIELD_REMAINING_MAH -> DisplayRow(key, "Remaining charge", telemetry?.chargeCounterMah?.let { String.format(Locale.US, "%.0f mAh", it) } ?: "—", "▤")
                FloatingInfoWindowPrefs.FIELD_SCREEN_ON_REMAINING_TIME -> DisplayRow(
                    key, "Screen-on time remaining",
                    runtimePredictions?.screenOn?.displayValue { formatOverlayDuration(it) } ?: "—", "☼"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_REMAINING_TIME -> DisplayRow(
                    key, "Current-app time remaining",
                    runtimePredictions?.currentApp?.displayValue { formatOverlayDuration(it) } ?: "—", "▣"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT -> DisplayRow(key, "Current", current?.let { String.format(Locale.US, "%+.0f mA", it) } ?: "—", "⚡")
                FloatingInfoWindowPrefs.FIELD_VOLTAGE -> DisplayRow(key, "Voltage", voltage?.let { String.format(Locale.US, "%.3f V", it) } ?: "—", "V")
                FloatingInfoWindowPrefs.FIELD_POWER -> {
                    val power = telemetry?.powerW ?: if (current != null && voltage != null) kotlin.math.abs(current) * voltage / 1000.0 else null
                    DisplayRow(key, "Current power", power?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "ϟ")
                }
                FloatingInfoWindowPrefs.FIELD_TEMPERATURE -> DisplayRow(key, "Temperature", temperature?.let { String.format(Locale.US, "%.1f°C", it) } ?: "—", "♨")
                FloatingInfoWindowPrefs.FIELD_CHARGING_STATUS -> DisplayRow(key, "Charging status", chargingStatus, "⚡")
                FloatingInfoWindowPrefs.FIELD_ON_BATTERY_TIME -> DisplayRow(key, "On battery", if (stats != null && stats.attributedSamples > 0) formatOverlayDuration(stats.onBatteryMillis) else "—", "◷")
                FloatingInfoWindowPrefs.FIELD_ATTRIBUTED_MAH -> DisplayRow(key, "Attributed today", if (stats != null && stats.attributedSamples > 0) String.format(Locale.US, "%.1f mAh", stats.attributedMah) else "—", "▱")
                FloatingInfoWindowPrefs.FIELD_DEVICE_DISCHARGE -> DisplayRow(key, "Device discharge today", if (stats != null && stats.deviceSamples > 0) String.format(Locale.US, "%.1f mAh", stats.deviceMah) else "—", "↯")
                FloatingInfoWindowPrefs.FIELD_ENERGY -> DisplayRow(key, "Energy today", if (stats != null && stats.energySamples > 0) String.format(Locale.US, "%.1f J", stats.energyJoules) else "—", "✦")
                FloatingInfoWindowPrefs.FIELD_SCREEN_STATE -> DisplayRow(key, "Screen", if (screenOn) "On" else "Off", "▣")
                FloatingInfoWindowPrefs.FIELD_AVERAGE_CURRENT -> DisplayRow(key, "Average current today", stats?.averageCurrentMa?.let { String.format(Locale.US, "%.1f mA", it) } ?: "—", "≈")
                FloatingInfoWindowPrefs.FIELD_SESSION_MAH -> {
                    val value = if (session?.sessionKind != null && session.sessionMah != null) {
                        val sign = if (session.sessionKind == "CHARGE") "+" else "−"
                        "$sign${String.format(Locale.US, "%.1f mAh", session.sessionMah)}"
                    } else "—"
                    val label = when (session?.sessionKind) {
                        "CHARGE" -> "Charged this session"
                        "DISCHARGE" -> "Discharged this session"
                        else -> "Session charge / discharge"
                    }
                    DisplayRow(key, label, value, if (session?.sessionKind == "CHARGE") "＋" else "−")
                }
                FloatingInfoWindowPrefs.FIELD_SESSION_AVERAGE_RATE -> {
                    val rate = session?.sessionAverageRateMahPerHour
                    val sign = if (session?.sessionKind == "CHARGE") "+" else "−"
                    DisplayRow(key, "Average session rate", if (rate != null && session?.sessionKind != null) "$sign${String.format(Locale.US, "%.1f mAh/h", rate)}" else "—", "↗")
                }
                FloatingInfoWindowPrefs.FIELD_SESSION_AVERAGE_POWER -> DisplayRow(
                    key, "Average session power", session?.sessionAveragePowerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "ϟ"
                )
                FloatingInfoWindowPrefs.FIELD_SESSION_SCREEN_ON_AVERAGE_POWER -> DisplayRow(
                    key, "Average session on-screen power",
                    session?.sessionScreenOnPowerAvgW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "☼"
                )
                FloatingInfoWindowPrefs.FIELD_SCREEN_TIME_TODAY -> DisplayRow(key, "Screen time today", formatTimer(todayScreenOnTime(now)), "◷")
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_USAGE_TODAY -> DisplayRow(
                    key, "Current app usage today", foregroundPackage?.let { formatTimer(todayTotalFor(it, now)) } ?: "—", "◴"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_SESSION -> DisplayRow(
                    key, "Current app session", if (foregroundPackage != null && foregroundSinceMillis > 0L) formatTimer(now - foregroundSinceMillis) else "—", "◷"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_NAME -> DisplayRow(
                    key, "Current app", foregroundPackage?.let { applicationLabel(it) } ?: "Unavailable", "▣"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_MAH_TODAY -> {
                    val usage = currentAppStats?.batteryUsage
                    DisplayRow(key, "Current app battery today", if (usage != null && usage.sampleCount > 0) String.format(Locale.US, "%.1f mAh", usage.consumedMah) else "—", "▱")
                }
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_TODAY -> {
                    val usage = currentAppStats?.batteryUsage
                    val averagePower = usage?.takeIf {
                        it.energySampleCount > 0 && it.energyAttributionMillis > 0L && it.consumedJoules > 0.000001
                    }?.let { it.consumedJoules / (it.energyAttributionMillis / 1_000.0) }
                    DisplayRow(
                        key, "Current app average power today",
                        averagePower?.takeIf { it.isFinite() && it > 0.0 }?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "ϟ"
                    )
                }
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_ALL_TIME -> DisplayRow(
                    key, "Current app average power all time",
                    currentAppStats?.allTimeAveragePowerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "∑"
                )
                FloatingInfoWindowPrefs.FIELD_AVERAGE_TOTAL_POWER_TODAY -> DisplayRow(
                    key, "Average total power today · screen-on",
                    stats?.screenOnAveragePowerTodayW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "☼"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_1M -> DisplayRow(
                    key, "Current app average power · last 1 minute",
                    currentAppStats?.last1MinuteAveragePowerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "ϟ"
                )
                FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_5M -> DisplayRow(
                    key, "Current app average power · last 5 minutes",
                    currentAppStats?.last5MinuteAveragePowerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "ϟ"
                )
                FloatingInfoWindowPrefs.FIELD_DEVICE_AVERAGE_POWER_1M -> DisplayRow(
                    key, "Whole-device average power · last 1 minute",
                    stats?.deviceLast1MinuteAveragePowerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "Σ"
                )
                FloatingInfoWindowPrefs.FIELD_DEVICE_AVERAGE_POWER_5M -> DisplayRow(
                    key, "Whole-device average power · last 5 minutes",
                    stats?.deviceLast5MinuteAveragePowerW?.let { String.format(Locale.US, "%.2f W", it) } ?: "—", "Σ"
                )
                FloatingInfoWindowPrefs.FIELD_MAH_METER_SCREEN_DELTA -> {
                    val value = if (FloatingTimerPrefs.isMahMeterActive(this)) {
                        val dateKey = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString()
                        formatTimer(FloatingTimerPrefs.mahMeterScreenOnDelta(this, todayScreenOnTime(now), dateKey))
                    } else "—"
                    DisplayRow(key, "mAh Meter normalized screen-on time", value, "◷")
                }
                FloatingInfoWindowPrefs.FIELD_MAH_METER_APP_MAH_DELTA -> {
                    val value = if (FloatingTimerPrefs.isMahMeterActive(this)) {
                        val dateKey = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString()
                        todayBatteryReconciliation(now)?.let {
                            "M${formatFloatingMah(FloatingTimerPrefs.mahMeterMahDelta(this, it.appAttributedMah, dateKey))}"
                        } ?: "—"
                    } else "—"
                    DisplayRow(key, "mAh Meter normalized app-attributed battery", value, "↯")
                }
                else -> null
            }
            row
        }
        val style = FloatingInfoWindowPrefs.displayStyle(this)
        val rendered = rows.map { row ->
            when (style) {
                FloatingInfoWindowPrefs.STYLE_VALUES -> row.value
                FloatingInfoWindowPrefs.STYLE_ICONS -> "${row.symbol}  ${row.value}"
                else -> "${row.label}  ${row.value}"
            }
        }
        view.text = rendered.joinToString("\n").ifBlank { "No selected information" }
        view.contentDescription = "Prime ON floating battery information. ${rows.joinToString("; ") { "${it.label}: ${it.value}" }}. Touches pass through this window."
    }

    private fun readLiveSessionState(now: Long): BatteryHealth.LiveState? {
        if (cachedLiveSessionState != null && now - lastLiveSessionReadAt < LIVE_SESSION_REFRESH_MS) return cachedLiveSessionState
        val state = try { BatteryHealth.liveState(this, now) } catch (_: Exception) { null }
        cachedLiveSessionState = state
        lastLiveSessionReadAt = now
        return state
    }

    private fun chargingStatusLabel(intent: Intent?): String {
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return when {
            plugged || status == BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            status == BatteryManager.BATTERY_STATUS_FULL -> "Full"
            status == BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            status == BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            else -> "Unknown"
        }
    }

    private fun readInfoWindowStats(now: Long): InfoWindowStats? {
        if (cachedInfoStats != null && now - lastInfoStatsReadAt < INFO_STATS_REFRESH_MS) return cachedInfoStats
        val stats = try {
            val db = UsageAnalyticsDb(this)
            try {
                val start = todayStartMillis(now)
                val r = db.batteryReconciliationBetween(start, now + 1L, now)
                val average = if (r.appAttributionSampleCount > 0 && r.appAttributionMillis > 0L && r.appAttributedMah >= 0.0) {
                    r.appAttributedMah / (r.appAttributionMillis / 3_600_000.0)
                } else null
                InfoWindowStats(
                    onBatteryMillis = r.appAttributionMillis,
                    attributedMah = r.appAttributedMah,
                    attributedSamples = r.appAttributionSampleCount,
                    deviceMah = r.deviceDischargeMah,
                    deviceSamples = r.deviceSampleCount,
                    energyJoules = r.deviceDischargeJoules,
                    energySamples = r.deviceEnergySampleCount,
                    averageCurrentMa = average?.takeIf { it.isFinite() },
                    screenOnAveragePowerTodayW = db.screenOnAveragePowerW(start, now + 1L),
                    deviceLast1MinuteAveragePowerW = db.deviceAveragePowerW(now - 60_000L, now + 1L),
                    deviceLast5MinuteAveragePowerW = db.deviceAveragePowerW(now - 300_000L, now + 1L)
                )
            } finally { try { db.close() } catch (_: Exception) { } }
        } catch (_: Exception) { null }
        lastInfoStatsReadAt = now
        cachedInfoStats = stats
        return stats
    }

    private fun formatOverlayDuration(millis: Long): String {
        val totalSeconds = millis.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds / 60L) % 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) String.format(Locale.US, "%dh %02dm", hours, minutes)
            else String.format(Locale.US, "%dm %02ds", minutes, seconds)
    }

    private fun removeInfoWindow() {
        val view = infoWindowView
        if (view != null) {
            try { windowManager.removeView(view) } catch (_: Exception) { }
        }
        infoWindowView = null
        infoWindowParams = null
        lastInfoConfig = null
        FloatingInfoWindowPrefs.clearOverlayHeartbeat(this)
        infoHeartbeatWrittenAt = 0L
    }

    private fun todayStartMillis(now: Long): Long {
        val zone = java.time.ZoneId.systemDefault()
        return java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
    }

    private fun batteryIntent(): Intent? = try {
        registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    } catch (_: Exception) { null }

    private inline fun <T> withUsageDb(block: (UsageAnalyticsDb) -> T): T? {
        val db = try { UsageAnalyticsDb(this) } catch (_: Exception) { return null }
        return try { block(db) } catch (_: Exception) { null } finally { try { db.close() } catch (_: Exception) { } }
    }

    private fun applicationLabel(appPackage: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(appPackage, 0)).toString()
    } catch (_: Exception) { appPackage }

    /** Uses recorded screen-interactive intervals, so app time plus unattributed time are both included. */
    private fun todayScreenOnTime(now: Long): Long {
        val db = try { UsageAnalyticsDb(this) } catch (_: Exception) { return 0L }
        return try {
            val start = db.periodStart("Today", now) ?: return 0L
            db.screenRangeSummary(start, now, 1, now).totalMillis.coerceAtLeast(0L)
        } catch (_: Exception) {
            0L
        } finally {
            try { db.close() } catch (_: Exception) { }
        }
    }

    /** Same reconciled whole-day battery snapshot used by the Battery tab and the mAh Meter. */
    private fun todayBatteryReconciliation(now: Long): UsageAnalyticsDb.BatteryReconciliation? {
        return try {
            val start = todayStartMillis(now)
            val db = UsageAnalyticsDb(this)
            try { db.batteryReconciliationBetween(start, now + 1L, now) }
            finally { try { db.close() } catch (_: Exception) { } }
        } catch (_: Exception) { null }
    }

    /** Reads the app's accumulated foreground intervals from the same local database as the usage screen. */
    private fun todayTotalFor(appPackage: String, now: Long): Long {
        val db = try { UsageAnalyticsDb(this) } catch (_: Exception) { return 0L }
        return try {
            val start = db.periodStart("Today", now) ?: return 0L
            val total = db.appTotals(start, now).firstOrNull { it.packageName == appPackage }?.millis ?: 0L
            val hasOpenRecordedSession = db.recentAppSessions(start, now, 100)
                .any { it.packageName == appPackage && it.endedAt == null }
            if (hasOpenRecordedSession) total else total + (now - maxOf(foregroundSinceMillis, start)).coerceAtLeast(0L)
        } catch (_: Exception) {
            0L
        } finally {
            try { db.close() } catch (_: Exception) { }
        }
    }

    private fun updateTimerWindowTouchMode() {
        val view = timerView ?: return
        val params = layoutParams ?: return
        val passThrough = FloatingTimerPrefs.isMainUiVisible(this)
        val desiredFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (passThrough) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        val infoAlsoVisible = FloatingInfoWindowPrefs.isEnabled(this) &&
            infoWindowView?.let { it.isAttachedToWindow && it.visibility == View.VISIBLE } == true
        val overlap = infoAlsoVisible && overlaysOverlap(view, params, infoWindowView, infoWindowParams)
        val infoAlpha = FloatingInfoWindowPrefs.opacity(this) / 100f
        val combinedSafeTimerAlpha = if (overlap && infoAlpha < 0.80f) {
            ((0.80f - infoAlpha) / (1f - infoAlpha)).coerceIn(0f, 0.80f)
        } else if (overlap) 0f else 0.80f
        val allowedAlpha = if (passThrough) combinedSafeTimerAlpha else 1f
        val desiredAlpha = minOf(FloatingTimerPrefs.opacity(this) / 100f, allowedAlpha)
        if (params.flags != desiredFlags || kotlin.math.abs(params.alpha - desiredAlpha) > 0.001f) {
            params.flags = desiredFlags
            params.alpha = desiredAlpha
            try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
        }
    }

    private fun applyAppearance() {
        val view = timerView ?: return
        val size = FloatingTimerPrefs.sizeSp(this)
        val textColor = FloatingTimerPrefs.textColor(this)
        val backgroundColor = FloatingTimerPrefs.backgroundColor(this)
        val fillBackground = FloatingTimerPrefs.isBackgroundFillEnabled(this)
        val appearanceConfig = "$size|$textColor|$backgroundColor|$fillBackground"
        if (appearanceConfig != lastTimerAppearanceConfig) {
            view.setTextSize(size.toFloat())
            view.setTextColor(textColor)
            // Tighten the gap between stacked timer values by exactly 1sp.
            val currentLineSpacingPx = dp((size * 0.10f).toInt().coerceAtLeast(0)).toFloat()
            val oneSpPx = resources.displayMetrics.scaledDensity
            view.setLineSpacing(currentLineSpacingPx - oneSpPx, 1f)
            // Keep the existing 2sp gap on both sides of the value.
            val horizontal = (2f * resources.displayMetrics.scaledDensity).roundToLong().toInt().coerceAtLeast(2)
            val vertical = dp((size * 0.10f).toInt().coerceAtLeast(0))
            view.setPadding(horizontal, vertical, horizontal, vertical)
            view.background = createOverlayBackground(fillBackground, backgroundColor, textColor, dp((size * 1.15f).toInt().coerceAtLeast(5)), dp(1))
            lastSizeSp = size
            lastTimerAppearanceConfig = appearanceConfig
        }
    }

    /** Keeps the capsule content-sized while adding exactly 1dp to its measured width. */
    private fun updateTimerContentWidth(view: TextView) {
        val horizontalPadding = (2f * resources.displayMetrics.scaledDensity).roundToLong().toInt().coerceAtLeast(2)
        val widestLine = view.text?.toString().orEmpty().lines().maxOfOrNull { view.paint.measureText(it) } ?: 0f
        val exactWidth = kotlin.math.ceil(widestLine).toInt() + horizontalPadding * 2 + dp(1)
        view.minimumWidth = exactWidth.coerceAtLeast(0)
    }

    private fun createOverlayBackground(fill: Boolean, color: Int, textColor: Int, radiusPx: Int, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(if (fill) color else Color.TRANSPARENT)
            val strokeColor = if (fill) Color.argb(105, Color.red(textColor), Color.green(textColor), Color.blue(textColor))
                else Color.TRANSPARENT
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    private fun overlaysOverlap(
        timer: View,
        timerParams: WindowManager.LayoutParams,
        info: View?,
        infoParams: WindowManager.LayoutParams?
    ): Boolean {
        if (info?.isAttachedToWindow != true || infoParams == null) return false
        val timerWidth = timer.width.takeIf { it > 0 } ?: timerParams.width.coerceAtLeast(0)
        val timerHeight = timer.height.takeIf { it > 0 } ?: timerParams.height.coerceAtLeast(0)
        val infoWidth = info.width.takeIf { it > 0 } ?: infoParams.width.coerceAtLeast(0)
        val infoHeight = info.height.takeIf { it > 0 } ?: infoParams.height.coerceAtLeast(0)
        return timerParams.x < infoParams.x + infoWidth &&
            timerParams.x + timerWidth > infoParams.x &&
            timerParams.y < infoParams.y + infoHeight &&
            timerParams.y + timerHeight > infoParams.y
    }

    private fun formatTimer(durationMillis: Long): String {
        val totalSeconds = durationMillis.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds / 60L) % 60L
        val seconds = totalSeconds % 60L
        return when (FloatingTimerPrefs.timeFormat(this)) {
            FloatingTimerPrefs.TIME_FORMAT_HYBRID -> if (hours > 0L) {
                // Once an hour exists, display H:M; the seconds and '+' marker disappear.
                String.format(Locale.US, "%d:%02d", hours, minutes)
            } else {
                // '+' explicitly marks this as minutes:seconds, not hours:minutes.
                String.format(Locale.US, "+%02d:%02d", totalSeconds / 60L, seconds)
            }
            else -> String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        }
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        return appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }

    @Suppress("DEPRECATION")
    private fun startAsForeground() {
        val openApp = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
            else Notification.Builder(this)
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle(if (FloatingTimerPrefs.isEnabled(this)) "Prime ON floating displays are on" else "Prime ON floating information is on")
            .setContentText("Live battery information and the optional app timer")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Floating app timer", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps the optional floating app timer available while other apps are open"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun removeTimerView() {
        val view = timerView
        if (view != null) {
            try { windowManager.removeView(view) } catch (_: Exception) { }
        }
        timerView = null
        layoutParams = null
        FloatingTimerPrefs.clearOverlayHeartbeat(this)
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        foregroundStarted = false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Removing the launcher task is not an explicit request to turn the timer off.
        // START_STICKY remains the primary recovery path; WorkManager is the fallback if
        // HyperOS also tears down this foreground service after the task is dismissed.
        if (FloatingTimerPrefs.isEnabled(this) || FloatingInfoWindowPrefs.isEnabled(this)) {
            // Reconcile immediately as well as scheduling the persisted fallback. Either
            // independent overlay may have been detached by task cleanup.
            handler.post {
                if (FloatingTimerPrefs.isEnabled(this) && hasRequiredPermissions(this) && timerView?.isAttachedToWindow != true) {
                    ensureTimerView()
                    updateTimerWindowTouchMode()
                    updateTimerView(System.currentTimeMillis())
                }
                if (FloatingInfoWindowPrefs.isEnabled(this) && infoWindowView?.isAttachedToWindow != true) {
                    ensureInfoWindow()
                    updateInfoWindow(System.currentTimeMillis())
                }
            }
            try { MonitorRecoveryScheduler.scheduleImmediateRecovery(applicationContext) } catch (_: Exception) { }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        removeTimerView()
        removeInfoWindow()
        FloatingTimerPrefs.setServiceAlive(this, false)
        if (foregroundStarted) stopForegroundCompat()
        val recover = FloatingTimerPrefs.isEnabled(this) || FloatingInfoWindowPrefs.isEnabled(this)
        super.onDestroy()
        if (recover) {
            try { MonitorRecoveryScheduler.scheduleImmediateRecovery(applicationContext) } catch (_: Exception) { }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.usbtracker.local.FLOATING_TIMER_STOP"
        private const val CHANNEL_ID = "floating_app_timer"
        private const val NOTIFICATION_ID = 7310
        private const val SESSION_POLL_INTERVAL_MS = 2_000L
        private const val UI_REFRESH_INTERVAL_MS = 1_000L
        private const val HEARTBEAT_WRITE_INTERVAL_MS = 10_000L
        private const val OVERLAY_RETRY_INTERVAL_MS = 5_000L
        private const val MAH_METER_HOLD_MS = 3_000L
        private const val INFO_STATS_REFRESH_MS = 5_000L
        private const val LIVE_SESSION_REFRESH_MS = 2_000L
        private const val RUNTIME_PREDICTION_REFRESH_MS = 5_000L
        private const val MAX_TELEMETRY_AGE_MS = 30_000L
        private val APP_USAGE_INFO_FIELDS = setOf(
            FloatingInfoWindowPrefs.FIELD_SCREEN_TIME_TODAY,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_USAGE_TODAY,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_SESSION,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_NAME,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_MAH_TODAY,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_TODAY,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_ALL_TIME,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_1M,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_AVERAGE_POWER_5M,
            FloatingInfoWindowPrefs.FIELD_CURRENT_APP_REMAINING_TIME
        )

        fun hasRequiredPermissions(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) return false
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            @Suppress("DEPRECATION")
            return appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            ) == AppOpsManager.MODE_ALLOWED
        }

        fun start(context: Context) {
            val intent = Intent(context, FloatingAppTimerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FloatingAppTimerService::class.java).setAction(ACTION_STOP))
        }
    }
}
