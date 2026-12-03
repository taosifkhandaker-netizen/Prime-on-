package com.usbtracker.local

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** First-run, resumable setup for Prime ON's permissions and background services. */
class PermissionSetupWizardActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var summary: TextView
    private lateinit var progress: ProgressBar
    private lateinit var stepsContainer: LinearLayout

    private val bg = Color.rgb(7, 12, 20)
    private val cardBg = Color.rgb(19, 31, 47)
    private val accent = Color.rgb(45, 212, 191)
    private val primary = Color.rgb(239, 246, 255)
    private val secondary = Color.rgb(151, 169, 190)
    private val green = Color.rgb(74, 222, 128)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        if (!PermissionWizardPrefs.defaultsApplied(this)) applyDefaultServices()
        buildUi()
        refreshWizard()
    }

    override fun onResume() {
        super.onResume()
        FloatingTimerPrefs.setMainUiVisible(this, true)
        // Settings intents return here. Re-check each special permission and start anything
        // that the user has now allowed; never pretend Android granted a setting automatically.
        refreshWizardIfReady()
    }

    override fun onPause() {
        FloatingTimerPrefs.setMainUiVisible(this, false)
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 8102) refreshWizard()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(bg)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(TextView(this).apply {
            text = "PRIME ON · SETUP"
            textSize = 11f
            letterSpacing = .12f
            setTextColor(accent)
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Enable your monitoring services"
            textSize = 25f
            setTextColor(primary)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(5))
        })
        root.addView(TextView(this).apply {
            text = "Prime ON will turn on its available monitoring features by default. Android still requires you to approve protected permissions in system settings. Return here after each approval to update the checklist."
            textSize = 13f
            setTextColor(secondary)
            setLineSpacing(dp(3).toFloat(), 1f)
        })

        val progressCard = card().apply { setPadding(dp(15), dp(13), dp(15), dp(13)) }
        summary = TextView(this).apply { textSize = 13f; setTextColor(primary) }
        progressCard.addView(summary)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(42, 58, 74))
        }
        progressCard.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7)).apply { topMargin = dp(10) })
        root.addView(progressCard, topParams(18))

        stepsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(stepsContainer, topParams(16))

        val privacy = card().apply { setPadding(dp(14), dp(12), dp(14), dp(12)) }
        privacy.addView(TextView(this).apply {
            text = "Privacy and control"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(primary)
        })
        privacy.addView(TextView(this).apply {
            text = "The foreground detector records app package names and timestamps for usage attribution. It does not read screen text or typed content. You can disable any permission or service later from Android settings or Prime ON's Service center."
            textSize = 12f
            setTextColor(secondary)
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        root.addView(privacy, topParams(14))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val enableAll = button("Enable all available services") { applyDefaultServices(); refreshWizard() }
        actions.addView(enableAll)
        val finish = button("Finish setup") {
            PermissionWizardPrefs.setCompleted(this)
            startAvailableServices()
            Toast.makeText(this, "Prime ON setup saved. Services requiring approval remain listed in Service center.", Toast.LENGTH_LONG).show()
            finish()
        }
        finish.setBackgroundTintList(android.content.res.ColorStateList.valueOf(accent))
        finish.setTextColor(Color.rgb(5, 20, 25))
        actions.addView(finish, topParams(8))
        val later = button("Do this later") { finish() }
        later.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(32, 54, 74)))
        later.setTextColor(primary)
        actions.addView(later, topParams(8))
        root.addView(actions, topParams(18))
    }

    private fun refreshWizardIfReady() {
        if (!::stepsContainer.isInitialized) return
        startAvailableServices()
        refreshWizard()
    }

    private data class Step(
        val title: String,
        val description: String,
        val done: Boolean,
        val status: String,
        val actionLabel: String? = null,
        val action: (() -> Unit)? = null
    )

    private fun getSteps(): List<Step> {
        val notificationDone = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val usageDone = hasUsageAccess()
        val accessibilityDone = ForegroundAccessibilityState.isEnabled(this)
        val overlayDone = Settings.canDrawOverlays(this)
        val batteryOptimizationDone = isIgnoringBatteryOptimizations()
        val usageOn = UsageTrackingPrefs.isEnabled(this)
        val batteryOn = BatteryTrackingPrefs.isEnabled(this)
        val usbOn = Prefs.isMonitoringEnabled(this)
        val floatingOn = FloatingTimerPrefs.isEnabled(this)
        val autoRecoveryOn = Prefs.isAutoRecoveryEnabled(this)
        val notificationStep = Step(
            "Notifications", "Allow ongoing monitoring notifications so Android can show service status.",
            notificationDone, if (notificationDone) "Allowed" else "Permission needed",
            if (notificationDone) null else "Allow notifications"
        ) { requestNotificationPermission() }
        return listOf(
            notificationStep,
            Step("Usage Access", "Lets Prime ON read Android app-usage events to build foreground sessions and app battery attribution.",
                usageDone, if (usageDone) "Allowed" else "Permission needed", if (usageDone) null else "Open Usage Access settings") {
                openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            },
            Step("Foreground app detector", "Recommended for HyperOS and reliable app switching. Android requires you to enable Prime ON in Accessibility settings.",
                accessibilityDone, if (accessibilityDone) "Enabled" else "Manual approval required", if (accessibilityDone) "Manage Accessibility" else "Open Accessibility settings") {
                openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            Step("Display over other apps", "Required for the floating app timer and floating battery information window.",
                overlayDone, if (overlayDone) "Allowed" else "Permission needed", if (overlayDone) null else "Allow overlay") {
                openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            Step("Battery optimization", "Allow Prime ON to run with fewer background restrictions. Android and HyperOS may still apply their own limits.",
                batteryOptimizationDone, if (batteryOptimizationDone) "Unrestricted" else "Review recommended", if (batteryOptimizationDone) "Manage battery settings" else "Open battery settings") {
                openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
            Step("USB & charging monitor", "Records supported USB-host connection and charging sessions.",
                usbOn && Prefs.isServiceAlive(this), if (usbOn && Prefs.isServiceAlive(this)) "Running" else if (usbOn) "Enabled · starting" else "Off"),
            Step("UsageEvents background updates", "Collects Android app and screen usage events periodically. Usage Access is required for this collection path; the Accessibility detector is an independent foreground-session source.",
                usageOn, if (usageOn) "Enabled" else "Off"),
            Step("Battery data collection", "Samples whole-device battery current/charge-counter readings and attributes discharge to app sessions.",
                batteryOn, if (batteryOn) "Enabled" else "Off"),
            Step("Floating app timer", "Displays the foreground app timer over other apps when its permissions are available.",
                floatingOn && FloatingTimerPrefs.isServiceHeartbeatFresh(this),
                when {
                    !floatingOn -> "Off"
                    !overlayDone -> "Enabled · overlay approval needed"
                    !usageDone -> "Enabled · Usage Access needed"
                    FloatingTimerPrefs.isServiceHeartbeatFresh(this) -> "Running"
                    else -> "Enabled · waiting for service"
                },
                if (FloatingTimerPrefs.isServiceHeartbeatFresh(this)) null else when {
                    !overlayDone -> "Allow overlay"
                    !usageDone -> "Grant Usage Access"
                    else -> "Start floating timer"
                }) {
                when {
                    !Settings.canDrawOverlays(this) -> openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    !hasUsageAccess() -> openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    else -> startAvailableServices()
                }
            },
            Step("Automatic recovery", "Schedules recovery checks for monitoring services after Android or the device manufacturer stops them.",
                autoRecoveryOn, if (autoRecoveryOn) "Enabled" else "Off"),
            Step("HyperOS background autostart", "On Xiaomi/HyperOS, open Settings > Apps > Permissions > Background autostart and enable Prime ON. Then open Prime ON under Manage apps > Battery saver and choose No restrictions. Menu names vary by HyperOS version.",
                false, "Device setting · manual review", "Open Prime ON app settings") {
                openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        )
    }

    private fun refreshWizard() {
        val steps = getSteps()
        val completed = steps.count { it.done }
        summary.text = "$completed of ${steps.size} setup checks complete"
        progress.progress = completed * 100 / steps.size
        stepsContainer.removeAllViews()
        steps.forEachIndexed { index, step ->
            val item = card().apply { setPadding(dp(13), dp(12), dp(13), dp(12)) }
            val heading = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(this).apply {
                text = "${index + 1}. ${step.title}"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(primary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val state = TextView(this).apply {
                text = if (step.done) "✓" else "•"
                textSize = 19f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (step.done) green else secondary)
                gravity = Gravity.CENTER
            }
            heading.addView(title)
            heading.addView(state, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
            item.addView(heading)
            item.addView(TextView(this).apply {
                text = step.description
                textSize = 12f
                setTextColor(secondary)
                setPadding(0, dp(5), 0, dp(5))
                setLineSpacing(dp(2).toFloat(), 1f)
            })
            item.addView(TextView(this).apply {
                text = step.status
                textSize = 11f
                setTextColor(if (step.done) green else accent)
            })
            if (step.action != null && step.actionLabel != null) {
                item.addView(button(step.actionLabel, step.action).apply {
                    setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(32, 54, 74)))
                    setTextColor(primary)
                }, topParams(7))
            }
            stepsContainer.addView(item, topParams(if (index == 0) 0 else 8))
        }
    }

    private fun applyDefaultServices() {
        // Default-on features explicitly requested by the user.
        Prefs.setAutoRecoveryEnabled(this, true)
        BatterySessionCapturePrefs.setEnabled(this, true)
        // UsageEvents polling requires the Usage Access app-op. Accessibility collection
        // works independently and should not be represented as UsageEvents being enabled.
        UsageTrackingPrefs.setEnabled(this, hasUsageAccess())
        if (!BatteryTrackingPrefs.isEnabled(this)) BatteryStatsCollector.resetTrackingBaseline(this)
        BatteryTrackingPrefs.setEnabled(this, true)
        FloatingTimerPrefs.setEnabled(this, true)
        if (!Prefs.isMonitoringEnabled(this)) Prefs.setMonitoringEnabled(this, true)
        PermissionWizardPrefs.setDefaultsApplied(this)
        startAvailableServices()
        Toast.makeText(this, "Default monitoring services enabled. Complete the permission steps below.", Toast.LENGTH_LONG).show()
    }

    private fun startAvailableServices() {
        try {
            if (Prefs.isMonitoringEnabled(this)) {
                // Re-issuing the start request is safe and repairs a stale saved alive flag
                // after process death; MonitorService handles repeated starts idempotently.
                val intent = Intent(this, MonitorService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
                MonitorRecoveryScheduler.ensureScheduled(this)
            }
        } catch (_: Exception) { }

        val usageGranted = hasUsageAccess()
        val foregroundDetector = ForegroundAccessibilityState.isEnabled(this)
        if (PermissionWizardPrefs.defaultsApplied(this) && usageGranted) UsageTrackingPrefs.setEnabled(this, true)
        try {
            if (UsageTrackingPrefs.isEnabled(this) || BatteryTrackingPrefs.isEnabled(this) || BatterySessionCapturePrefs.isEnabled(this)) {
                if (usageGranted || foregroundDetector || BatteryTrackingPrefs.isEnabled(this) || BatterySessionCapturePrefs.isEnabled(this)) {
                    if (!UsageTrackingPrefs.isServiceAlive(this)) UsageTrackingService.start(this)
                    MonitorRecoveryScheduler.ensureScheduled(this)
                }
            }
        } catch (_: Exception) { }

        try {
            if (BatteryTrackingPrefs.isEnabled(this)) BatteryStatsCollector.sampleAsync(this)
        } catch (_: Exception) { }

        try {
            val restoreTimer = FloatingTimerPrefs.isEnabled(this) && Settings.canDrawOverlays(this) && usageGranted
            val restoreInfoWindow = FloatingInfoWindowPrefs.isEnabled(this) && Settings.canDrawOverlays(this)
            val timerNeedsRecovery = restoreTimer && !FloatingTimerPrefs.isServiceHeartbeatFresh(this)
            val infoNeedsRecovery = restoreInfoWindow && !FloatingInfoWindowPrefs.isOverlayHeartbeatFresh(this)
            if (timerNeedsRecovery || infoNeedsRecovery) FloatingAppTimerService.start(this)
        } catch (_: Exception) { }
    }

    private fun hasUsageAccess(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        } catch (_: Exception) { false }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8102)
        } else Toast.makeText(this, "Notifications are already allowed or not required on this Android version.", Toast.LENGTH_SHORT).show()
    }

    private fun openSettings(intent: Intent) {
        try { startActivity(intent) }
        catch (_: Exception) { Toast.makeText(this, "This settings page is not available on this device.", Toast.LENGTH_LONG).show() }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(cardBg)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.rgb(39, 57, 76))
        }
    }

    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setOnClickListener { action() }
    }

    private fun topParams(top: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

object PermissionWizardPrefs {
    private const val FILE = "permission_setup_wizard"
    private const val KEY_PROMPTED = "first_run_prompted"
    private const val KEY_DEFAULTS_APPLIED = "default_services_applied"
    private const val KEY_COMPLETED = "setup_completed"

    fun shouldPrompt(context: Context): Boolean = !context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_PROMPTED, false)
    fun markPrompted(context: Context) { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_PROMPTED, true).apply() }
    fun defaultsApplied(context: Context): Boolean = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_DEFAULTS_APPLIED, false)
    fun setDefaultsApplied(context: Context) { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_DEFAULTS_APPLIED, true).apply() }
    fun setCompleted(context: Context) { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_COMPLETED, true).apply() }
    fun isCompleted(context: Context): Boolean = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_COMPLETED, false)
}
