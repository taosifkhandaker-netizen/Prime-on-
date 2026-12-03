package com.usbtracker.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** User-enabled background collector. Checks UsageEvents about once a minute while the CPU is awake. */
class UsageTrackingService : Service() {
    private lateinit var collector: UsageEventCollector
    private lateinit var usageDb: UsageAnalyticsDb
    private val handler = Handler(Looper.getMainLooper())
    private val telemetryExecutor = Executors.newSingleThreadExecutor()
    private val usageCollectionExecutor = Executors.newSingleThreadExecutor()
    private val telemetrySampleQueued = AtomicBoolean(false)
    private val usageCollectionQueued = AtomicBoolean(false)
    @Volatile private var serviceDestroyed = false
    private val batteryTick = object : Runnable {
        override fun run() {
            if (!BatterySessionCapturePrefs.isEnabled(this@UsageTrackingService) &&
                !BatteryTrackingPrefs.isEnabled(this@UsageTrackingService)) return
            val screenInteractive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
            val currentlyCharging = try { isChargingFromStickyBatteryState() } catch (_: Exception) { false }
            if (!screenInteractive && !currentlyCharging) {
                // Discharging work is event-driven across screen-off; do not keep waking
                // this service just to poll the screen/plug state once per sample interval.
                handler.removeCallbacks(this)
                return
            }
            try {
                // Poll UsageEvents more often when the Accessibility foreground detector is not active.
                if (screenInteractive && UsageTrackingPrefs.isEnabled(this@UsageTrackingService) &&
                    !ForegroundAccessibilityState.isAvailable(this@UsageTrackingService) && collector.hasUsageAccess()) {
                    scheduleUsageCollection()
                }
                if (screenInteractive) {
                    if (BatteryTrackingPrefs.isEnabled(this@UsageTrackingService)) BatteryStatsCollector.sampleAsync(this@UsageTrackingService)
                    if (telemetrySampleQueued.compareAndSet(false, true)) telemetryExecutor.execute {
                        try {
                            val reading = BatteryTelemetryEngine.sample(this@UsageTrackingService)
                            RemainingDischargeMonitor.sample(this@UsageTrackingService, reading)
                        } catch (_: Exception) { } finally { telemetrySampleQueued.set(false) }
                    }
                } else if (currentlyCharging && telemetrySampleQueued.compareAndSet(false, true)) {
                    // Screen-off charging exception: capture session-health telemetry and power,
                    // but never run app attribution or UsageEvents collection.
                    telemetryExecutor.execute {
                        try { BatteryTelemetryEngine.sample(this@UsageTrackingService) }
                        catch (_: Exception) { } finally { telemetrySampleQueued.set(false) }
                    }
                }
            } catch (_: Exception) {
                // A missed sample is handled by the collector's bounded-gap baseline reset.
            }
            handler.postDelayed(this, BatterySamplingPrefs.intervalMillis(this@UsageTrackingService))
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    try { BatteryHealth.onScreenStateChanged(this@UsageTrackingService, false) } catch (_: Exception) { }
                    try { BatteryStatsCollector.resetTrackingBaseline(this@UsageTrackingService) } catch (_: Exception) { }
                    try {
                        val reading = BatteryTelemetryEngine.sample(this@UsageTrackingService, forceRead = true)
                        RemainingDischargeMonitor.sample(this@UsageTrackingService, reading)
                    } catch (_: Exception) { }
                    if (isChargingFromStickyBatteryState()) startBatteryTickWhenAllowed() else handler.removeCallbacks(batteryTick)
                }
                Intent.ACTION_SCREEN_ON -> {
                    try { BatteryHealth.onScreenStateChanged(this@UsageTrackingService, true) } catch (_: Exception) { }
                    try { BatteryStatsCollector.resetTrackingBaseline(this@UsageTrackingService) } catch (_: Exception) { }
                    try {
                        val reading = BatteryTelemetryEngine.sample(this@UsageTrackingService, forceRead = true)
                        RemainingDischargeMonitor.sample(this@UsageTrackingService, reading)
                    } catch (_: Exception) { }
                    startBatteryTickWhenAllowed()
                }
                Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                    val connected = intent.action == Intent.ACTION_POWER_CONNECTED
                    try {
                        val reading = BatteryTelemetryEngine.sample(this@UsageTrackingService, pluggedOverride = connected, forceRead = true)
                        RemainingDischargeMonitor.sample(this@UsageTrackingService, reading)
                    } catch (_: Exception) { }
                    if (connected || (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) {
                        startBatteryTickWhenAllowed(forceCharging = connected)
                    } else {
                        handler.removeCallbacks(batteryTick)
                    }
                }
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val usageEnabled = UsageTrackingPrefs.isEnabled(this@UsageTrackingService)
            if (usageEnabled && !collector.hasUsageAccess()) {
                UsageTrackingPrefs.setEnabled(this@UsageTrackingService, false)
                MonitorRecoveryScheduler.ensureScheduled(this@UsageTrackingService)
            }
            if (!UsageTrackingPrefs.isEnabled(this@UsageTrackingService) &&
                !BatteryTrackingPrefs.isEnabled(this@UsageTrackingService) &&
                !BatterySessionCapturePrefs.isEnabled(this@UsageTrackingService)) {
                stopForegroundCompat()
                stopSelf()
                return
            }
            try {
                if (UsageTrackingPrefs.isEnabled(this@UsageTrackingService)) scheduleUsageCollection()
            } catch (_: Exception) {
                // A transient collection error must not terminate background monitoring.
            }
            handler.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        usageDb = UsageAnalyticsDb(this)
        collector = UsageEventCollector(this, usageDb)
        createNotificationChannel()
        try { BatteryHealth.onScreenStateChanged(this, (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) } catch (_: Exception) { }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED) else @Suppress("DEPRECATION") registerReceiver(screenReceiver, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            UsageTrackingPrefs.setEnabled(this, false)
            MonitorRecoveryScheduler.ensureScheduled(this)
            handler.removeCallbacks(tick)
            if (!BatteryTrackingPrefs.isEnabled(this) && !BatterySessionCapturePrefs.isEnabled(this)) {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            // The same foreground service continues the shared session telemetry stream.
            startAsForeground()
            startBatteryTickWhenAllowed()
            handler.postDelayed(tick, UPDATE_INTERVAL_MS)
            return START_STICKY
        }

        if (UsageTrackingPrefs.isEnabled(this) && !collector.hasUsageAccess()) {
            UsageTrackingPrefs.setEnabled(this, false)
            MonitorRecoveryScheduler.ensureScheduled(this)
        }
        if (!UsageTrackingPrefs.isEnabled(this) && !BatteryTrackingPrefs.isEnabled(this) &&
            !BatterySessionCapturePrefs.isEnabled(this)) {
            handler.removeCallbacks(tick)
            UsageTrackingPrefs.setServiceAlive(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        startAsForeground()
        UsageTrackingPrefs.setServiceAlive(this, true)
        handler.removeCallbacks(tick)
        if (UsageTrackingPrefs.isEnabled(this)) scheduleUsageCollection()
        startBatteryTickWhenAllowed()
        handler.postDelayed(tick, UPDATE_INTERVAL_MS)
        return START_STICKY
    }

    /** Starts periodic battery work only while interactive or while charging off-screen. */
    private fun startBatteryTickWhenAllowed(forceCharging: Boolean = false) {
        if (!BatteryTrackingPrefs.isEnabled(this) && !BatterySessionCapturePrefs.isEnabled(this)) return
        val screenInteractive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val charging = forceCharging || isChargingFromStickyBatteryState()
        handler.removeCallbacks(batteryTick)
        if (screenInteractive || charging) handler.post(batteryTick)
    }

    /** Reads only the sticky battery state to decide whether off-screen sampling is permitted. */
    private fun isChargingFromStickyBatteryState(): Boolean {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    /** Runs UsageEvents queries and SQLite reconciliation away from the app's main thread. */
    private fun scheduleUsageCollection() {
        if (!UsageTrackingPrefs.isEnabled(this) || !(getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) return
        if (!usageCollectionQueued.compareAndSet(false, true)) return
        try {
            usageCollectionExecutor.execute {
                var collected = false
                try {
                    collected = collector.runExclusively {
                        if (!serviceDestroyed && UsageTrackingPrefs.isEnabled(this@UsageTrackingService)) {
                            collector.collect()
                        } else false
                    }
                } catch (_: Exception) {
                    // Collector persists collection errors; a later scheduled run can recover.
                } finally {
                    usageCollectionQueued.set(false)
                }
                if (collected) sendUsageRefresh()
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            usageCollectionQueued.set(false)
        }
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 7301, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 7302, Intent(this, UsageTrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notificationBuilder = builder
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle(
                if (UsageTrackingPrefs.isEnabled(this) && BatteryTrackingPrefs.isEnabled(this)) "Usage and battery tracking active"
                else if (BatteryTrackingPrefs.isEnabled(this)) "Per-app battery tracking active"
                else if (UsageTrackingPrefs.isEnabled(this)) "Screen & app usage tracking active"
                else "Battery session history active"
            )
            .setContentText(
                if (BatteryTrackingPrefs.isEnabled(this) || BatterySessionCapturePrefs.isEnabled(this)) "Shared battery telemetry requested every ${BatterySamplingPrefs.seconds(this)} sec while awake"
                else "Usage history updates about every minute while device is awake"
            )
            .setSubText("Battery-saving: no permanent CPU wake lock")
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        // This action stops the UsageEvents collector only; battery sampling has its own switch.
        if (UsageTrackingPrefs.isEnabled(this)) {
            notificationBuilder.addAction(android.R.drawable.ic_media_pause, "Stop usage", stop)
        }
        return notificationBuilder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Screen and app usage tracking", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Indicates that Prime ON is collecting local screen and foreground app usage events"
                    setShowBadge(false)
                }
            )
        }
    }

    private fun sendUsageRefresh() {
        sendBroadcast(Intent(ACTION_USAGE_REFRESH).setPackage(packageName))
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
    }

    override fun onDestroy() {
        serviceDestroyed = true
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        handler.removeCallbacks(tick)
        handler.removeCallbacks(batteryTick)
        telemetryExecutor.shutdownNow()
        UsageTrackingPrefs.setServiceAlive(this, false)
        if (::usageDb.isInitialized) {
            // Queue the DB close behind any in-flight collection. Do not wait on the shared
            // collector lock from the main thread during Service teardown.
            try {
                usageCollectionExecutor.execute {
                    try { collector.runExclusively { usageDb.close() } } catch (_: Exception) { }
                }
                usageCollectionExecutor.shutdown()
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                usageCollectionExecutor.shutdownNow()
            }
        } else {
            usageCollectionExecutor.shutdownNow()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.usbtracker.local.USAGE_STOP"
        const val ACTION_USAGE_REFRESH = "com.usbtracker.local.USAGE_REFRESH"
        private const val CHANNEL_ID = "usb_counter_usage_tracking"
        private const val NOTIFICATION_ID = 7303
        private const val UPDATE_INTERVAL_MS = 60_000L

        fun start(context: Context) {
            val intent = Intent(context, UsageTrackingService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, UsageTrackingService::class.java).setAction(ACTION_STOP))
        }
    }
}

object UsageTrackingPrefs {
    private const val FILE = "usage_tracking_settings"
    private const val KEY_ENABLED = "background_updates_enabled"
    private const val KEY_ALIVE = "background_service_alive"
    private const val KEY_USAGE_EVENTS_ERROR = "usage_events_collection_error"
    private const val KEY_ACCESSIBILITY_ERROR = "accessibility_collection_error"

    fun isEnabled(context: Context): Boolean = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, value: Boolean) { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply() }
    fun isServiceAlive(context: Context): Boolean = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_ALIVE, false)
    fun setServiceAlive(context: Context, value: Boolean) { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_ALIVE, value).apply() }

    /** Stores database collection errors separately for the two independent foreground detectors. */
    fun recordCollectionError(context: Context, source: String, error: Exception) {
        val key = if (source == "Accessibility") KEY_ACCESSIBILITY_ERROR else KEY_USAGE_EVENTS_ERROR
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(key, "$source: ${detail.take(100)}")
            .apply()
        context.sendBroadcast(Intent(ACTION_COLLECTION_STATUS_CHANGED).setPackage(context.packageName))
    }

    fun clearCollectionError(context: Context, source: String) {
        val key = if (source == "Accessibility") KEY_ACCESSIBILITY_ERROR else KEY_USAGE_EVENTS_ERROR
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!prefs.contains(key)) return
        prefs.edit().remove(key).apply()
        context.sendBroadcast(Intent(ACTION_COLLECTION_STATUS_CHANGED).setPackage(context.packageName))
    }

    fun lastCollectionError(context: Context): String? {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return prefs.getString(KEY_USAGE_EVENTS_ERROR, null)
            ?: prefs.getString(KEY_ACCESSIBILITY_ERROR, null)
    }

    private const val ACTION_COLLECTION_STATUS_CHANGED = "com.usbtracker.local.COLLECTION_STATUS_CHANGED"
}
