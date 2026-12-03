package com.usbtracker.local

import android.content.Context
import java.util.concurrent.locks.ReentrantLock

/**
 * Serializes every foreground-session writer with battery interval attribution.
 * A battery sample first requests a fresh foreground reconciliation, then holds this
 * coordinator lock from the sensor timestamp through the attribution transaction.
 */
object ForegroundAttributionCoordinator {
    interface AccessibilitySynchronizer {
        /** Reconcile the focused app on the Accessibility service thread before returning. */
        fun requestForegroundReconciliation(timeoutMillis: Long): Boolean
    }

    private val attributionLock = ReentrantLock(true)

    @Volatile
    private var accessibilitySynchronizer: AccessibilitySynchronizer? = null

    fun registerAccessibilitySynchronizer(synchronizer: AccessibilitySynchronizer) {
        accessibilitySynchronizer = synchronizer
    }

    fun unregisterAccessibilitySynchronizer(synchronizer: AccessibilitySynchronizer) {
        if (accessibilitySynchronizer === synchronizer) accessibilitySynchronizer = null
    }

    fun requestImmediateForegroundReconciliation(timeoutMillis: Long = 1_500L): Boolean =
        accessibilitySynchronizer?.requestForegroundReconciliation(timeoutMillis) ?: false

    fun <T> withAttributionLock(block: () -> T): T {
        attributionLock.lock()
        return try {
            block()
        } finally {
            attributionLock.unlock()
        }
    }

    /**
     * Establishes the newest known foreground state before a battery interval is timestamped.
     * If neither foreground detector is enabled, stale open app sessions are closed and the
     * device-wide interval can still be recorded without assigning it to an unknown app.
     */
    fun synchronizeBeforeBatterySample(context: Context): Boolean {
        val now = System.currentTimeMillis()
        if (ForegroundAccessibilityState.isAvailable(context)) {
            val synchronizer = accessibilitySynchronizer ?: return false
            // A confirmed null/system focus closes the previous app session in the service;
            // the device-wide interval can still be retained without assigning it to an app.
            return synchronizer.requestForegroundReconciliation(1_500L)
        }

        if (UsageTrackingPrefs.isEnabled(context) || BatteryTrackingPrefs.isEnabled(context)) {
            val db = UsageAnalyticsDb(context)
            return try {
                val collector = UsageEventCollector(context, db)
                if (collector.hasUsageAccess()) {
                    // With Usage Access available, collection failure means the session timeline
                    // could not be confirmed. Do not advance the battery baseline in that case.
                    collector.collect()
                } else {
                    // The user can still collect whole-device discharge without Usage Access.
                    // Close any stale app row so no unknown app receives the device interval.
                    withAttributionLock {
                        val appClosed = db.closeApp(now)
                        val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                        val screenChanged = if (power.isInteractive) {
                            if (!db.hasOpenScreen()) db.openScreen(now)
                            false
                        } else db.closeScreen(now)
                        if (appClosed || screenChanged) {
                            try { UsageCompactionScheduler.enqueueAfterSessionCompletion(context) } catch (_: Exception) { }
                        }
                        true
                    }
                }
            } finally {
                db.close()
            }
        }

        // No foreground tracking source is enabled. Keep the independent whole-device battery
        // ledger usable, but never let a stale app session receive new samples.
        return withAttributionLock {
            val db = UsageAnalyticsDb(context)
            try {
                val appClosed = db.closeApp(now)
                val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                val screenChanged = if (power.isInteractive) {
                    if (!db.hasOpenScreen()) db.openScreen(now)
                    false
                } else db.closeScreen(now)
                if (appClosed || screenChanged) {
                    try { UsageCompactionScheduler.enqueueAfterSessionCompletion(context) } catch (_: Exception) { }
                }
                true
            } finally {
                db.close()
            }
        }
    }

    /** Runs a battery sample while foreground transitions and UsageEvents writes are excluded. */
    fun <T> runBatteryAttribution(block: () -> T): T = withAttributionLock(block)
}
