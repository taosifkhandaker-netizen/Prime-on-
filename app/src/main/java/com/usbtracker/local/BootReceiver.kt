package com.usbtracker.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

/** Shared reboot reconciliation for receiver, UsageEvents collection, and battery sampling. */
internal object UsageAnalyticsRecovery {
    fun reconcile(
        context: Context,
        database: UsageAnalyticsDb? = null,
        forceBootBoundary: Boolean = false
    ): Boolean = ForegroundAttributionCoordinator.withAttributionLock {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val bootTime = (now - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
        val bootCount = try {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) { -1 }
        val usageDb = database ?: UsageAnalyticsDb(appContext)
        val ownsDatabase = database == null
        try {
            val didRecover = usageDb.reconcileTrackingBoot(
                bootCount = bootCount,
                bootTimeEstimate = bootTime,
                now = now,
                legacyBatteryBaselineAt = BatteryStatsCollector.legacyBaselineTime(appContext),
                forceBootBoundary = forceBootBoundary
            )
            if (didRecover) {
                // Reset only transient baselines/watermarks. Historical aggregates are preserved;
                // open source sessions were conservatively closed at the last trusted heartbeat.
                check(appContext.getSharedPreferences("usage_analytics_state", Context.MODE_PRIVATE)
                    .edit().putLong("last_event_time", 0L).commit()) {
                    "Could not reset usage-event collection watermark after reboot"
                }
                BatteryStatsCollector.clearLegacyBaselinePreferences(appContext)
                usageDb.completeTrackingBootRecovery()
            }
            didRecover
        } finally {
            if (ownsDatabase) usageDb.close()
        }
    }

}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        try {
            UsageAnalyticsRecovery.reconcile(
                context,
                forceBootBoundary = intent.action == Intent.ACTION_BOOT_COMPLETED
            )
        } catch (_: Exception) {
            // Tracking services will retry recovery when they next start; do not mutate raw history.
        }
        MonitorRecoveryScheduler.ensureScheduled(context)

        // A user-enabled overlay is independent of USB monitoring. Restore it after reboot
        // and app updates whenever both required user permissions are still granted.
        val restoreFloatingTimer = FloatingTimerPrefs.isEnabled(context) &&
            FloatingAppTimerService.hasRequiredPermissions(context)
        val restoreFloatingInfo = FloatingInfoWindowPrefs.isEnabled(context) && Settings.canDrawOverlays(context)
        if (restoreFloatingTimer || restoreFloatingInfo) {
            try { FloatingAppTimerService.start(context) } catch (_: Exception) {
                // HyperOS may require Background autostart / unrestricted battery access.
            }
        }

        if (Prefs.isMonitoringEnabled(context)) {
            try {
                val service = Intent(context, MonitorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(service)
                else context.startService(service)
            } catch (_: Exception) {
                // HyperOS/OEM rules may require the user to reopen the app.
            }
        }

        val batteryTrackingReady = BatteryTrackingPrefs.isEnabled(context) &&
            BatteryStatsCollector.hasRequiredPermissions(context)
        val sessionCaptureReady = BatterySessionCapturePrefs.isEnabled(context)
        if (UsageTrackingPrefs.isEnabled(context) || batteryTrackingReady || sessionCaptureReady) {
            try {
                val usageReady = if (UsageTrackingPrefs.isEnabled(context)) {
                    val analyticsDb = UsageAnalyticsDb(context)
                    try { UsageEventCollector(context, analyticsDb).hasUsageAccess() } finally { analyticsDb.close() }
                } else false
                if (usageReady || batteryTrackingReady || sessionCaptureReady) UsageTrackingService.start(context)
            } catch (_: Exception) {
                // The collector can be started manually when the app is next opened.
            }
        }
    }
}
