package com.usbtracker.local

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Uses the currently input-focused application window as the foreground-app signal.
 * Only the package name and event timestamp are stored; view text and node contents are never read.
 */
class ForegroundWindowAccessibilityService : AccessibilityService(), ForegroundAttributionCoordinator.AccessibilitySynchronizer {
    private lateinit var usageDb: UsageAnalyticsDb
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var databasePaused = false
    private var lastWindowEventPackage: String? = null
    private var lastWindowEventAt = 0L
    private var currentAttributedPackage: String? = null
    private var homePackageResolved = false
    private var defaultHomePackage: String? = null
    private var lastHealthHeartbeatAt = 0L

    private fun openScreenSafely(at: Long) = ForegroundAttributionCoordinator.withAttributionLock {
        try {
            usageDb.openScreen(at)
            UsageTrackingPrefs.clearCollectionError(this, "Accessibility")
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(this, "Accessibility", e)
        }
    }

    private fun closeScreenSafely(at: Long): Boolean = ForegroundAttributionCoordinator.withAttributionLock {
        try {
            usageDb.closeScreen(at).also { UsageTrackingPrefs.clearCollectionError(this, "Accessibility") }
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(this, "Accessibility", e)
            false
        }
    }

    private fun closeAppSafely(at: Long): Boolean = ForegroundAttributionCoordinator.withAttributionLock {
        try {
            usageDb.closeApp(at).also { UsageTrackingPrefs.clearCollectionError(this, "Accessibility") }
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(this, "Accessibility", e)
            false
        }
    }

    private val updateFocusedWindow = Runnable { recordFocusedApplication() }
    private val pollFocusedWindow = object : Runnable {
        override fun run() {
            if (databasePaused || !::usageDb.isInitialized) return
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!power.isInteractive) {
                val at = System.currentTimeMillis()
                ForegroundAttributionCoordinator.withAttributionLock {
                    val screenClosed = closeScreenSafely(at)
                    val appClosed = closeAppSafely(at)
                    if (screenClosed || appClosed) UsageCompactionScheduler.enqueueAfterSessionCompletion(this@ForegroundWindowAccessibilityService)
                    currentAttributedPackage = null
                }
                // Keep polling. A brief non-interactive flicker must not stop tracking until
                // the next SCREEN_ON broadcast, which some firmware does not send again.
                handler.postDelayed(this, FOCUS_POLL_INTERVAL_MS)
                return
            }
            try {
                if (!usageDb.hasOpenScreen()) openScreenSafely(System.currentTimeMillis())
            } catch (e: Exception) {
                UsageTrackingPrefs.recordCollectionError(this@ForegroundWindowAccessibilityService, "Accessibility", e)
            }
            recordFocusedApplication()
            recordTrackingHealthHeartbeat()
            handler.postDelayed(this, FOCUS_POLL_INTERVAL_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val at = System.currentTimeMillis()
            when (intent?.action) {
                ACTION_PAUSE_DATABASE -> {
                    // Mark paused before touching SQLite so no queued focus callback can reopen a row.
                    databasePaused = true
                    currentAttributedPackage = null
                    handler.removeCallbacks(updateFocusedWindow)
                    handler.removeCallbacks(pollFocusedWindow)
                    ForegroundAccessibilityState.setConnected(this@ForegroundWindowAccessibilityService, false)
                    if (::usageDb.isInitialized) {
                        // Close active intervals before backup/restore replaces the SQLite file.
                        // Resume opens fresh intervals, avoiding stale open rows in a restored DB.
                        ForegroundAttributionCoordinator.withAttributionLock {
                            closeAppSafely(at)
                            closeScreenSafely(at)
                            try { usageDb.close() } catch (_: Exception) { }
                        }
                    }
                }
                ACTION_RESUME_DATABASE -> {
                    if (::usageDb.isInitialized) try { usageDb.close() } catch (_: Exception) { }
                    usageDb = UsageAnalyticsDb(this@ForegroundWindowAccessibilityService)
                    databasePaused = false
                    ForegroundAccessibilityState.setConnected(this@ForegroundWindowAccessibilityService, true)
                    val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                    if (power.isInteractive) {
                        ForegroundAttributionCoordinator.withAttributionLock { openScreenSafely(at) }
                        startFocusPolling(0L)
                    }
                    currentAttributedPackage = null
                    scheduleFocusRefresh(0L)
                }
                Intent.ACTION_SCREEN_OFF -> if (!databasePaused) {
                    handler.removeCallbacks(pollFocusedWindow)
                    ForegroundAttributionCoordinator.withAttributionLock {
                        val screenClosed = closeScreenSafely(at)
                        val appClosed = closeAppSafely(at)
                        if (screenClosed || appClosed) UsageCompactionScheduler.enqueueAfterSessionCompletion(this@ForegroundWindowAccessibilityService)
                        currentAttributedPackage = null
                    }
                }
                Intent.ACTION_SCREEN_ON -> if (!databasePaused) {
                    ForegroundAttributionCoordinator.withAttributionLock {
                        openScreenSafely(at)
                        currentAttributedPackage = null
                    }
                    startFocusPolling()
                    scheduleFocusRefresh()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        usageDb = UsageAnalyticsDb(this)
        databasePaused = false
        ForegroundAttributionCoordinator.registerAccessibilitySynchronizer(this)
        ForegroundAccessibilityState.setConnected(this, true)
        registerScreenReceiver()
        try { UsageCompactionScheduler.enqueue(this) } catch (_: Exception) { }

        // Ask for interactive windows explicitly. This is also declared in the XML config.
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }

        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (power.isInteractive) {
            openScreenSafely(System.currentTimeMillis())
            startFocusPolling(0L)
        }
        scheduleFocusRefresh(0L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val eventType = event?.eventType ?: return
        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                // Keep a short-lived package hint from actual window/view focus events. On some
                // vendor ROMs the window list briefly reports Home as focused during an app's
                // expand-to-full-screen transition even though the app emitted the focus event.
                if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                    eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED
                ) {
                    event.packageName?.toString()?.takeIf { it.isNotBlank() }?.let {
                        lastWindowEventPackage = it
                        lastWindowEventAt = System.currentTimeMillis()
                    }
                }
                if (eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                    try { UsageCompactionScheduler.enqueue(this) } catch (_: Exception) { }
                }
                scheduleFocusRefresh()
            }
        }
    }

    override fun onInterrupt() {
        // This service produces no spoken or visual feedback. Keep passive focus monitoring alive;
        // onUnbind() is the lifecycle callback that releases tracking when Android disconnects it.
    }

    private fun scheduleFocusRefresh(delayMillis: Long = FOCUS_DEBOUNCE_MS) {
        handler.removeCallbacks(updateFocusedWindow)
        handler.postDelayed(updateFocusedWindow, delayMillis)
    }

    private fun startFocusPolling(delayMillis: Long = FOCUS_POLL_INTERVAL_MS) {
        handler.removeCallbacks(pollFocusedWindow)
        handler.postDelayed(pollFocusedWindow, delayMillis)
    }

    /**
     * Prefer the application window with input focus. If an IME or transient system window
     * takes focus, retain the active application window instead of attributing time to it.
     */
    private fun findFocusedApplicationPackage(): String? {
        val interactiveWindows = try {
            windows
        } catch (_: Exception) {
            emptyList()
        }

        try {
            val applicationWindows = interactiveWindows.filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION
            }
            val focusedApplication = applicationWindows.firstOrNull { it.isFocused }
            val activeApplication = applicationWindows.firstOrNull { it.isActive }
            val focusedPackage = focusedApplication?.let { packageFromWindow(it) }
            val activePackage = activeApplication?.let { packageFromWindow(it) }
            val now = System.currentTimeMillis()
            val eventHint = lastWindowEventPackage?.takeIf {
                now - lastWindowEventAt in 0L..FOCUS_HINT_TTL_MS &&
                    applicationWindows.any { window -> packageFromWindow(window) == it }
            }

            if (!focusedPackage.isNullOrBlank()) {
                // Some vendor multi-window transitions briefly leave Home as the reported focused
                // window while a non-launcher app emitted the actual window/view focus event.
                if (isDefaultHomePackage(focusedPackage)) {
                    if (!eventHint.isNullOrBlank() && !isDefaultHomePackage(eventHint)) {
                        return eventHint
                    }
                    if (!activePackage.isNullOrBlank() && !isDefaultHomePackage(activePackage)) {
                        return activePackage
                    }
                }
                return focusedPackage
            }
            if (!activePackage.isNullOrBlank()) return activePackage
            if (!eventHint.isNullOrBlank()) return eventHint
        } finally {
            // AccessibilityWindowInfo instances are pooled on older Android releases.
            @Suppress("DEPRECATION")
            interactiveWindows.forEach { try { it.recycle() } catch (_: Exception) { } }
        }

        // Fallback for firmware that exposes an active root but an incomplete window list.
        val activeRoot = try { rootInActiveWindow } catch (_: Exception) { null } ?: return null
        val rootWindow = try { activeRoot.window } catch (_: Exception) { null }
        return try {
            if (rootWindow?.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                activeRoot.packageName?.toString()?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            @Suppress("DEPRECATION")
            try { rootWindow?.recycle() } catch (_: Exception) { }
            @Suppress("DEPRECATION")
            activeRoot.recycle()
        }
    }

    private fun isDefaultHomePackage(packageName: String): Boolean {
        if (!homePackageResolved) {
            defaultHomePackage = try {
                val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.packageName
            } catch (_: Exception) {
                null
            }
            homePackageResolved = true
        }
        return defaultHomePackage == packageName
    }

    private fun packageFromWindow(window: AccessibilityWindowInfo): String? {
        val root = try { window.root } catch (_: Exception) { null } ?: return null
        return try {
            root.packageName?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }
    }

    private fun recordTrackingHealthHeartbeat() {
        val now = System.currentTimeMillis()
        if (now - lastHealthHeartbeatAt < 60_000L) return
        lastHealthHeartbeatAt = now
        try {
            usageDb.recordUsageHeartbeat(
                now,
                usageAvailable = ForegroundAccessibilityState.isAvailable(this) || UsageTrackingPrefs.isEnabled(this),
                batteryEnabled = BatteryTrackingPrefs.isEnabled(this),
                permissionAvailable = true
            )
            // Accessibility can be the only foreground tracker. Keep hourly aggregation scheduled
            // even when the UsageTracking foreground service is not running.
            UsageCompactionScheduler.enqueue(this)
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(this, "Accessibility", e)
        }
    }

    private fun recordFocusedApplication() {
        if (!::usageDb.isInitialized || databasePaused) return
        ForegroundAttributionCoordinator.withAttributionLock {
            reconcileCurrentForegroundAt(System.currentTimeMillis())
        }
    }

    /** Re-reads the active application synchronously for a battery sample barrier. */
    private fun reconcileCurrentForegroundAt(at: Long): Boolean {
        if (!::usageDb.isInitialized || databasePaused) return false
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) {
            val appClosed = closeAppSafely(at)
            val screenClosed = closeScreenSafely(at)
            currentAttributedPackage = null
            if (appClosed || screenClosed) UsageCompactionScheduler.enqueueAfterSessionCompletion(this)
            return true
        }

        val focusedPackage = findFocusedApplicationPackage()
        if (focusedPackage.isNullOrBlank()) {
            val appClosed = closeAppSafely(at)
            currentAttributedPackage = null
            if (appClosed) UsageCompactionScheduler.enqueueAfterSessionCompletion(this)
            // A null/system-focused window is a confirmed "no app" attribution state.
            // Battery sampling can still record whole-device discharge without crediting a stale app.
            return true
        }
        return try {
            if (!usageDb.hasOpenScreen()) openScreenSafely(at)
            val previousPackage = ForegroundAccessibilityState.lastPackage(this)
            val sessionCompleted = usageDb.openApp(focusedPackage, at)
            UsageTrackingPrefs.clearCollectionError(this, "Accessibility")
            if (sessionCompleted) UsageCompactionScheduler.enqueueAfterSessionCompletion(this)
            currentAttributedPackage = focusedPackage
            ForegroundAccessibilityState.setLastPackage(this, focusedPackage, at)
            if (previousPackage != focusedPackage) {
                sendBroadcast(Intent(UsageTrackingService.ACTION_USAGE_REFRESH).setPackage(packageName))
            }
            true
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(this, "Accessibility", e)
            false
        }
    }

    override fun requestForegroundReconciliation(timeoutMillis: Long): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return ForegroundAttributionCoordinator.withAttributionLock {
                reconcileCurrentForegroundAt(System.currentTimeMillis())
            }
        }
        val completed = CountDownLatch(1)
        val success = AtomicBoolean(false)
        val posted = handler.post {
            try {
                success.set(ForegroundAttributionCoordinator.withAttributionLock {
                    reconcileCurrentForegroundAt(System.currentTimeMillis())
                })
            } finally {
                completed.countDown()
            }
        }
        if (!posted) return false
        return try {
            completed.await(timeoutMillis.coerceIn(100L, 3_000L), TimeUnit.MILLISECONDS) && success.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(ACTION_PAUSE_DATABASE)
            addAction(ACTION_RESUME_DATABASE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ForegroundAttributionCoordinator.unregisterAccessibilitySynchronizer(this)
        releaseCurrentAppSession()
        ForegroundAccessibilityState.setConnected(this, false)
        handler.removeCallbacks(updateFocusedWindow)
        handler.removeCallbacks(pollFocusedWindow)
        unregisterScreenReceiverSafely()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ForegroundAttributionCoordinator.unregisterAccessibilitySynchronizer(this)
        releaseCurrentAppSession()
        ForegroundAccessibilityState.setConnected(this, false)
        handler.removeCallbacks(updateFocusedWindow)
        handler.removeCallbacks(pollFocusedWindow)
        unregisterScreenReceiverSafely()
        if (::usageDb.isInitialized) usageDb.close()
        super.onDestroy()
    }

    private fun releaseCurrentAppSession() {
        ForegroundAttributionCoordinator.withAttributionLock {
            try {
                if (::usageDb.isInitialized && !databasePaused) {
                    val at = System.currentTimeMillis()
                    val appClosed = closeAppSafely(at)
                    val screenClosed = closeScreenSafely(at)
                    if (appClosed || screenClosed) UsageCompactionScheduler.enqueueAfterSessionCompletion(this)
                }
            } catch (_: Exception) { }
            currentAttributedPackage = null
        }
    }

    private fun unregisterScreenReceiverSafely() {
        if (!receiverRegistered) return
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        receiverRegistered = false
    }

    companion object {
        const val ACTION_PAUSE_DATABASE = "com.usbtracker.local.ACCESSIBILITY_PAUSE_DATABASE"
        const val ACTION_RESUME_DATABASE = "com.usbtracker.local.ACCESSIBILITY_RESUME_DATABASE"
        private const val FOCUS_DEBOUNCE_MS = 250L
        private const val FOCUS_POLL_INTERVAL_MS = 2_000L
        private const val FOCUS_HINT_TTL_MS = 1_500L
    }
}

/** Tracks whether the user-enabled window detector is available to the UsageEvents collector. */
object ForegroundAccessibilityState {
    private const val PREFS = "foreground_accessibility_state"
    private const val KEY_CONNECTED = "service_connected"
    private const val KEY_LAST_PACKAGE = "last_focused_package"
    private const val KEY_LAST_FOCUS_AT = "last_focus_at"

    fun isEnabled(context: Context): Boolean {
        val component = ComponentName(context, ForegroundWindowAccessibilityService::class.java)
        val listedByManager = try {
            val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
                val service = info.resolveInfo?.serviceInfo
                service != null &&
                    service.packageName == context.packageName &&
                    service.name == ForegroundWindowAccessibilityService::class.java.name
            }
        } catch (_: Exception) {
            false
        }
        if (listedByManager) return true

        val enabled = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
        } catch (_: Exception) {
            ""
        }
        return enabled.split(':').any {
            it.equals(component.flattenToString(), ignoreCase = true) ||
                it.equals(component.flattenToShortString(), ignoreCase = true)
        }
    }

    fun isAvailable(context: Context): Boolean = isEnabled(context) &&
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CONNECTED, false)

    fun isConnected(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CONNECTED, false)

    fun setConnected(context: Context, connected: Boolean) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CONNECTED, connected)
        if (!connected) editor.remove(KEY_LAST_PACKAGE).remove(KEY_LAST_FOCUS_AT)
        editor.apply()
    }

    fun lastPackage(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_PACKAGE, null)

    fun setLastPackage(context: Context, packageName: String, at: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_PACKAGE, packageName)
            .putLong(KEY_LAST_FOCUS_AT, at)
            .apply()
    }
}
