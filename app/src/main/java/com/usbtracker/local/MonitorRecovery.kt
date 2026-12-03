package com.usbtracker.local

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.Settings
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.PeriodicWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Schedules event-triggered checks plus a 15-minute best-effort recovery backstop. */
object MonitorRecoveryScheduler {
    private const val UNIQUE_WORK_NAME = "usb_counter_recovery_15m"
    private const val LEGACY_UNIQUE_WORK_NAME = "usb_counter_eight_hour_recovery"
    private const val UNIQUE_IMMEDIATE_WORK_NAME = "usb_counter_immediate_recovery"

    /**
     * Requests a persisted, near-immediate health check after the launcher task is dismissed
     * or the monitor service is unexpectedly destroyed. The worker only starts missing
     * monitoring services; it never brings the dashboard/activity back to the screen.
     */
    fun scheduleImmediateRecovery(context: Context) {
        val app = context.applicationContext
        val usbRecoveryWanted = Prefs.isMonitoringEnabled(app) && Prefs.isAutoRecoveryEnabled(app)
        val usageRecoveryWanted = UsageTrackingPrefs.isEnabled(app)
        val batteryRecoveryWanted = BatteryTrackingPrefs.isEnabled(app) &&
            BatteryStatsCollector.hasRequiredPermissions(app)
        val sessionRecoveryWanted = BatterySessionCapturePrefs.isEnabled(app)
        val floatingRecoveryWanted = FloatingTimerPrefs.isEnabled(app) || FloatingInfoWindowPrefs.isEnabled(app)
        if (!usbRecoveryWanted && !usageRecoveryWanted && !batteryRecoveryWanted && !sessionRecoveryWanted && !floatingRecoveryWanted) return

        val request = OneTimeWorkRequestBuilder<MonitorRecoveryWorker>()
            .setInitialDelay(10, TimeUnit.SECONDS)
            .addTag(UNIQUE_IMMEDIATE_WORK_NAME)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            UNIQUE_IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun ensureScheduled(context: Context) {
        val usbRecoveryWanted = Prefs.isMonitoringEnabled(context) && Prefs.isAutoRecoveryEnabled(context)
        val usageRecoveryWanted = UsageTrackingPrefs.isEnabled(context)
        val batteryRecoveryWanted = BatteryTrackingPrefs.isEnabled(context) && BatteryStatsCollector.hasRequiredPermissions(context)
        val sessionRecoveryWanted = BatterySessionCapturePrefs.isEnabled(context)
        val floatingRecoveryWanted = FloatingTimerPrefs.isEnabled(context) || FloatingInfoWindowPrefs.isEnabled(context)
        if (!usbRecoveryWanted && !usageRecoveryWanted && !batteryRecoveryWanted && !sessionRecoveryWanted && !floatingRecoveryWanted) {
            cancel(context)
            return
        }

        val manager = WorkManager.getInstance(context.applicationContext)
        // Remove the previous eight-hour schedule introduced in older releases.
        manager.cancelUniqueWork(LEGACY_UNIQUE_WORK_NAME)
        val request = PeriodicWorkRequest.Builder(
            MonitorRecoveryWorker::class.java,
            15, TimeUnit.MINUTES,
            5, TimeUnit.MINUTES
        ).addTag(UNIQUE_WORK_NAME).build()

        manager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext).apply {
            cancelUniqueWork(UNIQUE_WORK_NAME)
            cancelUniqueWork(LEGACY_UNIQUE_WORK_NAME)
        }
    }
}

/**
 * Runs periodically or after task removal. If an enabled monitor service has disappeared,
 * this worker temporarily promotes itself to a foreground worker before asking Android to
 * restart the monitor. Android and OEM power policies can still defer or block the restart.
 */
class MonitorRecoveryWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val app = applicationContext
        val recoverUsb = Prefs.isMonitoringEnabled(app) && Prefs.isAutoRecoveryEnabled(app)
        val recoverUsage = UsageTrackingPrefs.isEnabled(app)
        val recoverBattery = BatteryTrackingPrefs.isEnabled(app) && BatteryStatsCollector.hasRequiredPermissions(app)
        val recoverSessionCapture = BatterySessionCapturePrefs.isEnabled(app)
        val recoverFloatingTimer = FloatingTimerPrefs.isEnabled(app)
        val recoverInfoWindow = FloatingInfoWindowPrefs.isEnabled(app)
        val recoverFloating = recoverFloatingTimer || recoverInfoWindow
        if (!recoverUsb && !recoverUsage && !recoverBattery && !recoverSessionCapture && !recoverFloating) {
            MonitorRecoveryScheduler.cancel(app)
            return Result.success()
        }
        val usageAccessAvailable = if (recoverUsage) {
            try {
                val analyticsDb = UsageAnalyticsDb(app)
                try { UsageEventCollector(app, analyticsDb).hasUsageAccess() } finally { analyticsDb.close() }
            } catch (_: Exception) { false }
        } else false
        if (recoverUsage && !usageAccessAvailable) UsageTrackingPrefs.setEnabled(app, false)

        val restartUsb = recoverUsb && !isServiceRunning(MonitorService::class.java)
        val shouldRestartUsageService = !isServiceRunning(UsageTrackingService::class.java) &&
            ((UsageTrackingPrefs.isEnabled(app) && usageAccessAvailable) || recoverBattery || recoverSessionCapture)
        val floatingServiceRunning = isServiceRunning(FloatingAppTimerService::class.java)
        val canRecoverTimer = recoverFloatingTimer && FloatingAppTimerService.hasRequiredPermissions(app)
        val canRecoverInfoWindow = recoverInfoWindow && Settings.canDrawOverlays(app)
        // A live FGS may outlive a detached overlay on HyperOS. Check each independent
        // display heartbeat so either one can be recreated without requiring Usage Access
        // for the battery-only information window.
        val timerOverlayMissing = canRecoverTimer && !FloatingTimerPrefs.isOverlayHeartbeatFresh(app)
        val infoOverlayMissing = canRecoverInfoWindow && !FloatingInfoWindowPrefs.isOverlayHeartbeatFresh(app)
        val shouldRestartFloatingTimer = (canRecoverTimer || canRecoverInfoWindow) &&
            (!floatingServiceRunning || timerOverlayMissing || infoOverlayMissing)
        if (!restartUsb && !shouldRestartUsageService && !shouldRestartFloatingTimer) return Result.success()

        return try {
            // A short foreground-worker window helps a subsequent FGS launch where the
            // platform permits it. Android/OEM power rules can still deny either restart.
            setForegroundAsync(createForegroundInfo()).get(15, TimeUnit.SECONDS)
            if (restartUsb) {
                val serviceIntent = Intent(app, MonitorService::class.java).apply {
                    action = MonitorService.ACTION_RECOVERY
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(serviceIntent) else app.startService(serviceIntent)
            }
            if (shouldRestartUsageService) UsageTrackingService.start(app)
            if (shouldRestartFloatingTimer) FloatingAppTimerService.start(app)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    @Suppress("DEPRECATION")
    private fun isServiceRunning(serviceClass: Class<*>): Boolean {
        val manager = applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == serviceClass.name }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        createNotificationChannel()
        val openApp = PendingIntent.getActivity(
            applicationContext,
            8201,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(applicationContext, RECOVERY_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_rotate)
            .setContentTitle("Prime ON background recovery")
            .setContentText("Restoring background monitoring")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                RECOVERY_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(RECOVERY_NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(
                    RECOVERY_CHANNEL_ID,
                    "USB monitor recovery",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Brief notification while Prime ON attempts to recover monitoring"
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        private const val RECOVERY_CHANNEL_ID = "usb_counter_recovery"
        private const val RECOVERY_NOTIFICATION_ID = 8202
    }
}
