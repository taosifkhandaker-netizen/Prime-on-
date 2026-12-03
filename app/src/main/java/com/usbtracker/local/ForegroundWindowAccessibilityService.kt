package com.usbtracker.local

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object ForegroundAccessibilityState {
    private const val PREFS_FILE = "foreground_accessibility_state"
    private const val KEY_CONNECTED = "service_connected"
    private const val KEY_LAST_PACKAGE = "last_focused_package"

    @Volatile
    private var liveConnected = false

    @Volatile
    private var liveLastPackage: String? = null

    fun setConnected(context: Context, connected: Boolean) {
        liveConnected = connected
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONNECTED, connected)
            .apply()
    }

    fun setLastPackage(context: Context, packageName: String?) {
        val cleaned = packageName?.takeIf { it.isNotBlank() }
        liveLastPackage = cleaned
        val editor = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE).edit()
        if (cleaned == null) editor.remove(KEY_LAST_PACKAGE) else editor.putString(KEY_LAST_PACKAGE, cleaned)
        editor.apply()
    }

    fun isEnabled(context: Context): Boolean {
        return try {
            val enabled = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            ) == 1
            if (!enabled) return false
            val expected = ComponentName(context, ForegroundWindowAccessibilityService::class.java)
            val flat = expected.flattenToString()
            val shortFlat = expected.flattenToShortString()
            val settingValue = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            settingValue.split(':').any { entry ->
                val trimmed = entry.trim()
                trimmed.equals(flat, ignoreCase = true) || trimmed.equals(shortFlat, ignoreCase = true)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isConnected(context: Context): Boolean {
        if (liveConnected) return true
        if (!isEnabled(context)) return false
        return context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_CONNECTED, false)
    }

    fun isAvailable(context: Context): Boolean = isEnabled(context) && isConnected(context)

    fun lastPackage(context: Context): String? {
        return liveLastPackage ?: context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getString(KEY_LAST_PACKAGE, null)
            ?.takeIf { it.isNotBlank() }
    }
}

class ForegroundWindowAccessibilityService :
    AccessibilityService(),
    ForegroundAttributionCoordinator.AccessibilitySynchronizer {

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var usageDb: UsageAnalyticsDb? = null
    private val databasePaused = AtomicBoolean(false)
    private var receiversRegistered = false

    @Volatile
    private var rememberedPackage: String? = null

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PAUSE_DATABASE -> pauseDatabaseAccess()
                ACTION_RESUME_DATABASE -> resumeDatabaseAccess()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> {
                    workerHandler?.post { reconcileForeground(System.currentTimeMillis()) }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = (serviceInfo ?: AccessibilityServiceInfo()).apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 100
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val thread = HandlerThread("PrimeOnAccessibilityWorker").apply { start() }
        workerThread = thread
        workerHandler = Handler(thread.looper)

        if (!receiversRegistered) {
            val filter = IntentFilter().apply {
                addAction(ACTION_PAUSE_DATABASE)
                addAction(ACTION_RESUME_DATABASE)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(controlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(controlReceiver, filter)
            }
            receiversRegistered = true
        }

        databasePaused.set(false)
        ForegroundAccessibilityState.setConnected(this, true)
        ForegroundAttributionCoordinator.registerAccessibilitySynchronizer(this)
        workerHandler?.post { reconcileForeground(System.currentTimeMillis()) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (databasePaused.get()) return
        val handler = workerHandler ?: return
        val eventTime = System.currentTimeMillis()
        val eventPkg = event?.packageName?.toString()?.takeIf { it.isNotBlank() }
        handler.post { reconcileForeground(eventTime, eventPkg) }
    }

    override fun onInterrupt() {
        // No transient feedback state to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardownService()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardownService()
        super.onDestroy()
    }

    override fun requestForegroundReconciliation(timeoutMillis: Long): Boolean {
        if (databasePaused.get()) return false
        val handler = workerHandler ?: return false
        if (Thread.currentThread() === workerThread) {
            return reconcileForeground(System.currentTimeMillis())
        }
        val latch = CountDownLatch(1)
        var ok = false
        val posted = handler.post {
            try {
                ok = reconcileForeground(System.currentTimeMillis())
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return false
        return try {
            latch.await(timeoutMillis.coerceAtLeast(100L), TimeUnit.MILLISECONDS) && ok
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun pauseDatabaseAccess() {
        databasePaused.set(true)
        val latch = CountDownLatch(1)
        val handler = workerHandler
        if (handler != null && Thread.currentThread() !== workerThread) {
            val posted = handler.post {
                try {
                    closeDbInternal()
                } finally {
                    latch.countDown()
                }
            }
            if (posted) {
                try {
                    latch.await(1_500L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        } else {
            closeDbInternal()
        }
    }

    private fun resumeDatabaseAccess() {
        rememberedPackage = null
        ForegroundAccessibilityState.setLastPackage(this, null)
        databasePaused.set(false)
        workerHandler?.post { reconcileForeground(System.currentTimeMillis()) }
    }

    private fun ensureDb(): UsageAnalyticsDb {
        val current = usageDb
        if (current != null) return current
        return UsageAnalyticsDb(this).also { usageDb = it }
    }

    private fun closeDbInternal() {
        try {
            usageDb?.close()
        } catch (_: Exception) {
        } finally {
            usageDb = null
        }
    }

    private fun reconcileForeground(at: Long, fallbackPackage: String? = null): Boolean {
        if (databasePaused.get()) return false
        return try {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            val interactive = power.isInteractive
            val resolvedPackage = if (interactive) resolveFocusedPackage(fallbackPackage) else null

            var sessionCompleted = false
            ForegroundAttributionCoordinator.withAttributionLock {
                if (databasePaused.get()) return@withAttributionLock
                val db = ensureDb()
                if (!interactive) {
                    val screenClosed = db.closeScreen(at)
                    val appClosed = db.closeApp(at)
                    sessionCompleted = screenClosed || appClosed
                    rememberedPackage = null
                    ForegroundAccessibilityState.setLastPackage(this, null)
                } else {
                    if (!db.hasOpenScreen()) db.openScreen(at)
                    if (!resolvedPackage.isNullOrBlank()) {
                        sessionCompleted = db.openApp(resolvedPackage, at)
                        rememberedPackage = resolvedPackage
                        ForegroundAccessibilityState.setLastPackage(this, resolvedPackage)
                    } else {
                        sessionCompleted = db.closeApp(at)
                        rememberedPackage = null
                        ForegroundAccessibilityState.setLastPackage(this, null)
                    }
                }
                db.recordUsageHeartbeat(
                    at,
                    true,
                    BatteryTrackingPrefs.isEnabled(this),
                    true
                )
            }

            UsageTrackingPrefs.clearCollectionError(this, "Accessibility")
            if (sessionCompleted) {
                try {
                    UsageCompactionScheduler.enqueueAfterSessionCompletion(this)
                } catch (_: Exception) {
                }
                sendBroadcast(Intent(UsageTrackingService.ACTION_USAGE_REFRESH).setPackage(packageName))
            }
            true
        } catch (e: Exception) {
            UsageTrackingPrefs.recordCollectionError(this, "Accessibility", e)
            false
        }
    }

    private fun resolveFocusedPackage(fallbackPackage: String?): String? {
        try {
            val activeWindows = windows
            if (!activeWindows.isNullOrEmpty()) {
                val focusedApp = activeWindows.firstOrNull { window ->
                    window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        (window.isFocused || window.isActive)
                } ?: activeWindows.firstOrNull { window ->
                    window.type == AccessibilityWindowInfo.TYPE_APPLICATION
                }
                val pkg = focusedApp?.root?.packageName?.toString()?.takeIf { it.isNotBlank() }
                if (pkg != null) return pkg
            }
        } catch (_: Exception) {
        }

        try {
            val rootPkg = rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() }
            if (rootPkg != null) return rootPkg
        } catch (_: Exception) {
        }

        return fallbackPackage?.takeIf { it.isNotBlank() } ?: rememberedPackage
    }

    private fun teardownService() {
        ForegroundAttributionCoordinator.unregisterAccessibilitySynchronizer(this)
        ForegroundAccessibilityState.setConnected(this, false)
        if (receiversRegistered) {
            try {
                unregisterReceiver(controlReceiver)
            } catch (_: Exception) {
            }
            receiversRegistered = false
        }
        val handler = workerHandler
        val thread = workerThread
        workerHandler = null
        workerThread = null
        if (handler != null) {
            handler.post {
                closeDbInternal()
                thread?.quitSafely()
            }
        } else {
            closeDbInternal()
            thread?.quitSafely()
        }
    }

    companion object {
        const val ACTION_PAUSE_DATABASE = "com.usbtracker.local.ACCESSIBILITY_PAUSE_DATABASE"
        const val ACTION_RESUME_DATABASE = "com.usbtracker.local.ACCESSIBILITY_RESUME_DATABASE"
    }
}
