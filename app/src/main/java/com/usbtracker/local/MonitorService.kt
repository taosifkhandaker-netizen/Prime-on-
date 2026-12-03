package com.usbtracker.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.content.pm.ServiceInfo

class MonitorService : Service() {
    private lateinit var usbManager: UsbManager
    private lateinit var database: UsbDatabase
    private val handler = Handler(Looper.getMainLooper())
    private var firstScan = true
    private var receiverRegistered = false
    private var lastDeviceKeys: Set<String>? = null
    private var lastNotificationCount = -1

    // USB host and charging changes are event-driven. There is no USB polling loop.
    private val systemEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    handler.removeCallbacks(scanAfterUsbEvent)
                    handler.postDelayed(scanAfterUsbEvent, USB_EVENT_SETTLE_MS)
                }
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED -> {
                    handler.removeCallbacks(syncPowerAfterEvent)
                    handler.postDelayed(syncPowerAfterEvent, POWER_EVENT_SETTLE_MS)
                }
            }
        }
    }

    private val scanAfterUsbEvent = Runnable { scanUsbBus() }
    private val syncPowerAfterEvent = Runnable { syncCurrentPowerState(estimated = false) }

    override fun onCreate() {
        super.onCreate()
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        database = UsbDatabase(this)
        createNotificationChannel()
        startAsForeground()
        Prefs.setServiceAlive(this, true)
        registerSystemEvents()
        // One startup USB scan; subsequent scans happen only after USB attach/detach events.
        scanUsbBus()
        // Reconcile charging state in case monitoring starts while the phone is already plugged in.
        syncCurrentPowerState(estimated = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.setMonitoringEnabled(this, false)
            MonitorRecoveryScheduler.ensureScheduled(this)
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        Prefs.setServiceAlive(this, true)
        return START_STICKY
    }

    private fun registerSystemEvents() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemEvents, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(systemEvents, filter)
        }
        receiverRegistered = true
    }

    private fun scanUsbBus() {
        try {
            val devices = usbManager.deviceList.values.map { UsbDeviceInfo.from(it) }
            val keys = devices.map { it.key }.toSet()
            if (firstScan || keys != lastDeviceKeys) {
                database.syncDevices(devices, System.currentTimeMillis(), firstScan)
                firstScan = false
                lastDeviceKeys = keys
                val connected = database.getOpenSessions().size
                if (connected != lastNotificationCount) {
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    manager.notify(NOTIFICATION_ID, buildNotification(connected))
                    lastNotificationCount = connected
                }
                sendDashboardRefresh()
            }
        } catch (_: SecurityException) {
            // Some vendor builds restrict USB enumeration. Keep the service alive.
        } catch (_: Exception) {
            // A transient USB-bus error should not terminate the monitor.
        }
    }

    private fun syncCurrentPowerState(estimated: Boolean) {
        try {
            val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val sourceType = when {
                (plugged and BatteryManager.BATTERY_PLUGGED_USB) != 0 -> "USB power"
                (plugged and BatteryManager.BATTERY_PLUGGED_AC) != 0 -> "AC power"
                (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 -> "Wireless power"
                plugged != 0 -> "Other power"
                else -> null
            }
            database.syncPowerState(
                sourceType = sourceType,
                timestamp = System.currentTimeMillis(),
                estimated = estimated,
                note = if (estimated && sourceType != null) "Already connected when monitoring started; start time may be earlier" else ""
            )
            sendDashboardRefresh()
        } catch (_: Exception) {
            // Power-state reporting is supplementary; USB host monitoring continues independently.
        }
    }

    private fun sendDashboardRefresh() {
        sendBroadcast(Intent(ACTION_REFRESH).setPackage(packageName))
    }

    private fun startAsForeground() {
        val notification = buildNotification(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(connectedCount: Int?): Notification {
        val openApp = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 11,
            Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val status = connectedCount?.let { "$it USB device(s) connected" } ?: "Watching USB and charging events"
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Prime ON is monitoring")
            .setContentText(status)
            .setSubText("Events are stored on this phone")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stop)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "USB monitoring", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows that USB and charging connection monitoring is active"
                setShowBadge(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    /**
     * Removing the launcher task is not the same as Force stop. Keep the foreground service
     * running and enqueue a persisted check in case an OEM also tears the service down.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (Prefs.isMonitoringEnabled(this) && Prefs.isAutoRecoveryEnabled(this)) {
            try {
                MonitorRecoveryScheduler.scheduleImmediateRecovery(applicationContext)
            } catch (_: Exception) {
                // START_STICKY remains the primary recovery mechanism if scheduling is unavailable.
            }
        }
    }

    override fun onDestroy() {
        val shouldRecover = Prefs.isMonitoringEnabled(this) && Prefs.isAutoRecoveryEnabled(this)
        handler.removeCallbacks(scanAfterUsbEvent)
        handler.removeCallbacks(syncPowerAfterEvent)
        if (receiverRegistered) {
            try { unregisterReceiver(systemEvents) } catch (_: IllegalArgumentException) { }
            receiverRegistered = false
        }
        Prefs.setServiceAlive(this, false)
        if (::database.isInitialized) database.close()
        super.onDestroy()
        if (shouldRecover) {
            try {
                MonitorRecoveryScheduler.scheduleImmediateRecovery(applicationContext)
            } catch (_: Exception) {
                // START_STICKY remains the primary recovery mechanism if scheduling is unavailable.
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_REFRESH = "com.usbtracker.local.REFRESH"
        const val ACTION_STOP = "com.usbtracker.local.STOP"
        const val ACTION_RECOVERY = "com.usbtracker.local.ACTION_RECOVERY"
        private const val CHANNEL_ID = "usb_counter_monitor"
        private const val NOTIFICATION_ID = 4207
        private const val USB_EVENT_SETTLE_MS = 150L
        private const val POWER_EVENT_SETTLE_MS = 250L
    }
}
