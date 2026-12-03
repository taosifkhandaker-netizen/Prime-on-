package com.usbtracker.local

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** Shared gate prevents a background compaction transaction from racing backup/restore file copies. */
object UsageCompactionMutex {
    val lock = ReentrantLock(true)
}

/** Schedules permanent hourly aggregation, with a recurring backstop independent of collectors. */
object UsageCompactionScheduler {
    private const val UNIQUE_WORK_NAME = "usage-analytics-hourly-aggregation"
    private const val PERIODIC_WORK_NAME = "usage-analytics-hourly-aggregation-periodic"

    fun enqueue(context: Context, force: Boolean = false) {
        enqueueInternal(context, force, bypassHeartbeatThrottle = force)
    }

    /** A completed session bypasses the heartbeat throttle and requests an immediate coalesced pass. */
    fun enqueueAfterSessionCompletion(context: Context) {
        enqueueInternal(context, force = false, bypassHeartbeatThrottle = true)
    }

    @Synchronized private fun enqueueInternal(context: Context, force: Boolean, bypassHeartbeatThrottle: Boolean) {
        val appContext = context.applicationContext
        val workManager = WorkManager.getInstance(appContext)

        // WorkManager's minimum periodic interval is 15 minutes. Android may defer execution,
        // but this recurring request ensures compaction continues when no collector callback fires.
        val periodicRequest = PeriodicWorkRequestBuilder<UsageCompactionWorker>(
            PERIODIC_INTERVAL_MINUTES, TimeUnit.MINUTES
        ).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS).build()
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicRequest
        )

        // Heartbeat/focus callbacks can be frequent, so avoid repeated no-op jobs from those
        // sources. A real session-completion callback bypasses this guard; periodic work is also
        // an independent recovery path.
        val state = appContext.getSharedPreferences(SCHEDULER_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastRequested = state.getLong(KEY_LAST_HEARTBEAT_REQUEST, 0L)
        if (!bypassHeartbeatThrottle && now - lastRequested < HEARTBEAT_REQUEST_THROTTLE_MS) return
        // Record all accepted requests, including completion-triggered and forced runs, so a
        // nearby heartbeat does not immediately enqueue a redundant pass.
        state.edit().putLong(KEY_LAST_HEARTBEAT_REQUEST, now).apply()

        val request = OneTimeWorkRequestBuilder<UsageCompactionWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(
            UNIQUE_WORK_NAME,
            if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
    }

    private const val PERIODIC_INTERVAL_MINUTES = 15L
    private const val HEARTBEAT_REQUEST_THROTTLE_MS = 15L * 60L * 1000L
    private const val SCHEDULER_PREFS = "usage_compaction_scheduler"
    private const val KEY_LAST_HEARTBEAT_REQUEST = "last_heartbeat_compaction_request"
}

/** Processes bounded hourly aggregation transactions and retries any remaining backlog. */
class UsageCompactionWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        return try {
            repeat(MAX_BATCHES_PER_RUN) {
                if (isStopped) return Result.failure()
                val batch = UsageCompactionMutex.lock.run {
                    lock()
                    try {
                        // Open the helper only after acquiring the gate so restore can replace the
                        // database file without a stale worker connection remaining open.
                        val db = UsageAnalyticsDb(applicationContext)
                        try {
                            db.compactRawRecordsToHourly(
                                maxSessions = SESSIONS_PER_BATCH,
                                batteryAttributionEnabled = BatteryTrackingPrefs.isEnabled(applicationContext)
                            )
                        } finally {
                            db.close()
                        }
                    } finally {
                        unlock()
                    }
                }
                // Battery Health raw sample retention uses the same periodic cleanup backstop.
                // Stored session summaries and 60-day threshold captures are deliberately kept.
                BatteryHealth.pruneRawSamples(applicationContext)
                if (!batch.hasMore || batch.compactedRows == 0) return Result.success()
            }
            // A remaining backlog is processed by WorkManager's retry/backoff mechanism.
            Result.retry()
        } catch (_: Exception) {
            // The SQLite transaction rolls back on failure; the same raw rows can be retried safely.
            Result.retry()
        }
    }

    companion object {
        private const val SESSIONS_PER_BATCH = 200
        private const val MAX_BATCHES_PER_RUN = 5
    }
}
